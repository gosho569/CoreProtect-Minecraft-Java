package net.coreprotect.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.config.ConfigHandler.ActiveMappingTransaction;
import net.coreprotect.config.ConfigHandler.StagedMappingEntry;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.database.statement.EntitySpawnStatement.Updates;
import net.coreprotect.database.statement.UserStatement.Identity;
import net.coreprotect.utility.StringUtils;
import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;

public final class RelationalConsumerWriteBatch implements ConsumerWriteBatch {
    private static final int SIGN_BATCH = 0;
    private static final int BLOCK_BATCH = 1;
    private static final int CONTAINER_BATCH = 3;
    private static final int ENTITY_CONTAINER_BATCH = 4;
    private static final int ITEM_BATCH = 5;
    private static final int WORLD_BATCH = 6;
    private static final int CHAT_BATCH = 7;
    private static final int COMMAND_BATCH = 8;
    private static final int SESSION_BATCH = 9;
    private static final int MATERIAL_BATCH = 11;
    private static final int ART_BATCH = 12;
    private static final int ENTITY_MAP_BATCH = 13;
    private static final int BLOCK_DATA_BATCH = 14;
    private static final int ENTITY_KILL_LINK_BATCH = 15;
    private static final int BATCH_SIZE = 1000;
    private static final int INITIAL_DUCKDB_BLOCK_ID_RESERVATION = 256;
    private static final int MAXIMUM_DUCKDB_BLOCK_ID_RESERVATION = 65536;
    private static final long[] EMPTY_ROW_IDS = new long[0];
    private final Connection connection;
    private final DatabaseType databaseType;
    private final RelationalDatabaseLock relationalLock;
    private final DatabaseMappingCache mappingCache;
    private final boolean managesConfigHandlerCache;
    private final DatabaseMappingCache.TransactionStaging mappingStaging;
    private final List<StagedMappingEntry> stagedReferences = new ArrayList<>();
    private final EnumMap<ConsumerWriteBatch.ReferenceKind, Integer> stagedMaxima = new EnumMap<>(ConsumerWriteBatch.ReferenceKind.class);
    private final Statement transactionStatement;
    private final PreparedStatement[] batchStatements = new PreparedStatement[16];
    private final int[] pendingBatchCounts = new int[this.batchStatements.length];
    private final List<PreparedStatement> statements = new ArrayList<>();
    private final Map<String, Identity> pendingUsersByName = new HashMap<>();
    private final List<RelationalConsumerWriteBatch.UserCacheUpdate> userCacheUpdates = new ArrayList<>();
    private PreparedStatement blockReturningStatement;
    private PreparedStatement skullStatement;
    private PreparedStatement entityStatement;
    private PreparedStatement entitySpawnStatement;
    private PreparedStatement entitySpawnBlockLinkStatement;
    private PreparedStatement entitySpawnCheckpointStatement;
    private PreparedStatement entitySpawnCheckpointStateStatement;
    private PreparedStatement entityInteractionStatement;
    private PreparedStatement usernameHistoryStatement;
    private PreparedStatement usernameHistoryInsertStatement;
    private PreparedStatement databaseLockStatement;
    private PreparedStatement duckDBBlockRowIdStatement;
    private DuckDBAppender duckDBBlockAppender;
    private long[] duckDBBlockRowIds = EMPTY_ROW_IDS;
    private int duckDBBlockRowIdIndex;
    private int duckDBBlockIdReservationSize = 256;
    private DuckDBSpatialIndex.Transaction duckDBSpatialIndex;
    private Updates entitySpawnUpdates;
    private ActiveMappingTransaction activeMappingTransaction;
    private RelationalDatabaseLock.LeaseScope leaseScope;
    private SQLException batchFailure;
    private Throwable deferredFlushFailure;
    private boolean commitAttempted;
    private boolean commitDefinitelyRejected;
    private Throwable commitFailure;

    public RelationalConsumerWriteBatch(Connection connection, DatabaseType databaseType) throws SQLException {
        this(connection, databaseType, null, ConfigHandler.mappingCache());
    }

    RelationalConsumerWriteBatch(Connection connection, DatabaseType databaseType, RelationalDatabaseLock relationalLock) throws SQLException {
        this(connection, databaseType, relationalLock, ConfigHandler.mappingCache());
    }

    RelationalConsumerWriteBatch(Connection connection, DatabaseType databaseType, RelationalDatabaseLock relationalLock, DatabaseMappingCache mappingCache) throws SQLException {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.databaseType = Objects.requireNonNull(databaseType, "databaseType");
        this.relationalLock = relationalLock;
        this.mappingCache = Objects.requireNonNull(mappingCache, "mappingCache");
        this.managesConfigHandlerCache = this.mappingCache == ConfigHandler.mappingCache();
        this.mappingStaging = this.mappingCache.beginTransaction();
        this.transactionStatement = connection.createStatement();
    }

    @Override
    public void begin() throws Exception {
        this.clearMappingTransactionState(false);
        this.clearProcessedEntityRemovals();
        this.commitAttempted = false;
        this.commitDefinitelyRejected = false;
        this.commitFailure = null;
        this.deferredFlushFailure = null;
        if (this.relationalLock != null && (this.databaseType.isSQLite() || this.relationalLock.isPooledConnection())) {
            this.leaseScope = this.relationalLock.tryBeginInProcessWork();
        }

        boolean transactionStarted = false;

        try {
            if (this.databaseType.isDuckDB()) {
                this.duckDBSpatialIndex = DuckDBSpatialIndex.begin(this.connection, ConfigHandler.prefix);
            }

            Database.beginTransaction(this.transactionStatement, this.databaseType);
            if (this.managesConfigHandlerCache) {
                this.activeMappingTransaction = ConfigHandler.pushMappingTransaction(
                    this, this.mappingStaging, this.connection, this.databaseType, this.stagedReferences, this.stagedMaxima
                );
            }

            transactionStarted = true;
        } finally {
            if (!transactionStarted) {
                this.closeLeaseScope(null);
            }
        }
    }

