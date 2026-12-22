package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.Database.SavepointOperation;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.StringUtils;

public final class ClickHouseConsumerWriteBatch implements ConsumerWriteBatch {
    private static final int TARGET_BATCH_ROWS = 100000;
    private final ClickHouseDatabase database;
    private final String userTable;
    private final String usernameLogTable;
    private final ClickHouseEntitySpawnUpdates entitySpawnUpdates;
    private final EnumMap<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> localPointers = new EnumMap<>(ClickHouseFamily.class);
    private final Map<Long, Integer> localBlockActions = new HashMap<>();
    private final Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByName = new HashMap<>();
    private final Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByUuid = new HashMap<>();
    private final Map<String, Integer> userAliases = new HashMap<>();
    private final Set<String> usernameHistory = new HashSet<>();
    private final EnumMap<ReferenceKind, Map<Integer, String>> localReferences = new EnumMap<>(ReferenceKind.class);
    private final EnumMap<ReferenceKind, Map<String, Integer>> localReferenceIds = new EnumMap<>(ReferenceKind.class);
    private ClickHouseWriteBatch batch;
    private boolean closed;
    private boolean commitAttempted;
    private boolean commitDefinitelyRejected;
    private Throwable commitFailure;
    private boolean ownsConsumerTransaction;
    private Integer pendingDatabaseLockStatus;

    public ClickHouseConsumerWriteBatch(ClickHouseDatabase database, String prefix) {
        this.database = Objects.requireNonNull(database, "database");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        this.userTable = ClickHouseIdentifiers.quote(validatedPrefix + ClickHouseFamily.USER.getTableName(), "ClickHouse table");
        this.usernameLogTable = ClickHouseIdentifiers.quote(validatedPrefix + ClickHouseFamily.USERNAME_LOG.getTableName(), "ClickHouse table");
        this.entitySpawnUpdates = new ClickHouseEntitySpawnUpdates(this, ClickHouseIdentifiers.quote(validatedPrefix + "event_data", "ClickHouse table"));
    }

    @Override
    public void begin() throws SQLException {
        this.ensureOpen();
        if (this.batch != null) {
            throw new IllegalStateException("ClickHouse consumer batch is already active");
        }

        this.commitAttempted = false;
        this.commitDefinitelyRejected = false;
        this.commitFailure = null;
        this.batch = this.database.newWriteBatch();
        this.clearBatchState();
        this.entitySpawnUpdates.beginBatch();
        this.ownsConsumerTransaction = Consumer.isConsumerThread() && !Consumer.transacting;
        if (this.ownsConsumerTransaction) {
            Consumer.transacting = true;
        }
    }

    @Override
    public boolean commit() {
        ClickHouseWriteBatch current = this.requireBatch();
        boolean published = false;

        try {
            this.database.publish(current);
            published = true;

            try {
                Map<Integer, String> blockData = this.localReferences.get(ReferenceKind.BLOCK_DATA);
                if (blockData != null && !blockData.isEmpty()) {
                    this.database.cachePublishedBlockData(blockData);
                }

                this.localReferences.forEach((kind, references) -> references.forEach((id, value) -> ConfigHandler.cachePublishedIdentifier(kind, id, value)));
                this.publishUserCaches();
                if (this.pendingDatabaseLockStatus != null) {
                    this.database.recordDatabaseLockStatus(this.pendingDatabaseLockStatus);
                }
            } finally {
                this.entitySpawnUpdates.batchPublished();
            }

            return true;
        } catch (Exception exception) {
            this.commitFailure = exception;
            ErrorReporter.report(exception);
            return published;
        } finally {
            this.commitAttempted = current.wasPublicationAttempted();
            this.commitDefinitelyRejected = current.wasPublicationDefinitelyRejected();
            current.close();
            this.batch = null;
            if (!published) {
                this.entitySpawnUpdates.batchDiscarded();
            }

            this.clearBatchState();
            this.releaseConsumerTransaction();
        }
    }

