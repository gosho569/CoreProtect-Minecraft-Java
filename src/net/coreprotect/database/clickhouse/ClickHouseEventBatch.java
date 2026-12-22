package net.coreprotect.database.clickhouse;

import java.io.InputStream;
import java.sql.SQLException;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.Map.Entry;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.statement.BlockStatement;
import net.coreprotect.utility.serialize.BlockMetaCodec;
import net.coreprotect.utility.serialize.EntityDataCodec;

public final class ClickHouseEventBatch implements AutoCloseable {
    private static final long SINGLETON_ROW_ID = 1L;
    private final ClickHouseBatchIdentity identity;
    private final ClickHouseRowIdAllocator rowIdAllocator;
    private final ClickHouseRowBinaryBuffer rows = new ClickHouseRowBinaryBuffer(ClickHouseSchema.EVENT_COLUMNS, ClickHouseSchema.EVENT_COLUMN_TYPES);
    private final EnumMap<ClickHouseFamily, HashSet<Long>> versionRowIds = new EnumMap<>(ClickHouseFamily.class);
    private final TreeMap<Integer, Integer> partitionRowCounts = new TreeMap<>();
    private int eventCount;
    private int physicalCount;
    private int duplicateVersionCount;
    private int currentTime;
    private int currentWorldId;
    private int currentX;
    private int currentZ;
    private ClickHouseEventPointer lastPointer;
    private boolean sealed;
    private boolean closed;