    @Override
    public boolean commit() throws Exception {
        this.clearProcessedEntityRemovals();
        this.commitAttempted = false;
        this.commitDefinitelyRejected = false;
        this.commitFailure = null;
        this.deferredFlushFailure = null;
        boolean writesCommitted = false;
        boolean transactionEnded = false;

        try {
            this.finishDuckDBBlockAppender();
            if (this.batchFailure != null) {
                throw this.batchFailure;
            }

            boolean acknowledgedRollback = Database.isRollbackOnlyTransactionAcknowledged();
            if (!Database.isTransactionRollbackOnly()) {
                for (int index = 0; index < this.batchStatements.length; index++) {
                    this.flushPendingBatch(index);
                }

                if (this.duckDBSpatialIndex != null) {
                    this.duckDBSpatialIndex.flush(this.connection);
                }
            }

            boolean rollbackOnly = Database.isTransactionRollbackOnly();
            long committedLeaseTime = 0L;
            if (this.relationalLock == null || !this.databaseType.isSQLite() && !this.relationalLock.isPooledConnection()) {
                if (this.relationalLock != null) {
                    this.relationalLock.requireCurrent();
                }
            } else {
                committedLeaseTime = this.relationalLock.prepareCommitRenewal(this.connection);
            }

            AtomicReference<Exception> commitException = new AtomicReference<>();
            boolean committed = Database.commitTransactionChecked(
                this.transactionStatement, this.databaseType, () -> this.commitAttempted = true, commitException
            );
            if (committed) {
                transactionEnded = true;
                if (acknowledgedRollback) {
                    this.duckDBSpatialIndex = null;
                    return true;
                }

                writesCommitted = true;
                if (committedLeaseTime > 0L) {
                    this.relationalLock.completeCommitRenewal(committedLeaseTime);
                }

                if (this.managesConfigHandlerCache) {
                    ConfigHandler.publishStagedReferences(this.stagedReferences, this.stagedMaxima);
                }

                this.mappingStaging.commit();
                this.publishUserCacheUpdates();
                if (this.duckDBSpatialIndex != null) {
                    this.duckDBSpatialIndex.publish();
                    this.duckDBSpatialIndex = null;
                }

                return true;
            } else {
                this.commitFailure = commitException.get();
                if (!this.commitAttempted || this.databaseType.isSQLite() && Process.isSqliteBusy(this.commitFailure)) {
                    this.commitDefinitelyRejected = true;
                }

                boolean rolledBack = !rollbackOnly && Database.rollbackTransaction(this.transactionStatement, this.databaseType);
                transactionEnded = rollbackOnly || rolledBack;
                if (!this.commitAttempted && rolledBack) {
                    this.duckDBSpatialIndex = null;
                } else {
                    this.abandonDuckDBSpatialIndex();
                }

                boolean outcome = acknowledgedRollback && rolledBack;
                if (!outcome && this.commitFailure == null) {
                    this.commitFailure = new SQLException(rollbackOnly ? "Database transaction marked rollback-only" : "Database transaction commit failed");
                }

                return outcome;
            }
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }

            this.commitFailure = exception;
            if (!this.commitAttempted || this.databaseType.isSQLite() && Process.isSqliteBusy(exception)) {
                this.commitDefinitelyRejected = true;
            }

            if (!this.databaseType.isSQLite() || !Process.isSqliteBusy(exception) || !Process.isConsumerWriteFailurePropagationActive()) {
                Database.reportDatabaseFailure(exception);
            }

            boolean rolledBack = Database.rollbackTransaction(this.transactionStatement, this.databaseType);
            transactionEnded = rolledBack;
            if (!this.commitAttempted && rolledBack) {
                this.duckDBSpatialIndex = null;
            } else {
                this.abandonDuckDBSpatialIndex();
            }

            return false;
        } finally {
            this.deferredFlushFailure = null;
            this.clearMappingTransactionState(writesCommitted);
            this.clearUserCacheUpdates();
            if (!writesCommitted) {
                this.clearPendingBatches();
            }

            this.closeLeaseScope(transactionEnded ? this.connection : null);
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
    public Throwable getDeferredFlushFailure() {
        return this.deferredFlushFailure;
    }

    @Override
    public void rollback() {
        this.clearProcessedEntityRemovals();
        boolean rolledBack = false;

        try {
            if (this.deferredFlushFailure != null) {
                this.closeDuckDBBlockAppenderQuietly();
            } else {
                try {
                    this.finishDuckDBBlockAppender();
                } catch (Exception exception) {
                    Database.reportDatabaseFailure(exception);
                }
            }

            rolledBack = Database.rollbackTransaction(this.transactionStatement, this.databaseType);
            if (rolledBack) {
                this.duckDBSpatialIndex = null;
            } else {
                this.abandonDuckDBSpatialIndex();
            }
        } finally {
            this.deferredFlushFailure = null;
            this.clearMappingTransactionState(false);
            this.clearUserCacheUpdates();
            this.clearPendingBatches();
            this.closeLeaseScope(rolledBack ? this.connection : null);
        }
    }

    private void closeLeaseScope(Connection idleConnection) {
        RelationalDatabaseLock.LeaseScope scope = this.leaseScope;
        this.leaseScope = null;
        if (scope != null) {
            scope.close(idleConnection);
        }
    }

    private void abandonDuckDBSpatialIndex() {
        if (this.duckDBSpatialIndex != null) {
            this.duckDBSpatialIndex.abandon();
            this.duckDBSpatialIndex = null;
        }
    }

    @Override
    public void executeAtomically(String name, Database.SavepointOperation operation) throws Exception {
        label53:
        if (this.databaseType.isDuckDB() || Database.isTransactionRollbackOnly()) {
            int previousUpdateCount = this.userCacheUpdates.size();
            int previousMappingMark = this.mappingStaging.mark();
            int previousStagedReferenceCount = this.stagedReferences.size();
            EnumMap<ConsumerWriteBatch.ReferenceKind, Integer> previousStagedMaxima = new EnumMap<>(this.stagedMaxima);

            try {
                Database.executeSavepoint(this.transactionStatement, name, operation);
            } catch (Exception exception) {
                if (!this.databaseType.isDuckDB() && !Database.isTransactionRollbackOnly()) {
                    this.clearPendingBatches();
                }

                this.mappingStaging.rollbackTo(previousMappingMark);
                if (previousStagedReferenceCount < this.stagedReferences.size()) {
                    this.stagedReferences.subList(previousStagedReferenceCount, this.stagedReferences.size()).clear();
                }

                if (this.activeMappingTransaction != null) {
                    ConfigHandler.rollbackMappingSavepoint(this.activeMappingTransaction, previousStagedMaxima, this.stagedMaxima);
                } else {
                    this.stagedMaxima.clear();
                    this.stagedMaxima.putAll(previousStagedMaxima);
                }

                if (previousUpdateCount != this.userCacheUpdates.size()) {
                    this.userCacheUpdates.subList(previousUpdateCount, this.userCacheUpdates.size()).clear();
                    this.pendingUsersByName.clear();
                    this.userCacheUpdates.forEach(this::applyUserCacheUpdate);
                }

                throw exception;
            }
        } else {
            if (this.batchFailure != null) {
                throw this.batchFailure;
            }

            try {
                int index = 0;

                while (true) {
                    if (index >= this.batchStatements.length) {
                        break label53;
                    }

                    this.flushPendingBatch(index);
                    index++;
                }
            } catch (SQLException exception) {
                this.batchFailure = exception;
                throw exception;
            }
        }
    }

    @Override
    public int resolveUserId(String user, String uuid) throws Exception {
        user = StringUtils.normalizeUsername(user);
        uuid = UserStatement.normalizeUuid(uuid);
        if (uuid == null) {
            String cacheKey = user.toLowerCase(Locale.ROOT);
            Identity pending = this.pendingUsersByName.get(cacheKey);
            if (pending != null) {
                return pending.getId();
            }

            if (!this.pendingUsersByName.containsKey(cacheKey)) {
                Integer cachedId = ConfigHandler.playerIdCache.get(cacheKey);
                if (cachedId != null && cachedId > 0) {
                    return cachedId;
                }
            }
        }

        Identity identity = UserStatement.findIdentity(this.connection, user, uuid);
        if (identity != null && (uuid == null || identity.getUuid() != null)) {
            if (uuid == null) {
                this.stageUserCacheUpdate(null, identity);
            }
        } else {
            identity = UserStatement.storeIdentity(this.connection, identity, user, uuid, (int)(System.currentTimeMillis() / 1000L));
            this.stageUserCacheUpdate(null, identity);
        }

        return identity.getId();
    }

    @Override
    public void recordUsername(String suppliedUser, String suppliedUuid, int retainHistory, int time) throws Exception {
        String user = StringUtils.normalizeUsername(suppliedUser);
        String uuid = UserStatement.normalizeUuid(suppliedUuid);
        if (user != null && !user.isEmpty() && uuid != null && !ConfigHandler.isBlacklisted(user)) {
            this.executeAtomically("username_history", () -> {
                Identity previous = UserStatement.findIdentity(this.connection, user, uuid);
                boolean changed = previous == null || previous.getUuid() == null || !user.equalsIgnoreCase(previous.getName());
                Identity identity = changed ? UserStatement.storeIdentity(this.connection, previous, user, uuid, time) : previous;
                if (retainHistory == 1 && (changed || !this.hasUsernameHistory(user, uuid))) {
                    PreparedStatement statement = this.usernameHistoryInsertStatement();
                    statement.setInt(1, time);
                    statement.setString(2, uuid);
                    statement.setString(3, user);
                    statement.executeUpdate();
                }

                this.stageUserCacheUpdate(previous, identity);
            });
        }
    }

    private boolean hasUsernameHistory(String user, String uuid) throws SQLException {
        PreparedStatement statement = this.usernameHistoryStatement();
        statement.setString(1, uuid);
        statement.setString(2, user);

        try (ResultSet rows = statement.executeQuery()) {
            return rows.next();
        }
    }

    private void stageUserCacheUpdate(Identity previous, Identity current) {
        RelationalConsumerWriteBatch.UserCacheUpdate update = new RelationalConsumerWriteBatch.UserCacheUpdate(previous, current);
        this.userCacheUpdates.add(update);
        this.applyUserCacheUpdate(update);
    }

    private void applyUserCacheUpdate(RelationalConsumerWriteBatch.UserCacheUpdate update) {
        String key = update.current.getName().toLowerCase(Locale.ROOT);
        if (update.previous != null) {
            String previousKey = update.previous.getName().toLowerCase(Locale.ROOT);
            Identity pending = this.pendingUsersByName.get(previousKey);
            if (!key.equals(previousKey) && (pending == null || pending.getId() == update.previous.getId())) {
                this.pendingUsersByName.put(previousKey, null);
            }
        }

        this.pendingUsersByName.put(key, update.current);
    }

    private void publishUserCacheUpdates() {
        for (RelationalConsumerWriteBatch.UserCacheUpdate update : this.userCacheUpdates) {
            UserStatement.evictPreviousName(update.previous, update.current);
        }

        for (Identity identity : this.pendingUsersByName.values()) {
            if (identity != null) {
                UserStatement.publishIdentity(identity);
            }
        }
    }

    private void clearUserCacheUpdates() {
        this.userCacheUpdates.clear();
        this.pendingUsersByName.clear();
    }

    @Override
    public void updateDatabaseLock(int status, int time) throws Exception {
        PreparedStatement statement = this.databaseLockStatement();
        statement.setInt(1, status);
        statement.setInt(2, time);
        statement.setInt(3, 2);
        statement.executeUpdate();
    }

    @Override
    public void addReference(ConsumerWriteBatch.ReferenceKind kind, int batchCount, int id, String value) throws Exception {
        if (this.batchFailure != null) {
            throw this.batchFailure;
        }

        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(value, "value");
        switch (kind) {
            case ART:
                this.addReference(10, 12, id, value);
                this.stageMappingEntry(kind, id, value);
                break;
            case BLOCK_DATA:
                this.flushDuckDBBlockAppenderIfNeeded();
                String dataHash = DatabaseMappingCache.sha256Hex(value);
                int resolvedId = Database.resolveOrInsertBlockDataId(this.connection, this.databaseType, ConfigHandler.prefix, value, true, () -> id);
                this.mappingStaging.putData(ConfigHandler.prefix, "blockdata_map", dataHash, resolvedId, value);
                this.recordStagedReference(ConsumerWriteBatch.ReferenceKind.BLOCK_DATA, resolvedId, value, resolvedId != id);
                break;
            case ENTITY:
                this.addReference(11, 13, id, value);
                this.stageMappingEntry(kind, id, value);
                break;
            case MATERIAL:
                this.addReference(9, 11, id, value);
                this.stageMappingEntry(kind, id, value);
                break;
            case WORLD:
                this.addReference(4, 6, id, value);
                this.stageMappingEntry(kind, id, value);
                break;
            default:
                throw new IllegalArgumentException("Unsupported reference kind " + kind);
        }
    }

    public void flushDuckDBBlockAppenderIfNeeded() throws SQLException {
        if (this.databaseType.isDuckDB()) {
            this.flushDuckDBBlockAppender();
        }
    }

    private void stageMappingEntry(ConsumerWriteBatch.ReferenceKind kind, int id, String value) {
        this.mappingStaging.put(ConfigHandler.prefix, referenceTable(kind), value, id);
        this.recordStagedReference(kind, id, value);
    }

    private void recordStagedReference(ConsumerWriteBatch.ReferenceKind kind, int id, String value) {
        this.recordStagedReference(kind, id, value, false);
    }

    private void recordStagedReference(ConsumerWriteBatch.ReferenceKind kind, int id, String value, boolean reconciled) {
        this.stagedReferences.add(new StagedMappingEntry(kind, id, value, reconciled));
        if (id > 0) {
            this.stagedMaxima.merge(kind, id, Math::max);
        }
    }

    private void clearMappingTransactionState(boolean committed) {
        ActiveMappingTransaction currentTx = this.activeMappingTransaction;
        this.activeMappingTransaction = null;
        if (currentTx != null) {
            ConfigHandler.popMappingTransaction(currentTx, committed);
        }

        if (!committed) {
            this.mappingStaging.rollback();
        }

        this.stagedReferences.clear();
        this.stagedMaxima.clear();
    }

    private static String referenceTable(ConsumerWriteBatch.ReferenceKind kind) {
        switch (kind) {
            case ART:
                return "art_map";
            case BLOCK_DATA:
                return "blockdata_map";
            case ENTITY:
                return "entity_map";
            case MATERIAL:
                return "material_map";
            case WORLD:
                return "world";
            default:
                throw new IllegalArgumentException("Unsupported reference kind " + kind);
        }
    }

    private void addReference(int type, int index, int id, String value) throws SQLException {
        PreparedStatement statement = this.batchStatement(type, index);
        statement.setInt(1, id);
        statement.setString(2, value);
        this.addBatch(index);
    }

    @Override
    public void addBlock(
        int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack
    ) throws Exception {
        if (this.databaseType.isDuckDB()) {
            this.appendDuckDBBlock(time, userId, worldId, x, y, z, type, data, meta, blockData, action, rolledBack);
        } else {
            PreparedStatement statement = this.batchStatement(1, 1);
            setBlock(statement, time, userId, worldId, x, y, z, type, data, meta, blockData, action, rolledBack);
            this.addBatch(1);
        }
    }

    @Override
    public long addBlockReturningId(
        int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack
    ) throws Exception {
        if (this.databaseType.isDuckDB()) {
            this.flushDuckDBBlockAppender();
            this.resetDuckDBBlockRowIds();
        }

        if (this.blockReturningStatement == null) {
            this.blockReturningStatement = this.own(required(Database.prepareStatement(this.connection, 1, true), "block insert"));
        }

        setBlock(this.blockReturningStatement, time, userId, worldId, x, y, z, type, data, meta, blockData, action, rolledBack);
        long rowId = executeReturningId(this.blockReturningStatement, "block insert");
        this.trackDuckDBBlock(rowId, worldId, x, z);
        return rowId;
    }

    @Override
    public int addSkull(int time, String owner, String skin) throws Exception {
        if (this.skullStatement == null) {
            this.skullStatement = this.own(required(Database.prepareStatement(this.connection, 2, true), "skull insert"));
        }

        this.skullStatement.setInt(1, time);
        this.skullStatement.setString(2, owner);
        this.skullStatement.setString(3, skin);
        return Math.toIntExact(executeReturningId(this.skullStatement, "skull insert"));
    }

    @Override
    public void addContainer(
        int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, int data, int amount, byte[] metadata, int action, int rolledBack
    ) throws Exception {
        PreparedStatement statement = this.batchStatement(3, 3);
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setInt(7, type);
        statement.setInt(8, data);
        statement.setInt(9, amount);
        statement.setObject(10, metadata);
        statement.setInt(11, action);
        statement.setInt(12, rolledBack);
        this.addBatch(3);
        this.trackDuckDBGenerated("container", worldId, x, z);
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
        PreparedStatement statement = this.batchStatement(15, 4);
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, entitySpawnRowId);
        statement.setInt(4, worldId);
        statement.setInt(5, x);
        statement.setInt(6, y);
        statement.setInt(7, z);
        statement.setInt(8, type);
        statement.setInt(9, data);
        statement.setInt(10, amount);
        statement.setObject(11, metadata);
        statement.setInt(12, action);
        statement.setInt(13, rolledBack);
        this.addBatch(4);
        this.trackDuckDBGenerated("entity_container", worldId, x, z, entitySpawnRowId);
    }