    @Override
    public boolean wasCommitAttempted() {
        return this.commitAttempted;
    }

    @Override
    public boolean wasCommitDefinitelyRejected() {
        return this.commitDefinitelyRejected;
    }

    @Override
    public Throwable getCommitFailure() {
        return this.commitFailure;
    }

    @Override
    public boolean shouldCommit() {
        return this.batch != null && this.batch.size() >= 100000;
    }

    @Override
    public void rollback() {
        if (this.batch != null) {
            this.batch.close();
            this.batch = null;
            this.clearBatchState();
            this.entitySpawnUpdates.batchDiscarded();
            this.releaseConsumerTransaction();
        }
    }

    private void releaseConsumerTransaction() {
        if (this.ownsConsumerTransaction) {
            this.ownsConsumerTransaction = false;
            Consumer.transacting = false;
            Consumer.interrupt = false;
        }
    }

    @Override
    public void executeAtomically(String name, SavepointOperation operation) throws Exception {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(operation, "operation");
        ClickHouseWriteBatch current = this.requireBatch();
        ClickHouseWriteBatch.Checkpoint batchCheckpoint = current.checkpoint();
        ClickHouseConsumerWriteBatch.AdapterCheckpoint adapterCheckpoint = this.checkpoint();
        ClickHouseEntitySpawnUpdates.Checkpoint entityCheckpoint = this.entitySpawnUpdates.checkpoint();

        try {
            operation.execute();
        } catch (Exception exception) {
            try {
                current.restore(batchCheckpoint);
                this.restore(adapterCheckpoint);
                this.entitySpawnUpdates.restore(entityCheckpoint);
            } catch (RuntimeException restoreException) {
                exception.addSuppressed(restoreException);
                this.rollback();
            }

            throw exception;
        }
    }

    @Override
    public int resolveUserId(String user, String uuid) throws Exception {
        this.requireBatch();
        String requiredUser = StringUtils.normalizeUsername(requireText(user, "user"));
        String normalizedUuid = normalizeUuid(uuid);
        String cacheKey = normalizeName(requiredUser);
        Integer cachedId = this.cachedUserId(cacheKey, normalizedUuid);
        return cachedId != null ? cachedId : this.resolveUser(requiredUser, normalizedUuid, currentTime(), false).row.id;
    }

    private ClickHouseConsumerWriteBatch.UserResolution resolveUser(String user, String uuid, int time, boolean updateIdentity) throws Exception {
        String cacheKey = normalizeName(user);
        ClickHouseConsumerWriteBatch.UserRow row = null;
        if (!uuid.isEmpty()) {
            row = this.usersByUuid.get(uuid);
            if (row == null) {
                row = this.findUserByUuid(uuid);
            }
        }

        if (row == null) {
            row = this.usersByName.get(cacheKey);
            if (row == null) {
                row = this.findUserByName(user);
            }
        }

        Integer existingId = row != null && (uuid.isEmpty() || row.uuid.isEmpty() || uuid.equals(row.uuid)) ? row.id : null;
        int rowId = this.database.canonicalUserId(user, uuid, existingId);
        if (row == null || row.id != rowId) {
            row = this.findStagedUserById(rowId);
            if (row == null) {
                row = this.findUserById(rowId);
            }
        }

        boolean changed = row == null;
        if (changed) {
            this.events().addUserVersion(rowId, time, user, uuid);
            row = new ClickHouseConsumerWriteBatch.UserRow(rowId, user, uuid);
        } else if (uuid.isEmpty() || !row.uuid.isEmpty() && (!updateIdentity || user.equalsIgnoreCase(row.name) && uuid.equals(row.uuid))) {
            if (updateIdentity) {
                this.events().addUserVersion(rowId, time, user, uuid);
            }
        } else {
            this.events().addUserVersion(rowId, time, user, uuid);
            this.unstageUser(row);
            row = new ClickHouseConsumerWriteBatch.UserRow(rowId, user, uuid);
            changed = true;
        }

        this.stageUser(user, row);
        this.userAliases.put(cacheKey, row.id);
        return new ClickHouseConsumerWriteBatch.UserResolution(row, changed);
    }

