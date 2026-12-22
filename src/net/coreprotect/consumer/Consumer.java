package net.coreprotect.consumer;

import java.lang.Thread.UncaughtExceptionHandler;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.CoreProtectRuntime.ClaimOutcome;
import net.coreprotect.services.CoreProtectRuntime.OperationClaim;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Bukkit;

public class Consumer extends Process implements Runnable, UncaughtExceptionHandler {
    private static Thread consumerThread = null;
    private static final Object pauseMonitor = new Object();
    private static boolean operationPaused = false;
    private static boolean maintenancePaused = false;
    private static final ReentrantReadWriteLock databaseLifecycle = new ReentrantReadWriteLock(true);
    private static final Object rollbackPurgeGate = new Object();
    private static final Map<String, Object> activeRollbackTokens = new HashMap<>();
    private static final ThreadLocal<Consumer.RollbackClaim> LAST_CLAIMED_ROLLBACK = new ThreadLocal<>();
    private static final Object consumerDelayMonitor = new Object();
    private static long pendingRollbackPublications = 0L;
    private static volatile boolean backgroundPurgeRunning = false;
    private static volatile boolean backgroundPurgePausesPersistence = false;
    private static volatile boolean databaseReloadPaused = false;
    private static volatile boolean databaseReloadRunning = false;
    private static volatile boolean databaseReloadBlockedForShutdown = false;
    private static CompletableFuture<Void> databaseReloadShutdownSignal = new CompletableFuture<>();
    public static volatile int currentConsumer = 0;
    public static volatile boolean isPaused = false;
    public static volatile boolean transacting = false;
    public static volatile boolean interrupt = false;
    protected static volatile boolean pausedSuccess = false;
    private static volatile boolean persistenceHalted = false;
    private static final int ROLLBACK_UPDATE_BATCH_SIZE = 1000;
    private static final Object rollbackQueueAdmissionLock = new Object();
    private static final ConcurrentHashMap<Integer, InMemoryBatchQueue<ConsumerRecord>> consumerQueues = new ConcurrentHashMap<>(4, 0.75F, 2);
    private static final ConcurrentHashMap<Consumer.IdentityKey, ConsumerRecord> consumerRecordTokens = new ConcurrentHashMap<>();
    private static final Set<RollbackUpdateEntry> registeredTypedRollbackEntries = Collections.newSetFromMap(new IdentityHashMap<>());
    private static volatile boolean consumerStopped = false;
    private static volatile InMemoryRollbackUpdateQueue rollbackUpdateQueue = new InMemoryRollbackUpdateQueue();
    private static volatile ConsumerBatch<RollbackUpdateEntry> rollbackUpdateBatch = createRollbackUpdateBatch(rollbackUpdateQueue);
    public static ConcurrentHashMap<Integer, ArrayList<Object[]>> consumer = new ConcurrentHashMap<>(4, 0.75F, 2);
    public static Map<Integer, Integer[]> consumer_id = Collections.synchronizedMap(new HashMap<>());
    public static ConcurrentHashMap<Integer, Map<Integer, String[]>> consumerUsers = new ConcurrentHashMap<>(4, 0.75F, 2);
    public static ConcurrentHashMap<Integer, Map<Integer, Object>> consumerObjects = new ConcurrentHashMap<>(4, 0.75F, 2);

    private static void errorDelay() {
        try {
            Thread.sleep(30000L);
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    protected static long reserveConsumer() {
        return reserveConsumers(1);
    }

    protected static long reserveConsumers(int count) {
        synchronized (consumer_id) {
            int consumer = currentConsumer;
            Integer[] state = consumer_id.get(consumer);
            int id = state[0];
            consumer_id.put(consumer, new Integer[]{id + count, state[1] + count});
            return (long)consumer << 32 | id & 4294967295L;
        }
    }

    protected static void completeReservation(long reservation, int count) {
        int consumer = (int)(reservation >>> 32);
        synchronized (consumer_id) {
            Integer[] state = consumer_id.get(consumer);
            if (count > 0 && state != null && state[1] >= count) {
                consumer_id.put(consumer, new Integer[]{state[0], state[1] - count});
            } else {
                throw new IllegalStateException("Invalid consumer reservation completion");
            }
        }
    }

    public static int getConsumerSize(int id) {
        if (id != 0 && id != 1) {
            return 0;
        }

        synchronized (Queue.class) {
            ArrayList<Object[]> records = consumer.get(id);
            return records == null ? 0 : records.size();
        }
    }

    public static InMemoryBatchQueue<ConsumerRecord> consumerQueue(int id) {
        return id != 0 && id != 1 ? null : consumerQueues.get(id);
    }

    public static ConsumerRecord registerConsumerRecord(int processId, int id, Object[] data, String[] user, Object object, boolean first) {
        Objects.requireNonNull(data, "data");
        synchronized (Queue.class) {
            ConsumerRecord record = new ConsumerRecord(id, data, user, object);
            consumerRecordTokens.put(new Consumer.IdentityKey(data), record);
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<>());
            if (first) {
                queue.prepend(Collections.singletonList(record));
            } else {
                queue.enqueue(record);
            }

            return record;
        }
    }

    public static void registerConsumerRecordsFirst(int processId, List<ConsumerRecord> records) {
        if (records != null && !records.isEmpty()) {
            synchronized (Queue.class) {
                for (ConsumerRecord record : records) {
                    if (record != null && record.data() != null) {
                        consumerRecordTokens.put(new Consumer.IdentityKey(record.data()), record);
                    }
                }

                consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<>()).prepend(records);
            }
        }
    }