    @Override
    public void addItem(int batchCount, int time, int userId, int worldId, int x, int y, int z, int type, byte[] data, int amount, int action, int rolledBack) throws Exception {
        PreparedStatement statement = this.batchStatement(13, 5);
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setInt(7, type);
        statement.setObject(8, data);
        statement.setInt(9, amount);
        statement.setInt(10, action);
        statement.setInt(11, rolledBack);
        this.addBatch(5);
        this.trackDuckDBGenerated("item", worldId, x, z);
    }

    @Override
    public void addChat(int batchCount, long time, int userId, int worldId, int x, int y, int z, String message) throws Exception {
        PreparedStatement statement = this.batchStatement(5, 7);
        setMessage(statement, time, userId, worldId, x, y, z, message);
        this.addBatch(7);
        this.trackDuckDBGenerated("chat", worldId, x, z);
    }

    @Override
    public void addCommand(int batchCount, long time, int userId, int worldId, int x, int y, int z, String message) throws Exception {
        PreparedStatement statement = this.batchStatement(6, 8);
        setMessage(statement, time, userId, worldId, x, y, z, message);
        this.addBatch(8);
        this.trackDuckDBGenerated("command", worldId, x, z);
    }

    @Override
    public void addSession(int batchCount, int time, int userId, int worldId, int x, int y, int z, int action) throws Exception {
        PreparedStatement statement = this.batchStatement(7, 9);
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setInt(7, action);
        this.addBatch(9);
        this.trackDuckDBGenerated("session", worldId, x, z);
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
        if (lines.length != 8) {
            throw new IllegalArgumentException("Sign data must contain eight lines");
        }

        PreparedStatement statement = this.batchStatement(0, 0);
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setInt(7, action);
        statement.setInt(8, color);
        statement.setInt(9, colorSecondary);
        statement.setInt(10, data);
        statement.setInt(11, waxed);
        statement.setInt(12, face);

        for (int index = 0; index < lines.length; index++) {
            statement.setString(13 + index, lines[index]);
        }

        this.addBatch(0);
        this.trackDuckDBGenerated("sign", worldId, x, z);
    }