    @Override
    public void recordUsername(String user, String uuid, int retainHistory, int time) throws Exception {
        this.requireBatch();
        String requiredUser = StringUtils.normalizeUsername(requireText(user, "user"));
        String requiredUuid = requireText(uuid, "uuid");
        if (!ConfigHandler.isBlacklisted(requiredUser)) {
            ClickHouseConsumerWriteBatch.UserResolution resolution = this.resolveUser(requiredUser, requiredUuid, time, true);
            if (retainHistory == 1 && (resolution.changed || !this.hasUsernameHistory(requiredUuid, requiredUser))) {
                this.events().addUsernameLog(time, requiredUuid, requiredUser);
                this.usernameHistory.add(historyKey(requiredUuid, requiredUser));
            }
        }
    }

    @Override
    public void updateDatabaseLock(int status, int time) throws Exception {
        this.requireBatch();
        this.events().addDatabaseLock(time, status);
        this.pendingDatabaseLockStatus = status;
    }

    @Override
    public void addReference(ReferenceKind kind, int batchCount, int id, String value) throws Exception {
        this.requireBatch();
        Objects.requireNonNull(kind, "kind");
        String requiredValue = Objects.requireNonNull(value, "value");
        Map<Integer, String> references = this.localReferences.computeIfAbsent(kind, ignored -> new HashMap<>());
        Map<String, Integer> referenceIds = this.localReferenceIds.computeIfAbsent(kind, ignored -> new HashMap<>());
        Integer existingId = referenceIds.get(requiredValue);
        if (existingId != null && existingId != id) {
            throw referenceConflict(kind, id, requiredValue, existingId, requiredValue);
        }

        String stagedValue = references.get(id);
        if (stagedValue != null) {
            if (!stagedValue.equals(requiredValue)) {
                throw referenceConflict(kind, id, requiredValue, id, stagedValue);
            }
        } else {
            this.events().addReference(kind, id, requiredValue);
            references.put(id, requiredValue);
            referenceIds.put(requiredValue, id);
        }
    }

    @Override
    public void addBlock(
        int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack
    ) throws Exception {
        this.events().addBlock(time, userId, worldId, x, y, z, type, data, meta, blockData, action, rolledBack);
    }

    @Override
    public long addBlockReturningId(
        int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack
    ) throws Exception {
        long rowId = this.events().addBlock(time, userId, worldId, x, y, z, type, data, meta, blockData, action, rolledBack);
        this.registerPointer(ClickHouseFamily.BLOCK, rowId);
        this.localBlockActions.put(rowId, action);
        return rowId;
    }

    @Override
    public int addSkull(int time, String owner, String skin) throws Exception {
        return toIntId(this.events().addSkull(time, owner, skin), "skull");
    }

    @Override
    public void addContainer(
        int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, int data, int amount, byte[] metadata, int action, int rolledBack
    ) throws Exception {
        this.events().addContainer(time, userId, worldId, x, y, z, type, data, amount, metadata, action, rolledBack);
    }

    @Override
    public void addEntityContainer(
        int batchCount,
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
    ) throws Exception {
        this.events().addEntityContainer(time, userId, entitySpawnRowId, worldId, x, y, z, type, data, amount, metadata, action, rolledBack);
    }

    @Override
    public void addItem(int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, byte[] data, int amount, int action, int rolledBack) throws Exception {
        this.events().addItem(time, userId, worldId, x, y, z, type, data, amount, action, rolledBack);
    }

    @Override
    public void addChat(int batchCount, long time, int userId, int worldId, int x, int y, int z, String message) throws Exception {
        this.events().addChat(unsignedTime(time), userId, worldId, x, y, z, message);
    }