    ClickHouseEventBatch(ClickHouseBatchIdentity identity, ClickHouseRowIdAllocator rowIdAllocator) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.rowIdAllocator = Objects.requireNonNull(rowIdAllocator, "rowIdAllocator");
    }

    void addReference(ReferenceKind kind, int id, String value) throws SQLException {
        switch (kind) {
            case ART:
                this.addArtMap(id, value);
                break;
            case BLOCK_DATA:
                this.addBlockDataMap(id, value);
                break;
            case ENTITY:
                this.addEntityMap(id, value);
                break;
            case MATERIAL:
                this.addMaterialMap(id, value);
                break;
            case WORLD:
                this.addWorld(id, value);
                break;
            default:
                throw new IllegalArgumentException("Unsupported ClickHouse reference kind: " + kind);
        }
    }

    public long addArtMap(int id, String art) throws SQLException {
        return this.addNamedMap(ClickHouseFamily.ART_MAP, id, art);
    }

    public long addBlock(int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.BLOCK, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("type", type);
        this.set("data", (long)data);
        this.setBinary("meta", meta);
        this.setBinary("blockdata", blockData);
        this.set("action", action);
        this.set("rolled_back", rolledBack);
        this.commitRow(ClickHouseFamily.BLOCK, rowId);
        return rowId;
    }

    public long addChat(int time, int userId, int worldId, int x, int y, int z, String message) throws SQLException {
        return this.addMessage(ClickHouseFamily.CHAT, time, userId, worldId, x, y, z, message);
    }

    public long addCommand(int time, int userId, int worldId, int x, int y, int z, String message) throws SQLException {
        return this.addMessage(ClickHouseFamily.COMMAND, time, userId, worldId, x, y, z, message);
    }

    public long addContainer(
        int time, int userId, int worldId, int x, int y, int z, int type, int data, int amount, byte[] metadata, int action, int rolledBack
    ) throws SQLException {
        return this.addContainer(ClickHouseFamily.CONTAINER, time, userId, 0, worldId, x, y, z, type, data, amount, metadata, action, rolledBack);
    }

    public long addEntityContainer(
        int time,
        int userId,
        int entitySpawnRowId,
        int worldId,
        int x,
        int y,
        int z,
        int type,
        int data,
        int amount,
        byte[] metadata,
        int action,
        int rolledBack
    ) throws SQLException {
        return this.addContainer(
            ClickHouseFamily.ENTITY_CONTAINER, time, userId, entitySpawnRowId, worldId, x, y, z, type, data, amount, metadata, action, rolledBack
        );
    }

    public long addEntityInteraction(
        int time, int userId, int entitySpawnRowId, int worldId, int x, int y, int z, int type, int action, byte[] metadata, int rolledBack
    ) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.ENTITY_INTERACTION, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("entity_spawn_rowid", (long)entitySpawnRowId);
        this.set("type", type);
        this.set("action", action);
        this.setBinary("metadata", metadata);
        this.set("rolled_back", rolledBack);
        this.commitRow(ClickHouseFamily.ENTITY_INTERACTION, rowId);
        return rowId;
    }

    public long addItem(int time, int userId, int worldId, int x, int y, int z, int type, byte[] data, int amount, int action, int rolledBack) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.ITEM, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("type", type);
        this.setBinary("payload", data);
        this.set("amount", amount);
        this.set("action", action);
        this.set("rolled_back", rolledBack);
        this.commitRow(ClickHouseFamily.ITEM, rowId);
        return rowId;
    }

    public long addDatabaseLock(int time, int status) throws SQLException {
        return this.addDatabaseLockVersion(1L, time, status);
    }

    public long addDatabaseLockVersion(long rowId, int time, int status) throws SQLException {
        this.beginExplicitRow(ClickHouseFamily.DATABASE_LOCK, rowId, time);
        this.set("status", status);
        this.set("database_lock_time", time);
        this.commitRow(ClickHouseFamily.DATABASE_LOCK, rowId);
        return rowId;
    }

    public long addEntity(int time, byte[] data) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.ENTITY, time);
        this.setEntityData("payload", data);
        this.commitRow(ClickHouseFamily.ENTITY, rowId);
        return rowId;
    }

    public long addEntitySpawn(
        int time,
        Long blockRowId,
        Integer killRowId,
        UUID uuid,
        int worldId,
        int currentWorldId,
        double originX,
        double originY,
        double originZ,
        double currentX,
        double currentY,
        double currentZ,
        float yaw,
        float pitch,
        byte[] data,
        int removed
    ) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.ENTITY_SPAWN, time);
        this.set("block_rowid", blockRowId);
        this.set("kill_rowid", killRowId == null ? null : killRowId.longValue());
        this.set("block_rowid_present", blockRowId == null ? 0 : 1);
        this.set("kill_rowid_present", killRowId == null ? 0 : 1);
        this.set("uuid", Objects.requireNonNull(uuid, "uuid").toString());
        this.set("wid", worldId);
        this.set("x", (int)Math.floor(originX));
        this.set("z", (int)Math.floor(originZ));
        this.set("current_wid", currentWorldId);
        this.set("origin_x", originX);
        this.set("origin_y", originY);
        this.set("origin_z", originZ);
        this.set("current_x", currentX);
        this.set("current_y", currentY);
        this.set("current_z", currentZ);
        this.set("yaw", yaw);
        this.set("pitch", pitch);
        this.setEntityData("entity_data", data);
        this.set("entity_data_present", data == null ? 0 : 1);
        this.set("removed", removed);
        this.commitRow(ClickHouseFamily.ENTITY_SPAWN, rowId);
        return rowId;
    }

    public long addEntityMap(int id, String entity) throws SQLException {
        return this.addNamedMap(ClickHouseFamily.ENTITY_MAP, id, entity);
    }

    public long addMaterialMap(int id, String material) throws SQLException {
        return this.addNamedMap(ClickHouseFamily.MATERIAL_MAP, id, material);
    }

    public long addBlockDataMap(int id, String blockData) throws SQLException {
        long rowId = this.beginExplicitRow(ClickHouseFamily.BLOCKDATA_MAP, id, 0);
        this.set("id", id);
        this.set("text", Objects.requireNonNull(blockData, "blockData"));
        this.commitRow(ClickHouseFamily.BLOCKDATA_MAP, rowId);
        return rowId;
    }

    public long addSession(int time, int userId, int worldId, int x, int y, int z, int action) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.SESSION, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("action", action);
        this.commitRow(ClickHouseFamily.SESSION, rowId);
        return rowId;
    }

    public long addSign(
        int time, int userId, int worldId, int x, int y, int z, int action, int color, int colorSecondary, int data, int waxed, int face, String... lines
    ) throws SQLException {
        if (lines != null && lines.length == 8) {
            long rowId = this.beginRow(ClickHouseFamily.SIGN, time);
            this.setLocation(userId, worldId, x, y, z);
            this.set("action", action);
            this.set("color", color);
            this.set("color_secondary", colorSecondary);
            this.set("sign_data", data);
            this.set("rolled_back", 0);
            this.set("waxed", waxed);
            this.set("face", face);

            for (int index = 0; index < lines.length; index++) {
                this.set("line_" + (index + 1), lines[index]);
            }

            this.commitRow(ClickHouseFamily.SIGN, rowId);
            return rowId;
        } else {
            throw new IllegalArgumentException("ClickHouse sign events require exactly eight lines");
        }
    }

    public long addSkull(int time, String owner, String skin) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.SKULL, time);
        this.set("name", owner == null ? "" : owner);
        this.set("text", skin == null ? "" : skin);
        this.commitRow(ClickHouseFamily.SKULL, rowId);
        return rowId;
    }

    public long addUserVersion(long rowId, int time, String userName, String uuid) throws SQLException {
        this.beginExplicitRow(ClickHouseFamily.USER, rowId, time);
        this.setUser(userName, uuid);
        this.commitRow(ClickHouseFamily.USER, rowId);
        return rowId;
    }

    public long addUsernameLog(int time, String uuid, String userName) throws SQLException {
        long rowId = this.beginRow(ClickHouseFamily.USERNAME_LOG, time);
        this.setUser(userName, uuid);
        this.commitRow(ClickHouseFamily.USERNAME_LOG, rowId);
        return rowId;
    }

    public long addVersion(int time, String version) throws SQLException {
        return this.addVersionRevision(1L, time, version);
    }

    public long addVersionRevision(long rowId, int time, String version) throws SQLException {
        this.beginExplicitRow(ClickHouseFamily.VERSION, rowId, time);
        this.set("version", Objects.requireNonNull(version, "version"));
        this.commitRow(ClickHouseFamily.VERSION, rowId);
        return rowId;
    }

    public long addWorld(int id, String world) throws SQLException {
        return this.addNamedMap(ClickHouseFamily.WORLD, id, world);
    }

    public void addCompatibilityRow(ClickHouseFamily family, long rowId, Map<String, ?> values) throws SQLException {
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(values, "values");
        if (family != ClickHouseFamily.DATABASE_LOCK && family != ClickHouseFamily.VERSION) {
            int time = numberOrZero(values.get("time")).intValue();
            this.beginExplicitRow(family, rowId, time);
            if (family == ClickHouseFamily.ENTITY_SPAWN) {
                this.set("x", originKey(values.get("origin_x")));
                this.set("z", originKey(values.get("origin_z")));
            }

            for (Entry<String, ?> entry : values.entrySet()) {
                String canonicalColumn = Objects.requireNonNull(entry.getKey(), "compatibility column");
                if (!canonicalColumn.equals("time")) {
                    if (canonicalColumn.equals("write_version") || isReservedCompatibilityColumn(canonicalColumn)) {
                        throw new IllegalArgumentException("Reserved ClickHouse compatibility column: " + canonicalColumn);
                    }

                    Object value = entry.getValue();
                    if (!canonicalColumn.equals("data") || family != ClickHouseFamily.ENTITY && family != ClickHouseFamily.ENTITY_SPAWN) {
                        if (canonicalColumn.equals("meta") && family == ClickHouseFamily.BLOCK) {
                            value = blockMetadata(value);
                        }
                    } else {
                        value = entityData(value);
                    }

                    String physicalColumn = compatibilityColumn(family, canonicalColumn);
                    if (physicalColumn.equals("user_id") && value instanceof Integer) {
                        value = Integer.toUnsignedLong((Integer)value);
                    }

                    this.set(physicalColumn, value);
                    if (family == ClickHouseFamily.ENTITY_SPAWN) {
                        if (canonicalColumn.equals("block_rowid")) {
                            this.set("block_rowid_present", value == null ? 0 : 1);
                        } else if (canonicalColumn.equals("kill_rowid")) {
                            this.set("kill_rowid_present", value == null ? 0 : 1);
                        } else if (canonicalColumn.equals("data")) {
                            this.set("entity_data_present", value == null ? 0 : 1);
                        }
                    }
                }
            }

            this.commitRow(family, rowId);
        } else {
            throw new IllegalArgumentException("ClickHouse core data requires a dedicated writer: " + family.getTableName());
        }
    }

    public int size() {
        return this.eventCount;
    }

    int physicalSize() {
        return this.physicalCount;
    }

    int storageRowCount() {
        return this.partitionRowCounts.values().stream().mapToInt(Integer::intValue).sum();
    }

    int logicalSize() {
        return this.eventCount - this.duplicateVersionCount;
    }

    Map<Integer, Integer> seal(ClickHouseStateBatch state) throws SQLException {
        if (this.sealed) {
            return this.partitionRowCounts;
        }

        this.ensureWritable();
        ClickHouseStateBatch requiredState = Objects.requireNonNull(state, "state");
        int nextOrdinal = requiredState.appendTo(this.rows, this.physicalCount, this.partitionRowCounts);
        this.appendCommitMarkers(nextOrdinal);
        this.rows.seal();
        this.sealed = true;
        return this.partitionRowCounts;
    }

    private void appendCommitMarkers(int firstOrdinal) throws SQLException {
        int ordinal = firstOrdinal;

        for (Entry<Integer, Integer> partition : this.partitionRowCounts.entrySet()) {
            this.rows.beginRow();
            this.rows.set("write_version", 6);
            this.rows.set("dataset_id", this.identity.getDatasetId());
            this.rows.set("producer_id", this.identity.getProducerId());
            this.rows.set("batch_sequence", this.identity.getBatchSequence());
            this.rows.set("batch_id", this.identity.getBatchId());
            this.rows.set("batch_ordinal", ordinal++);
            this.rows.set("family", "_batch_receipt");
            this.rows.set("rowid", this.identity.getBatchSequence());
            this.rows.set("wid", partition.getKey());
            this.rows.set("amount", partition.getValue());
            this.rows.commitRow("batch commit marker", partition.getKey());
        }
    }

    InputStream openRows() {
        if (!this.sealed) {
            throw new IllegalStateException("ClickHouse event batch is not sealed");
        } else {
            return this.rows.openStream();
        }
    }

    InputStream openRows(int partitionId) {
        if (!this.sealed) {
            throw new IllegalStateException("ClickHouse event batch is not sealed");
        } else {
            return this.rows.openStream(partitionId);
        }
    }

    ClickHouseEventPointer getLastPointer() {
        if (this.lastPointer == null) {
            throw new IllegalStateException("ClickHouse event batch has no rows");
        } else {
            return this.lastPointer;
        }
    }

    ClickHouseEventBatch.Checkpoint checkpoint() {
        this.ensureWritable();
        return new ClickHouseEventBatch.Checkpoint(
            this.rows.checkpoint(),
            this.eventCount,
            this.physicalCount,
            this.duplicateVersionCount,
            this.versionRowIds,
            this.partitionRowCounts,
            this.lastPointer
        );
    }

    void restore(ClickHouseEventBatch.Checkpoint checkpoint) {
        this.ensureWritable();
        Objects.requireNonNull(checkpoint, "checkpoint");
        this.rows.restore(checkpoint.bufferSize);
        this.eventCount = checkpoint.eventCount;
        this.physicalCount = checkpoint.physicalCount;
        this.duplicateVersionCount = checkpoint.duplicateVersionCount;
        this.versionRowIds.clear();
        checkpoint.versionRowIds.forEach((family, rowIds) -> this.versionRowIds.put(family, new HashSet<>((Collection<? extends Long>)rowIds)));
        this.partitionRowCounts.clear();
        this.partitionRowCounts.putAll(checkpoint.partitionRowCounts);
        this.lastPointer = checkpoint.lastPointer;
    }

    @Override
    public void close() {
        this.closed = true;
        this.sealed = true;
        this.rows.close();
    }

    private long addNamedMap(ClickHouseFamily family, int id, String name) throws SQLException {
        long rowId = this.beginExplicitRow(family, id, 0);
        this.set("id", id);
        this.set("name", Objects.requireNonNull(name, family.getTableName()));
        this.commitRow(family, rowId);
        return rowId;
    }

    private long addMessage(ClickHouseFamily family, int time, int userId, int worldId, int x, int y, int z, String message) throws SQLException {
        long rowId = this.beginRow(family, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("message", Objects.requireNonNull(message, "message"));
        this.commitRow(family, rowId);
        return rowId;
    }

    private long addContainer(
        ClickHouseFamily family,
        int time,
        int userId,
        int entitySpawnRowId,
        int worldId,
        int x,
        int y,
        int z,
        int type,
        int data,
        int amount,
        byte[] metadata,
        int action,
        int rolledBack
    ) throws SQLException {
        long rowId = this.beginRow(family, time);
        this.setLocation(userId, worldId, x, y, z);
        this.set("entity_spawn_rowid", (long)entitySpawnRowId);
        this.set("type", type);
        this.set("data", (long)data);
        this.set("amount", amount);
        this.setBinary("metadata", metadata);
        this.set("action", action);
        this.set("rolled_back", rolledBack);
        this.commitRow(family, rowId);
        return rowId;
    }

    private long beginRow(ClickHouseFamily family, int time) throws SQLException {
        return this.beginRow(family, this.rowIdAllocator.nextRowId(family), time);
    }

    private long beginExplicitRow(ClickHouseFamily family, long rowId, int time) {
        this.ensureWritable();
        this.rowIdAllocator.observeRowId(family, rowId);
        return this.beginRow(family, rowId, time);
    }

    private long beginRow(ClickHouseFamily family, long rowId, int time) {
        this.ensureWritable();
        Objects.requireNonNull(family, "family");
        if (this.physicalCount > 2147483645) {
            throw new IllegalStateException("ClickHouse event batch exceeds the supported row count");
        }

        if (rowId < 1L) {
            throw new IllegalArgumentException("ClickHouse compatibility row IDs must be positive");
        }

        this.rows.beginRow();
        this.rows.set("write_version", 6);
        this.currentTime = time;
        this.currentWorldId = 0;
        this.currentX = 0;
        this.currentZ = 0;
        this.set("dataset_id", this.identity.getDatasetId());
        this.set("producer_id", this.identity.getProducerId());
        this.set("batch_sequence", this.identity.getBatchSequence());
        this.set("batch_id", this.identity.getBatchId());
        this.set("batch_ordinal", this.physicalCount);
        this.set("family", family.getTableName());
        this.set("rowid", rowId);
        this.set("time", Integer.toUnsignedLong(time));
        if (family == ClickHouseFamily.USER) {
            this.set("data", Integer.toUnsignedLong(time));
        }

        return rowId;
    }

    private void setLocation(int userId, int worldId, int x, int y, int z) {
        this.set("user_id", Integer.toUnsignedLong(userId));
        this.set("wid", worldId);
        this.set("x", x);
        this.set("y", y);
        this.set("z", z);
    }

    private void setUser(String userName, String uuid) {
        this.set("user_name", Objects.requireNonNull(userName, "userName"));
        this.set("uuid", uuid != null && !uuid.isEmpty() ? uuid : null);
    }

    private void setBinary(String column, byte[] value) {
        this.set(column, value);
    }

    private void setEntityData(String column, byte[] value) {
        if (value != null && !EntityDataCodec.isEncoded(value)) {
            throw new IllegalArgumentException("Entity data does not use the CoreProtect binary format");
        }

        this.set(column, value);
    }

    private static Object entityData(Object value) {
        if (value == null) {
            return null;
        }

        if (value instanceof byte[]) {
            if (!EntityDataCodec.isEncoded((byte[])value)) {
                throw new IllegalArgumentException("Entity data does not use the CoreProtect binary format");
            } else {
                return value;
            }
        } else {
            throw new IllegalArgumentException("ClickHouse entity data must be binary");
        }
    }

    private static Object blockMetadata(Object value) {
        if (value == null) {
            return null;
        }

        if (!(value instanceof byte[])) {
            throw new IllegalArgumentException("ClickHouse block metadata must be binary");
        }

        byte[] data = (byte[])value;
        if (!isJavaSerialization(data) && !BlockMetaCodec.isEncoded(data)) {
            return data;
        }

        try {
            return BlockStatement.transcodeMetadata(data, DatabaseType.CLICKHOUSE);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to transcode ClickHouse block metadata", exception);
        }
    }

    private static boolean isJavaSerialization(byte[] data) {
        return data.length >= 2 && data[0] == -84 && data[1] == -19;
    }

    private void set(String column, Object value) {
        Object storedValue = value;
        if (column.equals("wid") || column.equals("x") || column.equals("z")) {
            storedValue = numberOrZero(value);
            this.rows.set(column + "_present", value == null ? 0 : 1);
        }

        this.rows.set(column, storedValue);
        if (storedValue != null) {
            switch (column) {
                case "time":
                    this.currentTime = ((Number)storedValue).intValue();
                    break;
                case "wid":
                    this.currentWorldId = ((Number)storedValue).intValue();
                    break;
                case "x":
                    this.currentX = ((Number)storedValue).intValue();
                    break;
                case "z":
                    this.currentZ = ((Number)storedValue).intValue();
            }
        }
    }

    private void commitRow(ClickHouseFamily family, long rowId) throws SQLException {
        int partitionId = ClickHouseSchema.eventPartitionId(family, this.currentTime);
        int rowCount = ClickHouseLookupIndex.commitIndexedRow(this.rows, family, partitionId, this.physicalCount + 1, false);
        this.partitionRowCounts.merge(partitionId, rowCount, Math::addExact);
        if (isVersionedFamily(family) && !this.versionRowIds.computeIfAbsent(family, ignored -> new HashSet<>()).add(rowId)) {
            this.duplicateVersionCount++;
        }

        this.lastPointer = new ClickHouseEventPointer(
            this.identity.getDatasetId(),
            family,
            this.identity.getProducerId(),
            this.identity.getBatchSequence(),
            this.physicalCount,
            rowId,
            this.currentTime,
            this.currentWorldId,
            this.currentX,
            this.currentZ
        );
        this.physicalCount += rowCount;
        this.eventCount++;
    }

    private static boolean isVersionedFamily(ClickHouseFamily family) {
        return family == ClickHouseFamily.DATABASE_LOCK || family == ClickHouseFamily.USER || family == ClickHouseFamily.VERSION;
    }

    private static Number numberOrZero(Object value) {
        return value == null ? 0 : (Number)value;
    }

    private static Integer originKey(Object value) {
        return value == null ? null : (int)Math.floor(((Number)value).doubleValue());
    }

    private static boolean isReservedCompatibilityColumn(String column) {
        switch (column) {
            case "dataset_id":
            case "producer_id":
            case "batch_sequence":
            case "batch_id":
            case "batch_ordinal":
            case "family":
            case "rowid":
                return true;
            default:
                return false;
        }
    }

    private static String compatibilityColumn(ClickHouseFamily family, String column) {
        if (column.equals("user")) {
            return family != ClickHouseFamily.USER && family != ClickHouseFamily.USERNAME_LOG ? "user_id" : "user_name";
        }

        if (column.equals("data")) {
            if (family == ClickHouseFamily.ITEM || family == ClickHouseFamily.ENTITY) {
                return "payload";
            }

            if (family == ClickHouseFamily.ENTITY_SPAWN) {
                return "entity_data";
            }

            if (family == ClickHouseFamily.BLOCKDATA_MAP) {
                return "text";
            }

            if (family == ClickHouseFamily.SIGN) {
                return "sign_data";
            }
        }

        if (family == ClickHouseFamily.ENTITY_SPAWN && (column.equals("x") || column.equals("y") || column.equals("z"))) {
            return "current_" + column;
        } else if (family == ClickHouseFamily.ART_MAP && column.equals("art")
            || family == ClickHouseFamily.ENTITY_MAP && column.equals("entity")
            || family == ClickHouseFamily.MATERIAL_MAP && column.equals("material")
            || family == ClickHouseFamily.WORLD && column.equals("world")
            || family == ClickHouseFamily.SKULL && column.equals("owner")) {
            return "name";
        } else {
            return family == ClickHouseFamily.SKULL && column.equals("skin") ? "text" : column;
        }
    }

    private void ensureWritable() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse event batch is closed");
        }

        if (this.sealed) {
            throw new IllegalStateException("ClickHouse event batch is already sealed");
        }
    }

    static final class Checkpoint {
        private final int bufferSize;
        private final int eventCount;
        private final int physicalCount;
        private final int duplicateVersionCount;
        private final EnumMap<ClickHouseFamily, HashSet<Long>> versionRowIds = new EnumMap<>(ClickHouseFamily.class);
        private final TreeMap<Integer, Integer> partitionRowCounts;
        private final ClickHouseEventPointer lastPointer;

        private Checkpoint(
            int bufferSize,
            int eventCount,
            int physicalCount,
            int duplicateVersionCount,
            EnumMap<ClickHouseFamily, HashSet<Long>> versionRowIds,
            Map<Integer, Integer> partitionRowCounts,
            ClickHouseEventPointer lastPointer
        ) {
            this.bufferSize = bufferSize;
            this.eventCount = eventCount;
            this.physicalCount = physicalCount;
            this.duplicateVersionCount = duplicateVersionCount;
            versionRowIds.forEach((family, rowIds) -> this.versionRowIds.put(family, new HashSet<>((Collection<? extends Long>)rowIds)));
            this.partitionRowCounts = new TreeMap<>(partitionRowCounts);
            this.lastPointer = lastPointer;
        }
    }
}
