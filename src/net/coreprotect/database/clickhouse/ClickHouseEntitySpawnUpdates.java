package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.Map.Entry;
import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.Database;
import net.coreprotect.database.EntitySpawnUpdateCoordinator;
import net.coreprotect.database.Database.SavepointOperation;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.model.entity.EntitySpawnData.Operation;
import net.coreprotect.utility.DatabaseUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Location;
import org.bukkit.World;

final class ClickHouseEntitySpawnUpdates implements ConsumerEntitySpawnUpdates {
    private static final int SELECT_BATCH_SIZE = 500;
    private static final String COLUMNS = "rowid,producer_id,if(block_rowid_present=1,block_rowid,NULL) AS block_rowid,if(kill_rowid_present=1,kill_rowid,NULL) AS kill_rowid,uuid,current_wid,current_x,current_y,current_z,yaw,pitch,"
        + ClickHouseSchema.binary("if(entity_data_present=1,entity_data,NULL)", "data")
        + ",removed,batch_sequence,batch_ordinal,time,wid,x AS key_x,z AS key_z";
    private final ClickHouseConsumerWriteBatch owner;
    private final String eventTable;
    private final UUID datasetId;
    private final UUID producerId;
    private final Map<Integer, ClickHouseEntityState> states = new LinkedHashMap<>();
    private final Set<Integer> loadedTrackingRowIds = new HashSet<>();
    private final Set<UUID> loadedUuids = new HashSet<>();
    private final Set<Integer> loadedKillRowIds = new HashSet<>();
    private final EntitySpawnUpdateCoordinator coordinator = new EntitySpawnUpdateCoordinator();
    private boolean closed;