    @Override
    public void addCommand(int batchCount, long time, int userId, int worldId, int x, int y, int z, String message) throws Exception {
        this.events().addCommand(unsignedTime(time), userId, worldId, x, y, z, message);
    }

    @Override
    public void addSession(int batchCount, int time, int userId, int worldId, int x, int y, int z, int action) throws Exception {
        this.events().addSession(time, userId, worldId, x, y, z, action);
    }

    @Override
    public void addSign(
        int batchCount,
        int time,
        int userId,
        int worldId,
        int x,
        int y,
        int z,
        int action,
        int color,
        int colorSecondary,
        int data,
        int waxed,
        int face,
        String[] lines
    ) throws Exception {
        this.events().addSign(time, userId, worldId, x, y, z, action, color, colorSecondary, data, waxed, face, lines);
    }

    @Override
    public int addEntity(int time, byte[] data) throws Exception {
        return toIntId(this.events().addEntity(time, data), "entity");
    }

    @Override
    public int addEntitySpawn(
        int time,
        Long blockRowId,
        Integer killRowId,
        UUID uuid,
        int originWorldId,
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
    ) throws Exception {
        if (removed != 0 && removed != 1) {
            throw new IllegalArgumentException("ClickHouse entity spawn removed state must be zero or one");
        }

        this.entitySpawnUpdates.requireAvailable(uuid, killRowId, null);
        long rowId = this.events()
            .addEntitySpawn(
                time,
                blockRowId,
                killRowId,
                uuid,
                originWorldId,
                currentWorldId,
                originX,
                originY,
                originZ,
                currentX,
                currentY,
                currentZ,
                yaw,
                pitch,
                data,
                removed
            );
        ClickHouseEventPointer pointer = this.registerPointer(ClickHouseFamily.ENTITY_SPAWN, rowId);
        this.entitySpawnUpdates
            .register(
                new ClickHouseEntityState(pointer, blockRowId, killRowId, uuid, currentWorldId, currentX, currentY, currentZ, yaw, pitch, data, removed == 1)
            );
        return toIntId(rowId, "entity spawn");
    }

    @Override
    public void linkEntitySpawnBlock(int trackingRowId, long blockRowId) throws Exception {
        this.entitySpawnUpdates.linkBlock(trackingRowId, blockRowId);
    }

    @Override
    public void linkEntitySpawnKill(UUID uuid, int killRowId) throws Exception {
        this.entitySpawnUpdates.linkKill(uuid, killRowId);
    }

    @Override
    public boolean checkpointEntitySpawn(int trackingRowId, int worldId, double x, double y, double z, float yaw, float pitch) throws Exception {
        return this.entitySpawnUpdates.checkpointLocation(trackingRowId, worldId, x, y, z, yaw, pitch);
    }

    @Override
    public void addEntityInteraction(
        int time, int userId, int entitySpawnRowId, int worldId, int x, int y, int z, int type, int action, byte[] metadata, int rolledBack
    ) throws Exception {
        this.events().addEntityInteraction(time, userId, entitySpawnRowId, worldId, x, y, z, type, action, metadata, rolledBack);
    }

    @Override
    public void updateRolledBack(int target, int rolledBack, List<Long> rowIds) throws Exception {
        ClickHouseFamily family = rollbackFamily(target);
        Set<Long> unique = validateRowIds(rowIds);
        Map<Long, ClickHouseEventPointer> resolved = new LinkedHashMap<>();
        Map<Long, ClickHouseEventPointer> local = this.localPointers.get(family);
        List<Long> remote = new ArrayList<>();

        for (Long rowId : unique) {
            ClickHouseEventPointer pointer = local == null ? null : local.get(rowId);
            if (pointer == null) {
                remote.add(rowId);
            } else {
                resolved.put(rowId, pointer);
            }
        }

        if (!remote.isEmpty()) {
            resolved.putAll(this.database.resolveAvailableEventPointers(family, remote));
        }

        for (Long rowId : unique) {
            ClickHouseEventPointer pointer = resolved.get(rowId);
            if (pointer != null) {
                this.requireBatch().addRollback(pointer, rolledBack);
            }
        }
    }

