package net.coreprotect.database;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.CoreProtectRuntime.RecoveryReloadResult;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Throwables;

public final class DuckDBRecovery {
    private static final int MAXIMUM_RECOVERY_ATTEMPTS = 3;
    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 60000L;
    private static final long SHUTDOWN_POLL_INTERVAL_MILLIS = 250L;
    private static final long RETRY_DELAY_NANOS = 5000000000L;
    private static final long BUSY_RETRY_DELAY_NANOS = 250000000L;
    private static final Object STATE_LOCK = new Object();
    private static final DuckDBRecovery.RecoveryTarget LEGACY_TARGET = new DuckDBRecovery.LegacyRecoveryTarget();
    private static DuckDBRecovery.RecoveryTarget target;
    private static DuckDBRecovery.State state = DuckDBRecovery.State.HEALTHY;
    private static int recoveryAttempts;
    private static long nextAttemptNanos;
    private static long recoveryGeneration;
    private static boolean reloadInFlight;
    private static long inFlightGeneration;

    private DuckDBRecovery() {
        throw new IllegalStateException("Database class");
    }

    public static void install(CoreProtectRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        synchronized (STATE_LOCK) {
            target = new DuckDBRecovery.RuntimeRecoveryTarget(runtime);
            resetState();
        }
    }

    public static void shutdown(CoreProtectRuntime runtime) {
        if (runtime != null) {
            synchronized (STATE_LOCK) {
                if (target instanceof DuckDBRecovery.RuntimeRecoveryTarget && ((DuckDBRecovery.RuntimeRecoveryTarget)target).runtime == runtime) {
                    target = null;
                    resetState();
                }
            }
        }
    }

    public static boolean request(Throwable failure) {
        DuckDBRecovery.RecoveryTarget activeTarget;
        synchronized (STATE_LOCK) {
            activeTarget = activeTargetLocked();
        }

        if (activeTarget != null && activeTarget.isDuckDB() && requiresRestart(failure)) {
            boolean reportFailure = false;
            boolean recoveryExhausted = false;
            synchronized (STATE_LOCK) {
                if (activeTarget != activeTargetLocked()) {
                    return false;
                }

                if (state == DuckDBRecovery.State.HALTED) {
                    return true;
                }

                if (state == DuckDBRecovery.State.HEALTHY || state == DuckDBRecovery.State.RECOVERING) {
                    reportFailure = true;
                    recoveryGeneration++;
                    if (recoveryAttempts >= 3 && !reloadInFlight) {
                        state = DuckDBRecovery.State.HALTED;
                        recoveryExhausted = true;
                    } else {
                        state = DuckDBRecovery.State.REQUESTED;
                        nextAttemptNanos = 0L;
                    }

                    activeTarget.fence(failure);
                }
            }

            if (reportFailure) {
                ErrorReporter.report(failure);
                if (recoveryExhausted) {
                    activeTarget.logFailed(failure, true);
                    activeTarget.halt();
                } else {
                    activeTarget.logStarted();
                    if (activeTarget.schedulesAutomaticRetries()) {
                        scheduleRetry(250000000L);
                    }
                }
            }

            return true;
        } else {
            return false;
        }
    }

    public static boolean isPending() {
        synchronized (STATE_LOCK) {
            return state == DuckDBRecovery.State.REQUESTED || state == DuckDBRecovery.State.RECOVERING;
        }
    }

    public static boolean isHalted() {
        synchronized (STATE_LOCK) {
            return state == DuckDBRecovery.State.HALTED;
        }
    }

    public static boolean hasPendingWork() {
        DuckDBRecovery.RecoveryTarget activeTarget;
        synchronized (STATE_LOCK) {
            activeTarget = activeTargetLocked();
        }

        return activeTarget != null && activeTarget.isDuckDB() && activeTarget.hasPendingWork();
    }

