package net.coreprotect.consumer.process;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.BatchEntry;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.ConsumerBatch;
import net.coreprotect.consumer.ConsumerRecord;
import net.coreprotect.consumer.EventPreparationException;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.QueuePayload;
import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.RelationalDatabaseLock.LeaseScope;
import net.coreprotect.database.logger.EntityInteractionLogger;
import net.coreprotect.database.logger.EntityInteractionLogger.LogContext;
import net.coreprotect.database.rollback.EntitySpawnRollbackHandler;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntityContainerTransaction;
import net.coreprotect.model.entity.EntityInteraction;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.model.entity.EntitySpawnData.Operation;
import net.coreprotect.utility.EntitySpawnSession;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.HopperTransactionUtils;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Throwables;
import org.bukkit.Location;
import org.bukkit.Material;

public class Process {
    public static final int BLOCK_BREAK = 0;
    public static final int BLOCK_PLACE = 1;
    public static final int SIGN_TEXT = 2;
    public static final int CONTAINER_BREAK = 3;
    public static final int PLAYER_INTERACTION = 4;
    public static final int CONTAINER_TRANSACTION = 5;
    public static final int STRUCTURE_GROWTH = 6;
    public static final int ROLLBACK_UPDATE = 7;
    public static final int CONTAINER_ROLLBACK_UPDATE = 8;
    public static final int WORLD_INSERT = 9;
    public static final int SIGN_UPDATE = 10;
    public static final int SKULL_UPDATE = 11;
    public static final int PLAYER_CHAT = 12;
    public static final int PLAYER_COMMAND = 13;
    public static final int PLAYER_LOGIN = 14;
    public static final int PLAYER_LOGOUT = 15;
    public static final int ENTITY_KILL = 16;
    public static final int ENTITY_SPAWN = 17;
    public static final int NATURAL_BLOCK_BREAK = 20;
    public static final int MATERIAL_INSERT = 21;
    public static final int ART_INSERT = 22;
    public static final int ENTITY_INSERT = 23;
    public static final int PLAYER_KILL = 24;
    public static final int BLOCKDATA_INSERT = 25;
    public static final int ITEM_TRANSACTION = 26;
    public static final int INVENTORY_ROLLBACK_UPDATE = 27;
    public static final int INVENTORY_CONTAINER_ROLLBACK_UPDATE = 28;
    public static final int BLOCK_INVENTORY_ROLLBACK_UPDATE = 29;
    public static final int ENTITY_SPAWN_LOG = 30;
    public static final int ENTITY_SPAWN_UPDATE = 31;
    public static final int ENTITY_CONTAINER_TRANSACTION = 32;
    public static final int ENTITY_CONTAINER_ROLLBACK_UPDATE = 33;
    public static final int ENTITY_CONTAINER_TRANSITION_UPDATE = 34;
    public static final int ENTITY_INTERACTION = 35;
    public static final int SIGN_ROLLBACK_UPDATE = 36;
    public static int lastLockUpdate = 0;
    private static volatile int currentConsumerSize = 0;
    private static final int MAX_EVENT_FAILURES = 3;
    private static final int MAX_TRANSACTION_FAILURES = 3;
    private static final int DUCKDB_ENTITY_BATCH_SIZE = 1000;
    private static final int DEFAULT_LOCK_UPDATE_INTERVAL_SECONDS = 15;
    private static final int CLICKHOUSE_LOCK_UPDATE_INTERVAL_SECONDS = 5;
    private static final int SQLITE_ERROR_BUSY = 5;
    private static final int SQLITE_ERROR_LOCKED = 6;
    private static final Object SQLITE_CHECKPOINT_LOCK = new Object();
    private static volatile long lastSqliteCheckpointNanos = 0L;
    private static volatile boolean sqliteCheckpointTimerInitialized = false;
    private static final Map<UUID, Integer> eventFailures = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> transactionFailures = new ConcurrentHashMap<>();
    private static final Map<Object[], UUID> fallbackStorageTokens = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Integer, Integer> retrySubbatchLimits = new ConcurrentHashMap<>();
    private static final ThreadLocal<Integer> CONSUMER_WRITE_SCOPE_DEPTH = ThreadLocal.withInitial(() -> 0);

    public static int getCurrentConsumerSize() {
        return currentConsumerSize;
    }

    public static boolean isConsumerWriteFailurePropagationActive() {
        return CONSUMER_WRITE_SCOPE_DEPTH.get() > 0;
    }

    private static void enterConsumerWriteScope() {
        CONSUMER_WRITE_SCOPE_DEPTH.set(CONSUMER_WRITE_SCOPE_DEPTH.get() + 1);
    }

    private static void exitConsumerWriteScope() {
        int depth = CONSUMER_WRITE_SCOPE_DEPTH.get() - 1;
        if (depth <= 0) {
            CONSUMER_WRITE_SCOPE_DEPTH.remove();
        } else {
            CONSUMER_WRITE_SCOPE_DEPTH.set(depth);
        }
    }

    protected static void resetPreparationFailures() {
        eventFailures.clear();
        transactionFailures.clear();
        fallbackStorageTokens.clear();
        retrySubbatchLimits.clear();
    }

    private static Object preparationEntry(Object[] data) {
        ConsumerRecord record = Consumer.getConsumerRecord(data);
        return record != null ? record : data;
    }

    private static UUID resolveStorageToken(Object[] data) {
        if (data == null) {
            return null;
        }

        UUID token = Consumer.getStorageToken(data);
        if (token != null) {
            return token;
        }

        synchronized (fallbackStorageTokens) {
            UUID existing = fallbackStorageTokens.get(data);
            if (existing != null) {
                return existing;
            }

            UUID created = UUID.randomUUID();
            fallbackStorageTokens.put(data, created);
            return created;
        }
    }

    private static UUID removeStorageToken(Object[] data) {
        if (data == null) {
            return null;
        }

        UUID token = Consumer.releaseStorageToken(data);
        UUID fallback = fallbackStorageTokens.remove(data);
        return token != null ? token : fallback;
    }

    public static void resetSqliteCheckpointTimer() {
        synchronized (SQLITE_CHECKPOINT_LOCK) {
            sqliteCheckpointTimerInitialized = false;
            lastSqliteCheckpointNanos = 0L;
        }
    }

    public static void maybeCheckpointSqliteWal(Statement statement, boolean lastRun) {
        maybeCheckpointSqliteWal(statement, lastRun, System.nanoTime());
    }

    public static void maybeCheckpointSqliteWal(Statement statement, boolean lastRun, long nowNanos) {
        if (!lastRun && statement != null && ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite()) {
            Config global = Config.getGlobal();
            if (global != null && !global.DISABLE_WAL) {
                int intervalSeconds = ConfigHandler.sqliteCheckpointIntervalSeconds;
                if (intervalSeconds > 0) {
                    long intervalNanos = TimeUnit.SECONDS.toNanos(intervalSeconds);
                    synchronized (SQLITE_CHECKPOINT_LOCK) {
                        if (sqliteCheckpointTimerInitialized && nowNanos - lastSqliteCheckpointNanos < intervalNanos) {
                            return;
                        }

                        lastSqliteCheckpointNanos = nowNanos;
                        sqliteCheckpointTimerInitialized = true;
                    }

                    int previousBusyTimeout = 0;
                    boolean busyTimeoutZeroed = false;
                    Connection connection = null;
                    LeaseScope leaseScope = null;

                    try {
                        leaseScope = Database.beginInProcessLeaseWork();
                        connection = statement.getConnection();

                        try (ResultSet resultSet = statement.executeQuery("PRAGMA busy_timeout")) {
                            if (resultSet != null && resultSet.next()) {
                                previousBusyTimeout = Math.max(0, resultSet.getInt(1));
                            }
                        }

                        if (previousBusyTimeout > 0) {
                            statement.executeUpdate("PRAGMA busy_timeout = 0");
                            busyTimeoutZeroed = true;
                        }

                        Database.performCheckpoint(statement, ConfigHandler.databaseType);
                    } catch (SQLException e) {
                        if (!isSqliteBusy(e)) {
                            ErrorReporter.report(e);
                        }
                    } finally {
                        try {
                            if (busyTimeoutZeroed) {
                                try {
                                    statement.executeUpdate("PRAGMA busy_timeout = " + previousBusyTimeout);
                                } catch (SQLException restoreException) {
                                    if (!isSqliteBusy(restoreException)) {
                                        ErrorReporter.report(restoreException);
                                    }
                                }
                            }
                        } finally {
                            if (leaseScope != null) {
                                leaseScope.close(connection);
                            }
                        }
                    }
                }
            }
        }
    }

    public static boolean isSqliteBusy(Throwable failure) {
        return Throwables.anyMatch(failure, Process::isSqliteBusyException);
    }

    public static boolean isSqliteBusyException(Throwable failure) {
        if (!(failure instanceof SQLException)) {
            return false;
        }

        SQLException sqlException = (SQLException)failure;
        int primaryCode = sqlException.getErrorCode() & 0xFF;
        if (primaryCode != 5 && primaryCode != 6) {
            String message = sqlException.getMessage();
            if (message == null) {
                return false;
            }

            String lower = message.toLowerCase(Locale.ROOT);
            return lower.contains("sqlite_busy")
                || lower.contains("sqlite_locked")
                || lower.contains("database is locked")
                || lower.contains("database is busy");
        } else {
            return true;
        }
    }

    public static int consumerDelay(boolean backlog) {
        return consumerDelay(backlog, false);
    }

    public static int consumerDelay(boolean backlog, boolean stalled) {
        if (backlog) {
            return stalled ? 500 : 0;
        } else {
            DatabaseType databaseType = ConfigHandler.databaseType;
            if (databaseType == null) {
                return 500;
            } else {
                Config global = Config.getGlobal();
                if (databaseType.isClickHouse()) {
                    int delay = global != null ? global.CLICKHOUSE_CONSUMER_DELAY : 2500;
                    return Math.min(5000, Math.max(250, delay));
                } else if (databaseType.isDuckDB()) {
                    int delay = global != null ? global.DUCKDB_CONSUMER_DELAY : 2500;
                    return Math.min(5000, Math.max(500, delay));
                } else {
                    return 500;
                }
            }
        }
    }

    public static boolean isRollbackPublication(int action, Object object) {
        if (action == 7 || action == 36 || action == 8 || action == 27 || action == 28 || action == 29 || action == 33 || action == 34) {
            return true;
        } else if (action == 31 && object instanceof EntitySpawnData) {
            Operation operation = ((EntitySpawnData)object).getOperation();
            return operation == Operation.ROLLBACK
                || operation == Operation.RESTORE
                || operation == Operation.KILL_ROLLBACK
                || operation == Operation.KILL_RESTORE
                || operation == Operation.COMPOSITE_ROLLBACK
                || operation == Operation.COMPOSITE_RESTORE
                || operation == Operation.CLAIM_RELEASE;
        } else {
            return false;
        }
    }