    @Override
    public ConsumerEntitySpawnUpdates entitySpawnUpdates() {
        this.requireBatch();
        return this.entitySpawnUpdates;
    }

    @Override
    public void close() {
        if (!this.closed) {
            this.rollback();
            this.entitySpawnUpdates.close();
            this.closed = true;
        }
    }

    Connection openConnection() throws SQLException {
        return this.database.openAuxiliaryConnection();
    }

    ClickHouseDatabase database() {
        return this.database;
    }

    ClickHouseWriteBatch requireBatch() {
        this.ensureOpen();
        if (this.batch == null) {
            throw new IllegalStateException("ClickHouse consumer batch is not active");
        } else {
            return this.batch;
        }
    }

    boolean updateBlockState(long rowId, int rolledBack, int expectedAction) throws Exception {
        Integer action = this.localBlockActions.get(rowId);
        if (action == null) {
            this.prefetchBlockTargets(Collections.singleton(rowId));
            action = this.localBlockActions.get(rowId);
        }

        if (action != null && action == expectedAction) {
            this.updateRolledBack(0, rolledBack, Collections.singletonList(rowId));
            return true;
        } else {
            return false;
        }
    }

    void prefetchBlockTargets(Set<Long> rowIds) throws SQLException {
        if (!rowIds.isEmpty()) {
            Map<Long, ClickHouseEventPointer> blockPointers = this.localPointers.get(ClickHouseFamily.BLOCK);
            List<Long> remote = new ArrayList<>();

            for (Long rowId : rowIds) {
                if (rowId != null && rowId > 0L && (blockPointers == null || !blockPointers.containsKey(rowId) || !this.localBlockActions.containsKey(rowId))) {
                    remote.add(rowId);
                }
            }

            if (!remote.isEmpty()) {
                Map<Long, Integer> actions = new HashMap<>();
                Map<Long, ClickHouseEventPointer> resolved = this.database.resolveAvailableBlockTargets(remote, actions);
                if (!resolved.isEmpty()) {
                    Map<Long, ClickHouseEventPointer> pointers = this.localPointers.computeIfAbsent(ClickHouseFamily.BLOCK, ignored -> new LinkedHashMap<>());
                    resolved.forEach(pointers::putIfAbsent);
                    actions.forEach(this.localBlockActions::putIfAbsent);
                }
            }
        }
    }

    private ClickHouseEventBatch events() {
        return this.requireBatch().events();
    }

    private ClickHouseEventPointer registerPointer(ClickHouseFamily family, long rowId) {
        ClickHouseEventPointer pointer = this.events().getLastPointer();
        if (pointer.getFamily() == family && pointer.getRowId() == rowId) {
            this.localPointers.computeIfAbsent(family, ignored -> new LinkedHashMap<>()).put(rowId, pointer);
            return pointer;
        } else {
            throw new IllegalStateException("ClickHouse event pointer does not match the staged fact");
        }
    }

    private ClickHouseConsumerWriteBatch.UserRow findStagedUserById(int id) {
        for (ClickHouseConsumerWriteBatch.UserRow row : this.usersByUuid.values()) {
            if (row.id == id) {
                return row;
            }
        }

        for (ClickHouseConsumerWriteBatch.UserRow row : this.usersByName.values()) {
            if (row.id == id) {
                return row;
            }
        }

        return null;
    }