    public static void recoverIfRequested() {
        long attemptGeneration = 0L;
        boolean exhausted = false;
        DuckDBRecovery.RecoveryTarget activeTarget;
        synchronized (STATE_LOCK) {
            if (state != DuckDBRecovery.State.REQUESTED || System.nanoTime() < nextAttemptNanos || reloadInFlight) {
                return;
            }

            activeTarget = activeTargetLocked();
            if (activeTarget == null) {
                resetState();
                return;
            }

            if (recoveryAttempts >= 3) {
                state = DuckDBRecovery.State.HALTED;
                exhausted = true;
            } else {
                state = DuckDBRecovery.State.RECOVERING;
                recoveryAttempts++;
                attemptGeneration = ++recoveryGeneration;
                reloadInFlight = true;
                inFlightGeneration = attemptGeneration;
            }
        }

        if (exhausted) {
            activeTarget.logFailed(null, true);
            activeTarget.halt();
        } else if (!activeTarget.isOperational()) {
            finishTerminal(activeTarget, "DuckDB recovery was cancelled during shutdown.", attemptGeneration);
        } else {
            CompletableFuture<RecoveryReloadResult> reload;
            try {
                reload = activeTarget.recover();
            } catch (Throwable failure) {
                finishFailure(activeTarget, failure, attemptGeneration);
                return;
            }

            if (reload == null) {
                finishFailure(activeTarget, new IllegalStateException("CoreProtect returned no DuckDB recovery future"), attemptGeneration);
            } else {
                long completedGeneration = attemptGeneration;
                reload.whenComplete((result, failure) -> {
                    if (failure != null) {
                        Throwable unwrapped = unwrapCompletionException(failure);
                        if (!(unwrapped instanceof CancellationException) && activeTarget.isOperational()) {
                            finishFailure(activeTarget, unwrapped, completedGeneration);
                        } else {
                            finishTerminal(activeTarget, unwrapped.getMessage(), completedGeneration);
                        }
                    } else if (result == RecoveryReloadResult.SUCCESS) {
                        finishSuccess(activeTarget, completedGeneration);
                    } else if (!activeTarget.isOperational()) {
                        finishTerminal(activeTarget, "DuckDB recovery was cancelled during shutdown.", completedGeneration);
                    } else if (result == RecoveryReloadResult.BUSY) {
                        defer(activeTarget, completedGeneration);
                    } else {
                        finishFailure(activeTarget, null, completedGeneration);
                    }
                });
            }
        }
    }

    public static void markHealthy() {
        synchronized (STATE_LOCK) {
            if (state == DuckDBRecovery.State.HEALTHY) {
                recoveryAttempts = 0;
                nextAttemptNanos = 0L;
            }
        }
    }

    public static void reset() {
        synchronized (STATE_LOCK) {
            resetState();
        }
    }

    public static boolean releaseRuntimeFence(boolean resetRecovery, DuckDBRecovery.FenceRelease release) {
        Objects.requireNonNull(release, "release");
        synchronized (STATE_LOCK) {
            return release.release(() -> {
                if (resetRecovery) {
                    resetState();
                }
            });
        }
    }

    static DuckDBRecovery.State state() {
        synchronized (STATE_LOCK) {
            return state;
        }
    }

    static int recoveryAttempts() {
        synchronized (STATE_LOCK) {
            return recoveryAttempts;
        }
    }

    static void installForTests(DuckDBRecovery.RecoveryTarget recoveryTarget) {
        synchronized (STATE_LOCK) {
            target = recoveryTarget;
            resetState();
        }
    }

    static void clearForTests() {
        synchronized (STATE_LOCK) {
            target = null;
            resetState();
        }
    }

    static boolean requiresRestart(Throwable failure) {
        return Throwables.anyMatch(failure, new Predicate<Throwable>() {
            public boolean test(Throwable current) {
                return current instanceof SQLException && DuckDBRecovery.containsNativeFailureText(current.getMessage());
            }
        });
    }

    private static boolean containsNativeFailureText(String message) {
        if (message == null) {
            return false;
        }

        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("database has been invalidated")
            || normalized.contains("database must be restarted")
            || normalized.contains("failed to rollback transaction")
            || normalized.contains("out of memory error")
            || normalized.contains("failed to pin block");
    }

    private static DuckDBRecovery.RecoveryTarget activeTargetLocked() {
        return target != null ? target : LEGACY_TARGET;
    }

    private static void finishSuccess(DuckDBRecovery.RecoveryTarget activeTarget, long attemptGeneration) {
        boolean succeeded = false;
        boolean exhausted = false;
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }

            if (state == DuckDBRecovery.State.HALTED) {
                return;
            }