    @Override
    public int addEntity(int time, byte[] data) throws Exception {
        if (this.entityStatement == null) {
            this.entityStatement = this.own(required(Database.prepareStatement(this.connection, 8, true), "entity insert"));
        }

        this.entityStatement.setInt(1, time);
        if (this.databaseType.isDuckDB()) {
            setDuckDBEntityData(this.entityStatement, 2, data);
        } else {
            this.entityStatement.setObject(2, data);
        }

        return Math.toIntExact(executeReturningId(this.entityStatement, "entity insert"));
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
        PreparedStatement statement = this.entitySpawnStatement();
        statement.setInt(1, time);
        setNullableLong(statement, 2, blockRowId);
        setNullableInt(statement, 3, killRowId);
        statement.setString(4, uuid.toString());
        statement.setInt(5, originWorldId);
        statement.setInt(6, currentWorldId);
        statement.setDouble(7, originX);
        statement.setDouble(8, originY);
        statement.setDouble(9, originZ);
        statement.setDouble(10, currentX);
        statement.setDouble(11, currentY);
        statement.setDouble(12, currentZ);
        statement.setFloat(13, yaw);
        statement.setFloat(14, pitch);
        if (this.databaseType.isDuckDB()) {
            setDuckDBEntityData(statement, 15, data);
        } else if (data == null) {
            statement.setNull(15, 2004);
        } else {
            statement.setBytes(15, data);
        }

        statement.setInt(16, removed);
        return Math.toIntExact(executeReturningId(statement, "entity spawn insert"));
    }