    private Integer cachedUserId(String user, String uuid) {
        Integer id = this.userAliases.get(user);
        if (id != null) {
            if (uuid.isEmpty()) {
                return id;
            }

            ClickHouseConsumerWriteBatch.UserRow row = this.usersByUuid.get(uuid);
            return row != null && row.id == id ? id : null;
        } else {
            id = ConfigHandler.playerIdCache.get(user);
            return id == null || !uuid.isEmpty() && !uuid.equals(ConfigHandler.uuidCache.get(user)) ? null : id;
        }
    }

    private ClickHouseConsumerWriteBatch.UserRow findUserByName(String user) throws SQLException {
        String sql = "SELECT rowid,`user`,uuid FROM "
            + this.userTable
            + " WHERE lowerUTF8(`user`)=lowerUTF8(?) ORDER BY (uuid!='') DESC,time DESC,rowid DESC LIMIT 1";

        try (
            Connection connection = this.openConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            statement.setString(1, user);
            return this.readUser(statement);
        }
    }

    private ClickHouseConsumerWriteBatch.UserRow findUserByUuid(String uuid) throws SQLException {
        try (
            Connection connection = this.openConnection();
            PreparedStatement statement = connection.prepareStatement(
                "SELECT rowid,`user`,uuid FROM " + this.userTable + " WHERE uuid=? ORDER BY rowid LIMIT 1"
            );
        ) {
            statement.setString(1, uuid);
            return this.readUser(statement);
        }
    }

    private ClickHouseConsumerWriteBatch.UserRow findUserById(int id) throws SQLException {
        try (
            Connection connection = this.openConnection();
            PreparedStatement statement = connection.prepareStatement("SELECT rowid,`user`,uuid FROM " + this.userTable + " WHERE rowid=? LIMIT 1");
        ) {
            statement.setInt(1, id);
            return this.readUser(statement);
        }
    }