    private static boolean shouldSkipDatabaseLockUpdate() {
        if (ConfigHandler.databaseType == null) {
            return false;
        }

        if (!ConfigHandler.databaseType.isClickHouse()) {
            return Database.hasActiveRelationalLock();
        }

        Config global = Config.getGlobal();
        return global != null && !global.DATABASE_LOCK || Database.isMigrationLeaseActive();
    }

    private static int lockUpdateIntervalSeconds() {
        return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse() ? 5 : 15;
    }

    private static boolean isLockUpdateDue(boolean lastRun) {
        if (shouldSkipDatabaseLockUpdate()) {
            return false;
        }

        if (lastRun) {
            return true;
        }

        int unixTimestamp = (int)(System.currentTimeMillis() / 1000L);
        return unixTimestamp - lastLockUpdate >= lockUpdateIntervalSeconds();
    }

    protected static void updateLockTable(ConsumerWriteBatch batch, int locked) {
        if (!shouldSkipDatabaseLockUpdate()) {
            try {
                int unixTimestamp = (int)(System.currentTimeMillis() / 1000L);
                int timeSinceLastUpdate = unixTimestamp - lastLockUpdate;
                if (timeSinceLastUpdate >= lockUpdateIntervalSeconds() || locked == 0) {
                    batch.updateDatabaseLock(locked, unixTimestamp);
                    lastLockUpdate = unixTimestamp;
                }
            } catch (Exception e) {
                Database.handleWriteFailure(e);
            }
        }
    }

    public static void processConsumer(int processId, boolean lastRun) {
        processConsumerWithDeferredUntil(processId, lastRun);
    }