            if (state == DuckDBRecovery.State.RECOVERING && recoveryGeneration == attemptGeneration) {
                state = DuckDBRecovery.State.HEALTHY;
                nextAttemptNanos = 0L;
                succeeded = true;
            } else if (recoveryAttempts >= 3) {
                state = DuckDBRecovery.State.HALTED;
                exhausted = true;
            } else if (state == DuckDBRecovery.State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                shouldSchedule = true;
            }
        }

        if (exhausted) {
            activeTarget.logFailed(null, true);
            activeTarget.halt();
        } else if (shouldSchedule) {
            scheduleRetry(250000000L);
        } else if (succeeded) {
            activeTarget.logSuccess();
        }
    }

    private static void finishFailure(DuckDBRecovery.RecoveryTarget activeTarget, Throwable failure, long attemptGeneration) {
        boolean exhausted = false;
        boolean logAttemptFailure = false;
        boolean shouldSchedule = false;
        long retryDelayNanos = 5000000000L;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }

            if (state == DuckDBRecovery.State.HALTED) {
                return;
            }

            if (state == DuckDBRecovery.State.RECOVERING && recoveryGeneration == attemptGeneration) {
                logAttemptFailure = true;
                if (recoveryAttempts >= 3) {
                    state = DuckDBRecovery.State.HALTED;
                    exhausted = true;
                } else {
                    state = DuckDBRecovery.State.REQUESTED;
                    nextAttemptNanos = System.nanoTime() + 5000000000L;
                    exhausted = false;
                    shouldSchedule = activeTarget.schedulesAutomaticRetries();
                }
            } else if (recoveryAttempts >= 3) {
                state = DuckDBRecovery.State.HALTED;
                exhausted = true;
                logAttemptFailure = true;
            } else if (state == DuckDBRecovery.State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                shouldSchedule = true;
                retryDelayNanos = 250000000L;
            }
        }

        if (logAttemptFailure) {
            if (failure != null) {
                ErrorReporter.report(failure);
            }

            activeTarget.logFailed(failure, exhausted);
        }

        if (exhausted) {
            activeTarget.halt();
        } else if (shouldSchedule) {
            scheduleRetry(retryDelayNanos);
        }
    }

    private static void defer(DuckDBRecovery.RecoveryTarget activeTarget, long attemptGeneration) {
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }

            recoveryAttempts = Math.max(0, recoveryAttempts - 1);
            if (state == DuckDBRecovery.State.HALTED) {
                return;
            }

            if (state == DuckDBRecovery.State.RECOVERING || state == DuckDBRecovery.State.REQUESTED) {
                state = DuckDBRecovery.State.REQUESTED;
                nextAttemptNanos = System.nanoTime() + 250000000L;
                shouldSchedule = activeTarget.schedulesAutomaticRetries();
            }
        }

        if (shouldSchedule) {
            scheduleRetry(250000000L);
        }
    }

    private static void finishTerminal(DuckDBRecovery.RecoveryTarget activeTarget, String message, long attemptGeneration) {
        boolean shouldHalt = false;
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }

            if (state == DuckDBRecovery.State.HALTED) {
                return;
            }

            if ((state != DuckDBRecovery.State.RECOVERING || recoveryGeneration != attemptGeneration) && activeTarget.isOperational()) {
                if (state == DuckDBRecovery.State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                    shouldSchedule = true;
                }
            } else {
                state = DuckDBRecovery.State.HALTED;
                shouldHalt = true;
            }
        }

        if (shouldHalt) {
            activeTarget.halt();
            activeTarget.logTerminal(message);
        } else if (shouldSchedule) {
            scheduleRetry(250000000L);
        }
    }

    private static boolean finishInFlight(DuckDBRecovery.RecoveryTarget activeTarget, long attemptGeneration) {
        if (activeTarget != null && activeTarget == activeTargetLocked() && reloadInFlight && inFlightGeneration == attemptGeneration) {
            reloadInFlight = false;
            return true;
        } else {
            return false;
        }
    }

    private static void scheduleRetry(long delayNanos) {
        CompletableFuture.delayedExecutor(Math.max(0L, delayNanos), TimeUnit.NANOSECONDS).execute(DuckDBRecovery::recoverIfRequested);
    }

    private static Throwable unwrapCompletionException(Throwable failure) {
        Throwable current = failure;

        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }

        return current;
    }

    private static void resetState() {
        state = DuckDBRecovery.State.HEALTHY;
        recoveryAttempts = 0;
        nextAttemptNanos = 0L;
        recoveryGeneration++;
        reloadInFlight = false;
        inFlightGeneration = 0L;
    }

    private static void validateConnection() throws Exception {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                throw new SQLException("Unable to open DuckDB after database recovery");
            }

            try (
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT 1");
            ) {
                if (!resultSet.next() || resultSet.getInt(1) != 1) {
                    throw new SQLException("DuckDB recovery health check failed");
                }
            }
        }
    }

    private static long remainingMillis(long deadline) {
        return Math.max(0L, (deadline - System.nanoTime()) / 1000000L);
    }

    private static boolean lockDatabaseReload(long deadline, CompletableFuture<Void> shutdownSignal) throws InterruptedException {
        while (!shutdownSignal.isDone()) {
            long remaining = remainingMillis(deadline);
            if (remaining == 0L) {
                return false;
            }

            if (Consumer.lockDatabaseReload(Math.min(remaining, 250L))) {
                return true;
            }
        }

        return false;
    }

    private static boolean awaitConnectionDrain(long deadline, CompletableFuture<Void> shutdownSignal) throws InterruptedException {
        while (!shutdownSignal.isDone()) {
            long remaining = remainingMillis(deadline);
            if (remaining == 0L) {
                return false;
            }

            if (Database.awaitConnectionDrain(Math.min(remaining, 250L))) {
                return true;
            }
        }

        return false;
    }

    private static void reportRecoveryFailure() {
        Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_FAILED, Integer.toString(3)));
    }

    @FunctionalInterface
    public interface FenceRelease {
        boolean release(Runnable var1);
    }

    private static final class LegacyRecoveryTarget implements DuckDBRecovery.RecoveryTarget {
        @Override
        public boolean isDuckDB() {
            return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
        }

        @Override
        public boolean isOperational() {
            return !Consumer.isPersistenceHalted() && !ConfigHandler.shutdownDrainRunning && !Consumer.databaseReloadShutdownSignal().isDone();
        }

        @Override
        public boolean hasPendingWork() {
            return Consumer.hasPendingConsumerData();
        }

        @Override
        public boolean schedulesAutomaticRetries() {
            return false;
        }

        @Override
        public void fence(Throwable failure) {
            ConfigHandler.databaseReachable = false;
            Consumer.requireDatabaseReload();
            Config globalConfig = Config.getGlobal();
            if (ConfigHandler.duckdb != null
                && !ConfigHandler.duckdb.trim().isEmpty()
                && globalConfig != null
                && globalConfig.DATABASE_LOCK
                && Process.lastLockUpdate > 0) {
                CoreProtectRuntime.active()
                    .captureRetainedLockTarget(
                        ConfigHandler.databaseType, ConfigHandler.resolveDatabasePath(ConfigHandler.duckdb), ConfigHandler.prefix, (long)Process.lastLockUpdate
                    );
            }
        }

        @Override
        public CompletableFuture<RecoveryReloadResult> recover() {
            OperationStartResult startResult = Consumer.beginDatabaseRecovery();
            if (startResult != OperationStartResult.STARTED) {
                return startResult != OperationStartResult.PERSISTENCE_HALTED && startResult != OperationStartResult.INTERRUPTED
                    ? CompletableFuture.completedFuture(RecoveryReloadResult.BUSY)
                    : CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
            }

            boolean recovered = false;
            boolean connectionsDrained = false;
            boolean abortedForShutdown = false;
            Throwable failure = null;
            long expectedFenceGeneration = CoreProtectRuntime.active().databaseFenceGeneration();
            long deadline = System.nanoTime() + 60000000000L;
            CompletableFuture<Void> shutdownSignal = Consumer.databaseReloadShutdownSignal();

            try {
                if (!DuckDBRecovery.lockDatabaseReload(deadline, shutdownSignal)) {
                    if (shutdownSignal.isDone()) {
                        abortedForShutdown = true;
                        return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                    }

                    throw new SQLException("Timed out waiting for DuckDB database recovery lock");
                }

                if (!DuckDBRecovery.awaitConnectionDrain(deadline, shutdownSignal)) {
                    if (shutdownSignal.isDone()) {
                        abortedForShutdown = true;
                        return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                    }

                    throw new SQLException("Timed out waiting for active DuckDB connections to close");
                }

                connectionsDrained = true;
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }

                ConfigHandler.loadDatabase();
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }

                DuckDBRecovery.validateConnection();
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }

                recovered = true;
            } catch (Exception exception) {
                failure = exception;
            } finally {
                try {
                    if (connectionsDrained && !recovered) {
                        Database.closeConnection();
                    }
                } finally {
                    synchronized (DuckDBRecovery.STATE_LOCK) {
                        boolean releaseAllowed = !abortedForShutdown
                            && recovered
                            && CoreProtectRuntime.canReleaseDatabaseFence(true, expectedFenceGeneration, CoreProtectRuntime.active().databaseFenceGeneration());
                        if (recovered && !releaseAllowed) {
                            recovered = false;
                        }

                        ConfigHandler.databaseReachable = recovered;
                        Consumer.endDatabaseReload(recovered);
                    }
                }
            }

            if (abortedForShutdown) {
                return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
            } else {
                return failure != null
                    ? CompletableFuture.failedFuture(failure)
                    : CompletableFuture.completedFuture(recovered ? RecoveryReloadResult.SUCCESS : RecoveryReloadResult.FAILED);
            }
        }

        @Override
        public void halt() {
            Consumer.haltPersistence();
        }

        @Override
        public void logStarted() {
            Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_STARTED));
        }

        @Override
        public void logSuccess() {
            Chat.sendConsoleMessage(Color.GREEN + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_SUCCESS));
        }

        @Override
        public void logFailed(Throwable failure, boolean exhausted) {
            if (exhausted) {
                DuckDBRecovery.reportRecoveryFailure();
            }
        }

        @Override
        public void logTerminal(String message) {
        }
    }

    interface RecoveryTarget {
        boolean isDuckDB();

        boolean isOperational();

        default boolean hasPendingWork() {
            return false;
        }

        default boolean schedulesAutomaticRetries() {
            return true;
        }

        void fence(Throwable var1);

        CompletableFuture<RecoveryReloadResult> recover();

        void halt();

        void logStarted();

        void logSuccess();

        void logFailed(Throwable var1, boolean var2);

        void logTerminal(String var1);
    }

    private static final class RuntimeRecoveryTarget implements DuckDBRecovery.RecoveryTarget {
        private final CoreProtectRuntime runtime;

        private RuntimeRecoveryTarget(CoreProtectRuntime runtime) {
            this.runtime = runtime;
        }

        @Override
        public boolean isDuckDB() {
            return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
        }

        @Override
        public boolean isOperational() {
            return !this.runtime.isShuttingDown()
                && this.runtime.isEnabled()
                && !this.runtime.isPersistenceHalted()
                && !Consumer.isPersistenceHalted()
                && !ConfigHandler.shutdownDrainRunning
                && !Consumer.databaseReloadShutdownSignal().isDone();
        }

        @Override
        public boolean hasPendingWork() {
            return this.runtime.hasPendingPersistenceWork();
        }

        @Override
        public void fence(Throwable failure) {
            ConfigHandler.databaseReachable = false;
            Consumer.requireDatabaseReload();
            if (CoreProtectRuntime.active() != this.runtime) {
                this.runtime.requireDatabaseReopen();
            }

            Config globalConfig = Config.getGlobal();
            if (ConfigHandler.duckdb != null
                && !ConfigHandler.duckdb.trim().isEmpty()
                && globalConfig != null
                && globalConfig.DATABASE_LOCK
                && Process.lastLockUpdate > 0) {
                this.runtime
                    .captureRetainedLockTarget(
                        ConfigHandler.databaseType, ConfigHandler.resolveDatabasePath(ConfigHandler.duckdb), ConfigHandler.prefix, (long)Process.lastLockUpdate
                    );
            }
        }

        @Override
        public CompletableFuture<RecoveryReloadResult> recover() {
            return this.runtime.reloadAfterDatabaseFailureAsync();
        }

        @Override
        public void halt() {
            Consumer.haltPersistence();
        }

        @Override
        public void logStarted() {
            Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_STARTED));
        }

        @Override
        public void logSuccess() {
            Chat.sendConsoleMessage(Color.GREEN + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_SUCCESS));
        }

        @Override
        public void logFailed(Throwable failure, boolean exhausted) {
            if (exhausted) {
                DuckDBRecovery.reportRecoveryFailure();
            }
        }

        @Override
        public void logTerminal(String message) {
        }
    }

    enum State {
        HEALTHY,
        REQUESTED,
        RECOVERING,
        HALTED;
    }
}
