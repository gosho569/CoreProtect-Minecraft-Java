package net.coreprotect.database.clickhouse;

import java.sql.SQLException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class ClickHouseStateBatch implements AutoCloseable {
    private final ClickHouseBatchIdentity identity;
    private final EnumMap<ClickHouseFamily, LinkedHashMap<Long, ClickHouseStateBatch.RollbackUpdate>> rollbackUpdates = new EnumMap<>(ClickHouseFamily.class);
    private final LinkedHashMap<Long, ClickHouseEntityState> entityStateUpdates = new LinkedHashMap<>();
    private boolean sealed;

    ClickHouseStateBatch(ClickHouseBatchIdentity identity) {
        this.identity = Objects.requireNonNull(identity, "identity");
    }

    void addRollback(ClickHouseEventPointer pointer, int rolledBack) {
        this.ensureWritable();
        Objects.requireNonNull(pointer, "pointer");
        if (!this.identity.getDatasetId().equals(pointer.getDatasetId())) {
            throw new IllegalArgumentException("ClickHouse rollback target belongs to a different dataset");
        }

        this.addRollback(new ClickHouseStateBatch.RollbackUpdate(pointer, rolledBack));
    }

    void addRollback(ClickHouseFamily family, long rowId, int time, int worldId, int x, int z, int rolledBack) {
        this.ensureWritable();
        this.addRollback(new ClickHouseStateBatch.RollbackUpdate(family, rowId, time, worldId, x, z, rolledBack));
    }

    void addEntityState(ClickHouseEntityState state) {
        this.ensureWritable();
        Objects.requireNonNull(state, "state");
        ClickHouseEventPointer pointer = state.getPointer();
        if (!this.identity.getDatasetId().equals(pointer.getDatasetId())) {
            throw new IllegalArgumentException("ClickHouse entity state belongs to a different dataset");
        }

        if (pointer.getFamily() != ClickHouseFamily.ENTITY_SPAWN) {
            throw new IllegalArgumentException("ClickHouse entity state requires an entity spawn target");
        }

        this.entityStateUpdates.put(pointer.getRowId(), state);
    }

    int appendTo(ClickHouseRowBinaryBuffer rows, int firstOrdinal, Map<Integer, Integer> partitionRowCounts) throws SQLException {
        if (this.sealed) {
            throw new IllegalStateException("ClickHouse state batch is already appended");
        }

        this.ensureWritable();
        Objects.requireNonNull(rows, "rows");
        Objects.requireNonNull(partitionRowCounts, "partitionRowCounts");
        int ordinal = firstOrdinal;

        for (Map<Long, ClickHouseStateBatch.RollbackUpdate> familyUpdates : this.rollbackUpdates.values()) {
            for (ClickHouseStateBatch.RollbackUpdate update : familyUpdates.values()) {
                this.beginSparseRow(rows, update, ordinal++);
                rows.set("rolled_back", update.rolledBack);
                int partitionId = ClickHouseSchema.eventPartitionId(update.family, update.time);
                int rowCount = ClickHouseLookupIndex.commitIndexedRow(rows, update.family, partitionId, ordinal, true);
                ordinal += rowCount - 1;
                partitionRowCounts.merge(partitionId, rowCount, Math::addExact);
            }
        }

        for (ClickHouseEntityState state : this.entityStateUpdates.values()) {
            ClickHouseEventPointer pointer = state.getPointer();
            this.beginSparseRow(rows, pointer, ordinal++);
            Long blockRowId = state.getBlockRowId();
            Integer killRowId = state.getKillRowId();
            rows.set("block_rowid", blockRowId);
            rows.set("kill_rowid", killRowId == null ? null : killRowId.longValue());
            rows.set("block_rowid_present", blockRowId == null ? 0 : 1);
            rows.set("kill_rowid_present", killRowId == null ? 0 : 1);
            rows.set("uuid", state.getUuid().toString());
            rows.set("current_wid", state.getWorldId());
            rows.set("current_x", state.getX());
            rows.set("current_y", state.getY());
            rows.set("current_z", state.getZ());
            rows.set("yaw", state.getYaw());
            rows.set("pitch", state.getPitch());
            byte[] data = state.getData();
            rows.set("entity_data", data);
            rows.set("entity_data_present", data == null ? 0 : 1);
            rows.set("removed", state.isRemoved() ? 1 : 0);
            commitRow(rows, "entity state update", pointer.getFamily(), pointer.getTime(), partitionRowCounts);
        }

        this.sealed = true;
        return ordinal;
    }

    int getRollbackCount() {
        int count = 0;

        for (Map<Long, ClickHouseStateBatch.RollbackUpdate> updates : this.rollbackUpdates.values()) {
            count += updates.size();
        }

        return count;
    }

    int getEntityStateCount() {
        return this.entityStateUpdates.size();
    }

    int getLocalOverlapCount(int eventCount) {
        int count = 0;

        for (Map<Long, ClickHouseStateBatch.RollbackUpdate> updates : this.rollbackUpdates.values()) {
            for (ClickHouseStateBatch.RollbackUpdate update : updates.values()) {
                if (this.isLocal(update, eventCount)) {
                    count++;
                }
            }
        }

        for (ClickHouseEntityState state : this.entityStateUpdates.values()) {
            if (this.isLocal(state.getPointer(), eventCount)) {
                count++;
            }
        }

        return count;
    }

    ClickHouseStateBatch.Checkpoint checkpoint() {
        this.ensureWritable();
        return new ClickHouseStateBatch.Checkpoint(this.rollbackUpdates, this.entityStateUpdates);
    }

    void restore(ClickHouseStateBatch.Checkpoint checkpoint) {
        this.ensureWritable();
        Objects.requireNonNull(checkpoint, "checkpoint");
        this.rollbackUpdates.clear();
        checkpoint.rollbackUpdates
            .forEach(
                (family, updates) -> this.rollbackUpdates
                    .put(family, new LinkedHashMap<>((Map<? extends Long, ? extends ClickHouseStateBatch.RollbackUpdate>)updates))
            );
        this.entityStateUpdates.clear();
        this.entityStateUpdates.putAll(checkpoint.entityStateUpdates);
    }

    @Override
    public void close() {
        this.sealed = true;
        this.rollbackUpdates.clear();
        this.entityStateUpdates.clear();
    }

    private void addRollback(ClickHouseStateBatch.RollbackUpdate update) {
        if (!isRollbackFamily(update.family)) {
            throw new IllegalArgumentException("ClickHouse rollback state is unsupported for " + update.family.getTableName());
        }

        if (update.rowId < 1L) {
            throw new IllegalArgumentException("ClickHouse rollback row IDs must be positive");
        }

        if (update.rolledBack >= 0 && update.rolledBack <= 3) {
            this.rollbackUpdates.computeIfAbsent(update.family, ignored -> new LinkedHashMap<>()).put(update.rowId, update);
        } else {
            throw new IllegalArgumentException("CoreProtect rolled-back state must be between 0 and 3");
        }
    }

    private void beginSparseRow(ClickHouseRowBinaryBuffer rows, ClickHouseStateBatch.RollbackUpdate update, int ordinal) {
        this.beginSparseRow(rows, update.family, update.rowId, update.time, update.worldId, update.x, update.z, ordinal);
    }

    private void beginSparseRow(ClickHouseRowBinaryBuffer rows, ClickHouseEventPointer pointer, int ordinal) {
        this.beginSparseRow(rows, pointer.getFamily(), pointer.getRowId(), pointer.getTime(), pointer.getWorldId(), pointer.getX(), pointer.getZ(), ordinal);
    }

    private void beginSparseRow(ClickHouseRowBinaryBuffer rows, ClickHouseFamily family, long rowId, int time, int worldId, int x, int z, int ordinal) {
        rows.beginRow();
        rows.set("write_version", 6);
        rows.set("dataset_id", this.identity.getDatasetId());
        rows.set("producer_id", this.identity.getProducerId());
        rows.set("batch_sequence", this.identity.getBatchSequence());
        rows.set("batch_id", this.identity.getBatchId());
        rows.set("batch_ordinal", ordinal);
        rows.set("family", family.getTableName());
        rows.set("rowid", rowId);
        rows.set("time", Integer.toUnsignedLong(time));
        rows.set("wid", worldId);
        rows.set("x", x);
        rows.set("z", z);
    }

    private static void commitRow(
        ClickHouseRowBinaryBuffer rows, String description, ClickHouseFamily family, int time, Map<Integer, Integer> partitionRowCounts
    ) throws SQLException {
        int partitionId = ClickHouseSchema.eventPartitionId(family, time);
        rows.commitRow(description, partitionId);
        partitionRowCounts.merge(partitionId, 1, Math::addExact);
    }

    private void ensureWritable() {
        if (this.sealed) {
            throw new IllegalStateException("ClickHouse state batch is sealed");
        }
    }

    private boolean isLocal(ClickHouseStateBatch.RollbackUpdate update, int eventCount) {
        return update.pointer != null && this.isLocal(update.pointer, eventCount);
    }

    private boolean isLocal(ClickHouseEventPointer pointer, int eventCount) {
        return this.identity.getDatasetId().equals(pointer.getDatasetId())
            && this.identity.getProducerId().equals(pointer.getProducerId())
            && this.identity.getBatchSequence() == pointer.getBatchSequence()
            && pointer.getBatchOrdinal() < eventCount;
    }

    private static boolean isRollbackFamily(ClickHouseFamily family) {
        return family == ClickHouseFamily.BLOCK
            || family == ClickHouseFamily.CONTAINER
            || family == ClickHouseFamily.ENTITY_CONTAINER
            || family == ClickHouseFamily.ITEM
            || family == ClickHouseFamily.SIGN;
    }

    static final class Checkpoint {
        private final EnumMap<ClickHouseFamily, LinkedHashMap<Long, ClickHouseStateBatch.RollbackUpdate>> rollbackUpdates = new EnumMap<>(
            ClickHouseFamily.class
        );
        private final LinkedHashMap<Long, ClickHouseEntityState> entityStateUpdates;

        private Checkpoint(
            EnumMap<ClickHouseFamily, LinkedHashMap<Long, ClickHouseStateBatch.RollbackUpdate>> rollbackUpdates,
            LinkedHashMap<Long, ClickHouseEntityState> entityStateUpdates
        ) {
            rollbackUpdates.forEach(
                (family, updates) -> this.rollbackUpdates
                    .put(family, new LinkedHashMap<>((Map<? extends Long, ? extends ClickHouseStateBatch.RollbackUpdate>)updates))
            );
            this.entityStateUpdates = new LinkedHashMap<>(entityStateUpdates);
        }
    }

    private static final class RollbackUpdate {
        private final ClickHouseFamily family;
        private final long rowId;
        private final int time;
        private final int worldId;
        private final int x;
        private final int z;
        private final ClickHouseEventPointer pointer;
        private final int rolledBack;

        private RollbackUpdate(ClickHouseEventPointer pointer, int rolledBack) {
            this.family = pointer.getFamily();
            this.rowId = pointer.getRowId();
            this.time = pointer.getTime();
            this.worldId = pointer.getWorldId();
            this.x = pointer.getX();
            this.z = pointer.getZ();
            this.pointer = pointer;
            this.rolledBack = rolledBack;
        }

        private RollbackUpdate(ClickHouseFamily family, long rowId, int time, int worldId, int x, int z, int rolledBack) {
            this.family = Objects.requireNonNull(family, "family");
            this.rowId = rowId;
            this.time = time;
            this.worldId = worldId;
            this.x = x;
            this.z = z;
            this.pointer = null;
            this.rolledBack = rolledBack;
        }
    }
}