    public static void registerConsumerRecords(int processId, List<ConsumerRecord> records) {
        if (records != null && !records.isEmpty()) {
            synchronized (Queue.class) {
                InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<>());

                for (ConsumerRecord record : records) {
                    if (record != null) {
                        if (record.data() != null) {
                            consumerRecordTokens.put(new Consumer.IdentityKey(record.data()), record);
                        }

                        queue.enqueue(record);
                    }
                }
            }
        }
    }

    public static void unregisterConsumerRecord(int processId, Object[] data) {
        if (data != null) {
            synchronized (Queue.class) {
                consumerRecordTokens.remove(new Consumer.IdentityKey(data));
                removeConsumerRecordFromQueue(processId, data);
            }
        }
    }

    public static ConsumerRecord getConsumerRecord(Object[] data) {
        return data == null ? null : consumerRecordTokens.get(new Consumer.IdentityKey(data));
    }

    public static UUID getStorageToken(Object[] data) {
        ConsumerRecord record = getConsumerRecord(data);
        return record != null ? record.storageToken() : null;
    }

    public static UUID releaseStorageToken(Object[] data) {
        if (data == null) {
            return null;
        }

        ConsumerRecord removed = consumerRecordTokens.remove(new Consumer.IdentityKey(data));
        return removed != null ? removed.storageToken() : null;
    }

    public static void pruneReleasedConsumerQueue(int processId) {
        synchronized (Queue.class) {
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.get(processId);
            if (queue != null && queue.size() > 0) {
                ArrayList<Object[]> legacyData = consumer.get(processId);
                if (legacyData != null && legacyData.isEmpty()) {
                    List<ConsumerRecord> drained = new ArrayList<>();
                    queue.drainUpTo(drained, Integer.MAX_VALUE);

                    for (ConsumerRecord record : drained) {
                        if (record.data() != null) {
                            consumerRecordTokens.remove(new Consumer.IdentityKey(record.data()), record);
                        }
                    }
                } else {
                    List<ConsumerRecord> retained = new ArrayList<>();
                    List<ConsumerRecord> drained = new ArrayList<>();
                    queue.drainUpTo(drained, Integer.MAX_VALUE);

                    for (ConsumerRecord record : drained) {
                        if (record.data() != null && consumerRecordTokens.containsKey(new Consumer.IdentityKey(record.data()))) {
                            retained.add(record);
                        }
                    }

                    if (!retained.isEmpty()) {
                        queue.prepend(retained);
                    }
                }
            }
        }
    }

    public static void removeConsumerRecordFromQueue(int processId, Object[] data) {
        if (data != null) {
            synchronized (Queue.class) {
                consumerRecordTokens.remove(new Consumer.IdentityKey(data));
                InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.get(processId);
                if (queue != null && queue.size() > 0) {
                    List<ConsumerRecord> drained = new ArrayList<>();
                    queue.drainUpTo(drained, Integer.MAX_VALUE);
                    List<ConsumerRecord> retained = new ArrayList<>(drained.size());

                    for (ConsumerRecord record : drained) {
                        if (record.data() != data && (record.data() == null || consumerRecordTokens.containsKey(new Consumer.IdentityKey(record.data())))) {
                            retained.add(record);
                        }
                    }

                    if (!retained.isEmpty()) {
                        queue.prepend(retained);
                    }
                }
            }
        }
    }

    public static int getPendingRollbackUpdateCount() {
        return rollbackUpdateQueue.size();
    }

    static InMemoryRollbackUpdateQueue rollbackUpdateQueue() {
        return rollbackUpdateQueue;
    }

    public static CompletableFuture<Void> queueRollbackUpdate(int table, List<Long> rowIds, int rolledBack) {
        return queueRollbackUpdate(table, rolledBack, rowIds, rolledBack);
    }

    public static CompletableFuture<Void> queueRollbackUpdate(int table, int action, List<Long> rowIds, int rolledBack) {
        return rowIds != null && !rowIds.isEmpty()
            ? queueRollbackUpdate(new RollbackUpdateEntry(table, action, rowIds, rolledBack))
            : CompletableFuture.completedFuture(null);
    }

    public static CompletableFuture<Void> queueRollbackUpdate(RollbackUpdateEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (entry.rowIds().isEmpty()) {
            entry.complete();
            return entry.completionFuture();
        }

        boolean rejectedUnavailable = false;
        synchronized (rollbackQueueAdmissionLock) {
            if (isPersistenceHalted() || isShutdownDrainStopped() || consumerStopped) {
                entry.markTerminal();
                rejectedUnavailable = true;
            } else if (!entry.isTerminal() && !rollbackUpdateQueue.isOutstanding(entry) && registeredTypedRollbackEntries.add(entry)) {
                registerRollbackPublications(1);

                try {
                    if (!rollbackUpdateQueue.enqueueIfAbsent(entry)) {
                        releaseTypedRollbackEntryLocked(entry);
                    }
                } catch (RuntimeException | Error failure) {
                    releaseTypedRollbackEntryLocked(entry);
                    throw failure;
                }
            }
        }

        if (rejectedUnavailable) {
            entry.completeExceptionally(
                new RollbackUpdateQueue.PersistencePendingException(new IllegalStateException("CoreProtect persistence is unavailable"))
            );
        }

        return entry.completionFuture();
    }

    public static void failPendingPublications(Throwable reason) {
        List<RollbackUpdateEntry> toFail;
        synchronized (rollbackQueueAdmissionLock) {
            toFail = drainPendingPublicationsLocked();
        }

        if (!toFail.isEmpty()) {
            Throwable failure = InMemoryRollbackUpdateQueue.failureOrDefault(reason);

            for (RollbackUpdateEntry entry : toFail) {
                entry.completeExceptionally(failure);
            }
        }
    }

    private static List<RollbackUpdateEntry> drainPendingPublicationsLocked() {
        InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
        List<RollbackUpdateEntry> toFail = queue != null ? queue.drainPendingForFailure() : Collections.emptyList();
        int released = registeredTypedRollbackEntries.size();
        registeredTypedRollbackEntries.clear();
        if (released > 0) {
            completeRollbackPublications(released);
        }

        return toFail;
    }

    private static void releaseTypedRollbackEntry(RollbackUpdateEntry entry) {
        if (entry != null) {
            synchronized (rollbackQueueAdmissionLock) {
                releaseTypedRollbackEntryLocked(entry);
            }
        }
    }

    private static void releaseTypedRollbackEntries(List<RollbackUpdateEntry> entries) {
        if (entries != null && !entries.isEmpty()) {
            synchronized (rollbackQueueAdmissionLock) {
                int released = 0;

                for (RollbackUpdateEntry entry : entries) {
                    if (entry != null && registeredTypedRollbackEntries.remove(entry)) {
                        released++;
                    }
                }

                if (released > 0) {
                    completeRollbackPublications(released);
                }
            }
        }
    }

    private static void releaseTypedRollbackEntryLocked(RollbackUpdateEntry entry) {
        if (registeredTypedRollbackEntries.remove(entry)) {
            completeRollbackPublications(1);
        }
    }

    public static boolean hasPendingConsumerData() {
        synchronized (Queue.class) {
            synchronized (consumer_id) {
                for (int id = 0; id < 2; id++) {
                    Integer[] state = consumer_id.get(id);
                    ArrayList<Object[]> data = consumer.get(id);
                    if (state != null && state[1] > 0 || data != null && !data.isEmpty()) {
                        return true;
                    }
                }
            }

            InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
            return queue != null && (queue.size() > 0 || queue.hasOutstandingUpdates());
        }
    }

    public static void initialize() {
        synchronized (rollbackPurgeGate) {
            persistenceHalted = false;
            pendingRollbackPublications = 0L;
            activeRollbackTokens.clear();
            LAST_CLAIMED_ROLLBACK.remove();
            databaseReloadBlockedForShutdown = false;
            databaseReloadShutdownSignal.complete(null);
            databaseReloadShutdownSignal = new CompletableFuture<>();
            rollbackPurgeGate.notifyAll();
        }

        synchronized (pauseMonitor) {
            operationPaused = false;
            maintenancePaused = false;
            isPaused = false;
            pauseMonitor.notifyAll();
        }

        databaseReloadPaused = false;
        databaseReloadRunning = false;
        backgroundPurgeRunning = false;
        backgroundPurgePausesPersistence = false;
        CoreProtectRuntime.active().clearLegacyShutdownForInitialize();
        resetPreparationFailures();
        resetSqliteCheckpointTimer();
        DuckDBRecovery.reset();
        synchronized (Queue.class) {
            consumer.put(0, new ArrayList<>());
            consumer.put(1, new ArrayList<>());
            synchronized (consumer_id) {
                consumer_id.put(0, new Integer[]{0, 0});
                consumer_id.put(1, new Integer[]{0, 0});
            }

            consumerUsers.put(0, Collections.synchronizedMap(new HashMap<>()));
            consumerUsers.put(1, Collections.synchronizedMap(new HashMap<>()));
            consumerObjects.put(0, Collections.synchronizedMap(new HashMap<>()));
            consumerObjects.put(1, Collections.synchronizedMap(new HashMap<>()));
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = false;
                consumerQueues.put(0, new InMemoryBatchQueue<>());
                consumerQueues.put(1, new InMemoryBatchQueue<>());
                consumerRecordTokens.clear();
                registeredTypedRollbackEntries.clear();
                rollbackUpdateQueue = new InMemoryRollbackUpdateQueue();
                rollbackUpdateBatch = createRollbackUpdateBatch(rollbackUpdateQueue);
            }
        }
    }

    public static boolean isConsumerThread() {
        return Thread.currentThread() == consumerThread;
    }

    public static boolean isRunning() {
        return consumerThread != null && consumerThread.isAlive();
    }

    public static boolean isPersistenceHalted() {
        return persistenceHalted || CoreProtectRuntime.active().isPersistenceHalted();
    }

    public static boolean isLegacyPersistenceHalted() {
        return persistenceHalted;
    }

    public static boolean isLegacyDatabaseReloadPaused() {
        return databaseReloadPaused;
    }

    public static boolean isLegacyDatabaseReloadRunning() {
        return databaseReloadRunning;
    }

    public static boolean isLegacyBackgroundPurgeRunning() {
        return backgroundPurgeRunning;
    }

    public static void notifyConfigReloaded() {
        resetSqliteCheckpointTimer();
        synchronized (consumerDelayMonitor) {
            consumerDelayMonitor.notifyAll();
        }
    }

    public static boolean claimLookupPause() throws InterruptedException {
        synchronized (pauseMonitor) {
            while (isPaused && !persistenceHalted) {
                pauseMonitor.wait(1L);
            }

            if (persistenceHalted) {
                return false;
            }

            operationPaused = true;
            isPaused = true;
            return true;
        }
    }

    public static boolean tryClaimConsumerPause() {
        synchronized (pauseMonitor) {
            if (!isPaused && !persistenceHalted) {
                operationPaused = true;
                isPaused = true;
                return true;
            } else {
                return false;
            }
        }
    }

    public static void releaseOperationPause() {
        synchronized (pauseMonitor) {
            operationPaused = false;
            isPaused = maintenancePaused;
            pauseMonitor.notifyAll();
        }
    }

    public static void setMaintenancePaused(boolean paused) {
        synchronized (pauseMonitor) {
            maintenancePaused = paused;
            isPaused = operationPaused || maintenancePaused;
            pauseMonitor.notifyAll();
        }
    }

    public static boolean isPauseAcknowledged() {
        return pausedSuccess;
    }

    public static void lockDatabaseAccess() {
        databaseLifecycle.readLock().lock();
    }

    public static boolean tryLockDatabaseAccess() {
        if (isDatabaseReloadBlocked() || !databaseLifecycle.readLock().tryLock()) {
            return false;
        } else if (isDatabaseReloadBlocked()) {
            unlockDatabaseAccess();
            return false;
        } else {
            return true;
        }
    }

    public static void unlockDatabaseAccess() {
        databaseLifecycle.readLock().unlock();
    }

    public static void lockDatabaseMaintenance() {
        databaseLifecycle.writeLock().lock();
    }

    public static void lockDatabaseMaintenanceInterruptibly() throws InterruptedException {
        databaseLifecycle.writeLock().lockInterruptibly();
    }

    public static void unlockDatabaseMaintenance() {
        databaseLifecycle.writeLock().unlock();
    }

    public static boolean isDatabaseReloadBlocked() {
        return (databaseReloadPaused || CoreProtectRuntime.active().isLegacyReloadBlocked()) && !databaseLifecycle.isWriteLockedByCurrentThread();
    }

    public static boolean isWriteLockedByCurrentThread() {
        return databaseLifecycle.isWriteLockedByCurrentThread();
    }

    public static boolean isDatabaseReloadPaused() {
        return databaseReloadPaused;
    }

    public static boolean isDatabaseReloadRunning() {
        return databaseReloadRunning || CoreProtectRuntime.active().isDatabaseReloadRunning();
    }

    public static boolean trySetManualPause(boolean paused) {
        synchronized (rollbackPurgeGate) {
            if (!databaseReloadPaused
                && !persistenceHalted
                && !ConfigHandler.converterRunning
                && !ConfigHandler.migrationRunning
                && !ConfigHandler.purgeRunning) {
                if (!CoreProtectRuntime.active().trySetManualPause(paused)) {
                    return false;
                }

                ConfigHandler.pauseConsumer = paused;
                return true;
            } else {
                return false;
            }
        }
    }

    public static boolean isBackgroundPurgeRunning() {
        return backgroundPurgeRunning;
    }

    public static void requireDatabaseReload() {
        synchronized (rollbackPurgeGate) {
            databaseReloadPaused = true;
            CoreProtectRuntime.active().requireDatabaseReopen();
        }
    }

    public static void clearDatabaseReloadPause() {
        boolean notifyConsumer = false;
        synchronized (rollbackPurgeGate) {
            if (!isPersistenceHalted() && !CoreProtectRuntime.active().isDatabaseReopenRequired()) {
                databaseReloadPaused = false;
                if (!ConfigHandler.converterRunning) {
                    setMaintenancePaused(false);
                }

                notifyConsumer = true;
            }
        }

        if (notifyConsumer) {
            synchronized (consumerDelayMonitor) {
                consumerDelayMonitor.notifyAll();
            }
        }
    }

    public static Consumer.OperationStartResult beginDatabaseReload() {
        return beginDatabaseReload(false);
    }

    public static Consumer.OperationStartResult beginDatabaseRecovery() {
        return beginDatabaseReload(true);
    }

    private static Consumer.OperationStartResult beginDatabaseReload(boolean allowActiveRollbacks) {
        synchronized (rollbackPurgeGate) {
            if (databaseReloadBlockedForShutdown) {
                return Consumer.OperationStartResult.INTERRUPTED;
            }

            if (persistenceHalted) {
                return Consumer.OperationStartResult.PERSISTENCE_HALTED;
            }

            if (databaseReloadRunning) {
                return Consumer.OperationStartResult.RELOAD_RUNNING;
            }

            if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                return Consumer.OperationStartResult.PURGE_RUNNING;
            }

            if (!allowActiveRollbacks && ConfigHandler.activeRollbacks.isEmpty() && pendingRollbackPublications > 0L && isRunning()) {
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);

                while (true) {
                    if (pendingRollbackPublications > 0L
                        && ConfigHandler.activeRollbacks.isEmpty()
                        && !databaseReloadBlockedForShutdown
                        && !persistenceHalted
                        && !databaseReloadRunning
                        && !ConfigHandler.purgeRunning
                        && !backgroundPurgeRunning
                        && isRunning()) {
                        long remainingNanos = deadlineNanos - System.nanoTime();
                        if (remainingNanos > 0L) {
                            long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));

                            try {
                                rollbackPurgeGate.wait(waitMillis);
                                continue;
                            } catch (InterruptedException exception) {
                                Thread.currentThread().interrupt();
                                return Consumer.OperationStartResult.INTERRUPTED;
                            }
                        }
                    }

                    if (databaseReloadBlockedForShutdown) {
                        return Consumer.OperationStartResult.INTERRUPTED;
                    }

                    if (persistenceHalted) {
                        return Consumer.OperationStartResult.PERSISTENCE_HALTED;
                    }

                    if (databaseReloadRunning) {
                        return Consumer.OperationStartResult.RELOAD_RUNNING;
                    }

                    if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                        return Consumer.OperationStartResult.PURGE_RUNNING;
                    }
                    break;
                }
            }

            if (!allowActiveRollbacks && (!ConfigHandler.activeRollbacks.isEmpty() || pendingRollbackPublications > 0L)) {
                return Consumer.OperationStartResult.ROLLBACK_RUNNING;
            }

            Consumer.OperationStartResult runtimeResult = CoreProtectRuntime.active().beginLegacyReload(allowActiveRollbacks);
            if (runtimeResult != Consumer.OperationStartResult.STARTED) {
                return runtimeResult;
            }

            databaseReloadRunning = true;
            databaseReloadPaused = true;
        }

        return Consumer.OperationStartResult.STARTED;
    }

    public static void blockDatabaseReloadForShutdown() {
        synchronized (rollbackPurgeGate) {
            databaseReloadBlockedForShutdown = true;
            databaseReloadShutdownSignal.complete(null);
            CoreProtectRuntime.active().beginShutdown();
            rollbackPurgeGate.notifyAll();
        }
    }

    public static CompletableFuture<Void> databaseReloadShutdownSignal() {
        synchronized (rollbackPurgeGate) {
            return databaseReloadShutdownSignal.copy();
        }
    }

    public static void lockDatabaseReload() {
        databaseLifecycle.writeLock().lock();
    }

    public static boolean lockDatabaseReload(long timeoutMillis) throws InterruptedException {
        return databaseLifecycle.writeLock().tryLock(Math.max(0L, timeoutMillis), TimeUnit.MILLISECONDS);
    }

    public static void endDatabaseReload(boolean resumePersistence) {
        try {
            if (databaseLifecycle.isWriteLockedByCurrentThread()) {
                databaseLifecycle.writeLock().unlock();
            }
        } finally {
            boolean notifyConsumer = false;
            synchronized (rollbackPurgeGate) {
                if (resumePersistence && !isPersistenceHalted()) {
                    databaseReloadPaused = false;
                    if (!ConfigHandler.converterRunning) {
                        setMaintenancePaused(false);
                    }

                    notifyConsumer = true;
                }

                databaseReloadRunning = false;
                CoreProtectRuntime.active().endLegacyReload(resumePersistence);
            }

            if (notifyConsumer) {
                synchronized (consumerDelayMonitor) {
                    consumerDelayMonitor.notifyAll();
                }
            }
        }
    }

    public static void haltPersistence() {
        synchronized (rollbackPurgeGate) {
            if (persistenceHalted) {
                return;
            }

            persistenceHalted = true;
            CoreProtectRuntime.active().haltPersistence();
            rollbackPurgeGate.notifyAll();
        }

        failPendingPublications(
            new RollbackUpdateQueue.PersistencePendingException(new IllegalStateException("Database persistence halted before confirming rollback persistence"))
        );
        ConfigHandler.databaseReachable = false;
        Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_PERSISTENCE_HALTED));
        Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_QUEUE_LOSS));
    }

    public static Consumer.OperationStartResult claimPurge() {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);

        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                if (databaseReloadBlockedForShutdown) {
                    return Consumer.OperationStartResult.INTERRUPTED;
                }

                if (isPersistenceHalted()) {
                    return Consumer.OperationStartResult.PERSISTENCE_HALTED;
                }

                if (databaseReloadPaused) {
                    return Consumer.OperationStartResult.RELOAD_RUNNING;
                }

                if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                    return Consumer.OperationStartResult.PURGE_RUNNING;
                }

                if (ConfigHandler.activeRollbacks.isEmpty()
                    && pendingRollbackPublications > 0L
                    && isRunning()
                    && !ConfigHandler.pauseConsumer
                    && !isShutdownDrainStopped()) {
                    while (true) {
                        if (pendingRollbackPublications > 0L
                            && ConfigHandler.activeRollbacks.isEmpty()
                            && !databaseReloadBlockedForShutdown
                            && !isPersistenceHalted()
                            && !databaseReloadPaused
                            && !ConfigHandler.purgeRunning
                            && !backgroundPurgeRunning
                            && !ConfigHandler.pauseConsumer
                            && !isShutdownDrainStopped()
                            && isRunning()) {
                            long remainingNanos = deadlineNanos - System.nanoTime();
                            if (remainingNanos > 0L) {
                                long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));

                                try {
                                    rollbackPurgeGate.wait(waitMillis);
                                    continue;
                                } catch (InterruptedException exception) {
                                    Thread.currentThread().interrupt();
                                    return Consumer.OperationStartResult.INTERRUPTED;
                                }
                            }
                        }

                        if (databaseReloadBlockedForShutdown) {
                            return Consumer.OperationStartResult.INTERRUPTED;
                        }

                        if (isPersistenceHalted()) {
                            return Consumer.OperationStartResult.PERSISTENCE_HALTED;
                        }

                        if (databaseReloadPaused) {
                            return Consumer.OperationStartResult.RELOAD_RUNNING;
                        }

                        if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                            return Consumer.OperationStartResult.PURGE_RUNNING;
                        }
                        break;
                    }
                }

                if (!ConfigHandler.activeRollbacks.isEmpty() || pendingRollbackPublications > 0L) {
                    return Consumer.OperationStartResult.ROLLBACK_RUNNING;
                }

                CoreProtectRuntime runtime = CoreProtectRuntime.active();
                Consumer.OperationStartResult runtimeResult = runtime.beginLegacyPurge(false, 0L);
                if (runtimeResult == Consumer.OperationStartResult.STARTED) {
                    ConfigHandler.purgeRunning = true;
                    return Consumer.OperationStartResult.STARTED;
                }

                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (runtimeResult != Consumer.OperationStartResult.RELOAD_RUNNING || remainingMillis <= 0L || !runtime.isLegacyPurgeBlockedOnlyByReads()) {
                    return runtimeResult;
                }

                waitForReadDrain = true;
            }

            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                Consumer.OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != Consumer.OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
    }

    public static void releasePurge() {
        synchronized (rollbackPurgeGate) {
            ConfigHandler.purgeRunning = false;
            CoreProtectRuntime.active().endLegacyPurge(false);
        }
    }

    public static Consumer.OperationStartResult claimBackgroundPurge() {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);

        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                boolean pausePersistence = ConfigHandler.databaseType.isClickHouse();
                Consumer.OperationStartResult result = beginBackgroundPurge(pausePersistence);
                if (result == Consumer.OperationStartResult.STARTED) {
                    return lockBackgroundPurge(pausePersistence);
                }

                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (result != Consumer.OperationStartResult.RELOAD_RUNNING
                    || remainingMillis <= 0L
                    || !CoreProtectRuntime.active().isLegacyPurgeBlockedOnlyByReads()) {
                    return result;
                }

                waitForReadDrain = true;
            }

            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                Consumer.OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != Consumer.OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
    }

    public static Consumer.OperationStartResult claimBackgroundPurge(boolean pausePersistence) {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);

        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                Consumer.OperationStartResult result = beginBackgroundPurge(pausePersistence);
                if (result == Consumer.OperationStartResult.STARTED) {
                    return lockBackgroundPurge(pausePersistence);
                }

                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (result != Consumer.OperationStartResult.RELOAD_RUNNING
                    || remainingMillis <= 0L
                    || !CoreProtectRuntime.active().isLegacyPurgeBlockedOnlyByReads()) {
                    return result;
                }

                waitForReadDrain = true;
            }

            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                Consumer.OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != Consumer.OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
    }

    private static Consumer.OperationStartResult beginBackgroundPurge(boolean pausePersistence) {
        if (databaseReloadBlockedForShutdown) {
            return Consumer.OperationStartResult.INTERRUPTED;
        }

        if (persistenceHalted) {
            return Consumer.OperationStartResult.PERSISTENCE_HALTED;
        }

        if (databaseReloadPaused) {
            return Consumer.OperationStartResult.RELOAD_RUNNING;
        }

        if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
            return Consumer.OperationStartResult.PURGE_RUNNING;
        }

        if (ConfigHandler.activeRollbacks.isEmpty() && pendingRollbackPublications <= 0L) {
            Consumer.OperationStartResult runtimeResult = CoreProtectRuntime.active().beginLegacyPurge(true, 0L);
            if (runtimeResult != Consumer.OperationStartResult.STARTED) {
                return runtimeResult;
            }

            backgroundPurgeRunning = true;
            backgroundPurgePausesPersistence = pausePersistence;
            return Consumer.OperationStartResult.STARTED;
        } else {
            return Consumer.OperationStartResult.ROLLBACK_RUNNING;
        }
    }

    private static Consumer.OperationStartResult lockBackgroundPurge(boolean pausePersistence) {
        if (pausePersistence) {
            try {
                databaseLifecycle.writeLock().lockInterruptibly();
            } catch (InterruptedException exception) {
                synchronized (rollbackPurgeGate) {
                    backgroundPurgePausesPersistence = false;
                    backgroundPurgeRunning = false;
                    CoreProtectRuntime.active().endLegacyPurge(true);
                }

                Thread.currentThread().interrupt();
                return Consumer.OperationStartResult.INTERRUPTED;
            }

            synchronized (rollbackPurgeGate) {
                if (persistenceHalted) {
                    databaseLifecycle.writeLock().unlock();
                    backgroundPurgePausesPersistence = false;
                    backgroundPurgeRunning = false;
                    CoreProtectRuntime.active().endLegacyPurge(true);
                    return Consumer.OperationStartResult.PERSISTENCE_HALTED;
                }
            }
        }

        return Consumer.OperationStartResult.STARTED;
    }

    public static void releaseBackgroundPurge() {
        synchronized (rollbackPurgeGate) {
            if (backgroundPurgeRunning) {
                if (backgroundPurgePausesPersistence) {
                    databaseLifecycle.writeLock().unlock();
                }

                backgroundPurgePausesPersistence = false;
                backgroundPurgeRunning = false;
                CoreProtectRuntime.active().endLegacyPurge(true);
            }
        }
    }

    public static Consumer.OperationStartResult claimRollback(String user) {
        return claimRollback(user, true);
    }

    public static Consumer.OperationStartResult claimRollback(String user, boolean requiresPersistence) {
        synchronized (rollbackPurgeGate) {
            LAST_CLAIMED_ROLLBACK.remove();
            if (requiresPersistence && persistenceHalted) {
                return Consumer.OperationStartResult.PERSISTENCE_HALTED;
            }

            if (databaseReloadPaused) {
                return Consumer.OperationStartResult.RELOAD_RUNNING;
            }

            if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                return Consumer.OperationStartResult.PURGE_RUNNING;
            }

            if (ConfigHandler.activeRollbacks.containsKey(user)) {
                return Consumer.OperationStartResult.ROLLBACK_RUNNING;
            }

            ClaimOutcome runtimeOutcome = CoreProtectRuntime.active().claimLegacyRollback(user, requiresPersistence);
            if (!runtimeOutcome.isStarted()) {
                return runtimeOutcome.result();
            }

            Object token = new Object();
            activeRollbackTokens.put(user, token);
            ConfigHandler.activeRollbacks.put(user, true);
            LAST_CLAIMED_ROLLBACK.set(new Consumer.RollbackClaim(user, token, runtimeOutcome.claim()));
            return Consumer.OperationStartResult.STARTED;
        }
    }

    public static Consumer.RollbackClaim consumeRollbackClaim(String user) {
        Consumer.RollbackClaim claim = LAST_CLAIMED_ROLLBACK.get();
        LAST_CLAIMED_ROLLBACK.remove();
        return claim != null && Objects.equals(claim.user, user) ? claim : null;
    }

    public static Consumer.RollbackClaim claimRollbackHandle(String user, boolean requiresPersistence) {
        Consumer.OperationStartResult result = claimRollback(user, requiresPersistence);
        if (result != Consumer.OperationStartResult.STARTED) {
            LAST_CLAIMED_ROLLBACK.remove();
            return null;
        } else {
            return consumeRollbackClaim(user);
        }
    }

    public static void releaseRollback(String user) {
        synchronized (rollbackPurgeGate) {
            activeRollbackTokens.remove(user);
            ConfigHandler.activeRollbacks.remove(user);
            CoreProtectRuntime.active().endLegacyRollback(user);
        }
    }

    public static void registerRollbackPublications(int count) {
        if (count > 0) {
            synchronized (rollbackPurgeGate) {
                pendingRollbackPublications += count;
                CoreProtectRuntime.active().registerRollbackPublications(count);
            }
        }
    }

    public static void completeRollbackPublications(int count) {
        if (count > 0) {
            synchronized (rollbackPurgeGate) {
                if (pendingRollbackPublications < count) {
                    throw new IllegalStateException("Invalid rollback publication completion");
                }

                pendingRollbackPublications -= count;
                CoreProtectRuntime.active().completeRollbackPublications(count);
                if (pendingRollbackPublications == 0L) {
                    rollbackPurgeGate.notifyAll();
                }
            }
        }
    }

    public static boolean awaitPendingRollbackPublications(long timeoutMs, BooleanSupplier abortCheck) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        synchronized (rollbackPurgeGate) {
            while (pendingRollbackPublications > 0L) {
                if (isPersistenceHalted()
                    || databaseReloadPaused
                    || ConfigHandler.pauseConsumer
                    || isShutdownDrainStopped()
                    || !isRunning()
                    || abortCheck != null && abortCheck.getAsBoolean()) {
                    return pendingRollbackPublications == 0L;
                }

                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return false;
                }

                long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));

                try {
                    rollbackPurgeGate.wait(waitMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }

            return true;
        }
    }

    public static boolean isShutdownDrainStopped() {
        return databaseReloadBlockedForShutdown && !ConfigHandler.shutdownDrainRunning;
    }

    private static boolean pauseConsumer(int process_id) throws InterruptedException {
        try {
            while (
                consumer_id.get(process_id)[1] > 0
                    || isPaused
                    || (ConfigHandler.serverRunning || ConfigHandler.converterRunning || ConfigHandler.migrationRunning)
                        && (ConfigHandler.pauseConsumer || ConfigHandler.purgeRunning)
            ) {
                if (persistenceHalted || isShutdownDrainStopped()) {
                    return false;
                }

                pausedSuccess = true;
                Thread.sleep(100L);
            }

            return !persistenceHalted && !isShutdownDrainStopped();
        } finally {
            pausedSuccess = false;
        }
    }

    private static boolean lockConsumerDatabase(Lock lock) throws InterruptedException {
        while (!persistenceHalted && !isShutdownDrainStopped()) {
            if (lock.tryLock(100L, TimeUnit.MILLISECONDS)) {
                return true;
            }
        }

        return false;
    }

    static void processConsumerBatch(int processId, boolean lastRun) throws InterruptedException {
        processConsumerBatchWithDeferredUntil(processId, lastRun);
    }

    private static long processConsumerBatchWithDeferredUntil(int processId, boolean lastRun) throws InterruptedException {
        Lock databaseLock = databaseLifecycle.readLock();
        if (!lockConsumerDatabase(databaseLock)) {
            return -1L;
        }

        long deferredReadyAtMillis = -1L;

        try {
            if (databaseReloadPaused || isPaused || persistenceHalted || isShutdownDrainStopped()) {
                return -1L;
            }

            deferredReadyAtMillis = Process.processConsumerWithDeferredUntil(processId, lastRun);
            if (!databaseReloadPaused && !isPaused && !isPersistenceHalted() && !isShutdownDrainStopped()) {
                flushRollbackUpdatesOnce();
            }
        } finally {
            if (databaseLock != null) {
                databaseLock.unlock();
            }
        }

        return deferredReadyAtMillis;
    }

    public static int flushRollbackUpdatesOnce() {
        return flushRollbackUpdatesOnce(1000, 0L);
    }

    public static int flushRollbackUpdatesOnce(int maxBatchSize, long shutdownDeadlineMillis) {
        if (maxBatchSize > 0 && !isPersistenceHalted() && !isShutdownDrainStopped() && !databaseReloadPaused && !isPaused) {
            ConsumerBatch<RollbackUpdateEntry> batch = rollbackUpdateBatch;
            return batch == null
                ? 0
                : batch.flush(new ArrayList<>(), maxBatchSize, shutdownDeadlineMillis, () -> isPersistenceHalted() || isShutdownDrainStopped());
        } else {
            return 0;
        }
    }

    private static ConsumerBatch<RollbackUpdateEntry> createRollbackUpdateBatch(RollbackUpdateQueue queue) {
        return new ConsumerBatch<>(
            queue,
            () -> ConfigHandler.databaseType,
            entries -> processRollbackUpdateEntries(queue, entries),
            (entry, failure) -> rejectRollbackUpdateEntry(queue, entry, failure),
            Consumer::reportRollbackUpdateFailure,
            failure -> !(failure instanceof Consumer.CommitBusyExhaustedException)
                && ConfigHandler.databaseType != null
                && ConfigHandler.databaseType.isSQLite()
                && Process.isSqliteBusy(failure),
            Database::isLockOwnershipFailure,
            DuckDBRecovery::request,
            DuckDBRecovery::isPending,
            Consumer::isPersistenceHalted,
            Thread::sleep
        );
    }

    private static void processRollbackUpdateEntries(RollbackUpdateQueue queue, List<RollbackUpdateEntry> entries) throws Exception {
        if (entries != null && !entries.isEmpty()) {
            if (!Database.isRelationalLockLost() && !Database.isClickHouseLockLost()) {
                boolean pauseClaimed = false;
                Connection connection = null;
                Statement statement = null;
                ConsumerWriteBatch writeBatch = null;
                boolean committed = false;
                boolean handledAmbiguous = false;

                try {
                    connection = Database.getConnection(false, 500);
                    if (connection == null) {
                        throw new SQLException("Database connection is unavailable");
                    }

                    pauseClaimed = tryClaimConsumerPause();
                    if (!pauseClaimed) {
                        throw new Consumer.TransientPauseException();
                    }

                    statement = connection.createStatement();
                    Process.maybeCheckpointSqliteWal(statement, !ConfigHandler.serverRunning && !ConfigHandler.converterRunning);
                    writeBatch = Database.openConsumerWriteBatch(connection);
                    writeBatch.begin();

                    for (RollbackUpdateEntry entry : entries) {
                        if (entry != null && !entry.rowIds().isEmpty()) {
                            try {
                                int target = resolveRollbackTarget(entry.table());
                                writeBatch.updateRolledBack(target, entry.rolledBack(), entry.rowIds());
                            } catch (Exception e) {
                                throw new EventPreparationException(entry, e);
                            }
                        }
                    }

                    boolean batchCommitted = writeBatch.commit();
                    if (!batchCommitted) {
                        Throwable failure = writeBatch.getCommitFailure();
                        if (Database.isLockOwnershipFailure(failure)) {
                            haltPersistence();
                        }

                        if (failure == null) {
                            failure = new SQLException("Rollback update transaction commit failed");
                        }

                        if (writeBatch.wasCommitAttempted() && !writeBatch.wasCommitDefinitelyRejected()) {
                            handledAmbiguous = true;

                            for (RollbackUpdateEntry entry : new ArrayList<>(entries)) {
                                rejectRollbackUpdateEntry(queue, entry, failure);
                            }

                            entries.clear();
                            reportRollbackUpdateFailure(failure);
                            return;
                        }

                        if (writeBatch.wasCommitAttempted()
                            && ConfigHandler.databaseType != null
                            && ConfigHandler.databaseType.isSQLite()
                            && Process.isSqliteBusy(failure)) {
                            throw new Consumer.CommitBusyExhaustedException(failure);
                        }

                        if (failure instanceof Exception) {
                            throw (Exception)failure;
                        }

                        throw new SQLException("Rollback update transaction commit failed", failure);
                    }

                    committed = true;
                    completeRollbackUpdateEntries(queue, entries);
                    if (!hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                        DuckDBRecovery.markHealthy();
                    }
                } catch (Exception e) {
                    if (!committed && !handledAmbiguous && writeBatch != null && transacting) {
                        writeBatch.rollback();
                    }

                    if (Database.isLockOwnershipFailure(e)) {
                        haltPersistence();
                    }

                    throw e;
                } finally {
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
                        releaseOperationPause();
                    }
                }
            } else {
                haltPersistence();
                throw new SQLException("Database lock ownership lost");
            }
        }
    }

    private static void completeRollbackUpdateEntries(RollbackUpdateQueue queue, List<RollbackUpdateEntry> entries) {
        if (entries != null && !entries.isEmpty()) {
            if (!(queue instanceof InMemoryRollbackUpdateQueue)) {
                releaseTypedRollbackEntries(entries);
                if (queue != null) {
                    queue.complete(entries);
                }
            } else {
                List<RollbackUpdateEntry> toComplete = ((InMemoryRollbackUpdateQueue)queue).markCompleted(entries);
                releaseTypedRollbackEntries(entries);

                for (RollbackUpdateEntry entry : toComplete) {
                    entry.complete();
                }
            }
        }
    }

    private static void rejectRollbackUpdateEntry(RollbackUpdateQueue queue, RollbackUpdateEntry entry, Throwable failure) {
        if (entry != null) {
            Throwable effectiveFailure = InMemoryRollbackUpdateQueue.failureOrDefault(failure);
            if (queue instanceof InMemoryRollbackUpdateQueue) {
                boolean shouldFail = ((InMemoryRollbackUpdateQueue)queue).markRejected(entry);
                releaseTypedRollbackEntry(entry);
                if (shouldFail) {
                    entry.completeExceptionally(effectiveFailure);
                }
            } else {
                releaseTypedRollbackEntry(entry);
                if (queue != null) {
                    queue.reject(entry, effectiveFailure);
                }
            }
        }
    }

    private static void reportRollbackUpdateFailure(Throwable failure) {
        if (failure != null && !(failure instanceof Consumer.TransientPauseException)) {
            Database.reportDatabaseFailure(failure);
        }
    }

    static int resolveRollbackTarget(int table) {
        switch (table) {
            case 0:
            case 1:
            case 2:
            case 3:
            case 4:
            case 5:
            case 6:
                return table;
            case 7:
                return 0;
            case 8:
                return 1;
            case 9:
            case 10:
            case 11:
            case 12:
            case 13:
            case 14:
            case 15:
            case 16:
            case 17:
            case 18:
            case 19:
            case 20:
            case 21:
            case 22:
            case 23:
            case 24:
            case 25:
            case 26:
            case 30:
            case 31:
            case 32:
            case 34:
            case 35:
            default:
                throw new IllegalArgumentException("Unsupported rollback update target: " + table);
            case 27:
                return 2;
            case 28:
                return 3;
            case 29:
                return 4;
            case 33:
                return 5;
            case 36:
                return 6;
        }
    }

    @Override
    public void run() {
        boolean lastRun = false;
        boolean[] drained = new boolean[]{true, true};
        boolean[] stalled = new boolean[]{false, false};
        long deferredReadyAtMillis = -1L;
        synchronized (rollbackQueueAdmissionLock) {
            if (!isPersistenceHalted() && !isShutdownDrainStopped()) {
                consumerStopped = false;
            }
        }

        try {
            while (!isShutdownDrainStopped() && (ConfigHandler.serverRunning || ConfigHandler.converterRunning || !lastRun || hasPendingConsumerData())) {
                if (!ConfigHandler.serverRunning && !ConfigHandler.converterRunning) {
                    lastRun = true;
                }

                if (lastRun
                    && databaseReloadBlockedForShutdown
                    && !isDatabaseReloadRunning()
                    && (databaseReloadPaused || CoreProtectRuntime.active().isLegacyReloadBlocked())) {
                    haltPersistence();
                    break;
                }

                if (persistenceHalted) {
                    if (lastRun) {
                        break;
                    }

                    if (databaseReloadBlockedForShutdown) {
                        LockSupport.parkNanos(100000000L);
                    } else {
                        errorDelay();
                    }
                } else {
                    try {
                        if (DuckDBRecovery.isPending()) {
                            DuckDBRecovery.recoverIfRequested();
                            if (DuckDBRecovery.isPending()) {
                                Thread.sleep(500L);
                                continue;
                            }
                        }

                        int process_id = 0;
                        synchronized (consumer_id) {
                            if (currentConsumer == 0) {
                                currentConsumer = 1;
                            } else {
                                process_id = 1;
                                currentConsumer = 0;
                            }
                        }

                        boolean hasBacklog = lastRun || !drained[0] || !drained[1] || hasPendingConsumerData();
                        long delayMillis = consumerDelay(hasBacklog, stalled[0] || stalled[1]);
                        if (hasBacklog && deferredReadyAtMillis > 0L) {
                            long remainingMillis = deferredReadyAtMillis - System.currentTimeMillis();
                            long boundedDeferredDelay = remainingMillis <= 0L ? 0L : Math.min(delayMillis, remainingMillis + 5L);
                            delayMillis = Math.min(delayMillis, boundedDeferredDelay);
                        }

                        if (delayMillis > 0L) {
                            synchronized (consumerDelayMonitor) {
                                if (!isShutdownDrainStopped() && !DuckDBRecovery.isPending()) {
                                    consumerDelayMonitor.wait(delayMillis);
                                }
                            }
                        }

                        if (pauseConsumer(process_id)) {
                            int beforeSize = getConsumerSize(process_id);
                            int beforeRollbackSize = rollbackUpdateQueue.size();
                            long batchDeferredReadyAtMillis = -1L;

                            try {
                                batchDeferredReadyAtMillis = processConsumerBatchWithDeferredUntil(process_id, lastRun);
                            } finally {
                                int afterSize = getConsumerSize(process_id);
                                int afterRollbackSize = rollbackUpdateQueue.size();
                                drained[process_id] = afterSize == 0 && afterRollbackSize == 0;
                                boolean deferredOnly = batchDeferredReadyAtMillis > 0L;
                                boolean batchMadeProgress = beforeSize > 0 && afterSize < beforeSize && !deferredOnly;
                                boolean rollbackMadeProgress = beforeRollbackSize > 0 && afterRollbackSize < beforeRollbackSize;
                                boolean madeProgress = batchMadeProgress || rollbackMadeProgress;
                                if (madeProgress) {
                                    stalled[0] = false;
                                    stalled[1] = false;
                                    deferredReadyAtMillis = -1L;
                                } else {
                                    stalled[process_id] = beforeSize > 0 && (afterSize >= beforeSize || deferredOnly)
                                        || beforeRollbackSize > 0 && afterRollbackSize >= beforeRollbackSize;
                                    deferredReadyAtMillis = deferredOnly ? batchDeferredReadyAtMillis : -1L;
                                }
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                        if (ConfigHandler.serverRunning || ConfigHandler.converterRunning) {
                            errorDelay();
                        }
                    }
                }
            }
        } finally {
            List<RollbackUpdateEntry> toFail = Collections.emptyList();
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = true;
                InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
                if (queue != null && (queue.size() > 0 || queue.hasOutstandingUpdates()) || !registeredTypedRollbackEntries.isEmpty()) {
                    toFail = drainPendingPublicationsLocked();
                }
            }

            if (!toFail.isEmpty()) {
                Throwable failure = new RollbackUpdateQueue.PersistencePendingException(
                    new IllegalStateException("CoreProtect stopped before confirming rollback persistence")
                );

                for (RollbackUpdateEntry entry : toFail) {
                    entry.completeExceptionally(failure);
                }
            }
        }
    }

    @Override
    public void uncaughtException(Thread thread, Throwable e) {
        haltPersistence();
        ErrorReporter.report(e);
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin != null) {
            Scheduler.runTask(plugin, () -> Bukkit.getPluginManager().disablePlugin(plugin));
        }
    }

    public static void startConsumer() {
        if (!isRunning()) {
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = false;
            }

            consumerThread = new Thread(new Consumer());
            consumerThread.setUncaughtExceptionHandler(new Consumer());
            consumerThread.start();
        }
    }

    private static final class CommitBusyExhaustedException extends SQLException {
        private static final long serialVersionUID = 1L;

        private CommitBusyExhaustedException(Throwable cause) {
            super("SQLite busy retry budget exhausted at commit", cause);
        }
    }

    private static final class IdentityKey {
        private final Object[] array;
        private final int hashCode;

        private IdentityKey(Object[] array) {
            this.array = array;
            this.hashCode = System.identityHashCode(array);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            } else {
                return !(other instanceof Consumer.IdentityKey) ? false : this.array == ((Consumer.IdentityKey)other).array;
            }
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }

    public enum OperationStartResult {
        STARTED,
        PURGE_RUNNING,
        ROLLBACK_RUNNING,
        RELOAD_RUNNING,
        PERSISTENCE_HALTED,
        INTERRUPTED;
    }

    public static final class RollbackClaim {
        private final String user;
        private final Object token;
        private final OperationClaim runtimeClaim;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private RollbackClaim(String user, Object token, OperationClaim runtimeClaim) {
            this.user = user;
            this.token = token;
            this.runtimeClaim = runtimeClaim;
        }

        public void release() {
            if (this.released.compareAndSet(false, true)) {
                synchronized (Consumer.rollbackPurgeGate) {
                    if (Consumer.activeRollbackTokens.get(this.user) == this.token) {
                        Consumer.activeRollbackTokens.remove(this.user);
                        ConfigHandler.activeRollbacks.remove(this.user);
                    }

                    if (this.runtimeClaim != null) {
                        this.runtimeClaim.close();
                    } else {
                        CoreProtectRuntime.active().endLegacyRollback(this.user);
                    }
                }
            }
        }
    }

    private static final class TransientPauseException extends SQLTransientException {
        private static final long serialVersionUID = 1L;

        private TransientPauseException() {
            super("Consumer paused while flushing rollback updates");
        }
    }
}