    private ClickHouseConsumerWriteBatch.UserRow readUser(PreparedStatement statement) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery()) {
            return !resultSet.next()
                ? null
                : new ClickHouseConsumerWriteBatch.UserRow(toIntId(resultSet.getLong(1), "user"), resultSet.getString(2), normalizeUuid(resultSet.getString(3)));
        }
    }

    private boolean hasUsernameHistory(String uuid, String user) throws SQLException {
        String key = historyKey(uuid, user);
        if (this.usernameHistory.contains(key)) {
            return true;
        }

        try (
            Connection connection = this.openConnection();
            PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM " + this.usernameLogTable + " WHERE uuid=? AND `user`=? LIMIT 1");
        ) {
            statement.setString(1, uuid);
            statement.setString(2, user);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    this.usernameHistory.add(key);
                    return true;
                }
            }
        }

        return false;
    }

    static ClickHouseFamily referenceFamily(ReferenceKind kind) {
        switch (kind) {
            case ART:
                return ClickHouseFamily.ART_MAP;
            case BLOCK_DATA:
                return ClickHouseFamily.BLOCKDATA_MAP;
            case ENTITY:
                return ClickHouseFamily.ENTITY_MAP;
            case MATERIAL:
                return ClickHouseFamily.MATERIAL_MAP;
            case WORLD:
                return ClickHouseFamily.WORLD;
            default:
                throw new IllegalArgumentException("Unsupported ClickHouse reference kind: " + kind);
        }
    }

    static String referenceValueColumn(ReferenceKind kind) {
        switch (kind) {
            case ART:
                return "art";
            case BLOCK_DATA:
                return "data";
            case ENTITY:
                return "entity";
            case MATERIAL:
                return "material";
            case WORLD:
                return "world";
            default:
                throw new IllegalArgumentException("Unsupported ClickHouse reference kind: " + kind);
        }
    }

    private static SQLException referenceConflict(ReferenceKind kind, int id, String value, int storedId, String storedValue) {
        return new SQLIntegrityConstraintViolationException(
            "ClickHouse "
                + kind.name().toLowerCase(Locale.ROOT)
                + " reference "
                + id
                + "='"
                + value
                + "' conflicts with "
                + storedId
                + "='"
                + storedValue
                + "'"
        );
    }

    private void stageUser(String user, ClickHouseConsumerWriteBatch.UserRow row) {
        this.usersByName.put(normalizeName(user), row);
        if (!row.uuid.isEmpty()) {
            this.usersByUuid.put(row.uuid, row);
        }
    }

    private static void cacheUser(String key, ClickHouseConsumerWriteBatch.UserRow row) {
        ConfigHandler.playerIdCache.put(key, row.id);
        ConfigHandler.playerIdCacheReversed.put(row.id, row.name);
        if (!row.uuid.isEmpty()) {
            ConfigHandler.uuidCache.put(key, row.uuid);
            ConfigHandler.uuidCacheReversed.put(row.uuid, row.name);
        } else {
            ConfigHandler.uuidCache.remove(key);
        }
    }

    private void publishUserCaches() {
        this.userAliases.forEach((name, id) -> {
            ClickHouseConsumerWriteBatch.UserRow row = this.usersByName.get(name);
            if (row != null && row.id == id) {
                cacheUser(name, this.usersByUuid.getOrDefault(row.uuid, row));
            }
        });
    }

    private void unstageUser(ClickHouseConsumerWriteBatch.UserRow row) {
        this.usersByName.remove(normalizeName(row.name), row);
        if (!row.uuid.isEmpty()) {
            this.usersByUuid.remove(row.uuid, row);
        }
    }

    private ClickHouseConsumerWriteBatch.AdapterCheckpoint checkpoint() {
        EnumMap<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> pointers = new EnumMap<>(ClickHouseFamily.class);

        for (Entry<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> entry : this.localPointers.entrySet()) {
            pointers.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }

        return new ClickHouseConsumerWriteBatch.AdapterCheckpoint(
            pointers,
            this.localBlockActions,
            this.usersByName,
            this.usersByUuid,
            this.userAliases,
            this.usernameHistory,
            this.localReferences,
            this.pendingDatabaseLockStatus
        );
    }

    private void restore(ClickHouseConsumerWriteBatch.AdapterCheckpoint checkpoint) {
        this.localPointers.clear();

        for (Entry<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> entry : checkpoint.localPointers.entrySet()) {
            this.localPointers.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }

        this.localBlockActions.clear();
        this.localBlockActions.putAll(checkpoint.localBlockActions);
        this.usersByName.clear();
        this.usersByName.putAll(checkpoint.usersByName);
        this.usersByUuid.clear();
        this.usersByUuid.putAll(checkpoint.usersByUuid);
        this.userAliases.clear();
        this.userAliases.putAll(checkpoint.userAliases);
        this.usernameHistory.clear();
        this.usernameHistory.addAll(checkpoint.usernameHistory);
        this.localReferences.clear();
        this.localReferenceIds.clear();
        checkpoint.localReferences.forEach((kind, references) -> {
            this.localReferences.put(kind, new HashMap<>((Map<? extends Integer, ? extends String>)references));
            Map<String, Integer> ids = new HashMap<>(references.size());
            references.forEach((id, value) -> ids.put(value, id));
            this.localReferenceIds.put(kind, ids);
        });
        this.pendingDatabaseLockStatus = checkpoint.pendingDatabaseLockStatus;
    }

    private void clearBatchState() {
        this.localPointers.clear();
        this.localBlockActions.clear();
        this.usersByName.clear();
        this.usersByUuid.clear();
        this.userAliases.clear();
        this.usernameHistory.clear();
        this.localReferences.clear();
        this.localReferenceIds.clear();
        this.pendingDatabaseLockStatus = null;
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse consumer batch is closed");
        }
    }

    private static Set<Long> validateRowIds(List<Long> rowIds) {
        Objects.requireNonNull(rowIds, "rowIds");
        Set<Long> unique = new LinkedHashSet<>();

        for (Long rowId : rowIds) {
            if (rowId == null || rowId < 1L) {
                throw new IllegalArgumentException("ClickHouse rollback row IDs must be positive");
            }

            unique.add(rowId);
        }

        return unique;
    }

    private static ClickHouseFamily rollbackFamily(int target) {
        if (target == 6) {
            return ClickHouseFamily.SIGN;
        } else if (target == 5) {
            return ClickHouseFamily.ENTITY_CONTAINER;
        } else if (RollbackUpdateTargets.updatesContainerTable(target)) {
            return ClickHouseFamily.CONTAINER;
        } else {
            return RollbackUpdateTargets.updatesItemTable(target) ? ClickHouseFamily.ITEM : ClickHouseFamily.BLOCK;
        }
    }

    private static int toIntId(long rowId, String family) throws SQLException {
        if (rowId > 2147483647L) {
            throw new SQLDataException("ClickHouse " + family + " row IDs exceed CoreProtect's signed integer compatibility range");
        } else {
            return (int)rowId;
        }
    }

    private static int unsignedTime(long time) {
        if (time >= 0L && time <= 4294967295L) {
            return (int)time;
        } else {
            throw new IllegalArgumentException("ClickHouse timestamps must fit UInt32");
        }
    }

    private static int currentTime() {
        return (int)(System.currentTimeMillis() / 1000L);
    }

    private static String requireText(String value, String name) {
        if (value != null && !value.isEmpty()) {
            return value;
        } else {
            throw new IllegalArgumentException("ClickHouse " + name + " cannot be empty");
        }
    }

    private static String normalizeUuid(String uuid) {
        return uuid == null ? "" : uuid;
    }

    private static String normalizeName(String user) {
        return user.toLowerCase(Locale.ROOT);
    }

    private static String historyKey(String uuid, String user) {
        return uuid + "\u0000" + user;
    }

    private static final class AdapterCheckpoint {
        private final EnumMap<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> localPointers;
        private final Map<Long, Integer> localBlockActions;
        private final Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByName;
        private final Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByUuid;
        private final Map<String, Integer> userAliases;
        private final Set<String> usernameHistory;
        private final EnumMap<ReferenceKind, Map<Integer, String>> localReferences = new EnumMap<>(ReferenceKind.class);
        private final Integer pendingDatabaseLockStatus;

        private AdapterCheckpoint(
            EnumMap<ClickHouseFamily, Map<Long, ClickHouseEventPointer>> localPointers,
            Map<Long, Integer> localBlockActions,
            Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByName,
            Map<String, ClickHouseConsumerWriteBatch.UserRow> usersByUuid,
            Map<String, Integer> userAliases,
            Set<String> usernameHistory,
            EnumMap<ReferenceKind, Map<Integer, String>> localReferences,
            Integer pendingDatabaseLockStatus
        ) {
            this.localPointers = localPointers;
            this.localBlockActions = new HashMap<>(localBlockActions);
            this.usersByName = new HashMap<>(usersByName);
            this.usersByUuid = new HashMap<>(usersByUuid);
            this.userAliases = new HashMap<>(userAliases);
            this.usernameHistory = new HashSet<>(usernameHistory);
            localReferences.forEach((kind, references) -> this.localReferences.put(kind, new HashMap<>((Map<? extends Integer, ? extends String>)references)));
            this.pendingDatabaseLockStatus = pendingDatabaseLockStatus;
        }
    }

    private static final class UserResolution {
        private final ClickHouseConsumerWriteBatch.UserRow row;
        private final boolean changed;

        private UserResolution(ClickHouseConsumerWriteBatch.UserRow row, boolean changed) {
            this.row = row;
            this.changed = changed;
        }
    }

    private static final class UserRow {
        private final int id;
        private final String name;
        private final String uuid;

        private UserRow(int id, String name, String uuid) {
            this.id = id;
            this.name = Objects.requireNonNull(name, "name");
            this.uuid = Objects.requireNonNull(uuid, "uuid");
        }
    }
}