    protected static long processConsumerWithDeferredUntil(int processId, boolean lastRun) {
        if (!Database.isRelationalLockLost() && !Database.isClickHouseLockLost()) {
            ArrayList<Object[]> consumerData = Consumer.consumer.get(processId);
            if (consumerData == null) {
                deferConsumerRetry();
                return -1L;
            }

            boolean emptyDuckDBFastExit;
            synchronized (Queue.class) {
                emptyDuckDBFastExit = consumerData.isEmpty()
                    && ConfigHandler.databaseType != null
                    && ConfigHandler.databaseType.isDuckDB()
                    && ConfigHandler.databaseReachable
                    && !isLockUpdateDue(lastRun);
            }

            if (emptyDuckDBFastExit) {
                currentConsumerSize = 0;
                resetConsumerBufferState(processId, consumerData);
                if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                    DuckDBRecovery.markHealthy();
                }

                return -1L;
            } else {
                for (int busyAttempt = 1; busyAttempt <= 30; busyAttempt++) {
                    if (Consumer.isPersistenceHalted() || Consumer.isShutdownDrainStopped() || Thread.currentThread().isInterrupted()) {
                        deferConsumerRetry();
                        return -1L;
                    }

                    Process.AttemptResult result = processConsumerAttempt(processId, lastRun, consumerData);
                    if (!result.retrySqliteBusy) {
                        return result.deferredReadyAtMillis;
                    }

                    if (busyAttempt >= 30) {
                        if (result.busyFailure != null) {
                            Database.reportDatabaseFailure(result.busyFailure);
                        }

                        deferConsumerRetry();
                        return -1L;
                    }

                    long sleepMillis = ConsumerBatch.computeBusyBackoffMillis(busyAttempt, 0L, 0L);
                    if (sleepMillis > 0L) {
                        try {
                            Thread.sleep(sleepMillis);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            deferConsumerRetry();
                            return -1L;
                        }
                    }
                }

                return -1L;
            }
        } else {
            Consumer.haltPersistence();
            return -1L;
        }
    }

    private static Process.AttemptResult processConsumerAttempt(int processId, boolean lastRun, ArrayList<Object[]> consumerData) {
        long trackingSession = EntitySpawnSession.current();
        List<Process.PendingEntitySpawnLog> pendingEntitySpawnLogs = new ArrayList<>();
        Map<UUID, EntitySpawnIdentity> entitySpawnIdentities = new LinkedHashMap<>();
        Map<UUID, Location> pendingEntityIdentityConfirmations = new LinkedHashMap<>();
        Set<UUID> invalidatedEntityIdentityConfirmations = new HashSet<>();
        Set<UUID> promotedEntityIdentities = new HashSet<>();
        List<Process.PendingEntityContainerTransaction> pendingEntityContainerTransactions = new ArrayList<>();
        List<Process.PendingEntityInteraction> pendingEntityInteractions = new ArrayList<>();
        List<Process.EntityContainerRollbackRetry> pendingEntityContainerRollbacks = new ArrayList<>();
        ConsumerEntitySpawnUpdates entitySpawnUpdates = null;
        Map<Integer, String[]> users = null;
        Map<Integer, Object> consumerObject = null;
        List<Object[]> batchData = Collections.emptyList();
        ConsumerWriteBatch writeBatch = null;
        Connection connection = null;
        Statement statement = null;
        boolean pauseClaimed = false;
        boolean processingStarted = false;
        boolean consumerDataCleared = false;
        boolean batchedDuckDBEntityEvent = false;
        int previousLockUpdate = lastLockUpdate;
        boolean lockUpdatePending = false;
        int processedThrough = 0;
        Throwable busyRetryFailure = null;
        long earliestDeferredReadyAtMillis = Long.MAX_VALUE;
        boolean hasNonDeferredWork = false;
        enterConsumerWriteScope();

        try {
            connection = Database.getConnection(false, 500);
            if (connection == null) {
                deferUnavailableColumnarDatabase(processId);
                return Process.AttemptResult.done();
            }

            pauseClaimed = Consumer.tryClaimConsumerPause();
            if (!pauseClaimed) {
                return Process.AttemptResult.done();
            }

            statement = connection.createStatement();
            maybeCheckpointSqliteWal(statement, lastRun);
            int consumerDataSize;
            synchronized (Queue.class) {
                users = Consumer.consumerUsers.get(processId);
                consumerObject = Consumer.consumerObjects.get(processId);
                consumerDataSize = consumerData.size();
                if (consumerDataSize == 0) {
                    Consumer.pruneReleasedConsumerQueue(processId);
                    batchData = Collections.emptyList();
                } else {
                    batchData = new ArrayList<>(consumerData);
                }
            }

            currentConsumerSize = consumerDataSize;
            if (currentConsumerSize == 0) {
                boolean shouldUpdateIdleLock = ConfigHandler.databaseType == null
                    || !shouldSkipDatabaseLockUpdate() && (!ConfigHandler.databaseType.isColumnar() || isLockUpdateDue(lastRun));
                if (shouldUpdateIdleLock) {
                    writeBatch = Database.openConsumerWriteBatch(connection);
                    if (!beginConsumerTransaction(writeBatch)) {
                        deferConsumerRetry();
                        return Process.AttemptResult.done();
                    }

                    previousLockUpdate = lastLockUpdate;
                    updateLockTable(writeBatch, lastRun ? 0 : 1);
                    lockUpdatePending = lastLockUpdate != previousLockUpdate;
                    Process.CommitResult lockCommit = commitChecked(writeBatch);
                    if (lockCommit.outcome != Process.TransactionOutcome.COMMITTED) {
                        if (shouldRetrySqliteBusy(writeBatch, lockCommit.failure)) {
                            throw new Process.SqliteBusySignal(lockCommit.failure, true);
                        }

                        deferConsumerRetry();
                        return Process.AttemptResult.done();
                    }

                    lockUpdatePending = false;
                }

                resetConsumerBufferState(processId, consumerData);
                if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                    DuckDBRecovery.markHealthy();
                }

                return Process.AttemptResult.done();
            }

            ConsumerWriteBatch batch = Database.openConsumerWriteBatch(connection);
            writeBatch = batch;
            boolean coalesceDuckDBPreflight = ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
            if (!coalesceDuckDBPreflight && !beginConsumerTransaction(writeBatch)) {
                deferConsumerRetry();
                return Process.AttemptResult.done();
            }

            boolean hasUserPreflight = false;
            boolean hasEntitySpawnUpdates = false;
            boolean hasEntitySpawnLogs = false;
            boolean hasEntityContainerTransactions = false;
            boolean hasEntityInteractions = false;
            List<EntitySpawnData> entitySpawnUpdateData = new ArrayList<>();
            List<Integer> entitySpawnUpdateIndexes = new ArrayList<>();
            Set<UUID> entityIdentityUuids = new HashSet<>();
            Set<Integer> entityIdentityRowIds = new HashSet<>();

            for (int index = 0; index < consumerDataSize; index++) {
                Object[] data = batchData.get(index);
                if (data != null) {
                    try {
                        if (coalesceDuckDBPreflight) {
                            hasUserPreflight |= needsUserPreflight(data, users);
                        } else {
                            preflightUser(writeBatch, data, users);
                            if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse() && writeBatch.shouldCommit()) {
                                if (commit(writeBatch) != Process.TransactionOutcome.COMMITTED) {
                                    failConsumerBatch(processId, consumerData, batchData, users, consumerObject, 0, 0);
                                    return Process.AttemptResult.done();
                                }

                                if (!beginConsumerTransaction(writeBatch)) {
                                    deferConsumerRetry();
                                    return Process.AttemptResult.done();
                                }
                            }
                        }

                        int action = (Integer)data[1];
                        hasEntitySpawnUpdates |= action == 31 || action == 34;
                        hasEntitySpawnLogs |= action == 30;
                        hasEntityContainerTransactions |= action == 32;
                        hasEntityInteractions |= action == 35;
                        if (action == 32) {
                            Object object = QueuePayload.primary(consumerObject.get((Integer)data[0]));
                            if (object instanceof EntityContainerTransaction) {
                                entityIdentityUuids.add(((EntityContainerTransaction)object).getEntityUuid());
                            }
                        } else if (action == 35) {
                            Object object = QueuePayload.primary(consumerObject.get((Integer)data[0]));
                            if (object instanceof EntityInteraction) {
                                entityIdentityUuids.add(((EntityInteraction)object).getEntityUuid());
                            }
                        } else if (action == 30) {
                            Object object = QueuePayload.primary(consumerObject.get((Integer)data[0]));
                            if (object instanceof EntitySpawnData) {
                                UUID uuid = ((EntitySpawnData)object).getUuid();
                                if (uuid != null) {
                                    entityIdentityUuids.add(uuid);
                                }
                            }
                        } else if (action == 31 || action == 34) {
                            Object object = QueuePayload.primary(consumerObject.get((Integer)data[0]));
                            EntitySpawnData spawnData = getEntitySpawnUpdate(object);
                            if (spawnData != null) {
                                entitySpawnUpdateData.add(spawnData);
                                entitySpawnUpdateIndexes.add(index);
                                if (spawnData.getPreviousUuid() != null) {
                                    entityIdentityUuids.add(spawnData.getPreviousUuid());
                                }

                                if (spawnData.getTrackingRowId() > 0 && spawnData.getUuid() != null) {
                                    entityIdentityRowIds.add(spawnData.getTrackingRowId());
                                }
                            }
                        }
                    } catch (Process.SqliteBusySignal | EventPreparationException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new EventPreparationException(preparationEntry(data), e);
                    }
                }
            }

            if (!coalesceDuckDBPreflight || hasUserPreflight) {
                if (coalesceDuckDBPreflight) {
                    if (!beginConsumerTransaction(writeBatch)) {
                        deferConsumerRetry();
                        return Process.AttemptResult.done();
                    }

                    for (int index = 0; index < consumerDataSize; index++) {
                        Object[] data = batchData.get(index);
                        if (data != null) {
                            try {
                                preflightUser(writeBatch, data, users);
                            } catch (Process.SqliteBusySignal | EventPreparationException e) {
                                throw e;
                            } catch (Exception e) {
                                throw new EventPreparationException(preparationEntry(data), e);
                            }
                        }
                    }
                }

                previousLockUpdate = lastLockUpdate;
                updateLockTable(writeBatch, lastRun ? 0 : 1);
                lockUpdatePending = lastLockUpdate != previousLockUpdate;
                Process.CommitResult preflightCommit = commitChecked(writeBatch);
                if (preflightCommit.outcome != Process.TransactionOutcome.COMMITTED) {
                    if (shouldRetrySqliteBusy(writeBatch, preflightCommit.failure)) {
                        throw new Process.SqliteBusySignal(preflightCommit.failure, true);
                    }

                    failConsumerBatch(processId, consumerData, batchData, users, consumerObject, 0, 0);
                    return Process.AttemptResult.done();
                }

                lockUpdatePending = false;
            }

            if (hasEntityContainerTransactions
                || hasEntityInteractions
                || hasEntitySpawnLogs
                || !entityIdentityUuids.isEmpty()
                || !entityIdentityRowIds.isEmpty()) {
                entitySpawnIdentities.putAll(EntitySpawnStatement.loadIdentities(connection, entityIdentityUuids));
                Map<Integer, EntitySpawnIdentity> identitiesByRowId = EntitySpawnStatement.loadIdentitiesByRowIds(connection, entityIdentityRowIds);
                bindPendingEntitySpawnIdentities(batchData, consumerObject, entitySpawnIdentities, identitiesByRowId);
            }

            if (!beginConsumerTransaction(writeBatch)) {
                deferConsumerRetry();
                return Process.AttemptResult.done();
            }

            if (coalesceDuckDBPreflight && !hasUserPreflight) {
                previousLockUpdate = lastLockUpdate;
                updateLockTable(writeBatch, lastRun ? 0 : 1);
                lockUpdatePending = lastLockUpdate != previousLockUpdate;
            }

            entitySpawnUpdates = hasEntitySpawnUpdates ? writeBatch.entitySpawnUpdates() : null;
            if (entitySpawnUpdates != null) {
                entitySpawnUpdates.prefetch(entitySpawnUpdateData);
            }

            processingStarted = true;
            int subbatchLimit = retrySubbatchLimits.getOrDefault(processId, 0);
            int subbatchEventCount = 0;

            for (int i = 0; i < consumerDataSize; i++) {
                Object[] data = batchData.get(i);
                if (data != null) {
                    int action;
                    Material blockType;
                    int blockData;
                    Material replaceType;
                    int replaceData;
                    int forceData;
                    boolean isolatedTransaction;
                    int id;
                    try {
                        id = (Integer)data[0];
                        action = (Integer)data[1];
                        blockType = (Material)data[2];
                        blockData = (Integer)data[3];
                        replaceType = (Material)data[4];
                        replaceData = (Integer)data[5];
                        forceData = (Integer)data[6];
                        isolatedTransaction = requiresIsolatedDuckDBTransaction(action, action == 31 ? consumerObject.get(id) : null, entitySpawnIdentities);
                    } catch (EventPreparationException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new EventPreparationException(preparationEntry(data), e);
                    }

                    if (isolatedTransaction && i > processedThrough) {
                        Process.CommitResult commitResult = commitSubbatch(processId, writeBatch, batchData, processedThrough, i);
                        if (commitResult.outcome == Process.TransactionOutcome.COMMITTED) {
                            lockUpdatePending = false;
                            processedThrough = i;
                            subbatchEventCount = 0;
                            batchedDuckDBEntityEvent = false;
                        }

                        completeTransactionState(
                            entitySpawnUpdates,
                            pendingEntityContainerTransactions,
                            pendingEntityContainerRollbacks,
                            pendingEntityInteractions,
                            pendingEntityIdentityConfirmations,
                            invalidatedEntityIdentityConfirmations,
                            promotedEntityIdentities,
                            entitySpawnIdentities,
                            pendingEntitySpawnLogs,
                            commitResult.outcome,
                            trackingSession
                        );
                        if (commitResult.outcome != Process.TransactionOutcome.COMMITTED) {
                            if (commitResult.outcome == Process.TransactionOutcome.RETAINED && shouldRetrySqliteBusy(writeBatch, commitResult.failure)) {
                                consumerDataCleared = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
                                throw new Process.SqliteBusySignal(commitResult.failure, true);
                            }

                            completeFailedSubbatch(
                                processId, consumerData, batchData, users, consumerObject, processedThrough, i, commitResult, trackingSession
                            );
                            return Process.AttemptResult.done();
                        }

                        if (!beginConsumerTransaction(writeBatch)) {
                            retryConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough);
                            return Process.AttemptResult.done();
                        }
                    }

                    subbatchEventCount++;
                    String user = null;
                    Object object = null;

                    boolean processEntry;
                    Object payload;
                    try {
                        payload = consumerObject.get(id);
                        String[] userData = users.get(id);
                        processEntry = userData != null && payload != null;
                        if (processEntry) {
                            user = userData[0];
                            object = QueuePayload.primary(payload);
                        }
                    } catch (EventPreparationException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new EventPreparationException(preparationEntry(data), e);
                    }

                    if (processEntry) {
                        try {
                            switch (action) {
                                case 0:
                                    BlockBreakProcess.process(
                                        writeBatch, writeBatch, i, processId, id, blockType, blockData, replaceType, forceData, user, object, (String)data[7]
                                    );
                                    break;
                                case 1:
                                    Object placeDetail = QueuePayload.detail(payload);
                                    if (placeDetail instanceof String) {
                                        BlockPlaceProcess.process(
                                            writeBatch,
                                            writeBatch,
                                            i,
                                            blockType,
                                            blockData,
                                            replaceType,
                                            replaceData,
                                            forceData,
                                            user,
                                            object,
                                            (String)data[7],
                                            (String)data[8],
                                            (String)placeDetail
                                        );
                                    } else {
                                        BlockPlaceProcess.process(
                                            writeBatch,
                                            writeBatch,
                                            i,
                                            blockType,
                                            blockData,
                                            replaceType,
                                            replaceData,
                                            forceData,
                                            user,
                                            object,
                                            (String)data[7],
                                            (String)data[8]
                                        );
                                    }
                                    break;
                                case 2:
                                    SignTextProcess.process(writeBatch, i, processId, id, forceData, user, object, replaceData, blockData);
                                    break;
                                case 3:
                                    ContainerBreakProcess.process(writeBatch, i, processId, id, blockType, user, object);
                                    break;
                                case 4:
                                    PlayerInteractionProcess.process(writeBatch, i, user, object, blockType, (String)data[7]);
                                    break;
                                case 5:
                                    ContainerTransactionProcess.process(writeBatch, writeBatch, i, processId, id, blockType, forceData, user, object);
                                    break;
                                case 6:
                                    StructureGrowthProcess.process(statement, writeBatch, i, processId, id, user, object, forceData);
                                    break;
                                case 7:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 0);
                                    break;
                                case 8:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 1);
                                    break;
                                case 9:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.WORLD, i, object, forceData);
                                    break;
                                case 10:
                                    SignUpdateProcess.process(connection, object, replaceData, blockData, forceData);
                                    break;
                                case 11:
                                    SkullUpdateProcess.process(statement, object, forceData);
                                    break;
                                case 12:
                                    PlayerMessageProcess.process(writeBatch, i, object, user, QueuePayload.detail(payload), false);
                                    break;
                                case 13:
                                    PlayerMessageProcess.process(writeBatch, i, object, user, QueuePayload.detail(payload), true);
                                    break;
                                case 14:
                                    PlayerLoginProcess.process(writeBatch, i, processId, id, object, blockData, replaceData, forceData, user);
                                    break;
                                case 15:
                                    PlayerLogoutProcess.process(writeBatch, i, object, forceData, user);
                                    break;
                                case 16:
                                    EntityKillProcess.process(writeBatch, writeBatch, writeBatch, i, processId, id, object, user);
                                    break;
                                case 17:
                                    EntitySpawnProcess.process(statement, object, forceData);
                                case 18:
                                case 19:
                                default:
                                    break;
                                case 20:
                                    String deferredArtName = data.length > 8 && data[8] instanceof String ? (String)data[8] : null;
                                    if (deferredArtName != null) {
                                        NaturalBlockBreakProcess.process(
                                            statement, writeBatch, i, processId, id, user, object, blockType, blockData, (String)data[7], deferredArtName
                                        );
                                    } else {
                                        NaturalBlockBreakProcess.process(
                                            statement, writeBatch, i, processId, id, user, object, blockType, blockData, (String)data[7]
                                        );
                                    }
                                    break;
                                case 21:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.MATERIAL, i, object, forceData);
                                    break;
                                case 22:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.ART, i, object, forceData);
                                    break;
                                case 23:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.ENTITY, i, object, forceData);
                                    break;
                                case 24:
                                    PlayerKillProcess.process(writeBatch, i, id, object, user);
                                    break;
                                case 25:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.BLOCK_DATA, i, object, forceData);
                                    break;
                                case 26:
                                    long itemResult = ItemTransactionProcess.process(
                                        writeBatch, i, processId, id, forceData, replaceData, blockData, user, object, lastRun
                                    );
                                    if (itemResult > 0L) {
                                        earliestDeferredReadyAtMillis = Math.min(earliestDeferredReadyAtMillis, itemResult);
                                    } else if (itemResult == 0L) {
                                        hasNonDeferredWork = true;
                                    }
                                    break;
                                case 27:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 2);
                                    break;
                                case 28:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 3);
                                    break;
                                case 29:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 4);
                                    break;
                                case 30:
                                    if (object instanceof EntitySpawnData) {
                                        EntitySpawnData spawnData = (EntitySpawnData)object;
                                        EntitySpawnIdentity existingSpawnIdentity = entitySpawnIdentities.get(spawnData.getUuid());

                                        EntitySpawnIdentity spawnIdentity;
                                        try {
                                            spawnIdentity = EntitySpawnLogProcess.process(writeBatch, spawnData, user, existingSpawnIdentity);
                                        } catch (Exception e) {
                                            pendingEntitySpawnLogs.add(new Process.PendingEntitySpawnLog(user, spawnData, false, true));
                                            throw e;
                                        }

                                        if (spawnIdentity != null) {
                                            entitySpawnIdentities.put(spawnData.getUuid(), spawnIdentity);
                                            if (existingSpawnIdentity == null) {
                                                pendingEntitySpawnLogs.add(new Process.PendingEntitySpawnLog(user, spawnData, true, false));
                                                if (entitySpawnUpdates != null) {
                                                    entitySpawnUpdates.identityFound(spawnData.getUuid());
                                                }
                                            }
                                        } else if (existingSpawnIdentity == null) {
                                            pendingEntitySpawnLogs.add(new Process.PendingEntitySpawnLog(user, spawnData, false, false));
                                        }
                                    }
                                    break;
                                case 31:
                                    if (object instanceof EntitySpawnData) {
                                        EntitySpawnData update = (EntitySpawnData)object;
                                        invalidateEntityInteractionIdentityConfirmation(
                                            update, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations
                                        );
                                        if (update.getPreviousUuid() != null) {
                                            EntitySpawnIdentity previousIdentity = entitySpawnIdentities.get(update.getPreviousUuid());
                                            if (previousIdentity != null) {
                                                entitySpawnIdentities.putIfAbsent(update.getUuid(), previousIdentity);
                                            }
                                        }

                                        EntitySpawnIdentity createdIdentity = entitySpawnUpdates.apply(update);
                                        if (createdIdentity != null) {
                                            entitySpawnIdentities.put(createdIdentity.getUuid(), createdIdentity);
                                            promotedEntityIdentities.add(createdIdentity.getUuid());
                                        }
                                    }
                                    break;
                                case 32:
                                    EntityContainerTransaction transaction = (EntityContainerTransaction)object;
                                    EntitySpawnIdentity identity = entitySpawnIdentities.get(transaction.getEntityUuid());

                                    boolean processedEntityContainerTransaction;
                                    try {
                                        processedEntityContainerTransaction = ContainerTransactionProcess.processEntity(
                                            writeBatch, i, user, transaction, identity
                                        );
                                    } catch (Exception e) {
                                        pendingEntityContainerTransactions.add(new Process.PendingEntityContainerTransaction(user, transaction, true));
                                        throw e;
                                    }

                                    if (!processedEntityContainerTransaction) {
                                        pendingEntityContainerTransactions.add(new Process.PendingEntityContainerTransaction(user, transaction, true));
                                    } else if (ConfigHandler.databaseType.isColumnar()) {
                                        pendingEntityContainerTransactions.add(new Process.PendingEntityContainerTransaction(user, transaction, false));
                                    }
                                    break;
                                case 33:
                                    List<Object[]> entityContainerRows = QueuePayload.detail(payload);
                                    if (entityContainerRows != null) {
                                        try {
                                            writeBatch.executeAtomically(
                                                "entity_container_rollback",
                                                () -> RollbackUpdateProcess.processChecked(batch, entityContainerRows, forceData, 5, blockData == 1)
                                            );
                                            pendingEntityContainerRollbacks.add(
                                                new Process.EntityContainerRollbackRetry(
                                                    user,
                                                    object instanceof Location ? (Location)object : null,
                                                    entityContainerRows,
                                                    forceData,
                                                    blockData == 1,
                                                    false
                                                )
                                            );
                                        } catch (Exception e) {
                                            pendingEntityContainerRollbacks.add(
                                                new Process.EntityContainerRollbackRetry(
                                                    user,
                                                    object instanceof Location ? (Location)object : null,
                                                    entityContainerRows,
                                                    forceData,
                                                    blockData == 1,
                                                    true
                                                )
                                            );
                                            throw e;
                                        }
                                    }
                                    break;
                                case 34:
                                    EntityContainerRollbackUpdate containerUpdate = (EntityContainerRollbackUpdate)object;
                                    entitySpawnUpdates.applyCombined(
                                        containerUpdate,
                                        () -> RollbackUpdateProcess.processChecked(
                                            batch, containerUpdate.getRows(), containerUpdate.getRollbackType(), 5, containerUpdate.isInventoryRollback()
                                        )
                                    );
                                    break;
                                case 35:
                                    EntityInteraction interaction = (EntityInteraction)object;
                                    LogContext logContext = EntityInteractionLogger.prepare(user, interaction);
                                    if (logContext == null) {
                                        EntitySpawnSession.applyCommit(trackingSession, () -> cancelEntityInteractionPromotion(interaction));
                                    } else {
                                        EntitySpawnIdentity existingIdentity = entitySpawnIdentities.get(interaction.getEntityUuid());
                                        EntitySpawnIdentity[] loggedIdentity = new EntitySpawnIdentity[]{existingIdentity};
                                        boolean[] identityActive = new boolean[1];

                                        try {
                                            logEntityInteraction(writeBatch, interaction, logContext, loggedIdentity, identityActive);
                                        } catch (Exception e) {
                                            pendingEntityInteractions.add(new Process.PendingEntityInteraction(user, interaction, false, true));
                                            throw e;
                                        }

                                        entitySpawnIdentities.put(interaction.getEntityUuid(), loggedIdentity[0]);
                                        pendingEntityInteractions.add(new Process.PendingEntityInteraction(user, interaction, identityActive[0], false));
                                        if (existingIdentity == null) {
                                            promotedEntityIdentities.add(interaction.getEntityUuid());
                                        }

                                        if (identityActive[0]) {
                                            pendingEntityIdentityConfirmations.put(interaction.getEntityUuid(), interaction.getCurrentLocation());
                                            if (entitySpawnUpdates != null) {
                                                entitySpawnUpdates.identityFound(interaction.getEntityUuid());
                                            }
                                        }
                                    }
                                    break;
                                case 36:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, 6);
                            }

                            if (action != 26) {
                                hasNonDeferredWork = true;
                            }

                            if (ConfigHandler.databaseType != null
                                && ConfigHandler.databaseType.isDuckDB()
                                && !isolatedTransaction
                                && isDuckDBEntityBatchAction(action)) {
                                batchedDuckDBEntityEvent = true;
                            }
                        } catch (Process.SqliteBusySignal | EventPreparationException e) {
                            throw e;
                        } catch (Exception e) {
                            Throwable deferredFailure = writeBatch.getDeferredFlushFailure();
                            if (deferredFailure != null) {
                                Process.CommitResult commitResult = failDeferredFlushSubbatch(
                                    processId, writeBatch, batchData, processedThrough, i + 1, deferredFailure
                                );
                                completeTransactionState(
                                    entitySpawnUpdates,
                                    pendingEntityContainerTransactions,
                                    pendingEntityContainerRollbacks,
                                    pendingEntityInteractions,
                                    pendingEntityIdentityConfirmations,
                                    invalidatedEntityIdentityConfirmations,
                                    promotedEntityIdentities,
                                    entitySpawnIdentities,
                                    pendingEntitySpawnLogs,
                                    commitResult.outcome,
                                    trackingSession
                                );
                                if (commitResult.outcome == Process.TransactionOutcome.RETAINED && shouldRetrySqliteBusy(writeBatch, commitResult.failure)) {
                                    consumerDataCleared = discardProcessedConsumerData(
                                        processId, consumerData, batchData, users, consumerObject, processedThrough
                                    );
                                    throw new Process.SqliteBusySignal(commitResult.failure, true);
                                }

                                completeFailedSubbatch(
                                    processId, consumerData, batchData, users, consumerObject, processedThrough, i + 1, commitResult, trackingSession
                                );
                                return Process.AttemptResult.done();
                            }

                            throw new EventPreparationException(preparationEntry(data), e);
                        }
                    }

                    boolean interrupted = Consumer.interrupt;
                    boolean subbatchLimitReached = subbatchLimit > 0 && subbatchEventCount >= subbatchLimit && i + 1 < consumerDataSize;
                    boolean batchLimitReached = writeBatch.shouldCommit()
                        || subbatchLimitReached
                        || batchedDuckDBEntityEvent && i + 1 - processedThrough >= 1000;
                    if ((interrupted || batchLimitReached) && !isolatedTransaction) {
                        int batchStart = processedThrough;
                        Process.CommitResult commitResult = commitSubbatch(processId, writeBatch, batchData, processedThrough, i + 1);
                        if (commitResult.outcome == Process.TransactionOutcome.COMMITTED) {
                            lockUpdatePending = false;
                            processedThrough = i + 1;
                            subbatchEventCount = 0;
                            batchedDuckDBEntityEvent = false;
                        }

                        completeTransactionState(
                            entitySpawnUpdates,
                            pendingEntityContainerTransactions,
                            pendingEntityContainerRollbacks,
                            pendingEntityInteractions,
                            pendingEntityIdentityConfirmations,
                            invalidatedEntityIdentityConfirmations,
                            promotedEntityIdentities,
                            entitySpawnIdentities,
                            pendingEntitySpawnLogs,
                            commitResult.outcome,
                            trackingSession
                        );
                        if (commitResult.outcome != Process.TransactionOutcome.COMMITTED) {
                            if (commitResult.outcome == Process.TransactionOutcome.RETAINED && shouldRetrySqliteBusy(writeBatch, commitResult.failure)) {
                                consumerDataCleared = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
                                throw new Process.SqliteBusySignal(commitResult.failure, true);
                            }

                            completeFailedSubbatch(
                                processId, consumerData, batchData, users, consumerObject, processedThrough, i + 1, commitResult, trackingSession
                            );
                            return Process.AttemptResult.done();
                        }

                        if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse()) {
                            releaseProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, batchStart, processedThrough);
                        }

                        boolean backlog = batchLimitReached
                            && ConfigHandler.databaseType != null
                            && ConfigHandler.databaseType.isClickHouse()
                            && i + 1 < consumerDataSize;
                        int continuationDelay = interrupted ? consumerDelay(true, true) : (backlog ? consumerDelay(true) : 0);
                        if (continuationDelay > 0) {
                            try {
                                Thread.sleep(continuationDelay);
                            } catch (InterruptedException exception) {
                                Thread.currentThread().interrupt();
                                retryConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough);
                                return Process.AttemptResult.done();
                            }
                        }

                        if (!beginConsumerTransaction(writeBatch)) {
                            retryConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough);
                            return Process.AttemptResult.done();
                        }

                        if (entitySpawnUpdates != null) {
                            int firstRemaining = 0;

                            while (firstRemaining < entitySpawnUpdateIndexes.size() && entitySpawnUpdateIndexes.get(firstRemaining) <= i) {
                                firstRemaining++;
                            }

                            if (firstRemaining > 0) {
                                entitySpawnUpdateIndexes.subList(0, firstRemaining).clear();
                                entitySpawnUpdateData.subList(0, firstRemaining).clear();
                            }

                            if (!entitySpawnUpdateData.isEmpty()) {
                                entitySpawnUpdates.prefetch(entitySpawnUpdateData);
                            }
                        }
                    }

                    if (statement.isClosed()) {
                        throw new IllegalStateException("Database connection closed during consumer processing");
                    }

                    if (isolatedTransaction) {
                        Process.CommitResult commitResult = commitSubbatch(processId, writeBatch, batchData, processedThrough, i + 1);
                        if (commitResult.outcome == Process.TransactionOutcome.COMMITTED) {
                            lockUpdatePending = false;
                            processedThrough = i + 1;
                            subbatchEventCount = 0;
                            batchedDuckDBEntityEvent = false;
                        }

                        completeTransactionState(
                            entitySpawnUpdates,
                            pendingEntityContainerTransactions,
                            pendingEntityContainerRollbacks,
                            pendingEntityInteractions,
                            pendingEntityIdentityConfirmations,
                            invalidatedEntityIdentityConfirmations,
                            promotedEntityIdentities,
                            entitySpawnIdentities,
                            pendingEntitySpawnLogs,
                            commitResult.outcome,
                            trackingSession
                        );
                        if (commitResult.outcome != Process.TransactionOutcome.COMMITTED) {
                            if (commitResult.outcome == Process.TransactionOutcome.RETAINED && shouldRetrySqliteBusy(writeBatch, commitResult.failure)) {
                                consumerDataCleared = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
                                throw new Process.SqliteBusySignal(commitResult.failure, true);
                            }

                            completeFailedSubbatch(
                                processId, consumerData, batchData, users, consumerObject, processedThrough, i + 1, commitResult, trackingSession
                            );
                            return Process.AttemptResult.done();
                        }

                        if (!beginConsumerTransaction(writeBatch)) {
                            retryConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough);
                            return Process.AttemptResult.done();
                        }
                    }
                }

                currentConsumerSize--;
            }

            Process.CommitResult commitResult = commitSubbatch(processId, writeBatch, batchData, processedThrough, consumerDataSize);
            if (commitResult.outcome == Process.TransactionOutcome.COMMITTED) {
                lockUpdatePending = false;
                processedThrough = consumerDataSize;
            }

            completeTransactionState(
                entitySpawnUpdates,
                pendingEntityContainerTransactions,
                pendingEntityContainerRollbacks,
                pendingEntityInteractions,
                pendingEntityIdentityConfirmations,
                invalidatedEntityIdentityConfirmations,
                promotedEntityIdentities,
                entitySpawnIdentities,
                pendingEntitySpawnLogs,
                commitResult.outcome,
                trackingSession
            );
            if (commitResult.outcome != Process.TransactionOutcome.COMMITTED) {
                if (commitResult.outcome == Process.TransactionOutcome.RETAINED && shouldRetrySqliteBusy(writeBatch, commitResult.failure)) {
                    consumerDataCleared = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
                    throw new Process.SqliteBusySignal(commitResult.failure, true);
                }

                completeFailedSubbatch(
                    processId, consumerData, batchData, users, consumerObject, processedThrough, consumerDataSize, commitResult, trackingSession
                );
                return Process.AttemptResult.done();
            }

            consumerDataCleared = clearConsumerData(processId, consumerData, batchData, users, consumerObject, consumerDataSize);
            retrySubbatchLimits.remove(processId);
        } catch (Exception var191) {
            Exception e = var191;
            if (var191 instanceof Process.SqliteBusySignal && ((Process.SqliteBusySignal)var191).handled) {
                busyRetryFailure = var191.getCause();
            } else {
                Throwable failure = var191 instanceof Process.SqliteBusySignal && var191.getCause() != null ? var191.getCause() : var191;
                if (Database.isLockOwnershipFailure(failure)) {
                    Consumer.haltPersistence();
                }

                boolean recoveryRequested = DuckDBRecovery.request(failure);
                if (writeBatch != null && Consumer.transacting) {
                    writeBatch.rollback();
                }

                if (processingStarted && !consumerDataCleared && consumerData != null && users != null && consumerObject != null) {
                    try {
                        completeTransactionState(
                            entitySpawnUpdates,
                            pendingEntityContainerTransactions,
                            pendingEntityContainerRollbacks,
                            pendingEntityInteractions,
                            pendingEntityIdentityConfirmations,
                            invalidatedEntityIdentityConfirmations,
                            promotedEntityIdentities,
                            entitySpawnIdentities,
                            pendingEntitySpawnLogs,
                            Process.TransactionOutcome.RETAINED,
                            trackingSession
                        );
                        consumerDataCleared = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
                    } catch (Exception cleanupException) {
                        failure.addSuppressed(cleanupException);
                    }
                }

                boolean sqliteBusy = !recoveryRequested && ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && isSqliteBusy(failure);
                if (sqliteBusy && !Consumer.isPersistenceHalted() && !Consumer.isShutdownDrainStopped() && !Thread.currentThread().isInterrupted()) {
                    busyRetryFailure = failure;
                } else if (!recoveryRequested) {
                    EventPreparationException preparation = EventPreparationException.find(failure);
                    Object failedEntry = preparation != null ? preparation.entry() : null;
                    Object[] failedEvent = failedEntry instanceof ConsumerRecord
                        ? ((ConsumerRecord)failedEntry).data()
                        : (failedEntry instanceof Object[] ? (Object[])failedEntry : null);
                    UUID failedToken = failedEntry instanceof BatchEntry ? ((BatchEntry)failedEntry).storageToken() : resolveStorageToken(failedEvent);
                    if (!DuckDBRecovery.isPending()
                        && !Consumer.isPersistenceHalted()
                        && !Database.isLockOwnershipFailure(failure)
                        && failedEvent != null
                        && failedToken != null
                        && EventPreparationException.shouldLimitRetries(failure, ConfigHandler.databaseType)
                        && eventFailures.merge(failedToken, 1, Integer::sum) >= 3) {
                        try {
                            consumerDataCleared = discardFailedConsumerData(
                                processId,
                                consumerData,
                                users,
                                consumerObject,
                                failedEvent,
                                failure instanceof Exception ? (Exception)failure : e,
                                trackingSession
                            );
                            ErrorReporter.report(new IllegalStateException("Dropped consumer record after 3 failed attempts", failure));
                        } catch (Exception cleanupException) {
                            failure.addSuppressed(cleanupException);
                        }
                    }

                    Database.reportDatabaseFailure(failure);
                }
            }
        } finally {
            exitConsumerWriteScope();
            if (lockUpdatePending) {
                lastLockUpdate = previousLockUpdate;
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }

            if (writeBatch != null) {
                try {
                    writeBatch.close();
                } catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }

            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }

            if (pauseClaimed) {
                Consumer.releaseOperationPause();
            }
        }

        Process.TransactionOutcome cleanupOutcome = Process.TransactionOutcome.RETRY;
        completeEntityInteractions(
            pendingEntityInteractions,
            pendingEntityIdentityConfirmations,
            invalidatedEntityIdentityConfirmations,
            promotedEntityIdentities,
            entitySpawnIdentities,
            cleanupOutcome,
            trackingSession
        );
        completeEntitySpawnLogs(pendingEntitySpawnLogs, cleanupOutcome, trackingSession);
        if (consumerDataCleared) {
            currentConsumerSize = 0;
            resetConsumerBufferState(processId, consumerData);
            if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                DuckDBRecovery.markHealthy();
            }

            if (earliestDeferredReadyAtMillis != Long.MAX_VALUE && !hasNonDeferredWork) {
                return Process.AttemptResult.deferredUntil(earliestDeferredReadyAtMillis);
            }
        } else if (!Consumer.isPersistenceHalted()) {
            deferConsumerRetry();
        }

        return busyRetryFailure != null ? Process.AttemptResult.retry(busyRetryFailure) : Process.AttemptResult.done();
    }

    private static void bindPendingEntitySpawnIdentities(
        List<Object[]> consumerData,
        Map<Integer, Object> consumerObjects,
        Map<UUID, EntitySpawnIdentity> identities,
        Map<Integer, EntitySpawnIdentity> identitiesByRowId
    ) {
        for (Object[] data : consumerData) {
            if (data != null && ((Integer)data[1] == 31 || (Integer)data[1] == 34)) {
                Object object = QueuePayload.primary(consumerObjects.get((Integer)data[0]));
                EntitySpawnData spawnData = getEntitySpawnUpdate(object);
                if (spawnData != null) {
                    UUID uuid = spawnData.getUuid();
                    if (uuid != null) {
                        EntitySpawnIdentity identity = null;
                        if (spawnData.getPreviousUuid() != null) {
                            identity = identities.get(spawnData.getPreviousUuid());
                        }

                        if (identity == null && spawnData.getTrackingRowId() > 0) {
                            identity = identitiesByRowId.get(spawnData.getTrackingRowId());
                        }

                        if (identity != null) {
                            identities.put(uuid, identity);
                        }
                    }
                }
            }
        }
    }

    private static EntitySpawnData getEntitySpawnUpdate(Object object) {
        if (object instanceof EntitySpawnData) {
            return (EntitySpawnData)object;
        } else {
            return object instanceof EntityContainerRollbackUpdate ? ((EntityContainerRollbackUpdate)object).getTransition() : null;
        }
    }

    private static void retryEntityContainerTransaction(String user, EntityContainerTransaction transaction) {
        EntityContainerTransaction retry = transaction.retry();
        if (retry != null) {
            Queue.queueEntityContainerTransaction(user, retry);
        } else {
            ErrorReporter.report(
                new IllegalStateException("Dropped entity container transaction without tracking row: " + transaction.getEntityUuid()),
                ConfigHandler.EDITION_BRANCH.contains("-dev")
            );
        }
    }

    private static void retryEntityInteraction(String user, EntityInteraction interaction, long trackingSession) {
        EntityInteraction retry = interaction.retry();
        if (retry != null) {
            EntitySpawnSession.applyCommit(trackingSession, () -> Queue.queueEntityInteraction(user, retry));
        } else {
            EntitySpawnSession.applyCommit(trackingSession, () -> cancelEntityInteractionPromotion(interaction));
            ErrorReporter.report(
                new IllegalStateException("Dropped entity interaction after repeated persistence failures: " + interaction.getEntityUuid()),
                ConfigHandler.EDITION_BRANCH.contains("-dev")
            );
        }
    }

    private static void cancelEntityInteractionPromotion(EntityInteraction interaction) {
        if (interaction.hasIdentityPromotion()) {
            EntitySpawnTracking.cancelDatabaseIdentityPromotion(interaction.getEntityUuid(), interaction.getCurrentLocation());
        }
    }

    static void invalidateEntityInteractionIdentityConfirmation(
        EntitySpawnData data, Map<UUID, Location> identityConfirmations, Set<UUID> invalidatedIdentities
    ) {
        if (data.getOperation() == Operation.REMOVED && data.getUuid() != null) {
            identityConfirmations.remove(data.getUuid());
            invalidatedIdentities.add(data.getUuid());
        }
    }

    private static void completeEntityInteractions(
        List<Process.PendingEntityInteraction> interactions,
        Map<UUID, Location> identityConfirmations,
        Set<UUID> invalidatedIdentities,
        Set<UUID> promotedIdentities,
        Map<UUID, EntitySpawnIdentity> identities,
        Process.TransactionOutcome outcome
    ) {
        completeEntityInteractions(
            interactions, identityConfirmations, invalidatedIdentities, promotedIdentities, identities, outcome, EntitySpawnSession.current()
        );
    }

    private static void completeEntityInteractions(
        List<Process.PendingEntityInteraction> interactions,
        Map<UUID, Location> identityConfirmations,
        Set<UUID> invalidatedIdentities,
        Set<UUID> promotedIdentities,
        Map<UUID, EntitySpawnIdentity> identities,
        Process.TransactionOutcome outcome,
        long trackingSession
    ) {
        if (outcome == Process.TransactionOutcome.COMMITTED) {
            for (Entry<UUID, Location> entry : identityConfirmations.entrySet()) {
                if (!invalidatedIdentities.contains(entry.getKey())) {
                    try {
                        EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.confirmDatabaseIdentity(entry.getKey(), entry.getValue()));
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }

            Set<UUID> clearedIdentities = new HashSet<>(invalidatedIdentities);

            for (Process.PendingEntityInteraction pending : interactions) {
                if (!pending.retryRequired && !pending.identityActive) {
                    clearedIdentities.add(pending.interaction.getEntityUuid());
                }
            }

            for (UUID uuid : clearedIdentities) {
                try {
                    EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.clearTracking(uuid));
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        } else if (outcome == Process.TransactionOutcome.DISCARDED) {
            Set<UUID> verifiedIdentities = new HashSet<>();

            for (Process.PendingEntityInteraction pending : interactions) {
                if (pending.retryRequired) {
                    EntitySpawnSession.applyCommit(trackingSession, () -> cancelEntityInteractionPromotion(pending.interaction));
                } else {
                    UUID uuid = pending.interaction.getEntityUuid();
                    if (verifiedIdentities.add(uuid)) {
                        try {
                            EntitySpawnSession.applyCommit(
                                trackingSession, () -> EntitySpawnTracking.verifyPendingDatabaseIdentity(uuid, pending.interaction.getCurrentLocation())
                            );
                        } catch (Exception e) {
                            verifiedIdentities.remove(uuid);
                            ErrorReporter.report(e);
                        }
                    }
                }
            }

            for (Process.PendingEntityInteraction pending : interactions) {
                if (!pending.retryRequired && verifiedIdentities.contains(pending.interaction.getEntityUuid())) {
                    EntitySpawnSession.applyCommit(trackingSession, () -> cancelEntityInteractionPromotion(pending.interaction));
                }
            }
        }

        if (outcome == Process.TransactionOutcome.COMMITTED || outcome == Process.TransactionOutcome.RETRY) {
            for (Process.PendingEntityInteraction pending : interactions) {
                if (outcome != Process.TransactionOutcome.COMMITTED || pending.retryRequired) {
                    try {
                        retryEntityInteraction(pending.user, pending.interaction, trackingSession);
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }
        }

        if (outcome != Process.TransactionOutcome.COMMITTED) {
            for (UUID uuid : promotedIdentities) {
                identities.remove(uuid);
            }
        }

        interactions.clear();
        identityConfirmations.clear();
        invalidatedIdentities.clear();
        promotedIdentities.clear();
    }

    private static void retryEntityContainerRollbacks(List<Process.EntityContainerRollbackRetry> updates, Process.TransactionOutcome outcome) {
        if (outcome == Process.TransactionOutcome.COMMITTED || outcome == Process.TransactionOutcome.RETRY) {
            for (Process.EntityContainerRollbackRetry update : updates) {
                if (outcome != Process.TransactionOutcome.COMMITTED || update.retryRequired) {
                    try {
                        Queue.queueEntityContainerRollbackUpdate(update.user, update.location, update.rows, update.rollbackType, update.inventoryRollback);
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }
        }

        updates.clear();
    }

    private static boolean beginConsumerTransaction(ConsumerWriteBatch batch) {
        try {
            batch.begin();
            return true;
        } catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                Consumer.haltPersistence();
            }

            if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && isSqliteBusy(e)) {
                throw new Process.SqliteBusySignal(e, false);
            }

            Database.reportDatabaseFailure(e);
            return false;
        }
    }

    private static boolean needsUserPreflight(Object[] data, Map<Integer, String[]> users) {
        String[] userData = users.get((Integer)data[0]);
        if (userData == null) {
            return false;
        }

        String user = StringUtils.normalizeUsername(userData[0]);
        String uuid = userData[1];
        boolean hasUuid = uuid != null && !uuid.isEmpty();
        return !hasUuid && data.length > 1 && data[1] instanceof Integer && Config.getGlobal().API_ENABLED && resolvesUserAfterPreLog((Integer)data[1])
            ? false
            : user != null
                && (
                    ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse() && hasUuid
                        || ConfigHandler.playerIdCache.get(user.toLowerCase(Locale.ROOT)) == null
                );
    }

    private static boolean resolvesUserAfterPreLog(int action) {
        switch (action) {
            case 0:
            case 1:
            case 2:
            case 3:
            case 4:
            case 5:
            case 6:
            case 12:
            case 13:
            case 15:
            case 16:
            case 20:
            case 24:
            case 26:
            case 30:
            case 32:
            case 35:
                return true;
            case 7:
            case 8:
            case 9:
            case 10:
            case 11:
            case 14:
            case 17:
            case 18:
            case 19:
            case 21:
            case 22:
            case 23:
            case 25:
            case 27:
            case 28:
            case 29:
            case 31:
            case 33:
            case 34:
            default:
                return false;
        }
    }

    static void preflightUser(ConsumerWriteBatch batch, Object[] data, Map<Integer, String[]> users) throws Exception {
        if (needsUserPreflight(data, users)) {
            String[] userData = users.get((Integer)data[0]);
            batch.resolveUserId(StringUtils.normalizeUsername(userData[0]), userData[1]);
        }
    }

    private static void deferConsumerRetry() {
        currentConsumerSize = 0;
    }

    private static int resolveProcessId(ArrayList<Object[]> consumerData) {
        if (consumerData == null) {
            return -1;
        }

        for (int id = 0; id < 2; id++) {
            if (Consumer.consumer.get(id) == consumerData) {
                return id;
            }
        }

        return -1;
    }

    private static void resetConsumerBufferState(int processId, ArrayList<Object[]> consumerData) {
        synchronized (Queue.class) {
            Consumer.pruneReleasedConsumerQueue(processId);
            if (consumerData != null && consumerData.isEmpty()) {
                synchronized (Consumer.consumer_id) {
                    Integer[] state = Consumer.consumer_id.get(processId);
                    if (state == null || state[1] == 0) {
                        Consumer.consumer_id.put(processId, new Integer[]{0, 0});
                    }
                }
            }
        }
    }

    private static int indexOfIdentity(List<Object[]> list, Object[] target) {
        for (int index = 0; index < list.size(); index++) {
            if (list.get(index) == target) {
                return index;
            }
        }

        return -1;
    }

    static void retryConsumerBatch(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int processedThrough) {
        retryConsumerBatch(resolveProcessId(consumerData), consumerData, consumerData, users, consumerObject, processedThrough);
    }

    private static void retryConsumerBatch(
        int processId,
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int processedThrough
    ) {
        discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
        deferConsumerRetry();
    }

    private static void deferUnavailableColumnarDatabase(int processId) {
        if (ConfigHandler.databaseType.isColumnar()) {
            synchronized (Queue.class) {
                ArrayList<Object[]> consumerData = Consumer.consumer.get(processId);
                if (consumerData != null) {
                    currentConsumerSize = consumerData.size();
                }
            }
        }
    }

    static void failConsumerBatch(
        ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int processedThrough, int discardThrough
    ) {
        failConsumerBatch(resolveProcessId(consumerData), consumerData, consumerData, users, consumerObject, processedThrough, discardThrough);
    }

    private static void failConsumerBatch(
        int processId,
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int processedThrough,
        int discardThrough
    ) {
        int remainingDiscard = Math.max(0, discardThrough - processedThrough);
        discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
        discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, remainingDiscard);
        deferConsumerRetry();
    }

    static void completeFailedConsumerBatch(
        ArrayList<Object[]> consumerData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int processedThrough,
        int attemptedThrough,
        boolean retainAttemptedRows
    ) {
        completeFailedConsumerBatch(
            resolveProcessId(consumerData), consumerData, consumerData, users, consumerObject, processedThrough, attemptedThrough, retainAttemptedRows
        );
    }

    private static void completeFailedConsumerBatch(
        int processId,
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int processedThrough,
        int attemptedThrough,
        boolean retainAttemptedRows
    ) {
        if (retainAttemptedRows) {
            retryConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough);
        } else {
            failConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough, attemptedThrough);
        }
    }

    private static boolean discardProcessedConsumerData(
        int processId, ArrayList<Object[]> consumerData, List<Object[]> batchData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int count
    ) {
        synchronized (Queue.class) {
            int processed = Math.min(count, batchData.size());
            if (processed <= 0) {
                if (processId >= 0) {
                    Consumer.pruneReleasedConsumerQueue(processId);
                }

                return consumerData.isEmpty();
            } else {
                if (batchData == consumerData) {
                    releaseConsumerEntries(consumerData, batchData, users, consumerObject, 0, processed, false);
                    consumerData.subList(0, processed).clear();
                } else {
                    List<Object[]> removing = new ArrayList<>(batchData.subList(0, processed));
                    releaseConsumerEntries(consumerData, batchData, users, consumerObject, 0, processed, false);
                    batchData.subList(0, processed).clear();
                    removeBatchEntriesFromConsumerData(consumerData, removing);
                }

                if (processId >= 0) {
                    Consumer.pruneReleasedConsumerQueue(processId);
                }

                return consumerData.isEmpty();
            }
        }
    }

    private static void removeBatchEntriesFromConsumerData(ArrayList<Object[]> consumerData, List<Object[]> removing) {
        int count = removing.size();
        if (count != 0 && !consumerData.isEmpty()) {
            if (consumerData.size() >= count) {
                boolean exactPrefixMatch = true;

                for (int index = 0; index < count; index++) {
                    if (consumerData.get(index) != removing.get(index)) {
                        exactPrefixMatch = false;
                        break;
                    }
                }

                if (exactPrefixMatch) {
                    consumerData.subList(0, count).clear();
                    return;
                }
            }

            for (int index = 0; index < count; index++) {
                Object[] target = removing.get(index);
                int consumerIndex = indexOfIdentity(consumerData, target);
                if (consumerIndex >= 0) {
                    consumerData.remove(consumerIndex);
                }
            }
        }
    }

    private static void releaseProcessedConsumerData(
        int processId,
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int fromIndex,
        int toIndex
    ) {
        synchronized (Queue.class) {
            releaseConsumerEntries(consumerData, batchData, users, consumerObject, fromIndex, toIndex, true);
            if (processId >= 0) {
                Consumer.pruneReleasedConsumerQueue(processId);
            }
        }
    }

    private static void releaseConsumerEntries(
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int fromIndex,
        int toIndex,
        boolean nullConsumerSlots
    ) {
        for (int index = fromIndex; index < toIndex; index++) {
            Object[] data = batchData.get(index);
            if (data != null) {
                UUID token = removeStorageToken(data);
                if (token != null) {
                    eventFailures.remove(token);
                    transactionFailures.remove(token);
                }

                Integer id = (Integer)data[0];
                discardConsumerData(users, consumerObject, id, (Integer)data[1]);
                if (batchData != consumerData) {
                    batchData.set(index, null);
                }

                if (nullConsumerSlots) {
                    if (batchData == consumerData) {
                        consumerData.set(index, null);
                    } else if (index < consumerData.size() && consumerData.get(index) == data) {
                        consumerData.set(index, null);
                    } else {
                        int consumerIndex = indexOfIdentity(consumerData, data);
                        if (consumerIndex >= 0) {
                            consumerData.set(consumerIndex, null);
                        }
                    }
                }
            }
        }
    }

    private static boolean discardFailedConsumerData(
        int processId,
        ArrayList<Object[]> consumerData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        Object[] failedEvent,
        Exception failure,
        long trackingSession
    ) {
        int action = failedEvent.length > 1 && failedEvent[1] instanceof Integer ? (Integer)failedEvent[1] : -1;
        Map<Integer, Object> primaryObjects = new LinkedHashMap<>();
        Map<Integer, String[]> failedUsers = new LinkedHashMap<>();
        int failedIndex;
        Set<Integer> failedIds;
        boolean emptyAfterDiscard;
        synchronized (Queue.class) {
            failedIndex = indexOfIdentity(consumerData, failedEvent);
            if (failedIndex == -1) {
                return consumerData.isEmpty();
            }

            consumerData.remove(failedIndex);
            UUID token = removeStorageToken(failedEvent);
            if (token != null) {
                eventFailures.remove(token);
                transactionFailures.remove(token);
            }

            Consumer.removeConsumerRecordFromQueue(processId, failedEvent);
            if (failedEvent.length > 0 && failedEvent[0] instanceof Integer) {
                failedIds = Collections.singleton((Integer)failedEvent[0]);
            } else {
                failedIds = new HashSet<>(users.keySet());
                failedIds.addAll(consumerObject.keySet());

                for (Object[] data : consumerData) {
                    if (data != null && data.length > 0 && data[0] instanceof Integer) {
                        failedIds.remove((Integer)data[0]);
                    }
                }
            }

            for (int id : failedIds) {
                primaryObjects.put(id, QueuePayload.primary(consumerObject.get(id)));
                failedUsers.put(id, users.get(id));
            }

            emptyAfterDiscard = consumerData.isEmpty();
        }

        for (int id : failedIds) {
            Object object = primaryObjects.get(id);

            try {
                String[] userData = failedUsers.get(id);
                if (object instanceof Location
                    && userData != null
                    && userData.length > 0
                    && userData[0] != null
                    && failedEvent.length > 6
                    && failedEvent[6] instanceof Integer) {
                    if (action == 5) {
                        Material type = failedEvent[2] instanceof Material ? (Material)failedEvent[2] : null;
                        ContainerTransactionProcess.discard(processId, failedIndex, type, (Integer)failedEvent[6], userData[0], (Location)object);
                    } else if (action == 26) {
                        ItemTransactionProcess.discard((Integer)failedEvent[6], userData[0], (Location)object);
                    }
                }

                if (object instanceof EntityInteraction) {
                    EntitySpawnSession.applyCommit(trackingSession, () -> cancelEntityInteractionPromotion((EntityInteraction)object));
                }

                EntitySpawnData spawnData = getEntitySpawnUpdate(object);
                if (spawnData != null) {
                    int trackingRowId = spawnData.getTrackingRowId();
                    if (trackingRowId > 0) {
                        synchronized (Queue.class) {
                            if (!hasRetainedTrackingRow(consumerObject, failedIds, trackingRowId)) {
                                EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                            }
                        }
                    }

                    if (spawnData.getOperation() == null) {
                        EntitySpawnSession.applyCommit(
                            trackingSession, () -> EntitySpawnTracking.reverifyDatabaseRow(spawnData.getUuid(), spawnData.getLocation())
                        );
                    } else if (spawnData.getOperation() == Operation.VERIFY) {
                        EntitySpawnSession.applyCommit(
                            trackingSession,
                            () -> EntitySpawnTracking.abandonDatabaseIdentityVerification(spawnData.getUuid(), spawnData.getVerificationEpoch())
                        );
                    }
                }
            } catch (Exception cleanupException) {
                failure.addSuppressed(cleanupException);
            } finally {
                synchronized (Queue.class) {
                    discardConsumerData(users, consumerObject, id, action);
                    emptyAfterDiscard = consumerData.isEmpty();
                }
            }
        }

        return emptyAfterDiscard;
    }

    static Integer inventoryTransactionGeneration(int processId, Object[] data, int action, String loggingId) {
        if (data != null
            && data.length >= 7
            && data[0] instanceof Integer
            && data[1] instanceof Integer
            && (Integer)data[1] == action
            && data[6] instanceof Integer) {
            int id = (Integer)data[0];
            String[] userData = Consumer.consumerUsers.get(processId).get(id);
            Object object = QueuePayload.primary(Consumer.consumerObjects.get(processId).get(id));
            if (userData != null && userData.length != 0 && userData[0] != null && object instanceof Location) {
                Location location = (Location)object;
                if (action == 5 && location.getWorld() == null) {
                    return null;
                }

                Material type = data[2] instanceof Material ? (Material)data[2] : null;
                String candidate = action == 5
                    ? HopperTransactionUtils.getLoggingId(userData[0], type, location)
                    : ItemTransactionProcess.getLoggingId(userData[0], location);
                return loggingId.equals(candidate) ? (Integer)data[6] : null;
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    private static boolean hasRetainedTrackingRow(Map<Integer, Object> consumerObject, Set<Integer> failedIds, int trackingRowId) {
        for (Entry<Integer, Object> entry : consumerObject.entrySet()) {
            if (!failedIds.contains(entry.getKey())) {
                EntitySpawnData data = getEntitySpawnUpdate(entry.getValue());
                if (data != null && data.getTrackingRowId() == trackingRowId) {
                    return true;
                }
            }
        }

        return false;
    }

    private static void discardConsumerData(Map<Integer, String[]> users, Map<Integer, Object> consumerObject, Integer id, int action) {
        Object object = QueuePayload.primary(consumerObject.get(id));
        if (action == -1) {
            if (object instanceof EntityContainerRollbackUpdate) {
                action = 34;
            } else if (object instanceof EntitySpawnData) {
                action = 31;
            }
        }

        if (isRollbackPublication(action, object)) {
            Consumer.completeRollbackPublications(1);
        }

        users.remove(id);
        consumerObject.remove(id);
    }

    private static void completeFailedSubbatch(
        int processId,
        ArrayList<Object[]> consumerData,
        List<Object[]> batchData,
        Map<Integer, String[]> users,
        Map<Integer, Object> consumerObject,
        int processedThrough,
        int attemptedThrough,
        Process.CommitResult commitResult,
        long trackingSession
    ) {
        if (commitResult.outcome == Process.TransactionOutcome.RETAINED) {
            completeFailedConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough, attemptedThrough, true);
        } else if (commitResult.isolatedPoisonEntry != null) {
            discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, processedThrough);
            Exception failure = commitResult.failure instanceof Exception
                ? (Exception)commitResult.failure
                : new IllegalStateException("Consumer transaction failed", commitResult.failure);
            discardFailedConsumerData(processId, consumerData, users, consumerObject, commitResult.isolatedPoisonEntry, failure, trackingSession);
            retrySubbatchLimits.remove(processId);
            deferConsumerRetry();
        } else {
            completeFailedConsumerBatch(processId, consumerData, batchData, users, consumerObject, processedThrough, attemptedThrough, false);
        }
    }

    private static boolean shouldRetrySqliteBusy(ConsumerWriteBatch writeBatch, Throwable failure) {
        return ConfigHandler.databaseType != null
            && ConfigHandler.databaseType.isSQLite()
            && isSqliteBusy(failure)
            && !writeBatch.wasCommitAttempted()
            && !Consumer.isPersistenceHalted()
            && !Consumer.isShutdownDrainStopped()
            && !Thread.currentThread().isInterrupted();
    }

    private static int countNonNullEntries(List<Object[]> data, int fromIndex, int toIndex) {
        int count = 0;

        for (int index = fromIndex; index < toIndex; index++) {
            if (data.get(index) != null) {
                count++;
            }
        }

        return count;
    }

    private static Object[] firstNonNullEntry(List<Object[]> data, int fromIndex, int toIndex) {
        for (int index = fromIndex; index < toIndex; index++) {
            Object[] event = data.get(index);
            if (event != null) {
                return event;
            }
        }

        return null;
    }

    private static void logEntityInteraction(
        ConsumerWriteBatch batch, EntityInteraction interaction, LogContext context, EntitySpawnIdentity[] identity, boolean[] active
    ) throws Exception {
        batch.executeAtomically(
            "entity_interaction_log",
            () -> {
                if (identity[0] == null) {
                    identity[0] = EntitySpawnStatement.insertIdentity(
                        batch, interaction.getTime(), interaction.getEntityUuid(), interaction.getOrigin(), interaction.getCurrentLocation()
                    );
                }

                active[0] = EntityInteractionLogger.log(batch, identity[0], interaction, context);
            }
        );
    }

    private static boolean clearConsumerData(
        int processId, ArrayList<Object[]> consumerData, List<Object[]> batchData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int count
    ) {
        synchronized (Queue.class) {
            boolean empty = discardProcessedConsumerData(processId, consumerData, batchData, users, consumerObject, count);
            if (empty) {
                users.clear();
                consumerObject.clear();
            }

            return empty;
        }
    }

    private static void completeEntityContainerTransactions(List<Process.PendingEntityContainerTransaction> transactions, Process.TransactionOutcome outcome) {
        if (outcome == Process.TransactionOutcome.COMMITTED || outcome == Process.TransactionOutcome.RETRY) {
            for (Process.PendingEntityContainerTransaction pending : transactions) {
                if (outcome != Process.TransactionOutcome.COMMITTED || pending.retryRequired) {
                    try {
                        retryEntityContainerTransaction(pending.user, pending.transaction);
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }
        }

        transactions.clear();
    }

    private static void completeEntitySpawnLogs(List<Process.PendingEntitySpawnLog> pendingEntitySpawnLogs, Process.TransactionOutcome outcome) {
        completeEntitySpawnLogs(pendingEntitySpawnLogs, outcome, EntitySpawnSession.current());
    }

    private static void completeEntitySpawnLogs(
        List<Process.PendingEntitySpawnLog> pendingEntitySpawnLogs, Process.TransactionOutcome outcome, long trackingSession
    ) {
        for (Process.PendingEntitySpawnLog pending : pendingEntitySpawnLogs) {
            EntitySpawnData spawnData = pending.data;
            if (outcome == Process.TransactionOutcome.COMMITTED) {
                if (pending.retryRequired) {
                    retryEntitySpawnLog(pending, trackingSession);
                } else {
                    try {
                        if (pending.confirmIdentity) {
                            EntitySpawnSession.applyCommit(
                                trackingSession, () -> EntitySpawnTracking.confirmDatabaseIdentity(spawnData.getUuid(), spawnData.getLocation())
                            );
                        } else {
                            EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.clearTracking(spawnData.getUuid()));
                        }
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            } else if (outcome != Process.TransactionOutcome.RETAINED) {
                try {
                    EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.reverifyDatabaseRow(spawnData.getUuid(), spawnData.getLocation()));
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }

        pendingEntitySpawnLogs.clear();
    }

    private static void retryEntitySpawnLog(Process.PendingEntitySpawnLog pending, long trackingSession) {
        EntitySpawnData spawnData = pending.data;

        try {
            EntitySpawnData retry = spawnData.retryLog();
            if (retry != null) {
                EntitySpawnSession.applyCommit(trackingSession, () -> Queue.queueEntitySpawnLog(pending.user, retry));
            } else {
                EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.clearTracking(spawnData.getUuid()));
                ErrorReporter.report(
                    new IllegalStateException("Dropped entity spawn log after repeated persistence failures: " + spawnData.getUuid()),
                    ConfigHandler.EDITION_BRANCH.contains("-dev")
                );
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static boolean isDuckDBEntityBatchAction(int action) {
        return action == 32 || action == 35 || action == 33 || action == 30 || action == 31;
    }

    private static boolean requiresIsolatedDuckDBTransaction(int action, Object object, Map<UUID, EntitySpawnIdentity> identities) {
        if (!ConfigHandler.databaseType.isDuckDB()) {
            return false;
        }

        if (action == 34) {
            return true;
        }

        if (action == 31 && object instanceof EntitySpawnData) {
            EntitySpawnData update = (EntitySpawnData)object;
            if (!isRollbackPublication(action, update) && update.getOperation() != Operation.REVIVED) {
                EntitySpawnIdentity identity = identities.get(update.getUuid());
                return update.getOperation() == Operation.REMOVED && identity != null && !identity.getUuid().equals(update.getUuid());
            } else {
                return true;
            }
        } else {
            return false;
        }
    }

    private static Process.TransactionOutcome failedCommitOutcome(ConsumerWriteBatch batch, Throwable failure) {
        if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && isSqliteBusy(failure)) {
            return Process.TransactionOutcome.RETAINED;
        } else {
            return batch.wasCommitAttempted() && !batch.wasCommitDefinitelyRejected()
                ? Process.TransactionOutcome.DISCARDED
                : Process.TransactionOutcome.RETAINED;
        }
    }

    private static void completeTransactionState(
        ConsumerEntitySpawnUpdates entitySpawnUpdates,
        List<Process.PendingEntityContainerTransaction> pendingEntityContainerTransactions,
        List<Process.EntityContainerRollbackRetry> pendingEntityContainerRollbacks,
        List<Process.PendingEntityInteraction> pendingEntityInteractions,
        Map<UUID, Location> pendingEntityIdentityConfirmations,
        Set<UUID> invalidatedEntityIdentityConfirmations,
        Set<UUID> promotedEntityIdentities,
        Map<UUID, EntitySpawnIdentity> entitySpawnIdentities,
        List<Process.PendingEntitySpawnLog> pendingEntitySpawnLogs,
        Process.TransactionOutcome outcome,
        long trackingSession
    ) {
        try {
            if (entitySpawnUpdates != null) {
                if (outcome == Process.TransactionOutcome.RETAINED) {
                    entitySpawnUpdates.afterRetain();
                } else if (outcome == Process.TransactionOutcome.DISCARDED) {
                    entitySpawnUpdates.afterDiscard();
                } else {
                    entitySpawnUpdates.afterCommit(outcome == Process.TransactionOutcome.COMMITTED);
                }
            }
        } finally {
            try {
                completeEntityContainerTransactions(pendingEntityContainerTransactions, outcome);
            } finally {
                try {
                    retryEntityContainerRollbacks(pendingEntityContainerRollbacks, outcome);
                } finally {
                    try {
                        completeEntityInteractions(
                            pendingEntityInteractions,
                            pendingEntityIdentityConfirmations,
                            invalidatedEntityIdentityConfirmations,
                            promotedEntityIdentities,
                            entitySpawnIdentities,
                            outcome,
                            trackingSession
                        );
                    } finally {
                        completeEntitySpawnLogs(pendingEntitySpawnLogs, outcome, trackingSession);
                    }
                }
            }
        }
    }

    private static Process.TransactionOutcome commit(ConsumerWriteBatch batch) {
        return commitChecked(batch).outcome;
    }

    private static Process.CommitResult commitChecked(ConsumerWriteBatch batch) {
        try {
            boolean committed = batch.commit();
            if (committed) {
                return Process.CommitResult.committed();
            }

            Throwable failure = batch.getCommitFailure();
            if (Database.isLockOwnershipFailure(failure)) {
                Consumer.haltPersistence();
            }

            return new Process.CommitResult(failedCommitOutcome(batch, failure), failure, null);
        } catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                Consumer.haltPersistence();
            }

            boolean sqliteBusy = ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && isSqliteBusy(e);
            if (!sqliteBusy || batch.wasCommitAttempted()) {
                Database.reportDatabaseFailure(e);
            }

            batch.rollback();
            return new Process.CommitResult(failedCommitOutcome(batch, e), e, null);
        }
    }

    private static Process.CommitResult commitSubbatch(int processId, ConsumerWriteBatch batch, List<Object[]> data, int fromIndex, int toIndex) {
        Process.CommitResult result = commitChecked(batch);
        return applySubbatchBisection(processId, data, fromIndex, toIndex, result);
    }

    private static Process.CommitResult failDeferredFlushSubbatch(
        int processId, ConsumerWriteBatch batch, List<Object[]> data, int fromIndex, int toIndex, Throwable failure
    ) {
        if (Database.isLockOwnershipFailure(failure)) {
            Consumer.haltPersistence();
        }

        boolean recoveryRequested = DuckDBRecovery.request(failure);
        if (Consumer.transacting) {
            batch.rollback();
        }

        boolean sqliteBusy = !recoveryRequested && ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && isSqliteBusy(failure);
        if (!sqliteBusy) {
            Database.reportDatabaseFailure(failure);
        }

        Process.CommitResult result = new Process.CommitResult(Process.TransactionOutcome.RETAINED, failure, null);
        return applySubbatchBisection(processId, data, fromIndex, toIndex, result);
    }

    private static Process.CommitResult applySubbatchBisection(int processId, List<Object[]> data, int fromIndex, int toIndex, Process.CommitResult result) {
        if (result.outcome == Process.TransactionOutcome.RETAINED
            && (ConfigHandler.databaseType == null || !ConfigHandler.databaseType.isClickHouse())
            && !DuckDBRecovery.isPending()
            && !Consumer.isPersistenceHalted()
            && !Database.isLockOwnershipFailure(result.failure)
            && EventPreparationException.shouldLimitRetries(result.failure, ConfigHandler.databaseType)) {
            int subbatchCount = countNonNullEntries(data, fromIndex, toIndex);
            if (subbatchCount > 1) {
                retrySubbatchLimits.put(processId, Math.max(1, subbatchCount / 2));
                return result;
            }

            Object[] isolatedEvent = firstNonNullEntry(data, fromIndex, toIndex);
            UUID isolatedToken = resolveStorageToken(isolatedEvent);
            if (isolatedEvent != null && isolatedToken != null && transactionFailures.merge(isolatedToken, 1, Integer::sum) >= 3) {
                ErrorReporter.report(new IllegalStateException("Dropped consumer record after 3 failed transaction attempts", result.failure));
                return new Process.CommitResult(Process.TransactionOutcome.DISCARDED, result.failure, isolatedEvent);
            }
        }

        return result;
    }

    private static final class AttemptResult {
        private final boolean retrySqliteBusy;
        private final Throwable busyFailure;
        private final long deferredReadyAtMillis;

        private AttemptResult(boolean retrySqliteBusy, Throwable busyFailure, long deferredReadyAtMillis) {
            this.retrySqliteBusy = retrySqliteBusy;
            this.busyFailure = busyFailure;
            this.deferredReadyAtMillis = deferredReadyAtMillis;
        }

        private static Process.AttemptResult done() {
            return new Process.AttemptResult(false, null, -1L);
        }

        private static Process.AttemptResult deferredUntil(long readyAtMillis) {
            return new Process.AttemptResult(false, null, readyAtMillis);
        }

        private static Process.AttemptResult retry(Throwable busyFailure) {
            return new Process.AttemptResult(true, busyFailure, -1L);
        }
    }

    private static final class CommitResult {
        private final Process.TransactionOutcome outcome;
        private final Throwable failure;
        private final Object[] isolatedPoisonEntry;

        private CommitResult(Process.TransactionOutcome outcome, Throwable failure, Object[] isolatedPoisonEntry) {
            this.outcome = outcome;
            this.failure = failure;
            this.isolatedPoisonEntry = isolatedPoisonEntry;
        }

        private static Process.CommitResult committed() {
            return new Process.CommitResult(Process.TransactionOutcome.COMMITTED, null, null);
        }
    }

    private static final class EntityContainerRollbackRetry {
        private final String user;
        private final Location location;
        private final List<Object[]> rows;
        private final int rollbackType;
        private final boolean inventoryRollback;
        private final boolean retryRequired;

        private EntityContainerRollbackRetry(
            String user, Location location, List<Object[]> rows, int rollbackType, boolean inventoryRollback, boolean retryRequired
        ) {
            this.user = user;
            this.location = location == null ? null : location.clone();
            this.rows = new ArrayList<>(rows.size());

            for (Object[] row : rows) {
                if (row != null && row.length > 9 && row[0] instanceof Long && row[9] instanceof Integer) {
                    Object[] copy = new Object[10];
                    copy[0] = row[0];
                    copy[9] = row[9];
                    this.rows.add(copy);
                }
            }

            this.rollbackType = rollbackType;
            this.inventoryRollback = inventoryRollback;
            this.retryRequired = retryRequired;
        }
    }

    private static final class PendingEntityContainerTransaction {
        private final String user;
        private final EntityContainerTransaction transaction;
        private final boolean retryRequired;

        private PendingEntityContainerTransaction(String user, EntityContainerTransaction transaction, boolean retryRequired) {
            this.user = user;
            this.transaction = transaction;
            this.retryRequired = retryRequired;
        }
    }

    private static final class PendingEntityInteraction {
        private final String user;
        private final EntityInteraction interaction;
        private final boolean identityActive;
        private final boolean retryRequired;

        private PendingEntityInteraction(String user, EntityInteraction interaction, boolean identityActive, boolean retryRequired) {
            this.user = user;
            this.interaction = interaction;
            this.identityActive = identityActive;
            this.retryRequired = retryRequired;
        }
    }

    private static final class PendingEntitySpawnLog {
        private final String user;
        private final EntitySpawnData data;
        private final boolean confirmIdentity;
        private final boolean retryRequired;

        private PendingEntitySpawnLog(String user, EntitySpawnData data, boolean confirmIdentity, boolean retryRequired) {
            this.user = user;
            this.data = data;
            this.confirmIdentity = confirmIdentity;
            this.retryRequired = retryRequired;
        }
    }

    private static final class SqliteBusySignal extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean handled;

        private SqliteBusySignal(Throwable cause, boolean handled) {
            super(null, cause, false, false);
            this.handled = handled;
        }
    }

    private enum TransactionOutcome {
        COMMITTED,
        RETRY,
        RETAINED,
        DISCARDED;
    }
}