    ClickHouseEntitySpawnUpdates(ClickHouseConsumerWriteBatch owner, String eventTable) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.eventTable = Objects.requireNonNull(eventTable, "eventTable");
        this.datasetId = owner.database().getDatasetId();
        UUID databaseProducerId = owner.database().getProducerId();
        this.producerId = databaseProducerId != null
            ? databaseProducerId
            : (this.datasetId == null ? null : ClickHouseStorageIdentity.producerIdFor(this.datasetId));
    }

    void beginBatch() {
        this.ensureOpen();
        this.clearStateCache();
    }

    void batchPublished() {
        this.clearStateCache();
    }

    void batchDiscarded() {
        this.clearStateCache();
    }

    void register(ClickHouseEntityState state) {
        this.ensureOpen();
        this.cacheState(state, true);
    }

    @Override
    public void prefetch(List<EntitySpawnData> updates) throws Exception {
        this.ensureOpen();
        Set<Integer> rowIds = new LinkedHashSet<>();
        Set<UUID> uuids = new LinkedHashSet<>();
        Set<Integer> killRowIds = new LinkedHashSet<>();
        Set<Long> blockRowIds = new LinkedHashSet<>();

        for (EntitySpawnData data : updates) {
            if (data.getTrackingRowId() > 0) {
                rowIds.add(data.getTrackingRowId());
            }

            if (data.getUuid() != null) {
                uuids.add(data.getUuid());
            }

            if (data.getPreviousUuid() != null) {
                uuids.add(data.getPreviousUuid());
            }

            if (data.getKillRowId() > 0) {
                killRowIds.add(data.getKillRowId());
            }

            Operation operation = data.getOperation();
            if (operation != null) {
                switch (operation) {
                    case ROLLBACK:
                    case RESTORE:
                    case KILL_ROLLBACK:
                    case KILL_RESTORE:
                        addPositive(blockRowIds, data.getBlockRowId());
                        break;
                    case COMPOSITE_ROLLBACK:
                    case COMPOSITE_RESTORE:
                        addPositive(blockRowIds, data.getBlockRowId());
                        addPositive(blockRowIds, data.getPairedBlockRowId());
                }
            }
        }

        try {
            this.loadTrackingRows(rowIds);
            this.loadUuids(uuids);
            this.loadKillRowIds(killRowIds);
            this.owner.prefetchBlockTargets(blockRowIds);
        } catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            if (exception.getSuppressed().length != 0) {
                throw exception;
            }
        }
    }

    void linkBlock(int trackingRowId, long blockRowId) throws Exception {
        ClickHouseEntityState state = this.requireState(trackingRowId);
        if (state.getBlockRowId() != null) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("Entity spawn tracking row already has a block link");
        }

        this.append(trackingRowId, state.withBlockRowId(blockRowId));
    }

    void linkKill(UUID uuid, int killRowId) throws Exception {
        ClickHouseEntityState state = this.findByUuid(Objects.requireNonNull(uuid, "uuid"), null);
        if (state != null) {
            int trackingRowId = toTrackingRowId(state.getPointer().getRowId());
            this.requireAvailable(uuid, killRowId, trackingRowId);
            if (!Objects.equals(state.getKillRowId(), killRowId)) {
                this.append(trackingRowId, state.withKillRowId(killRowId));
            }
        }
    }

    void requireAvailable(UUID uuid, Integer killRowId, Integer allowedTrackingRowId) throws Exception {
        Objects.requireNonNull(uuid, "uuid");
        rejectDifferentOwner(this.findByUuid(uuid, null), allowedTrackingRowId, "entity UUID " + uuid);
        if (killRowId != null) {
            rejectDifferentOwner(this.findByKillRowId(killRowId), allowedTrackingRowId, "entity kill row " + killRowId);
        }
    }

    boolean checkpointLocation(int trackingRowId, int worldId, double x, double y, double z, float yaw, float pitch) throws Exception {
        ClickHouseEntityState state = this.requireState(trackingRowId);
        if (state.isRemoved()) {
            return false;
        }

        if (!sameBlock(state, worldId, x, y, z)) {
            this.append(trackingRowId, state.withLocation(worldId, x, y, z, yaw, pitch));
        }

        return true;
    }

    @Override
    public EntitySpawnIdentity apply(EntitySpawnData data) {
        Objects.requireNonNull(data, "data");
        this.ensureOpen();
        if (!this.coordinator.begin(data)) {
            return null;
        }

        EntitySpawnIdentity[] createdIdentity = new EntitySpawnIdentity[1];

        try {
            switch (data.getOperation()) {
                case VERIFY:
                    this.verify(data);
                    break;
                case LOCATION:
                    this.updateLocation(data);
                    break;
                case REMOVED:
                    this.owner.executeAtomically("entity_spawn_removal", () -> createdIdentity[0] = this.remove(data));
                    break;
                case REVIVED:
                    this.owner.executeAtomically("entity_spawn_revival", () -> this.revive(data));
                    break;
                default:
                    this.owner.executeAtomically("entity_spawn_transition", () -> this.applyTransition(data));
            }

            this.coordinator.applied(data);
        } catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            this.coordinator.permanentTransitionFailed(data, exception);
            ErrorReporter.report(exception);
        } catch (Exception exception) {
            this.coordinator.failed(data);
            Database.handleWriteFailure(exception);
        }

        return createdIdentity[0];
    }

    @Override
    public void applyCombined(EntityContainerRollbackUpdate update, SavepointOperation rowUpdate) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(rowUpdate, "rowUpdate");
        EntitySpawnData data = update.getTransition();
        int trackingRowId = data.getTrackingRowId();
        this.coordinator.beginCombined(update);

        try {
            this.owner.executeAtomically("entity_container_transition", () -> {
                this.applyCombinedTransition(data);
                rowUpdate.execute();
            });
            this.coordinator.combinedApplied(trackingRowId);
        } catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            this.coordinator.permanentCombinedFailed(data, exception);
            ErrorReporter.report(exception);
        } catch (Exception exception) {
            this.coordinator.combinedFailed(data);
            Database.handleWriteFailure(exception);
        }
    }

    @Override
    public void identityFound(UUID uuid) {
        this.coordinator.entityFound(uuid);
    }

    @Override
    public void afterCommit(boolean committed) {
        this.coordinator.afterCommit(committed);
        this.clearStateCache();
    }

    @Override
    public void afterRetain() {
        this.coordinator.afterRetain();
        this.clearStateCache();
    }

    @Override
    public void afterDiscard() {
        this.coordinator.afterDiscard();
        this.clearStateCache();
    }

    @Override
    public void close() {
        if (!this.closed) {
            this.afterCommit(false);
            this.closed = true;
        }
    }

    ClickHouseEntitySpawnUpdates.Checkpoint checkpoint() {
        this.ensureOpen();
        return new ClickHouseEntitySpawnUpdates.Checkpoint(this);
    }

    void restore(ClickHouseEntitySpawnUpdates.Checkpoint checkpoint) {
        this.ensureOpen();
        Objects.requireNonNull(checkpoint, "checkpoint");
        replace(this.states, checkpoint.states);
        replace(this.loadedTrackingRowIds, checkpoint.loadedTrackingRowIds);
        replace(this.loadedUuids, checkpoint.loadedUuids);
        replace(this.loadedKillRowIds, checkpoint.loadedKillRowIds);
        this.coordinator.restore(checkpoint.coordinator);
    }

    private void verify(EntitySpawnData data) throws Exception {
        if (this.findByUuid(data.getUuid(), false) == null) {
            this.coordinator.verificationMissing(data);
        } else {
            this.coordinator.verificationFound(data);
        }
    }

    private void updateLocation(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.findByUuid(data.getUuid(), false);
        if (state == null) {
            this.coordinator.locationMissing(data);
        } else {
            ClickHouseEntityState updated = withLocation(state, data.getLocation());
            if (!sameBlock(state, updated.getWorldId(), updated.getX(), updated.getY(), updated.getZ())) {
                this.append(toTrackingRowId(state.getPointer().getRowId()), updated);
            }

            this.coordinator.locationFound(data);
        }
    }

    private EntitySpawnIdentity remove(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.findByUuid(data.getUuid(), false);
        if (state != null) {
            this.append(toTrackingRowId(state.getPointer().getRowId()), withLocation(state, data.getLocation()).withData(null).withRemoved(true));
            return null;
        } else {
            return this.findByUuid(data.getUuid(), true) != null ? null : EntitySpawnStatement.insertTerminalIdentity(this.owner, data);
        }
    }

    private void revive(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.findByUuid(data.getPreviousUuid(), true);
        if (state == null) {
            state = this.findByUuid(data.getPreviousUuid(), false);
        }

        if (state != null) {
            this.requireAvailable(data.getUuid(), null, toTrackingRowId(state.getPointer().getRowId()));
            ClickHouseEntityState revived = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withRemoved(false);
            this.append(toTrackingRowId(state.getPointer().getRowId()), revived);
            this.coordinator.entityFound(data.getUuid());
        } else if (this.findByUuid(data.getUuid(), false) == null) {
            this.coordinator.entityMissing(data.getUuid());
        } else {
            this.coordinator.entityFound(data.getUuid());
        }
    }

    private void applyTransition(EntitySpawnData data) throws Exception {
        switch (data.getOperation()) {
            case ROLLBACK:
                this.applyRollback(data);
                break;
            case RESTORE:
                this.applyRestore(data);
                break;
            case KILL_ROLLBACK:
                this.applyKillRollback(data);
                break;
            case KILL_RESTORE:
                this.applyKillRestore(data);
                break;
            case COMPOSITE_ROLLBACK:
                this.applyCompositeRollback(data);
                break;
            case COMPOSITE_RESTORE:
                this.applyCompositeRestore(data);
            case VERIFY:
            case LOCATION:
            case REMOVED:
            case REVIVED:
            default:
                break;
            case CLAIM_RELEASE:
                this.requireState(data.getTrackingRowId());
                this.coordinator.transitionApplied(data.getTrackingRowId());
        }
    }

    private void applyCombinedTransition(EntitySpawnData data) throws Exception {
        if (!isTransition(data)) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("Unsupported combined entity spawn transition " + data.getOperation());
        }

        this.applyTransition(data);
    }

    private void applyRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireState(data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(data.getState()).withKillRowId(null).withRemoved(true);
        this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 13);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireState(data.getTrackingRowId());
        this.requireAvailable(data.getUuid(), null, data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withKillRowId(null).withRemoved(false);
        this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 13);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.entityFound(data.getUuid());
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyKillRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireKillState(data);
        this.requireAvailable(data.getUuid(), null, data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withRemoved(false);
        this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 3);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.entityFound(data.getUuid());
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyKillRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireKillState(data);
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(null).withRemoved(true);
        this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 3);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyCompositeRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireKillState(data);
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(data.getState()).withRemoved(true);
        this.updateBlockState(data.getBlockRowId(), 1, 13);
        this.updateBlockState(data.getPairedBlockRowId(), 1, 3);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyCompositeRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireKillState(data);
        ClickHouseEntityState updated = state.withData(null).withRemoved(true);
        this.updateBlockState(data.getBlockRowId(), 0, 13);
        this.updateBlockState(data.getPairedBlockRowId(), 0, 3);
        this.append(data.getTrackingRowId(), updated);
        this.coordinator.transitionApplied(data.getTrackingRowId());
    }

    private ClickHouseEntityState requireKillState(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = this.requireState(data.getTrackingRowId());
        if (state.getKillRowId() != null && state.getKillRowId() == data.getKillRowId()) {
            return state;
        } else {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("Entity spawn tracking row does not match kill row " + data.getKillRowId());
        }
    }

    private void updateBlockState(long rowId, int rolledBack, int expectedAction) throws Exception {
        if (!this.owner.updateBlockState(rowId, rolledBack, expectedAction)) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("ClickHouse block row " + rowId + " does not match action " + expectedAction);
        }
    }

    private ClickHouseEntityState requireState(int trackingRowId) throws Exception {
        ClickHouseEntityState state = this.findByRowId(trackingRowId);
        if (state == null) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("Missing entity spawn tracking row " + trackingRowId);
        } else {
            return state;
        }
    }

    private ClickHouseEntityState findByRowId(int trackingRowId) throws Exception {
        if (!this.loadedTrackingRowIds.contains(trackingRowId)) {
            this.loadTrackingRows(Collections.singleton(trackingRowId));
        }

        return this.states.get(trackingRowId);
    }

    private ClickHouseEntityState findByUuid(UUID uuid, Boolean removed) throws Exception {
        Objects.requireNonNull(uuid, "uuid");
        if (!this.loadedUuids.contains(uuid)) {
            this.loadUuids(Collections.singleton(uuid));
        }

        Map<Integer, ClickHouseEntityState> matches = new LinkedHashMap<>();

        for (Entry<Integer, ClickHouseEntityState> entry : this.states.entrySet()) {
            if (matches(entry.getValue(), uuid, removed)) {
                matches.put(entry.getKey(), entry.getValue());
            }
        }

        if (matches.size() > 1) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("ClickHouse entity UUID resolves to multiple tracking rows: " + uuid);
        } else {
            return matches.isEmpty() ? null : matches.values().iterator().next();
        }
    }

    private ClickHouseEntityState findByKillRowId(int killRowId) throws Exception {
        if (!this.loadedKillRowIds.contains(killRowId)) {
            this.loadKillRowIds(Collections.singleton(killRowId));
        }

        Map<Integer, ClickHouseEntityState> matches = new LinkedHashMap<>();

        for (Entry<Integer, ClickHouseEntityState> entry : this.states.entrySet()) {
            if (Objects.equals(entry.getValue().getKillRowId(), killRowId)) {
                matches.put(entry.getKey(), entry.getValue());
            }
        }

        if (matches.size() > 1) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("ClickHouse kill row resolves to multiple entity spawn rows: " + killRowId);
        } else {
            return matches.isEmpty() ? null : matches.values().iterator().next();
        }
    }

    private void loadTrackingRows(Set<Integer> rowIds) throws Exception {
        this.loadValues("rowid", missing(rowIds, this.loadedTrackingRowIds), "");
        this.loadedTrackingRowIds.addAll(rowIds);
    }

    private void loadUuids(Set<UUID> uuids) throws Exception {
        List<UUID> missing = missing(uuids, this.loadedUuids);
        List<String> values = new ArrayList<>(missing.size());

        for (UUID uuid : missing) {
            values.add(uuid.toString());
        }

        this.loadValues("uuid", values, "");
        this.loadedUuids.addAll(uuids);
    }

    private void loadKillRowIds(Set<Integer> killRowIds) throws Exception {
        this.loadValues("kill_rowid", missing(killRowIds, this.loadedKillRowIds), " AND kill_rowid_present=1");
        this.loadedKillRowIds.addAll(killRowIds);
    }

    private void loadValues(String column, List<?> values, String additionalFilter) throws Exception {
        if (!values.isEmpty()) {
            try (Connection connection = this.owner.openConnection()) {
                for (int offset = 0; offset < values.size(); offset += 500) {
                    List<?> batch = values.subList(offset, Math.min(offset + 500, values.size()));
                    StringJoiner placeholders = new StringJoiner(",");

                    for (int ignored = 0; ignored < batch.size(); ignored++) {
                        placeholders.add("?");
                    }

                    String sql = "SELECT "
                        + COLUMNS
                        + " FROM "
                        + this.eventTable
                        + " FINAL WHERE family=? AND origin_x IS NOT NULL AND (dataset_id=toUUID(?) OR (dataset_id=toUUID('00000000-0000-0000-0000-000000000000') AND write_version<6)) AND "
                        + column
                        + " IN("
                        + placeholders
                        + ")"
                        + additionalFilter;

                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        statement.setString(1, ClickHouseFamily.ENTITY_SPAWN.getTableName());
                        statement.setString(2, Objects.requireNonNull(this.datasetId, "datasetId").toString());

                        for (int index = 0; index < batch.size(); index++) {
                            statement.setObject(index + 3, batch.get(index));
                        }

                        try (ResultSet resultSet = statement.executeQuery()) {
                            while (resultSet.next()) {
                                ClickHouseEntityState state = this.readState(resultSet);
                                this.cacheState(state, false);
                            }
                        }
                    }
                }
            }
        }
    }

    private static <T> List<T> missing(Set<T> requested, Set<T> loaded) {
        List<T> values = new ArrayList<>(requested.size());

        for (T value : requested) {
            if (!loaded.contains(value)) {
                values.add(value);
            }
        }

        return values;
    }

    private static void addPositive(Set<Long> values, long value) {
        if (value > 0L) {
            values.add(value);
        }
    }

    private static void rejectDifferentOwner(ClickHouseEntityState owner, Integer allowedTrackingRowId, String identity) throws SQLException {
        if (owner != null) {
            int ownerRowId = toTrackingRowId(owner.getPointer().getRowId());
            if (allowedTrackingRowId == null || ownerRowId != allowedTrackingRowId) {
                throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException(
                    "ClickHouse " + identity + " already belongs to entity spawn row " + ownerRowId
                );
            }
        }
    }

    private ClickHouseEntityState readState(ResultSet resultSet) throws Exception {
        int rowId;
        try {
            rowId = toTrackingRowId(resultSet.getLong("rowid"));
        } catch (IllegalStateException exception) {
            throw new SQLDataException("Invalid ClickHouse entity spawn row ID", exception);
        }

        ClickHouseEventPointer pointer;
        try {
            UUID resolvedProducerId = this.resolveProducerId(resultSet.getString("producer_id"));
            pointer = new ClickHouseEventPointer(
                this.datasetId,
                ClickHouseFamily.ENTITY_SPAWN,
                resolvedProducerId,
                resultSet.getLong("batch_sequence"),
                resultSet.getInt("batch_ordinal"),
                rowId,
                (int)resultSet.getLong("time"),
                resultSet.getInt("wid"),
                resultSet.getInt("key_x"),
                resultSet.getInt("key_z")
            );
        } catch (IllegalArgumentException exception) {
            throw new SQLDataException("Invalid ClickHouse entity spawn event pointer for row " + rowId, exception);
        }

        byte[] data = DatabaseUtils.getBytes(resultSet, "data");
        return new ClickHouseEntityState(
            pointer,
            nullableLong(resultSet, "block_rowid"),
            nullableInteger(resultSet, "kill_rowid"),
            UUID.fromString(resultSet.getString("uuid")),
            resultSet.getInt("current_wid"),
            resultSet.getDouble("current_x"),
            resultSet.getDouble("current_y"),
            resultSet.getDouble("current_z"),
            resultSet.getFloat("yaw"),
            resultSet.getFloat("pitch"),
            data,
            resultSet.getInt("removed") == 1
        );
    }

    private UUID resolveProducerId(String rawProducerId) {
        if (rawProducerId != null && !rawProducerId.isEmpty() && !"00000000-0000-0000-0000-000000000000".equals(rawProducerId)) {
            UUID parsed = UUID.fromString(rawProducerId);
            return parsed.getMostSignificantBits() == 0L && parsed.getLeastSignificantBits() == 0L
                ? Objects.requireNonNull(this.producerId, "producerId")
                : parsed;
        } else {
            return Objects.requireNonNull(this.producerId, "producerId");
        }
    }

    private void append(int trackingRowId, ClickHouseEntityState state) throws SQLException {
        if (toTrackingRowId(state.getPointer().getRowId()) != trackingRowId) {
            throw new ClickHouseEntitySpawnUpdates.PermanentTransitionException("ClickHouse entity state does not match tracking row " + trackingRowId);
        }

        this.owner.requireBatch().addEntityState(state);
        this.cacheState(state, true);
    }

    private void cacheState(ClickHouseEntityState state, boolean replace) {
        int rowId = toTrackingRowId(state.getPointer().getRowId());
        if (replace) {
            this.states.put(rowId, state);
        } else {
            this.states.putIfAbsent(rowId, state);
        }

        this.loadedTrackingRowIds.add(rowId);
    }

    private void clearStateCache() {
        this.states.clear();
        this.loadedTrackingRowIds.clear();
        this.loadedUuids.clear();
        this.loadedKillRowIds.clear();
    }

    private static boolean isTransition(EntitySpawnData data) {
        Operation operation = data.getOperation();
        return operation == Operation.ROLLBACK
            || operation == Operation.RESTORE
            || operation == Operation.KILL_ROLLBACK
            || operation == Operation.KILL_RESTORE
            || operation == Operation.COMPOSITE_ROLLBACK
            || operation == Operation.COMPOSITE_RESTORE
            || operation == Operation.CLAIM_RELEASE;
    }

    private static boolean matches(ClickHouseEntityState state, UUID uuid, Boolean removed) {
        return state.getUuid().equals(uuid) && (removed == null || state.isRemoved() == removed);
    }

    private static ClickHouseEntityState withLocation(ClickHouseEntityState state, Location location) {
        if (location == null) {
            return state;
        }

        World world;
        try {
            world = location.getWorld();
        } catch (IllegalArgumentException unloadedWorld) {
            return state;
        }

        return world == null
            ? state
            : state.withLocation(
                WorldUtils.getWorldId(world.getName()), location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch()
            );
    }

    private static boolean sameBlock(ClickHouseEntityState state, int worldId, double x, double y, double z) {
        return state.getWorldId() == worldId
            && Math.floor(state.getX()) == Math.floor(x)
            && Math.floor(state.getY()) == Math.floor(y)
            && Math.floor(state.getZ()) == Math.floor(z);
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        Object value = resultSet.getObject(column);
        return value == null ? null : ((Number)value).longValue();
    }

    private static Integer nullableInteger(ResultSet resultSet, String column) throws SQLException {
        Object value = resultSet.getObject(column);
        return value == null ? null : ((Number)value).intValue();
    }

    private static int toTrackingRowId(long rowId) {
        if (rowId >= 1L && rowId <= 2147483647L) {
            return (int)rowId;
        } else {
            throw new IllegalStateException("ClickHouse entity spawn row ID is outside CoreProtect's signed integer compatibility range");
        }
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse entity spawn updates are closed");
        }
    }

    private static <K, V> void replace(Map<K, V> target, Map<K, V> source) {
        target.clear();
        target.putAll(source);
    }

    private static <E> void replace(Set<E> target, Set<E> source) {
        target.clear();
        target.addAll(source);
    }

    static final class Checkpoint {
        private final Map<Integer, ClickHouseEntityState> states;
        private final Set<Integer> loadedTrackingRowIds;
        private final Set<UUID> loadedUuids;
        private final Set<Integer> loadedKillRowIds;
        private final EntitySpawnUpdateCoordinator.Checkpoint coordinator;

        private Checkpoint(ClickHouseEntitySpawnUpdates updates) {
            this.states = new LinkedHashMap<>(updates.states);
            this.loadedTrackingRowIds = new HashSet<>(updates.loadedTrackingRowIds);
            this.loadedUuids = new HashSet<>(updates.loadedUuids);
            this.loadedKillRowIds = new HashSet<>(updates.loadedKillRowIds);
            this.coordinator = updates.coordinator.checkpoint();
        }
    }

    private static final class PermanentTransitionException extends SQLIntegrityConstraintViolationException {
        private static final long serialVersionUID = 1L;

        private PermanentTransitionException(String message) {
            super(message);
        }
    }
}