    @Override
    public void linkEntitySpawnBlock(int trackingRowId, long blockRowId) throws Exception {
        if (this.entitySpawnBlockLinkStatement == null) {
            this.entitySpawnBlockLinkStatement = this.own(
                this.connection.prepareStatement("UPDATE " + ConfigHandler.prefix + "entity_spawn SET block_rowid=? WHERE rowid=? AND block_rowid IS NULL")
            );
        }

        this.entitySpawnBlockLinkStatement.setLong(1, blockRowId);
        this.entitySpawnBlockLinkStatement.setInt(2, trackingRowId);
        if (this.entitySpawnBlockLinkStatement.executeUpdate() != 1) {
            throw new SQLException("Entity spawn tracking row did not link to its block row");
        }
    }

    @Override
    public void linkEntitySpawnKill(UUID uuid, int killRowId) throws Exception {
        PreparedStatement statement = this.batchStatements[15];
        if (statement == null) {
            statement = this.own(this.connection.prepareStatement("UPDATE " + ConfigHandler.prefix + "entity_spawn SET kill_rowid=? WHERE uuid=?"));
            this.batchStatements[15] = statement;
        }

        statement.setInt(1, killRowId);
        statement.setString(2, uuid.toString());
        this.addBatch(15);
    }

    @Override
    public boolean checkpointEntitySpawn(int trackingRowId, int worldId, double x, double y, double z, float yaw, float pitch) throws Exception {
        if (this.entitySpawnCheckpointStatement == null) {
            this.entitySpawnCheckpointStatement = this.own(
                this.connection
                    .prepareStatement("UPDATE " + ConfigHandler.prefix + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=? WHERE rowid=? AND removed=0")
            );
        }

        this.entitySpawnCheckpointStatement.setInt(1, worldId);
        this.entitySpawnCheckpointStatement.setDouble(2, x);
        this.entitySpawnCheckpointStatement.setDouble(3, y);
        this.entitySpawnCheckpointStatement.setDouble(4, z);
        this.entitySpawnCheckpointStatement.setFloat(5, yaw);
        this.entitySpawnCheckpointStatement.setFloat(6, pitch);
        this.entitySpawnCheckpointStatement.setInt(7, trackingRowId);
        int updated = this.entitySpawnCheckpointStatement.executeUpdate();
        if (updated == 1) {
            return true;
        }

        if (updated > 1) {
            throw new SQLException("Entity interaction tracking row is ambiguous: " + trackingRowId);
        }

        if (this.entitySpawnCheckpointStateStatement == null) {
            this.entitySpawnCheckpointStateStatement = this.own(
                this.connection.prepareStatement("SELECT removed FROM " + ConfigHandler.prefix + "entity_spawn WHERE rowid=?")
            );
        }

        this.entitySpawnCheckpointStateStatement.setInt(1, trackingRowId);

        try (ResultSet resultSet = this.entitySpawnCheckpointStateStatement.executeQuery()) {
            if (!resultSet.next()) {
                throw new SQLException("Entity interaction tracking row is missing: " + trackingRowId);
            } else {
                int removed = resultSet.getInt("removed");
                if (resultSet.wasNull() || removed != 0 && removed != 1) {
                    throw new SQLException("Entity interaction tracking row has invalid lifecycle state: " + trackingRowId);
                } else if (resultSet.next()) {
                    throw new SQLException("Entity interaction tracking row is ambiguous: " + trackingRowId);
                } else {
                    return removed == 0;
                }
            }
        }
    }

    @Override
    public void addEntityInteraction(
        int time, int userId, int entitySpawnRowId, int worldId, int x, int y, int z, int type, int action, byte[] metadata, int rolledBack
    ) throws Exception {
        if (this.entityInteractionStatement == null) {
            this.entityInteractionStatement = this.own(required(Database.prepareStatement(this.connection, 16, false), "entity interaction insert"));
        }

        this.entityInteractionStatement.setInt(1, time);
        this.entityInteractionStatement.setInt(2, userId);
        this.entityInteractionStatement.setInt(3, entitySpawnRowId);
        this.entityInteractionStatement.setInt(4, worldId);
        this.entityInteractionStatement.setInt(5, x);
        this.entityInteractionStatement.setInt(6, y);
        this.entityInteractionStatement.setInt(7, z);
        this.entityInteractionStatement.setInt(8, type);
        this.entityInteractionStatement.setInt(9, action);
        if (metadata == null) {
            this.entityInteractionStatement.setNull(10, 2004);
        } else {
            this.entityInteractionStatement.setBytes(10, metadata);
        }

        this.entityInteractionStatement.setInt(11, rolledBack);
        if (this.entityInteractionStatement.executeUpdate() != 1) {
            throw new SQLException("Entity interaction insert did not insert one row");
        }

        this.trackDuckDBGenerated("entity_interaction", worldId, x, z, entitySpawnRowId);
    }

    @Override
    public void updateRolledBack(int target, int rolledBack, List<Long> rowIds) throws Exception {
        Database.performRolledBackUpdateChecked(this.transactionStatement, rolledBack, rowIds, target);
    }

    @Override
    public ConsumerEntitySpawnUpdates entitySpawnUpdates() throws Exception {
        if (this.entitySpawnUpdates == null) {
            this.entitySpawnUpdates = new Updates(this.connection, this, this.databaseType);
        }

        return this.entitySpawnUpdates;
    }

    private void clearProcessedEntityRemovals() {
        if (this.entitySpawnUpdates != null) {
            this.entitySpawnUpdates.clearProcessedRemovals();
        }
    }

    @Override
    public void close() throws Exception {
        this.clearMappingTransactionState(false);
        Exception failure = null;

        try {
            this.closeLeaseScope(null);
        } catch (Exception exception) {
            failure = exception;
        }

        try {
            this.finishDuckDBBlockAppender();
        } catch (Exception exception) {
            failure = addFailure(failure, exception);
        }

        if (this.entitySpawnUpdates != null) {
            try {
                this.entitySpawnUpdates.close();
            } catch (Exception exception) {
                failure = addFailure(failure, exception);
            }
        }

        for (PreparedStatement statement : this.statements) {
            try {
                statement.close();
            } catch (Exception exception) {
                failure = addFailure(failure, exception);
            }
        }

        try {
            this.transactionStatement.close();
        } catch (Exception exception) {
            failure = addFailure(failure, exception);
        }

        if (failure != null) {
            throw failure;
        }
    }

    private PreparedStatement batchStatement(int type, int index) throws SQLException {
        PreparedStatement statement = this.batchStatements[index];
        if (statement == null) {
            statement = this.own(required(Database.prepareStatement(this.connection, type, false), "batched insert"));
            this.batchStatements[index] = statement;
        }

        return statement;
    }

    private PreparedStatement entitySpawnStatement() throws SQLException {
        if (this.entitySpawnStatement == null || this.databaseType.isDuckDB() && this.entitySpawnStatement.isClosed()) {
            String sql = "INSERT INTO "
                + ConfigHandler.prefix
                + "entity_spawn (time,block_rowid,kill_rowid,uuid,wid,current_wid,origin_x,origin_y,origin_z,x,y,z,yaw,pitch,data,removed) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            this.entitySpawnStatement = this.own(this.prepare(sql, true));
        }

        return this.entitySpawnStatement;
    }

    private static void setDuckDBEntityData(PreparedStatement statement, int index, byte[] data) throws SQLException {
        if (data == null) {
            statement.setNull(index, 2004);
        } else {
            statement.setBytes(index, data);
        }
    }

    private PreparedStatement usernameHistoryStatement() throws SQLException {
        if (this.usernameHistoryStatement == null) {
            this.usernameHistoryStatement = this.own(
                this.connection
                    .prepareStatement(
                        "SELECT rowid FROM "
                            + ConfigHandler.prefix
                            + "username_log WHERE uuid=? AND "
                            + this.databaseType.getUserColumn()
                            + "=? LIMIT 1 OFFSET 0"
                    )
            );
        }

        return this.usernameHistoryStatement;
    }

    private PreparedStatement usernameHistoryInsertStatement() throws SQLException {
        if (this.usernameHistoryInsertStatement == null) {
            this.usernameHistoryInsertStatement = this.own(
                this.connection
                    .prepareStatement(
                        "INSERT INTO " + ConfigHandler.prefix + "username_log (time,uuid," + this.databaseType.getUserColumn() + ") VALUES (?,?,?)"
                    )
            );
        }

        return this.usernameHistoryInsertStatement;
    }

    private PreparedStatement databaseLockStatement() throws SQLException {
        if (this.databaseLockStatement == null) {
            this.databaseLockStatement = this.own(
                this.connection.prepareStatement("UPDATE " + ConfigHandler.prefix + "database_lock SET status=?,time=? WHERE rowid=1 AND status<>?")
            );
        }

        return this.databaseLockStatement;
    }

    private void appendDuckDBBlock(
        int time, int userId, int worldId, int x, int y, int z, int type, int data, byte[] meta, byte[] blockData, int action, int rolledBack
    ) throws SQLException {
        long rowId = this.nextDuckDBBlockRowId();
        if (this.duckDBBlockAppender == null) {
            DuckDBConnection duckDBConnection = this.connection.unwrap(DuckDBConnection.class);
            this.duckDBBlockAppender = duckDBConnection.createAppender("main", ConfigHandler.prefix + "block");
        }

        try {
            this.duckDBBlockAppender
                .beginRow()
                .append(rowId)
                .append(time)
                .append(userId)
                .append(worldId)
                .append(x)
                .append(y)
                .append(z)
                .append(type)
                .append(data);
            appendNullable(this.duckDBBlockAppender, meta);
            appendNullable(this.duckDBBlockAppender, blockData);
            this.duckDBBlockAppender.append((byte)action).append((byte)rolledBack).endRow();
        } catch (SQLException exception) {
            this.deferredFlushFailure = exception;
            throw exception;
        }

        this.trackDuckDBBlock(rowId, worldId, x, z);
    }

    private void trackDuckDBBlock(long rowId, int worldId, int x, int z) throws SQLException {
        if (this.duckDBSpatialIndex != null) {
            this.duckDBSpatialIndex.addBlock(rowId, worldId, x, z);
        }
    }

    private void trackDuckDBGenerated(String table, int worldId, int x, int z) {
        this.trackDuckDBGenerated(table, worldId, x, z, null);
    }

    private void trackDuckDBGenerated(String table, int worldId, int x, int z, Integer entitySpawnRowId) {
        if (this.duckDBSpatialIndex != null) {
            this.duckDBSpatialIndex.addGenerated(table, worldId, x, z, entitySpawnRowId);
        }
    }

    private long nextDuckDBBlockRowId() throws SQLException {
        if (this.duckDBBlockRowIdIndex >= this.duckDBBlockRowIds.length) {
            this.reserveDuckDBBlockRowIds();
        }

        return this.duckDBBlockRowIds[this.duckDBBlockRowIdIndex++];
    }

    private void reserveDuckDBBlockRowIds() throws SQLException {
        this.flushDuckDBBlockAppender();
        if (this.duckDBBlockRowIdStatement == null) {
            String sequence = ConfigHandler.prefix + "block_rowid_seq";
            this.duckDBBlockRowIdStatement = this.own(this.connection.prepareStatement("SELECT nextval('" + sequence + "') FROM range(?)"));
        }

        int reservationSize = this.duckDBBlockIdReservationSize;
        long[] rowIds = new long[reservationSize];
        this.duckDBBlockRowIdStatement.setInt(1, reservationSize);

        try (ResultSet resultSet = this.duckDBBlockRowIdStatement.executeQuery()) {
            for (int index = 0; index < reservationSize; index++) {
                if (!resultSet.next()) {
                    throw new SQLException("DuckDB block row id reservation returned too few values");
                }

                rowIds[index] = resultSet.getLong(1);
            }

            if (resultSet.next()) {
                throw new SQLException("DuckDB block row id reservation returned too many values");
            }
        }

        this.duckDBBlockRowIds = rowIds;
        this.duckDBBlockRowIdIndex = 0;
        this.duckDBBlockIdReservationSize = Math.min(65536, reservationSize * 2);
    }

    private void flushDuckDBBlockAppender() throws SQLException {
        if (this.duckDBBlockAppender != null) {
            try {
                this.duckDBBlockAppender.flush();
            } catch (SQLException exception) {
                this.deferredFlushFailure = exception;
                throw exception;
            }
        }
    }

    private void closeDuckDBBlockAppenderQuietly() {
        DuckDBAppender appender = this.duckDBBlockAppender;
        this.duckDBBlockAppender = null;
        this.resetDuckDBBlockRowIds();
        if (appender != null) {
            try {
                appender.close();
            } catch (SQLException var3) {
            }
        }
    }

    private void finishDuckDBBlockAppender() throws SQLException {
        DuckDBAppender appender = this.duckDBBlockAppender;
        this.duckDBBlockAppender = null;
        this.resetDuckDBBlockRowIds();
        if (appender != null) {
            SQLException failure = null;

            try {
                appender.flush();
            } catch (SQLException exception) {
                failure = exception;
            }

            try {
                appender.close();
            } catch (SQLException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }

            if (failure != null) {
                throw failure;
            }
        }
    }

    private void resetDuckDBBlockRowIds() {
        this.duckDBBlockRowIds = EMPTY_ROW_IDS;
        this.duckDBBlockRowIdIndex = 0;
        this.duckDBBlockIdReservationSize = 256;
    }

    private static void appendNullable(DuckDBAppender appender, byte[] value) throws SQLException {
        if (value == null) {
            appender.appendNull();
        } else {
            appender.append(value);
        }
    }

    private PreparedStatement prepare(String sql, boolean keys) throws SQLException {
        if (!keys) {
            return this.connection.prepareStatement(sql);
        } else {
            return Database.hasReturningKeys() ? this.connection.prepareStatement(sql + " RETURNING rowid") : this.connection.prepareStatement(sql, 1);
        }
    }

    private PreparedStatement own(PreparedStatement statement) {
        this.statements.add(statement);
        return statement;
    }

    private static PreparedStatement required(PreparedStatement statement, String operation) throws SQLException {
        if (statement == null) {
            throw new SQLException("Unable to prepare " + operation);
        } else {
            return statement;
        }
    }

    private void addBatch(int index) throws SQLException {
        if (this.batchFailure != null) {
            throw this.batchFailure;
        }

        try {
            this.batchStatements[index].addBatch();
            if (++this.pendingBatchCounts[index] == 1000) {
                this.flushPendingBatch(index);
            }
        } catch (SQLException exception) {
            this.batchFailure = exception;
            throw exception;
        }
    }

    private void flushPendingBatch(int index) throws SQLException {
        if (this.pendingBatchCounts[index] > 0) {
            try {
                this.batchStatements[index].executeBatch();
                this.pendingBatchCounts[index] = 0;
            } catch (SQLException exception) {
                this.deferredFlushFailure = exception;
                throw exception;
            }
        }
    }

    private void clearPendingBatches() {
        this.batchFailure = null;

        for (int index = 0; index < this.batchStatements.length; index++) {
            this.pendingBatchCounts[index] = 0;
            PreparedStatement statement = this.batchStatements[index];
            if (statement != null) {
                try {
                    statement.clearBatch();
                } catch (SQLException exception) {
                    this.batchStatements[index] = null;

                    try {
                        statement.close();
                        this.statements.remove(statement);
                    } catch (SQLException closeException) {
                        exception.addSuppressed(closeException);
                    }

                    Database.reportDatabaseFailure(exception);
                }
            }
        }
    }

    private static long executeReturningId(PreparedStatement statement, String operation) throws Exception {
        if (Database.hasReturningKeys()) {
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException(operation + " did not return a row id");
                } else {
                    return resultSet.getLong(1);
                }
            }
        } else {
            int updated = statement.executeUpdate();
            if (updated != 1) {
                throw new SQLException("Expected one row for " + operation + ", updated " + updated);
            }

            try (ResultSet resultSet = statement.getGeneratedKeys()) {
                if (!resultSet.next()) {
                    throw new SQLException(operation + " did not generate a row id");
                } else {
                    return resultSet.getLong(1);
                }
            }
        }
    }

    private static void setBlock(
        PreparedStatement statement,
        int time,
        int userId,
        int worldId,
        int x,
        int y,
        int z,
        int type,
        int data,
        byte[] meta,
        byte[] blockData,
        int action,
        int rolledBack
    ) throws SQLException {
        statement.setInt(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setInt(7, type);
        statement.setInt(8, data);
        statement.setObject(9, meta);
        statement.setObject(10, blockData);
        statement.setInt(11, action);
        statement.setInt(12, rolledBack);
    }

    private static void setMessage(PreparedStatement statement, long time, int userId, int worldId, int x, int y, int z, String message) throws SQLException {
        statement.setLong(1, time);
        statement.setInt(2, userId);
        statement.setInt(3, worldId);
        statement.setInt(4, x);
        statement.setInt(5, y);
        statement.setInt(6, z);
        statement.setString(7, message);
    }

    private static void setNullableLong(PreparedStatement statement, int index, Long value) throws SQLException {
        if (value == null) {
            statement.setNull(index, -5);
        } else {
            statement.setLong(index, value);
        }
    }

    private static void setNullableInt(PreparedStatement statement, int index, Integer value) throws SQLException {
        if (value == null) {
            statement.setNull(index, 4);
        } else {
            statement.setInt(index, value);
        }
    }

    private static Exception addFailure(Exception failure, Exception exception) {
        if (failure == null) {
            return exception;
        }

        failure.addSuppressed(exception);
        return failure;
    }

    private static final class UserCacheUpdate {
        private final Identity previous;
        private final Identity current;

        private UserCacheUpdate(Identity previous, Identity current) {
            this.previous = previous;
            this.current = current;
        }
    }
}
