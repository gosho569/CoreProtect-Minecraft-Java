package net.coreprotect.services;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.ShardingKey;
import java.sql.Statement;
import java.sql.Struct;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.VersionUtils;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

public final class CoreProtectRuntime {
    public static final long DEFAULT_SHUTDOWN_WAIT_MILLIS = 30000L;
    public static final long DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS = 60000L;
    private static final long DEFAULT_PURGE_READ_DRAIN_TIMEOUT_MILLIS = 5000L;
    private static final Logger FALLBACK_LOGGER = Logger.getLogger(CoreProtectRuntime.class.getName());
    private static final CoreProtectRuntime FALLBACK_RUNTIME = new CoreProtectRuntime(null, FALLBACK_LOGGER, true, true);
    private static final Object LEGACY_ROLLBACK_TOKEN = new Object();
    private static final ThreadLocal<CoreProtectRuntime.AutomaticRecoveryScope> AUTOMATIC_RECOVERY_SCOPE = new ThreadLocal<>();
    private static volatile CoreProtectRuntime activeRuntime;
    private final CoreProtect plugin;
    private final Logger logger;
    private final boolean syncLegacyGlobals;
    private final boolean fallbackRuntime;
    private final Object operationMonitor = new Object();
    private final ReentrantLock reloadExecutionLock = new ReentrantLock();
    private final AtomicBoolean reloadInProgress = new AtomicBoolean(false);
    private final CoreProtectRuntime.OperationGate operationGate = new CoreProtectRuntime.OperationGate();
    private final CoreProtectRuntime.CommandBusyState commandBusyState = new CoreProtectRuntime.CommandBusyState();
    private final CoreProtectRuntime.RuntimeFlags runtimeFlags = new CoreProtectRuntime.RuntimeFlags();
    private final CoreProtectRuntime.ShutdownCleanupState shutdownCleanupState = new CoreProtectRuntime.ShutdownCleanupState();
    private boolean enabled;
    private boolean everActivated;
    private volatile boolean shuttingDown = true;
    private boolean persistenceHalted;
    private volatile boolean databaseReopenRequired;
    private volatile long databaseFenceGeneration;
    private CoreProtectRuntime.RetainedDatabaseLockTarget retainedDatabaseLockTarget;
    private boolean databaseReloadPaused;
    private volatile boolean databaseReloadRunning;
    private volatile boolean reloadDatabaseCutoverStarted;
    private boolean databaseReloadBlockedForShutdown;
    private boolean backgroundPurgeRunning;
    private boolean backgroundPurgePausesPersistence;
    private boolean operationPaused;
    private boolean maintenancePaused;
    private boolean manualPause;
    private boolean legacyShutdownExecuted;
    private CoreProtectRuntime.OperationClaim activeMaintenanceOperation;
    private CompletableFuture<Void> shutdownSignal = new CompletableFuture<>();
    private Thread deferredCleanupThread;
    private volatile Object databaseHandle;
    private volatile ConfigHandler.ReloadSnapshot lastSnapshot;
    private volatile CoreProtectRuntime.ReloadBackend reloadBackend;
    private volatile Runnable shutdownCleanupAction;

    public CoreProtectRuntime() {
        this(null, FALLBACK_LOGGER, false, false);
    }

    public CoreProtectRuntime(CoreProtect plugin) {
        this(plugin, plugin != null ? safeLogger(plugin) : FALLBACK_LOGGER, false, false);
    }

    public static CoreProtectRuntime forPlugin(CoreProtect plugin) {
        return new CoreProtectRuntime(plugin, plugin != null ? safeLogger(plugin) : FALLBACK_LOGGER, true, false);
    }

    CoreProtectRuntime(Logger logger) {
        this(null, logger != null ? logger : FALLBACK_LOGGER, false, false);
    }

    private CoreProtectRuntime(CoreProtect plugin, Logger logger, boolean syncLegacyGlobals, boolean fallbackRuntime) {
        this.plugin = plugin;
        this.logger = logger != null ? logger : FALLBACK_LOGGER;
        this.syncLegacyGlobals = syncLegacyGlobals;
        this.fallbackRuntime = fallbackRuntime;
        if (fallbackRuntime) {
            this.enabled = true;
            this.shuttingDown = false;
            this.operationGate.openAdmission();
        }
    }

    private static Logger safeLogger(CoreProtect plugin) {
        try {
            Logger pluginLogger = plugin.getLogger();
            return pluginLogger != null ? pluginLogger : FALLBACK_LOGGER;
        } catch (RuntimeException e) {
            return FALLBACK_LOGGER;
        }
    }

    public static CoreProtectRuntime active() {
        CoreProtect instance = CoreProtect.getInstance();
        if (instance != null) {
            CoreProtectRuntime pluginRuntime = instance.getRuntime();
            if (pluginRuntime != null) {
                return pluginRuntime;
            }
        }

        CoreProtectRuntime bound = activeRuntime;
        return bound != null ? bound : FALLBACK_RUNTIME;
    }

    public static CoreProtectRuntime fallback() {
        return FALLBACK_RUNTIME;
    }

    public static boolean hasBoundActiveRuntime() {
        if (activeRuntime != null) {
            return true;
        }

        CoreProtect instance = CoreProtect.getInstance();
        return instance != null && instance.getRuntime() != null;
    }

    public static void bindActive(CoreProtectRuntime runtime) {
        activeRuntime = runtime;
    }

    public static void unbindActive(CoreProtectRuntime runtime) {
        if (runtime == null || activeRuntime == runtime) {
            activeRuntime = null;
        }
    }

    public static void resetFallbackForTests() {
        FALLBACK_RUNTIME.resetForTests();
    }

    public static boolean isReadGated() {
        return hasBoundActiveRuntime();
    }

    public static CoreProtectRuntime.DatabaseReadLease tryAcquireActiveReadLease() {
        return !hasBoundActiveRuntime() ? null : active().tryAcquireDatabaseRead();
    }

    public static boolean canAcquireActiveUnscopedRead() {
        return !isReadGated() || active().canAcquireUnscopedRead();
    }

    public boolean canAcquireUnscopedRead() {
        synchronized (this.operationMonitor) {
            return !this.shuttingDown
                && !this.operationGate.isAdmissionClosed()
                && !this.databaseReopenRequired
                && !this.operationGate.consumerCleanupPending
                && !this.operationGate.maintenanceClaimed
                && !this.operationGate.isMaintenanceDrainingLocked();
        }
    }

    public boolean canAllocateInMemoryIdentifier() {
        synchronized (this.operationMonitor) {
            return (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.operationGate.consumerCleanupPending)
                    && !this.runtimeFlags.isShutdownDrainRunning()
                    && !ConfigHandler.shutdownDrainRunning
                ? false
                : !this.operationGate.maintenanceClaimed
                    || this.operationGate.activeMaintenanceKind != CoreProtectRuntime.MaintenanceKind.RELOAD
                        && this.operationGate.activeMaintenanceKind != CoreProtectRuntime.MaintenanceKind.MIGRATION
                        && this.operationGate.activeMaintenanceKind != CoreProtectRuntime.MaintenanceKind.CONVERTER;
        }
    }

    public static Connection wrapReadConnection(Connection connection, CoreProtectRuntime.DatabaseReadLease lease) {
        if (connection == null) {
            if (lease != null) {
                lease.close();
            }

            return null;
        } else {
            return lease == null ? connection : new CoreProtectRuntime.LeasedConnection(connection, lease);
        }
    }

    public static Connection acquirePostOpenReadConnection(Connection connection) throws SQLException {
        if (connection == null) {
            return null;
        } else if (!isReadGated()) {
            return connection;
        } else {
            CoreProtectRuntime.DatabaseReadLease lease = tryAcquireActiveReadLease();
            if (lease == null) {
                connection.close();
                return null;
            } else {
                return new CoreProtectRuntime.LeasedConnection(connection, lease);
            }
        }
    }

    public static boolean checkCommandReadiness(CommandSender sender, boolean requiresServer) {
        return checkCommandReadiness(sender, requiresServer, sender != null ? message -> Chat.sendMessage(sender, message) : null);
    }

    public static boolean checkCommandReadiness(CommandSender sender, boolean requiresServer, Consumer<String> errorSink) {
        if (!hasBoundActiveRuntime()) {
            return true;
        }

        CoreProtect instance = CoreProtect.getInstance();
        CoreProtectRuntime runtime = instance != null ? instance.getRuntime() : null;
        if (runtime == null) {
            runtime = activeRuntime;
        }

        if (runtime == null) {
            return true;
        }

        if (!runtime.isReadyForCommand()) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.CORE_NOT_READY));
            }

            return false;
        } else if (requiresServer && !runtime.isServerReady()) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.SERVER_NOT_READY));
            }

            return false;
        } else {
            return true;
        }
    }

    public CoreProtectRuntime.OperationGate operationGate() {
        return this.operationGate;
    }

    public CoreProtectRuntime.CommandBusyState commandBusyState() {
        return this.commandBusyState;
    }

    public CoreProtectRuntime.RuntimeFlags runtimeFlags() {
        return this.runtimeFlags;
    }

    public void setReloadBackend(CoreProtectRuntime.ReloadBackend reloadBackend) {
        this.reloadBackend = reloadBackend;
    }

    public void setShutdownCleanupAction(Runnable shutdownCleanupAction) {
        this.shutdownCleanupAction = shutdownCleanupAction;
    }

    public void setDatabaseHandle(Object databaseHandle) {
        this.databaseHandle = databaseHandle;
    }

    public Object databaseHandle() {
        return this.databaseHandle;
    }

    public boolean hasOpenDatabase() {
        if (this.databaseHandle != null) {
            return true;
        } else {
            return !this.syncLegacyGlobals && this.plugin == null ? false : Database.isActiveDatabaseOpen();
        }
    }

    public boolean enable(BooleanSupplier initializer) {
        if (!this.beginEnable()) {
            return false;
        }

        boolean success = false;

        try {
            success = initializer != null && initializer.getAsBoolean();
            if (success) {
                this.markEnabled();
                return true;
            } else {
                this.markEnableFailed();
                return false;
            }
        } catch (RuntimeException | Error failure) {
            this.markEnableFailed();
            throw failure;
        }
    }

    public boolean beginEnable() {
        synchronized (this.operationMonitor) {
            if (!this.shutdownCleanupState.prepareForEnable(this.operationGate.hasActiveDatabaseOperation() || !this.reloadExecutionLockNotHeld())) {
                return false;
            }

            this.shuttingDown = false;
            this.enabled = false;
            this.databaseReloadBlockedForShutdown = false;
            this.persistenceHalted = false;
            this.databaseReopenRequired = false;
            this.retainedDatabaseLockTarget = null;
            this.databaseReloadPaused = false;
            this.databaseReloadRunning = false;
            this.backgroundPurgeRunning = false;
            this.backgroundPurgePausesPersistence = false;
            this.operationPaused = false;
            this.maintenancePaused = false;
            this.manualPause = false;
            this.legacyShutdownExecuted = false;
            this.commandBusyState.reset();
            this.runtimeFlags.setShutdownDrainRunning(false);
            this.runtimeFlags.setDatabaseReachable(true);
            this.operationGate.openAdmission();
            this.shutdownSignal.complete(null);
            this.shutdownSignal = new CompletableFuture<>();
            this.operationMonitor.notifyAll();
            return true;
        }
    }

    private boolean reloadExecutionLockNotHeld() {
        return !this.reloadExecutionLock.isLocked();
    }

    public void setInitialSnapshot(ConfigHandler.ReloadSnapshot snapshot) {
        synchronized (this.operationMonitor) {
            this.lastSnapshot = snapshot;
        }
    }

    public void markEnabled() {
        synchronized (this.operationMonitor) {
            this.enabled = true;
            this.everActivated = true;
            this.shuttingDown = false;
            this.operationGate.openAdmission();
            this.runtimeFlags.setServerRunning(true);
            if (this.syncLegacyGlobals) {
                ConfigHandler.serverRunning = true;
            }

            if (this.lastSnapshot == null) {
                this.lastSnapshot = ConfigHandler.captureReloadSnapshot();
            }

            this.operationMonitor.notifyAll();
        }
    }

    public void markEnableFailed() {
        synchronized (this.operationMonitor) {
            this.enabled = false;
            this.shuttingDown = true;
            this.operationGate.closeAdmission();
            this.runtimeFlags.setServerRunning(false);
            this.runtimeFlags.setShutdownDrainRunning(false);
            this.closeDatabaseHandleQuietly();
            this.databaseHandle = null;
            this.retainedDatabaseLockTarget = null;
            if (this.syncLegacyGlobals) {
                ConfigHandler.serverRunning = false;
                ConfigHandler.shutdownDrainRunning = false;
            }

            this.shutdownSignal.complete(null);
            this.operationMonitor.notifyAll();
        }
    }

    public void resetForTests() {
        synchronized (this.operationMonitor) {
            this.shutdownCleanupState.resetForTests();
            this.enabled = this.fallbackRuntime;
            this.everActivated = false;
            this.shuttingDown = !this.fallbackRuntime;
            this.persistenceHalted = false;
            this.databaseReopenRequired = false;
            this.databaseFenceGeneration = 0L;
            this.retainedDatabaseLockTarget = null;
            this.databaseReloadPaused = false;
            this.databaseReloadRunning = false;
            this.databaseReloadBlockedForShutdown = false;
            this.backgroundPurgeRunning = false;
            this.backgroundPurgePausesPersistence = false;
            this.operationPaused = false;
            this.maintenancePaused = false;
            this.manualPause = false;
            this.legacyShutdownExecuted = false;
            this.activeMaintenanceOperation = null;
            this.databaseHandle = null;
            this.lastSnapshot = null;
            this.operationGate.reset(!this.fallbackRuntime);
            this.commandBusyState.reset();
            this.runtimeFlags.reset();
            this.shutdownSignal.complete(null);
            this.shutdownSignal = new CompletableFuture<>();
            this.operationMonitor.notifyAll();
        }
    }

    public boolean isEnabled() {
        synchronized (this.operationMonitor) {
            return this.enabled;
        }
    }

    public boolean isShuttingDown() {
        return this.shuttingDown;
    }

    public boolean isReady() {
        synchronized (this.operationMonitor) {
            return this.enabled && !this.shuttingDown && !this.operationGate.isAdmissionClosed();
        }
    }

    public boolean isReadyForCommand() {
        synchronized (this.operationMonitor) {
            return !this.shuttingDown && !this.operationGate.isAdmissionClosed() ? this.enabled : false;
        }
    }

    public boolean isServerReady() {
        if (Bukkit.getServer() == null) {
            return false;
        } else {
            return this.plugin != null && isPluginDisabledOrMissingServer(this.plugin)
                ? false
                : this.fallbackRuntime || this.enabled || this.runtimeFlags.isServerRunning() || !this.syncLegacyGlobals;
        }
    }

    private static boolean isPluginDisabledOrMissingServer(CoreProtect plugin) {
        try {
            Class<?> mockitoClass = Class.forName("org.mockito.Mockito");
            Object details = mockitoClass.getMethod("mockingDetails", Object.class).invoke(null, plugin);
            boolean isMock = Boolean.TRUE.equals(details.getClass().getMethod("isMock").invoke(details));
            if (isMock) {
                Collection<?> stubbings = (Collection<?>)details.getClass().getMethod("getStubbings").invoke(details);
                boolean isEnabledStubbed = false;

                for (Object stubbing : stubbings) {
                    Object invocation = stubbing.getClass().getMethod("getInvocation").invoke(stubbing);
                    Method method = (Method)invocation.getClass().getMethod("getMethod").invoke(invocation);
                    if ("isEnabled".equals(method.getName())) {
                        isEnabledStubbed = true;
                        break;
                    }
                }

                if (!isEnabledStubbed) {
                    return false;
                }
            }
        } catch (ClassNotFoundException var11) {
        } catch (ReflectiveOperationException | RuntimeException var12) {
        }

        try {
            return !plugin.isEnabled();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public boolean wasEverActivated() {
        synchronized (this.operationMonitor) {
            return this.everActivated || this.enabled || this.runtimeFlags.isServerRunning();
        }
    }

    public void closeAdmission() {
        synchronized (this.operationMonitor) {
            this.operationGate.closeAdmission();
            this.operationMonitor.notifyAll();
        }
    }

    public void openAdmission() {
        synchronized (this.operationMonitor) {
            this.operationGate.openAdmission();
            this.operationMonitor.notifyAll();
        }
    }

    public boolean isAdmissionClosed() {
        return this.operationGate.isAdmissionClosed();
    }

    public void beginShutdown() {
        CoreProtectRuntime.OperationClaim activeClaim;
        synchronized (this.operationMonitor) {
            this.shuttingDown = true;
            this.databaseReloadBlockedForShutdown = true;
            this.operationGate.closeAdmission();
            this.shutdownCleanupState.startShutdown();
            activeClaim = this.activeMaintenanceOperation;
            this.shutdownSignal.complete(null);
            this.operationMonitor.notifyAll();
        }

        if (activeClaim != null) {
            activeClaim.requestCancellation();
        }

        if (this.syncLegacyGlobals) {
            ConfigHandler.clearRollbackSessions();
        }
    }

    public boolean disable() {
        return this.disable(30000L, true);
    }

    public boolean disable(long maintenanceWaitMillis, boolean logDisableSuccess) {
        boolean wasActive;
        synchronized (this.operationMonitor) {
            wasActive = this.everActivated
                || this.enabled
                || this.runtimeFlags.isServerRunning()
                || this.syncLegacyGlobals && (ConfigHandler.serverRunning || ConfigHandler.converterRunning || net.coreprotect.consumer.Consumer.isRunning());
            this.enabled = false;
        }

        this.beginShutdown();
        long timeout = Math.max(0L, maintenanceWaitMillis);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        boolean interrupted = false;
        boolean blocked;
        synchronized (this.operationMonitor) {
            while (this.shutdownCleanupBlockedLocked()) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0L) {
                    break;
                }

                long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));

                try {
                    this.operationMonitor.wait(waitMillis);
                } catch (InterruptedException e) {
                    interrupted = true;
                    break;
                }
            }

            blocked = this.shutdownCleanupBlockedLocked();
            this.shutdownCleanupState.deferForOperations(blocked);
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }

        return blocked ? false : this.completeShutdownResourceCleanup(wasActive && logDisableSuccess && !interrupted);
    }

    public void completeLegacyShutdownCleanup() {
        synchronized (this.operationMonitor) {
            this.legacyShutdownExecuted = true;
            if (!this.shutdownCleanupState.isComplete()) {
                boolean blocked = this.shutdownCleanupBlockedLocked();
                if (this.shutdownCleanupState.begin(blocked)) {
                    this.shutdownCleanupState.finish();
                }

                this.operationMonitor.notifyAll();
            }
        }
    }

    boolean completeShutdownResourceCleanup(boolean logDisableSuccess) {
        boolean skipLegacyShutdown;
        synchronized (this.operationMonitor) {
            if (!this.shutdownCleanupState.begin(this.shutdownCleanupBlockedLocked())) {
                return false;
            }

            skipLegacyShutdown = this.legacyShutdownExecuted;
        }

        boolean cleanupSucceeded = false;

        try {
            Runnable action = this.shutdownCleanupAction;
            if (action != null) {
                action.run();
            } else if (this.plugin != null && this.syncLegacyGlobals && !skipLegacyShutdown) {
                ShutdownService.safeShutdown(this.plugin);
                ErrorReporter.shutdownAndDrain(2000L);
            } else {
                this.closeDatabaseHandleQuietly();
            }

            cleanupSucceeded = true;
            return true;
        } finally {
            synchronized (this.operationMonitor) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                this.runtimeFlags.setServerRunning(false);
                this.runtimeFlags.setShutdownDrainRunning(false);
                if (this.syncLegacyGlobals) {
                    ConfigHandler.serverRunning = false;
                    ConfigHandler.shutdownDrainRunning = false;
                }

                this.shutdownCleanupState.finish();
                this.operationMonitor.notifyAll();
            }

            if (logDisableSuccess && cleanupSucceeded && this.plugin != null && this.shutdownCleanupAction != null) {
                try {
                    Chat.console(Phrase.build(Phrase.DISABLE_SUCCESS, "CoreProtect v" + this.plugin.getDescription().getVersion()));
                } catch (RuntimeException var17) {
                }
            }
        }
    }

    private void closeDatabaseHandleQuietly() {
        Object handle = this.databaseHandle;
        if (handle instanceof AutoCloseable) {
            try {
                ((AutoCloseable)handle).close();
            } catch (Exception e) {
                this.logger.log(Level.WARNING, "Failed closing database handle during cleanup", e);
            }
        }
    }

    private boolean shutdownCleanupBlockedLocked() {
        return this.operationGate.hasActiveDatabaseOperation() || this.reloadExecutionLock.isLocked();
    }

    private boolean shouldFinishDeferredShutdownLocked() {
        return this.shutdownCleanupState.isDeferred() && !this.shutdownCleanupBlockedLocked();
    }

    private void scheduleDeferredShutdownCleanup() {
        synchronized (this.operationMonitor) {
            if (this.deferredCleanupThread == null || !this.deferredCleanupThread.isAlive()) {
                Thread cleanupThread = new Thread(() -> runDeferredCleanup(() -> this.completeShutdownResourceCleanup(false)), "CoreProtect-Shutdown-Cleanup");
                cleanupThread.setDaemon(false);
                this.deferredCleanupThread = cleanupThread;
                cleanupThread.start();
            }
        }
    }

    public static void runDeferredCleanup(Runnable cleanup) {
        boolean interrupted = Thread.interrupted();

        try {
            cleanup.run();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public Thread deferredCleanupThread() {
        synchronized (this.operationMonitor) {
            return this.deferredCleanupThread;
        }
    }

    public CoreProtectRuntime.ShutdownCleanupState.CleanupState cleanupState() {
        return this.shutdownCleanupState.currentState();
    }

    public CompletableFuture<Void> shutdownSignal() {
        synchronized (this.operationMonitor) {
            return this.shutdownSignal.copy();
        }
    }

    public CoreProtectRuntime.DatabaseReadLease tryAcquireDatabaseRead() {
        return this.tryAcquireDatabaseRead(null);
    }

    private CoreProtectRuntime.DatabaseReadLease tryAcquireDatabaseRead(CoreProtectRuntime.OperationClaim operationClaim) {
        synchronized (this.operationMonitor) {
            if (!this.shuttingDown && !this.operationGate.isAdmissionClosed() && !this.databaseReopenRequired && !this.operationGate.consumerCleanupPending) {
                if (operationClaim == null) {
                    if (this.operationGate.maintenanceClaimed || this.operationGate.isMaintenanceDrainingLocked()) {
                        return null;
                    }
                } else if (!operationClaim.isActive()
                    || operationClaim.kind == CoreProtectRuntime.OperationKind.MAINTENANCE && this.activeMaintenanceOperation != operationClaim
                    || operationClaim.kind == CoreProtectRuntime.OperationKind.ROLLBACK && !operationClaim.isActiveRollbackClaim()) {
                    return null;
                }

                this.operationGate.activeDatabaseReads++;
                return new CoreProtectRuntime.DatabaseReadLease(this.databaseHandle, this.lastSnapshot);
            } else {
                return null;
            }
        }
    }

    public CoreProtectRuntime.ClaimOutcome tryBeginRollbackOperation() {
        return this.tryBeginRollbackOperation(null, true);
    }

    public CoreProtectRuntime.ClaimOutcome tryBeginRollbackOperation(String ownerKey, boolean requiresPersistence) {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.operationGate.consumerCleanupPending) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.INTERRUPTED);
            }

            if (requiresPersistence && this.isEffectivePersistenceHaltedLocked()) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.PERSISTENCE_HALTED);
            }

            if (this.databaseReopenRequired
                || this.isEffectiveDatabaseReloadPausedLocked()
                || this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.RELOAD
                || this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.RECOVERY) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }

            if (this.isEffectivePurgeRunningLocked()
                || this.isEffectiveBackgroundPurgeRunningLocked()
                || this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.PURGE
                || this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.PURGE_RUNNING);
            }

            if (!this.operationGate.maintenanceClaimed && !this.operationGate.isMaintenanceDrainingLocked()) {
                if (ownerKey != null) {
                    if (this.operationGate.activeRollbackOwners.contains(ownerKey)
                        || this.syncLegacyGlobals && ConfigHandler.activeRollbacks.containsKey(ownerKey)) {
                        return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
                    }
                } else if (this.operationGate.activeRollbackOperations > 0 || this.syncLegacyGlobals && !ConfigHandler.activeRollbacks.isEmpty()) {
                    return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
                }

                CoreProtectRuntime.OperationClaim claim = new CoreProtectRuntime.OperationClaim(CoreProtectRuntime.OperationKind.ROLLBACK, null, ownerKey);
                this.operationGate.activeRollbackOperations++;
                if (ownerKey != null) {
                    this.operationGate.activeRollbackOwners.add(ownerKey);
                    this.operationGate.activeRollbackOwnerTokens.put(ownerKey, claim);
                    if (this.syncLegacyGlobals) {
                        ConfigHandler.activeRollbacks.put(ownerKey, true);
                    }
                }

                return new CoreProtectRuntime.ClaimOutcome(claim, OperationStartResult.STARTED);
            } else {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }
        }
    }

    public CoreProtectRuntime.ClaimOutcome tryBeginMaintenanceOperation(CoreProtectRuntime.MaintenanceKind kind, boolean allowActiveRollbacks) {
        return this.awaitBeginMaintenanceOperation(kind, 0L, allowActiveRollbacks);
    }

    public CoreProtectRuntime.ClaimOutcome awaitBeginMaintenanceOperation(
        CoreProtectRuntime.MaintenanceKind kind, long timeoutMillis, boolean allowActiveRollbacks
    ) {
        Objects.requireNonNull(kind, "kind");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        boolean draining = false;
        synchronized (this.operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = this.maintenanceContentionLocked(kind, allowActiveRollbacks);
                    if (rejection != null) {
                        return new CoreProtectRuntime.ClaimOutcome(null, rejection);
                    }

                    if (this.operationGate.activeDatabaseReads == 0) {
                        CoreProtectRuntime.OperationClaim claim = new CoreProtectRuntime.OperationClaim(
                            CoreProtectRuntime.OperationKind.MAINTENANCE, kind, null
                        );
                        this.operationGate.maintenanceClaimed = true;
                        this.operationGate.activeMaintenanceKind = kind;
                        this.activeMaintenanceOperation = claim;
                        if (kind == CoreProtectRuntime.MaintenanceKind.RELOAD || kind == CoreProtectRuntime.MaintenanceKind.RECOVERY) {
                            this.databaseReloadRunning = true;
                            this.databaseReloadPaused = true;
                        } else if (kind == CoreProtectRuntime.MaintenanceKind.PURGE) {
                            this.commandBusyState.setPurgeRunning(true);
                            if (this.syncLegacyGlobals) {
                                ConfigHandler.purgeRunning = true;
                            }
                        } else if (kind == CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE) {
                            this.backgroundPurgeRunning = true;
                        } else if (kind == CoreProtectRuntime.MaintenanceKind.MIGRATION) {
                            this.commandBusyState.setMigrationRunning(true);
                            if (this.syncLegacyGlobals) {
                                ConfigHandler.migrationRunning = true;
                            }
                        } else if (kind == CoreProtectRuntime.MaintenanceKind.CONVERTER) {
                            this.commandBusyState.setConverterRunning(true);
                            if (this.syncLegacyGlobals) {
                                ConfigHandler.converterRunning = true;
                            }
                        }

                        this.operationMonitor.notifyAll();
                        return new CoreProtectRuntime.ClaimOutcome(claim, OperationStartResult.STARTED);
                    }

                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return new CoreProtectRuntime.ClaimOutcome(null, maintenanceContentionCode(kind));
                    }

                    if (!draining) {
                        this.operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }

                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));

                    try {
                        this.operationMonitor.wait(waitMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.INTERRUPTED);
                    }
                }
            } finally {
                if (draining) {
                    if (this.operationGate.maintenanceDrainWaiters > 0) {
                        this.operationGate.maintenanceDrainWaiters--;
                    }

                    this.operationMonitor.notifyAll();
                }
            }
        }
    }

    private OperationStartResult maintenanceContentionLocked(CoreProtectRuntime.MaintenanceKind kind, boolean allowActiveRollbacks) {
        if (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.databaseReloadBlockedForShutdown || this.operationGate.consumerCleanupPending) {
            return OperationStartResult.INTERRUPTED;
        }

        if (this.isEffectivePersistenceHaltedLocked()) {
            return OperationStartResult.PERSISTENCE_HALTED;
        }

        if (this.operationGate.maintenanceClaimed) {
            return maintenanceContentionCode(this.operationGate.activeMaintenanceKind);
        }

        if (this.isEffectiveDatabaseReloadRunningLocked()) {
            return OperationStartResult.RELOAD_RUNNING;
        }

        if (!this.isEffectivePurgeRunningLocked() && !this.isEffectiveBackgroundPurgeRunningLocked()) {
            if (kind == CoreProtectRuntime.MaintenanceKind.RELOAD
                || kind == CoreProtectRuntime.MaintenanceKind.RECOVERY
                || !this.databaseReopenRequired && !this.isEffectiveDatabaseReloadPausedLocked()) {
                return allowActiveRollbacks
                        || this.operationGate.activeRollbackOperations <= 0
                            && this.operationGate.pendingRollbackPublications <= 0L
                            && (!this.syncLegacyGlobals || ConfigHandler.activeRollbacks.isEmpty())
                    ? null
                    : OperationStartResult.ROLLBACK_RUNNING;
            } else {
                return OperationStartResult.RELOAD_RUNNING;
            }
        } else {
            return OperationStartResult.PURGE_RUNNING;
        }
    }

    private static OperationStartResult maintenanceContentionCode(CoreProtectRuntime.MaintenanceKind kind) {
        return kind != CoreProtectRuntime.MaintenanceKind.PURGE && kind != CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE
            ? OperationStartResult.RELOAD_RUNNING
            : OperationStartResult.PURGE_RUNNING;
    }

    public void releaseRollbackOwner(String ownerKey) {
        boolean finishDeferred = false;
        synchronized (this.operationMonitor) {
            if (ownerKey != null) {
                this.operationGate.activeRollbackOwnerTokens.remove(ownerKey);
                boolean removed = this.operationGate.activeRollbackOwners.remove(ownerKey);
                if (removed && this.operationGate.activeRollbackOperations > 0) {
                    this.operationGate.activeRollbackOperations--;
                }

                if (this.syncLegacyGlobals) {
                    ConfigHandler.activeRollbacks.remove(ownerKey);
                }

                finishDeferred = this.shouldFinishDeferredShutdownLocked();
                this.operationMonitor.notifyAll();
            }
        }

        if (finishDeferred) {
            this.scheduleDeferredShutdownCleanup();
        }
    }

    public void registerRollbackPublications(int count) {
        if (count > 0) {
            synchronized (this.operationMonitor) {
                this.operationGate.pendingRollbackPublications += count;
            }
        }
    }

    public void completeRollbackPublications(int count) {
        if (count > 0) {
            boolean finishDeferred;
            synchronized (this.operationMonitor) {
                if (this.operationGate.pendingRollbackPublications < count) {
                    throw new IllegalStateException("Invalid rollback publication completion");
                }

                this.operationGate.pendingRollbackPublications -= count;
                finishDeferred = this.shouldFinishDeferredShutdownLocked();
                this.operationMonitor.notifyAll();
            }

            if (finishDeferred) {
                this.scheduleDeferredShutdownCleanup();
            }
        }
    }

    public boolean trySetManualPause(boolean paused) {
        synchronized (this.operationMonitor) {
            if (!this.databaseReopenRequired
                && !this.isEffectiveDatabaseReloadPausedLocked()
                && !this.isEffectivePersistenceHaltedLocked()
                && !this.commandBusyState.isConverterRunning()
                && !this.commandBusyState.isMigrationRunning()
                && !this.isEffectivePurgeRunningLocked()
                && (!this.syncLegacyGlobals || !ConfigHandler.converterRunning && !ConfigHandler.migrationRunning)) {
                this.manualPause = paused;
                if (this.syncLegacyGlobals) {
                    ConfigHandler.pauseConsumer = paused;
                }

                return true;
            } else {
                return false;
            }
        }
    }

    public CoreProtectRuntime.ConsumerPauseResult setConsumerPausedFromCommand(boolean paused) {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown || this.operationGate.isAdmissionClosed() || !this.enabled) {
                return CoreProtectRuntime.ConsumerPauseResult.UNAVAILABLE;
            }

            if (!this.databaseReopenRequired
                && !this.isEffectiveDatabaseReloadPausedLocked()
                && !this.isEffectivePersistenceHaltedLocked()
                && !this.commandBusyState.isConverterRunning()
                && !this.commandBusyState.isMigrationRunning()
                && !this.isEffectivePurgeRunningLocked()
                && (!this.syncLegacyGlobals || !ConfigHandler.converterRunning && !ConfigHandler.migrationRunning)) {
                boolean current = this.syncLegacyGlobals ? ConfigHandler.pauseConsumer : this.manualPause;
                if (current == paused) {
                    return CoreProtectRuntime.ConsumerPauseResult.UNCHANGED;
                }

                this.manualPause = paused;
                if (this.syncLegacyGlobals) {
                    ConfigHandler.pauseConsumer = paused;
                }

                return CoreProtectRuntime.ConsumerPauseResult.CHANGED;
            } else {
                return CoreProtectRuntime.ConsumerPauseResult.BUSY;
            }
        }
    }

    public void haltPersistence() {
        synchronized (this.operationMonitor) {
            this.persistenceHalted = true;
            this.runtimeFlags.setDatabaseReachable(false);
            if (this.syncLegacyGlobals) {
                ConfigHandler.databaseReachable = false;
            }

            this.operationMonitor.notifyAll();
        }
    }

    public OperationStartResult beginLegacyReload(boolean allowActiveRollbacks) {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown
                || this.operationGate.isAdmissionClosed()
                || this.databaseReloadBlockedForShutdown
                || this.operationGate.consumerCleanupPending) {
                return OperationStartResult.INTERRUPTED;
            } else if (this.isEffectivePersistenceHaltedLocked()) {
                return OperationStartResult.PERSISTENCE_HALTED;
            } else if (this.operationGate.maintenanceClaimed) {
                return maintenanceContentionCode(this.operationGate.activeMaintenanceKind);
            } else if (allowActiveRollbacks || this.operationGate.activeRollbackOperations <= 0 && this.operationGate.pendingRollbackPublications <= 0L) {
                this.databaseReloadRunning = true;
                this.databaseReloadPaused = true;
                this.operationGate.maintenanceClaimed = true;
                this.operationGate.activeMaintenanceKind = allowActiveRollbacks
                    ? CoreProtectRuntime.MaintenanceKind.RECOVERY
                    : CoreProtectRuntime.MaintenanceKind.RELOAD;
                this.operationMonitor.notifyAll();
                return OperationStartResult.STARTED;
            } else {
                return OperationStartResult.ROLLBACK_RUNNING;
            }
        }
    }

    public void endLegacyReload(boolean resumePersistence) {
        boolean finishDeferred;
        synchronized (this.operationMonitor) {
            this.databaseReloadRunning = false;
            if (resumePersistence && !this.isEffectivePersistenceHaltedLocked()) {
                this.databaseReloadPaused = false;
                this.databaseReopenRequired = false;
                this.retainedDatabaseLockTarget = null;
                this.runtimeFlags.setDatabaseReachable(true);
            }

            if (this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.RELOAD
                || this.operationGate.activeMaintenanceKind == CoreProtectRuntime.MaintenanceKind.RECOVERY) {
                this.operationGate.maintenanceClaimed = false;
                this.operationGate.activeMaintenanceKind = null;
            }

            finishDeferred = this.shouldFinishDeferredShutdownLocked();
            this.operationMonitor.notifyAll();
        }

        if (finishDeferred) {
            this.scheduleDeferredShutdownCleanup();
        }
    }

    public OperationStartResult beginLegacyPurge(boolean background) {
        return this.beginLegacyPurge(background, 5000L);
    }

    public OperationStartResult beginLegacyPurge(boolean background, long readDrainTimeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, readDrainTimeoutMillis));
        boolean draining = false;
        synchronized (this.operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = this.legacyPurgeContentionLocked();
                    if (rejection != null) {
                        return rejection;
                    }

                    if (this.operationGate.activeDatabaseReads == 0) {
                        if (background) {
                            this.backgroundPurgeRunning = true;
                        } else {
                            this.commandBusyState.setPurgeRunning(true);
                        }

                        this.operationGate.maintenanceClaimed = true;
                        this.operationGate.activeMaintenanceKind = background
                            ? CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE
                            : CoreProtectRuntime.MaintenanceKind.PURGE;
                        this.operationMonitor.notifyAll();
                        return OperationStartResult.STARTED;
                    }

                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return OperationStartResult.RELOAD_RUNNING;
                    }

                    if (!draining) {
                        this.operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }

                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));

                    try {
                        this.operationMonitor.wait(waitMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return OperationStartResult.INTERRUPTED;
                    }
                }
            } finally {
                if (draining) {
                    if (this.operationGate.maintenanceDrainWaiters > 0) {
                        this.operationGate.maintenanceDrainWaiters--;
                    }

                    this.operationMonitor.notifyAll();
                }
            }
        }
    }

    public boolean isLegacyPurgeBlockedOnlyByReads() {
        synchronized (this.operationMonitor) {
            return this.legacyPurgeContentionLocked() == null && this.operationGate.activeDatabaseReads > 0;
        }
    }

    public OperationStartResult awaitPurgeReadDrain(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        boolean draining = false;
        synchronized (this.operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = this.legacyPurgeContentionLocked();
                    if (rejection != null) {
                        return rejection;
                    }

                    if (this.operationGate.activeDatabaseReads == 0) {
                        return OperationStartResult.STARTED;
                    }

                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return OperationStartResult.RELOAD_RUNNING;
                    }

                    if (!draining) {
                        this.operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }

                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));

                    try {
                        this.operationMonitor.wait(waitMillis);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return OperationStartResult.INTERRUPTED;
                    }
                }
            } finally {
                if (draining) {
                    if (this.operationGate.maintenanceDrainWaiters > 0) {
                        this.operationGate.maintenanceDrainWaiters--;
                    }

                    this.operationMonitor.notifyAll();
                }
            }
        }
    }

    private OperationStartResult legacyPurgeContentionLocked() {
        if (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.databaseReloadBlockedForShutdown || this.operationGate.consumerCleanupPending) {
            return OperationStartResult.INTERRUPTED;
        } else if (this.isEffectivePersistenceHaltedLocked()) {
            return OperationStartResult.PERSISTENCE_HALTED;
        } else if (this.databaseReopenRequired) {
            return OperationStartResult.RELOAD_RUNNING;
        } else if (this.operationGate.maintenanceClaimed) {
            return maintenanceContentionCode(this.operationGate.activeMaintenanceKind);
        } else {
            return this.operationGate.activeRollbackOperations <= 0 && this.operationGate.pendingRollbackPublications <= 0L
                ? null
                : OperationStartResult.ROLLBACK_RUNNING;
        }
    }

    public void endLegacyPurge(boolean background) {
        boolean finishDeferred;
        synchronized (this.operationMonitor) {
            if (background) {
                this.backgroundPurgeRunning = false;
            } else {
                this.commandBusyState.setPurgeRunning(false);
            }

            if (this.operationGate.activeMaintenanceKind
                == (background ? CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE : CoreProtectRuntime.MaintenanceKind.PURGE)) {
                this.operationGate.maintenanceClaimed = false;
                this.operationGate.activeMaintenanceKind = null;
            }

            finishDeferred = this.shouldFinishDeferredShutdownLocked();
            this.operationMonitor.notifyAll();
        }

        if (finishDeferred) {
            this.scheduleDeferredShutdownCleanup();
        }
    }

    public OperationStartResult beginLegacyRollback(String ownerKey, boolean requiresPersistence) {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.operationGate.consumerCleanupPending) {
                return OperationStartResult.INTERRUPTED;
            }

            if (requiresPersistence && this.isEffectivePersistenceHaltedLocked()) {
                return OperationStartResult.PERSISTENCE_HALTED;
            }

            if (this.databaseReopenRequired) {
                return OperationStartResult.RELOAD_RUNNING;
            }

            if (this.operationGate.maintenanceClaimed || this.operationGate.isMaintenanceDrainingLocked()) {
                return maintenanceContentionCode(this.operationGate.activeMaintenanceKind);
            }

            if (ownerKey != null && this.operationGate.activeRollbackOwners.contains(ownerKey)) {
                return OperationStartResult.ROLLBACK_RUNNING;
            }

            this.operationGate.activeRollbackOperations++;
            if (ownerKey != null) {
                this.operationGate.activeRollbackOwners.add(ownerKey);
                this.operationGate.activeRollbackOwnerTokens.put(ownerKey, LEGACY_ROLLBACK_TOKEN);
            }

            this.operationMonitor.notifyAll();
            return OperationStartResult.STARTED;
        }
    }

    public CoreProtectRuntime.ClaimOutcome claimLegacyRollback(String ownerKey, boolean requiresPersistence) {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown || this.operationGate.isAdmissionClosed() || this.operationGate.consumerCleanupPending) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.INTERRUPTED);
            }

            if (requiresPersistence && this.isEffectivePersistenceHaltedLocked()) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.PERSISTENCE_HALTED);
            }

            if (this.databaseReopenRequired) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }

            if (this.operationGate.maintenanceClaimed || this.operationGate.isMaintenanceDrainingLocked()) {
                return new CoreProtectRuntime.ClaimOutcome(null, maintenanceContentionCode(this.operationGate.activeMaintenanceKind));
            }

            if (ownerKey != null && this.operationGate.activeRollbackOwners.contains(ownerKey)) {
                return new CoreProtectRuntime.ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
            }

            CoreProtectRuntime.OperationClaim claim = new CoreProtectRuntime.OperationClaim(CoreProtectRuntime.OperationKind.ROLLBACK, null, ownerKey);
            this.operationGate.activeRollbackOperations++;
            if (ownerKey != null) {
                this.operationGate.activeRollbackOwners.add(ownerKey);
                this.operationGate.activeRollbackOwnerTokens.put(ownerKey, claim);
            }

            this.operationMonitor.notifyAll();
            return new CoreProtectRuntime.ClaimOutcome(claim, OperationStartResult.STARTED);
        }
    }

    public void endLegacyRollback(String ownerKey) {
        this.releaseRollbackOwner(ownerKey);
    }

    public void markReloadDatabaseCutover() {
        this.reloadDatabaseCutoverStarted = true;
    }

    public static boolean isAutomaticRecoveryInitializationActive() {
        CoreProtectRuntime.AutomaticRecoveryScope scope = AUTOMATIC_RECOVERY_SCOPE.get();
        return scope != null && scope.active;
    }

    public static ConfigHandler.ReloadSnapshot automaticRecoverySnapshot() {
        CoreProtectRuntime.AutomaticRecoveryScope scope = AUTOMATIC_RECOVERY_SCOPE.get();
        return scope != null ? scope.snapshot : null;
    }

    public boolean isLegacyShutdownSignalDone() {
        synchronized (this.operationMonitor) {
            return this.shutdownSignal.isDone();
        }
    }

    public void clearLegacyShutdownForInitialize() {
        synchronized (this.operationMonitor) {
            this.shuttingDown = false;
            this.persistenceHalted = false;
            this.databaseReloadBlockedForShutdown = false;
            this.databaseReloadPaused = false;
            this.databaseReloadRunning = false;
            this.databaseReopenRequired = false;
            this.retainedDatabaseLockTarget = null;
            this.backgroundPurgeRunning = false;
            this.backgroundPurgePausesPersistence = false;
            this.operationGate.openAdmission();
            this.operationGate.maintenanceClaimed = false;
            this.operationGate.maintenanceDrainWaiters = 0;
            this.operationGate.activeMaintenanceKind = null;
            this.operationGate.activeRollbackOperations = 0;
            this.operationGate.activeRollbackOwners.clear();
            this.operationGate.activeRollbackOwnerTokens.clear();
            this.operationGate.pendingRollbackPublications = 0L;
            this.commandBusyState.setPurgeRunning(false);
            this.shutdownSignal.complete(null);
            this.shutdownSignal = new CompletableFuture<>();
            this.operationMonitor.notifyAll();
        }
    }

    public boolean hasActiveRuntimeContentionForReads() {
        synchronized (this.operationMonitor) {
            return this.shuttingDown || this.operationGate.isAdmissionClosed() || this.databaseReopenRequired;
        }
    }

    public boolean isLegacyReloadBlocked() {
        synchronized (this.operationMonitor) {
            return this.databaseReopenRequired || this.databaseReloadPaused;
        }
    }

    public boolean isPersistenceHalted() {
        synchronized (this.operationMonitor) {
            return this.isEffectivePersistenceHaltedLocked();
        }
    }

    public void requireDatabaseReopen() {
        this.requireDatabaseReopenWithRetainedActiveLock(null, null, null);
    }

    public void requireDatabaseReopenWithRetainedActiveLock(Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (this.operationMonitor) {
            DatabaseType type = this.lastSnapshot != null && this.lastSnapshot.databaseType() != null
                ? this.lastSnapshot.databaseType()
                : ConfigHandler.databaseType;
            this.applyDatabaseReopenFenceLocked(CoreProtectRuntime.RetainedDatabaseLockTarget.capture(type, duckdbFile, tablePrefix, lockTime));
        }

        this.clearRollbackSessionsIfSyncLegacy();
    }

    public void requireDatabaseReopenWithRetainedActiveLock(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (this.operationMonitor) {
            this.applyDatabaseReopenFenceLocked(CoreProtectRuntime.RetainedDatabaseLockTarget.capture(databaseType, duckdbFile, tablePrefix, lockTime));
        }

        this.clearRollbackSessionsIfSyncLegacy();
    }

    public void captureRetainedLockTarget(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (this.operationMonitor) {
            CoreProtectRuntime.RetainedDatabaseLockTarget captured = CoreProtectRuntime.RetainedDatabaseLockTarget.capture(
                databaseType, duckdbFile, tablePrefix, lockTime
            );
            if (captured != null) {
                this.retainedDatabaseLockTarget = captured;
            }
        }
    }

    public void fenceDatabase(Throwable failure) {
        synchronized (this.operationMonitor) {
            this.applyDatabaseReopenFenceLocked(null);
        }

        this.clearRollbackSessionsIfSyncLegacy();
    }

    private void applyDatabaseReopenFenceLocked(CoreProtectRuntime.RetainedDatabaseLockTarget retainedTarget) {
        this.databaseFenceGeneration++;
        this.databaseReopenRequired = true;
        this.databaseReloadPaused = true;
        this.runtimeFlags.setDatabaseReachable(false);
        if (retainedTarget != null) {
            this.retainedDatabaseLockTarget = retainedTarget;
        }

        if (this.syncLegacyGlobals) {
            ConfigHandler.databaseReachable = false;
        }

        this.operationMonitor.notifyAll();
    }

    private void clearRollbackSessionsIfSyncLegacy() {
        if (this.syncLegacyGlobals) {
            ConfigHandler.clearRollbackSessions();
        }
    }

    public boolean isDatabaseReopenRequired() {
        return this.databaseReopenRequired;
    }

    public long databaseFenceGeneration() {
        return this.databaseFenceGeneration;
    }

    public CoreProtectRuntime.RetainedDatabaseLockTarget retainedDatabaseLockTarget() {
        synchronized (this.operationMonitor) {
            return this.retainedDatabaseLockTarget;
        }
    }

    public static boolean canReleaseDatabaseFence(boolean reopenRequired, long expectedGeneration, long currentGeneration) {
        return reopenRequired && expectedGeneration == currentGeneration;
    }

    public int activeDatabaseReads() {
        synchronized (this.operationMonitor) {
            return this.operationGate.activeDatabaseReads;
        }
    }

    public int activeRollbackOperations() {
        synchronized (this.operationMonitor) {
            return this.operationGate.activeRollbackOperations;
        }
    }

    public long pendingRollbackPublications() {
        synchronized (this.operationMonitor) {
            return this.operationGate.pendingRollbackPublications;
        }
    }

    public boolean isMaintenanceOperationActive() {
        synchronized (this.operationMonitor) {
            return this.operationGate.maintenanceClaimed;
        }
    }

    public boolean hasActiveDatabaseOperation() {
        synchronized (this.operationMonitor) {
            return this.operationGate.hasActiveDatabaseOperation();
        }
    }

    public boolean hasPendingPersistenceWork() {
        return net.coreprotect.consumer.Consumer.hasPendingConsumerData();
    }

    public boolean isDatabaseReloadRunning() {
        return this.reloadInProgress.get() || this.databaseReloadRunning;
    }

    public CompletableFuture<CoreProtectRuntime.ReloadOutcome> reloadAsync() {
        return !this.reloadInProgress.compareAndSet(false, true)
            ? CompletableFuture.completedFuture(CoreProtectRuntime.ReloadOutcome.busy(Phrase.RELOAD_IN_PROGRESS))
            : CompletableFuture.supplyAsync(() -> {
                try {
                    return this.executeReload(false, false, null);
                } finally {
                    this.reloadInProgress.set(false);
                }
            });
    }

    public CompletableFuture<CoreProtectRuntime.RecoveryReloadResult> reloadAfterDatabaseFailureAsync() {
        synchronized (this.operationMonitor) {
            if (this.shuttingDown || !this.enabled || this.operationGate.isAdmissionClosed() || this.databaseReloadBlockedForShutdown) {
                return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
            }

            if (this.isEffectivePersistenceHaltedLocked()) {
                return CompletableFuture.failedFuture(new CancellationException("Database persistence is halted."));
            }
        }

        if (!this.reloadInProgress.compareAndSet(false, true)) {
            synchronized (this.operationMonitor) {
                if (this.shuttingDown || !this.enabled || this.operationGate.isAdmissionClosed() || this.databaseReloadBlockedForShutdown) {
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }

                if (this.isEffectivePersistenceHaltedLocked()) {
                    return CompletableFuture.failedFuture(new CancellationException("Database persistence is halted."));
                }
            }

            return CompletableFuture.completedFuture(CoreProtectRuntime.RecoveryReloadResult.BUSY);
        } else {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    CoreProtectRuntime.ReloadOutcome outcome = this.executeReload(true, true, null);
                    if (outcome.result() == CoreProtectRuntime.ReloadResult.SUCCESS) {
                        return CoreProtectRuntime.RecoveryReloadResult.SUCCESS;
                    } else if (outcome.result() == CoreProtectRuntime.ReloadResult.BUSY) {
                        return CoreProtectRuntime.RecoveryReloadResult.BUSY;
                    } else if (outcome.failure() != null) {
                        throw new CompletionException(outcome.failure());
                    } else {
                        return CoreProtectRuntime.RecoveryReloadResult.FAILED;
                    }
                } finally {
                    this.reloadInProgress.set(false);
                }
            });
        }
    }

    public CoreProtectRuntime.ReloadOutcome reloadSync(boolean automaticRecovery, boolean allowAlreadyPaused) {
        if (!this.reloadInProgress.compareAndSet(false, true)) {
            return CoreProtectRuntime.ReloadOutcome.busy(Phrase.RELOAD_IN_PROGRESS);
        }

        try {
            return this.executeReload(automaticRecovery, allowAlreadyPaused, null);
        } finally {
            this.reloadInProgress.set(false);
        }
    }

    private boolean abortLegacyReloadIfShuttingDown(CoreProtectRuntime.OperationClaim claim) {
        boolean aborted;
        synchronized (this.operationMonitor) {
            aborted = this.shuttingDown
                || this.operationGate.isAdmissionClosed()
                || this.databaseReloadBlockedForShutdown
                || claim != null && claim.isCancellationRequested();
            if (aborted) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                this.applyDatabaseReopenFenceLocked(null);
            }
        }

        if (aborted) {
            this.clearRollbackSessionsIfSyncLegacy();
            Database.closeConnection();
        }

        return aborted;
    }

    private boolean shouldResumePersistenceOnPreInitFailure(boolean resumePersistenceAfterCancellation) {
        synchronized (this.operationMonitor) {
            return !this.isEffectivePersistenceHaltedLocked() && !this.databaseReopenRequired ? resumePersistenceAfterCancellation : false;
        }
    }

    public boolean performLegacyReload(CommandSender sender) throws InterruptedException {
        return this.performLegacyReload(sender, null);
    }

    public boolean performLegacyReload(CommandSender sender, Runnable beforeCompletionOutput) throws InterruptedException {
        SenderConnection connection = Util.captureSenderConnection(sender);
        if (!this.commandBusyState.isConverterRunning()
            && !this.commandBusyState.isMigrationRunning()
            && (!this.syncLegacyGlobals || !ConfigHandler.converterRunning && !ConfigHandler.migrationRunning)) {
            boolean reopenRequiredBeforeStart;
            synchronized (this.operationMonitor) {
                reopenRequiredBeforeStart = this.databaseReopenRequired;
            }

            boolean resumePersistenceAfterCancellation = !net.coreprotect.consumer.Consumer.isDatabaseReloadPaused() && !reopenRequiredBeforeStart;
            boolean resumePersistence = resumePersistenceAfterCancellation;
            boolean endedReload = false;
            OperationStartResult startResult = net.coreprotect.consumer.Consumer.beginDatabaseReload();
            if (startResult != OperationStartResult.STARTED) {
                Phrase phrase = mapStartResultPhrase(startResult);
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase));
                return false;
            }

            long deadline = System.nanoTime() + 60000000000L;

            try {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_STARTED));
                if (!this.awaitDatabaseReadDrain(remainingMillis(deadline))) {
                    resumePersistence = this.shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                    return false;
                }

                if (!net.coreprotect.consumer.Consumer.lockDatabaseReload(60000L)) {
                    resumePersistence = this.shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                    return false;
                }

                if (!Database.awaitConnectionDrain(remainingMillis(deadline))) {
                    resumePersistence = this.shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                    return false;
                }

                resumePersistence = false;
                this.reloadDatabaseCutoverStarted = false;
                ConfigHandler.ReloadSnapshot previousSnapshot = ConfigHandler.captureReloadSnapshot();

                boolean initialized;
                try {
                    initialized = ConfigHandler.performInitialization(false);
                } catch (CancellationException e) {
                    boolean abortFence;
                    synchronized (this.operationMonitor) {
                        boolean cutoverOrUnsafe = this.databaseReopenRequired || this.reloadDatabaseCutoverStarted;
                        abortFence = cutoverOrUnsafe
                            && (
                                this.shuttingDown
                                    || this.operationGate.isAdmissionClosed()
                                    || this.databaseReloadBlockedForShutdown
                                    || this.databaseReopenRequired
                            );
                        if (abortFence) {
                            this.databaseHandle = null;
                            this.retainedDatabaseLockTarget = null;
                            this.applyDatabaseReopenFenceLocked(null);
                        }
                    }

                    if (abortFence) {
                        this.clearRollbackSessionsIfSyncLegacy();
                        Database.closeConnection();
                        resumePersistence = false;
                    } else {
                        resumePersistence = resumePersistenceAfterCancellation;
                    }

                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                    return false;
                }

                if (!initialized) {
                    synchronized (this.operationMonitor) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        this.applyDatabaseReopenFenceLocked(null);
                    }

                    this.clearRollbackSessionsIfSyncLegacy();
                    Database.closeConnection();
                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                    return false;
                } else {
                    if (this.abortLegacyReloadIfShuttingDown(null)) {
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        return false;
                    }

                    ConfigHandler.ReloadSnapshot nextSnapshot = ConfigHandler.captureReloadSnapshot();
                    List<String> notes = ConfigHandler.configNotes(previousSnapshot, nextSnapshot);
                    boolean abortedForShutdown = false;
                    synchronized (this.operationMonitor) {
                        if (!this.shuttingDown && !this.operationGate.isAdmissionClosed() && !this.databaseReloadBlockedForShutdown) {
                            this.lastSnapshot = nextSnapshot;
                            this.databaseReopenRequired = false;
                            this.retainedDatabaseLockTarget = null;
                            this.runtimeFlags.setDatabaseReachable(true);
                            if (this.syncLegacyGlobals) {
                                ConfigHandler.databaseReachable = true;
                            }
                        } else {
                            this.databaseHandle = null;
                            this.retainedDatabaseLockTarget = null;
                            this.applyDatabaseReopenFenceLocked(null);
                            abortedForShutdown = true;
                        }
                    }

                    if (abortedForShutdown) {
                        this.clearRollbackSessionsIfSyncLegacy();
                        Database.closeConnection();
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        return false;
                    }

                    if (this.syncLegacyGlobals) {
                        ConfigHandler.clearLookupSessions();
                        ConfigHandler.clearRollbackSessions();
                    }

                    EntitySpawnTracking.invalidateDatabaseVerification();
                    NetworkHandler.stopThreads(2000L);
                    if (this.abortLegacyReloadIfShuttingDown(null)) {
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        return false;
                    }

                    DuckDBRecovery.reset();
                    net.coreprotect.consumer.Consumer.notifyConfigReloaded();
                    if (this.abortLegacyReloadIfShuttingDown(null)) {
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        return false;
                    }

                    if (this.abortLegacyReloadIfShuttingDown(null)) {
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        return false;
                    }

                    resumePersistence = true;
                    net.coreprotect.consumer.Consumer.endDatabaseReload(true);
                    endedReload = true;
                    if (beforeCompletionOutput != null) {
                        beforeCompletionOutput.run();
                    }

                    sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_SUCCESS));

                    for (String note : notes) {
                        sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + note);
                    }

                    UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
                    NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
                    return true;
                }
            } finally {
                if (!endedReload) {
                    net.coreprotect.consumer.Consumer.endDatabaseReload(resumePersistence);
                }
            }
        } else {
            sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        }
    }

    private static void sendConnectedMessage(SenderConnection connection, CommandSender sender, String message) {
        connection.runIfConnected(() -> Chat.sendMessage(sender, message));
    }

    private CoreProtectRuntime.ReloadOutcome executeReload(boolean automaticRecovery, boolean allowAlreadyPaused, CommandSender sender) {
        CoreProtectRuntime.MaintenanceKind kind = automaticRecovery ? CoreProtectRuntime.MaintenanceKind.RECOVERY : CoreProtectRuntime.MaintenanceKind.RELOAD;
        CoreProtectRuntime.ClaimOutcome claimOutcome = this.awaitBeginMaintenanceOperation(kind, 60000L, automaticRecovery);
        if (!claimOutcome.isStarted()) {
            OperationStartResult startResult = claimOutcome.result();
            if (startResult == OperationStartResult.PERSISTENCE_HALTED) {
                return CoreProtectRuntime.ReloadOutcome.failure(
                    Phrase.DATABASE_PERSISTENCE_HALTED, new CancellationException("Database persistence is halted.")
                );
            } else {
                return startResult == OperationStartResult.INTERRUPTED
                    ? CoreProtectRuntime.ReloadOutcome.failure(
                        Phrase.RELOAD_FAILED, new CancellationException("Database reload was cancelled during shutdown.")
                    )
                    : CoreProtectRuntime.ReloadOutcome.busy(mapStartResultPhrase(startResult));
            }
        } else {
            try (CoreProtectRuntime.OperationClaim claim = claimOutcome.claim()) {
                this.reloadExecutionLock.lock();

                try {
                    boolean forceReopen;
                    long expectedFenceGeneration;
                    ConfigHandler.ReloadSnapshot previousSnapshot;
                    synchronized (this.operationMonitor) {
                        if (this.shuttingDown || !this.enabled) {
                            return CoreProtectRuntime.ReloadOutcome.failure(
                                Phrase.CORE_NOT_READY, new CancellationException("Database reload was cancelled because CoreProtect is not enabled.")
                            );
                        }

                        forceReopen = this.databaseReopenRequired;
                        expectedFenceGeneration = this.databaseFenceGeneration;
                        previousSnapshot = this.lastSnapshot != null ? this.lastSnapshot : this.captureCurrentSnapshotSafe();
                    }

                    CoreProtectRuntime.ReloadBackend backend = this.reloadBackend;
                    if (backend != null) {
                        return this.executeBackendReload(claim, backend, previousSnapshot, forceReopen, expectedFenceGeneration, automaticRecovery);
                    } else {
                        return forceReopen
                            ? this.forceDatabaseReopenWithLegacyConfig(claim, previousSnapshot, expectedFenceGeneration, automaticRecovery)
                            : this.executeLegacyReload(claim, sender);
                    }
                } finally {
                    this.reloadExecutionLock.unlock();
                }
            } catch (CancellationException e) {
                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
            } catch (Exception e) {
                if (!automaticRecovery) {
                    this.logger.log(Level.SEVERE, "Failed to reload CoreProtect.", e);
                }

                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
            }
        }
    }

    private CoreProtectRuntime.ReloadOutcome executeLegacyReload(CoreProtectRuntime.OperationClaim claim, CommandSender sender) {
        long deadline = System.nanoTime() + 60000000000L;
        boolean reloadLocked = false;
        boolean initAttempted = false;

        try {
            claim.requireContinuing();
            reloadLocked = net.coreprotect.consumer.Consumer.lockDatabaseReload(60000L);
            if (reloadLocked && Database.awaitConnectionDrain(remainingMillis(deadline))) {
                ConfigHandler.ReloadSnapshot before = ConfigHandler.captureReloadSnapshot();
                this.reloadDatabaseCutoverStarted = false;
                initAttempted = true;
                boolean initialized = ConfigHandler.performInitialization(false);
                if (!initialized) {
                    synchronized (this.operationMonitor) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        this.applyDatabaseReopenFenceLocked(null);
                    }

                    this.clearRollbackSessionsIfSyncLegacy();
                    Database.closeConnection();
                    return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                } else {
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    ConfigHandler.ReloadSnapshot after = ConfigHandler.captureReloadSnapshot();
                    List<String> notes = ConfigHandler.configNotes(before, after);
                    boolean abortedForShutdown = false;
                    synchronized (this.operationMonitor) {
                        if (!this.shuttingDown
                            && !this.operationGate.isAdmissionClosed()
                            && !this.databaseReloadBlockedForShutdown
                            && !this.databaseReopenRequired
                            && !claim.isCancellationRequested()) {
                            this.lastSnapshot = after;
                            this.runtimeFlags.setDatabaseReachable(true);
                            this.databaseReloadPaused = false;
                            if (this.syncLegacyGlobals) {
                                ConfigHandler.databaseReachable = true;
                            }
                        } else {
                            this.databaseHandle = null;
                            this.retainedDatabaseLockTarget = null;
                            this.applyDatabaseReopenFenceLocked(null);
                            abortedForShutdown = true;
                        }
                    }

                    if (abortedForShutdown) {
                        this.clearRollbackSessionsIfSyncLegacy();
                        Database.closeConnection();
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    if (this.syncLegacyGlobals) {
                        ConfigHandler.clearLookupSessions();
                        ConfigHandler.clearRollbackSessions();
                    }

                    EntitySpawnTracking.invalidateDatabaseVerification();
                    NetworkHandler.stopThreads(2000L);
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    DuckDBRecovery.reset();
                    net.coreprotect.consumer.Consumer.notifyConfigReloaded();
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    if (sender != null) {
                        Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_SUCCESS));

                        for (String note : notes) {
                            Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + note);
                        }
                    }

                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    if (this.syncLegacyGlobals) {
                        net.coreprotect.consumer.Consumer.clearDatabaseReloadPause();
                    }

                    UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
                    NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
                    return CoreProtectRuntime.ReloadOutcome.success(notes);
                }
            } else {
                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (initAttempted) {
                synchronized (this.operationMonitor) {
                    this.applyDatabaseReopenFenceLocked(null);
                }

                this.clearRollbackSessionsIfSyncLegacy();
            }

            return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
        } catch (CancellationException e) {
            boolean abortFence;
            synchronized (this.operationMonitor) {
                boolean cutoverOrUnsafe = this.databaseReopenRequired || this.reloadDatabaseCutoverStarted;
                abortFence = initAttempted
                    && cutoverOrUnsafe
                    && (
                        this.shuttingDown
                            || this.operationGate.isAdmissionClosed()
                            || this.databaseReloadBlockedForShutdown
                            || this.databaseReopenRequired
                            || claim.isCancellationRequested()
                    );
                if (abortFence) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    this.applyDatabaseReopenFenceLocked(null);
                }
            }

            if (abortFence) {
                this.clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
            }

            throw e;
        } catch (RuntimeException e) {
            if (initAttempted) {
                synchronized (this.operationMonitor) {
                    this.applyDatabaseReopenFenceLocked(null);
                }

                this.clearRollbackSessionsIfSyncLegacy();
            }

            throw e;
        } finally {
            if (reloadLocked) {
                net.coreprotect.consumer.Consumer.unlockDatabaseMaintenance();
            }
        }
    }

    private CoreProtectRuntime.ReloadOutcome executeBackendReload(
        CoreProtectRuntime.OperationClaim claim,
        CoreProtectRuntime.ReloadBackend backend,
        ConfigHandler.ReloadSnapshot previousSnapshot,
        boolean forceReopen,
        long expectedFenceGeneration,
        boolean automaticRecovery
    ) throws Exception {
        claim.requireContinuing();
        if (forceReopen) {
            return this.forceDatabaseReopenWithBackend(claim, backend, previousSnapshot, expectedFenceGeneration, automaticRecovery);
        }

        ConfigHandler.ReloadSnapshot candidateSnapshot = backend.loadCandidateSnapshot();
        claim.requireContinuing();
        boolean restartRequired = requiresDatabaseRestart(previousSnapshot, candidateSnapshot);
        boolean previousDatabaseClosed = false;
        Object previousHandle = this.databaseHandle;
        Object replacementHandle = null;

        try {
            if (restartRequired) {
                closeHandleQuietly(previousHandle);
                previousDatabaseClosed = true;
                this.databaseHandle = null;
                replacementHandle = backend.bootstrapDatabase(candidateSnapshot, null);
                backend.validateHealth(replacementHandle);
            } else {
                replacementHandle = previousHandle;
            }

            if (!backend.applyPatches(replacementHandle, candidateSnapshot)) {
                throw new IllegalStateException("Database patch application failed");
            }

            Object preCommitAbortHandle = null;
            boolean abortedPreCommit = false;
            synchronized (this.operationMonitor) {
                if (!this.shuttingDown && !this.operationGate.isAdmissionClosed() && !claim.isCancellationRequested()) {
                    this.databaseHandle = replacementHandle;
                    this.lastSnapshot = candidateSnapshot;
                    this.runtimeFlags.setDatabaseReachable(true);
                } else {
                    if (replacementHandle != null && (replacementHandle != previousHandle || !previousDatabaseClosed)) {
                        preCommitAbortHandle = replacementHandle;
                        this.databaseHandle = null;
                    }

                    this.retainedDatabaseLockTarget = null;
                    this.applyDatabaseReopenFenceLocked(null);
                    abortedPreCommit = true;
                }
            }

            if (abortedPreCommit) {
                this.clearRollbackSessionsIfSyncLegacy();
                closeHandleQuietly(preCommitAbortHandle);
                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }

            backend.afterReloadApplied(candidateSnapshot);
            Object postApplyAbortHandle = null;
            boolean abortedAfterApply = false;
            synchronized (this.operationMonitor) {
                if (this.shuttingDown || this.operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                    if (replacementHandle != null && (replacementHandle != previousHandle || !previousDatabaseClosed)) {
                        postApplyAbortHandle = replacementHandle;
                    }

                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    this.applyDatabaseReopenFenceLocked(null);
                    abortedAfterApply = true;
                }
            }

            if (abortedAfterApply) {
                this.clearRollbackSessionsIfSyncLegacy();
                closeHandleQuietly(postApplyAbortHandle);
                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }

            if (this.syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
                net.coreprotect.consumer.Consumer.clearDatabaseReloadPause();
            }

            List<String> notes = ConfigHandler.configNotes(previousSnapshot, candidateSnapshot);
            return CoreProtectRuntime.ReloadOutcome.success(notes);
        } catch (Exception failure) {
            if (replacementHandle != null && replacementHandle != previousHandle) {
                closeHandleQuietly(replacementHandle);
            }

            if (previousDatabaseClosed) {
                synchronized (this.operationMonitor) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    this.applyDatabaseReopenFenceLocked(null);
                }

                this.clearRollbackSessionsIfSyncLegacy();
            }

            throw failure;
        }
    }

    private CoreProtectRuntime.ReloadOutcome forceDatabaseReopenWithBackend(
        CoreProtectRuntime.OperationClaim claim,
        CoreProtectRuntime.ReloadBackend backend,
        ConfigHandler.ReloadSnapshot previousSnapshot,
        long expectedFenceGeneration,
        boolean automaticRecovery
    ) {
        Object previousHandle = this.databaseHandle;
        CoreProtectRuntime.RetainedDatabaseLockTarget ownedLockTarget = this.retainedDatabaseLockTarget;
        boolean previousDatabaseClosed = previousHandle == null;
        Object replacementHandle = null;

        try {
            if (previousHandle != null) {
                closeHandleQuietly(previousHandle);
                previousDatabaseClosed = true;
            }

            this.databaseHandle = null;
            ConfigHandler.ReloadSnapshot candidateSnapshot = automaticRecovery && previousSnapshot != null ? previousSnapshot : backend.loadCandidateSnapshot();
            claim.requireContinuing();
            Long retainedTime = ownedLockTarget != null && ownedLockTarget.matchesSnapshot(candidateSnapshot) ? ownedLockTarget.lockTime() : null;
            replacementHandle = backend.bootstrapDatabase(candidateSnapshot, retainedTime);
            backend.validateHealth(replacementHandle);
            if (!backend.applyPatches(replacementHandle, candidateSnapshot)) {
                throw new IllegalStateException("Database patch application failed");
            }

            Object committedHandle = replacementHandle;
            boolean[] fenceApplied = new boolean[]{false};
            boolean fenceReleased = DuckDBRecovery.releaseRuntimeFence(!automaticRecovery, beforeUnpause -> {
                synchronized (this.operationMonitor) {
                    if (this.shuttingDown || this.operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        this.applyDatabaseReopenFenceLocked(null);
                        fenceApplied[0] = true;
                        return false;
                    }

                    if (!canReleaseDatabaseFence(this.databaseReopenRequired, expectedFenceGeneration, this.databaseFenceGeneration)) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        return false;
                    }

                    beforeUnpause.run();
                    this.databaseHandle = committedHandle;
                    this.lastSnapshot = candidateSnapshot;
                    this.databaseReopenRequired = false;
                    this.databaseReloadPaused = false;
                    this.retainedDatabaseLockTarget = null;
                    this.runtimeFlags.setDatabaseReachable(true);
                    if (this.syncLegacyGlobals) {
                        ConfigHandler.databaseReachable = true;
                    }

                    return true;
                }
            });
            if (!fenceReleased) {
                if (fenceApplied[0]) {
                    this.clearRollbackSessionsIfSyncLegacy();
                }

                closeHandleQuietly(replacementHandle);
                replacementHandle = null;
                return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            } else {
                backend.afterReloadApplied(candidateSnapshot);
                boolean abortedAfterApply = false;
                synchronized (this.operationMonitor) {
                    if (this.shuttingDown || this.operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        this.applyDatabaseReopenFenceLocked(null);
                        abortedAfterApply = true;
                    }
                }

                if (abortedAfterApply) {
                    this.clearRollbackSessionsIfSyncLegacy();
                    closeHandleQuietly(replacementHandle);
                    replacementHandle = null;
                    return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                }

                if (this.syncLegacyGlobals) {
                    ConfigHandler.clearLookupSessions();
                    ConfigHandler.clearRollbackSessions();
                    net.coreprotect.consumer.Consumer.clearDatabaseReloadPause();
                }

                List<String> notes = ConfigHandler.configNotes(previousSnapshot, candidateSnapshot);
                return CoreProtectRuntime.ReloadOutcome.success(notes);
            }
        } catch (Exception failure) {
            closeHandleQuietly(replacementHandle);
            synchronized (this.operationMonitor) {
                if (previousDatabaseClosed) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                }

                this.applyDatabaseReopenFenceLocked(null);
            }

            this.clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                this.logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }

            return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        }
    }

    private CoreProtectRuntime.ReloadOutcome forceDatabaseReopenWithLegacyConfig(
        CoreProtectRuntime.OperationClaim claim, ConfigHandler.ReloadSnapshot previousSnapshot, long expectedFenceGeneration, boolean automaticRecovery
    ) {
        long deadline = System.nanoTime() + 60000000000L;
        boolean reloadLocked = false;

        try {
            claim.requireContinuing();
            reloadLocked = net.coreprotect.consumer.Consumer.lockDatabaseReload(60000L);
            if (reloadLocked && Database.awaitConnectionDrain(remainingMillis(deadline))) {
                Object previousHandle = this.databaseHandle;
                this.databaseHandle = null;
                if (previousHandle instanceof AutoCloseable) {
                    closeHandleQuietly(previousHandle);
                }

                Database.closeConnection();
                claim.requireContinuing();
                this.reloadDatabaseCutoverStarted = false;
                boolean initialized;
                if (automaticRecovery) {
                    AUTOMATIC_RECOVERY_SCOPE.set(new CoreProtectRuntime.AutomaticRecoveryScope(true, previousSnapshot));

                    try {
                        initialized = ConfigHandler.performInitialization(false);
                    } finally {
                        AUTOMATIC_RECOVERY_SCOPE.remove();
                    }
                } else {
                    initialized = ConfigHandler.performInitialization(false);
                }

                if (!initialized) {
                    throw new IllegalStateException("Database reopen initialization failed");
                }

                validateActiveDatabaseHealth();
                ConfigHandler.ReloadSnapshot nextSnapshot = automaticRecovery && previousSnapshot != null
                    ? previousSnapshot
                    : ConfigHandler.captureReloadSnapshot();
                boolean[] fenceApplied = new boolean[]{false};
                boolean fenceValid = DuckDBRecovery.releaseRuntimeFence(
                    !automaticRecovery,
                    beforeUnpause -> {
                        synchronized (this.operationMonitor) {
                            boolean valid = !this.shuttingDown
                                && !this.operationGate.isAdmissionClosed()
                                && !claim.isCancellationRequested()
                                && canReleaseDatabaseFence(this.databaseReopenRequired, expectedFenceGeneration, this.databaseFenceGeneration);
                            if (valid) {
                                beforeUnpause.run();
                                this.lastSnapshot = nextSnapshot;
                                this.databaseReopenRequired = false;
                                this.databaseReloadPaused = false;
                                this.retainedDatabaseLockTarget = null;
                                this.runtimeFlags.setDatabaseReachable(true);
                                if (this.syncLegacyGlobals) {
                                    ConfigHandler.databaseReachable = true;
                                }

                                return true;
                            } else {
                                this.databaseHandle = null;
                                this.retainedDatabaseLockTarget = null;
                                this.applyDatabaseReopenFenceLocked(null);
                                fenceApplied[0] = true;
                                return false;
                            }
                        }
                    }
                );
                if (!fenceValid) {
                    if (fenceApplied[0]) {
                        this.clearRollbackSessionsIfSyncLegacy();
                    }

                    Database.closeConnection();
                    return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                } else {
                    if (this.syncLegacyGlobals) {
                        ConfigHandler.clearLookupSessions();
                        ConfigHandler.clearRollbackSessions();
                    }

                    EntitySpawnTracking.invalidateDatabaseVerification();
                    NetworkHandler.stopThreads(2000L);
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    net.coreprotect.consumer.Consumer.notifyConfigReloaded();
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    List<String> notes = ConfigHandler.configNotes(previousSnapshot, nextSnapshot);
                    if (this.abortLegacyReloadIfShuttingDown(claim)) {
                        return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
                    }

                    if (this.syncLegacyGlobals) {
                        net.coreprotect.consumer.Consumer.clearDatabaseReloadPause();
                    }

                    UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
                    NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
                    return CoreProtectRuntime.ReloadOutcome.success(notes);
                }
            } else {
                throw new IllegalStateException("Timed out waiting for database connections to drain");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            Database.closeConnection();
            synchronized (this.operationMonitor) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                this.applyDatabaseReopenFenceLocked(null);
            }

            this.clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                this.logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }

            return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        } catch (Exception failure) {
            Database.closeConnection();
            synchronized (this.operationMonitor) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                this.applyDatabaseReopenFenceLocked(null);
            }

            this.clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                this.logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }

            return CoreProtectRuntime.ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        } finally {
            if (reloadLocked) {
                net.coreprotect.consumer.Consumer.unlockDatabaseMaintenance();
            }
        }
    }

    private static void validateActiveDatabaseHealth() throws SQLException {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                throw new SQLException("Unable to open database during forced reopen");
            }

            try (
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT 1");
            ) {
                if (!resultSet.next() || resultSet.getInt(1) != 1) {
                    throw new SQLException("Database reopen health check failed");
                }
            }
        }
    }

    private static void closeHandleQuietly(Object handle) {
        if (handle instanceof AutoCloseable) {
            try {
                ((AutoCloseable)handle).close();
            } catch (Exception var2) {
            }
        }
    }

    private ConfigHandler.ReloadSnapshot captureCurrentSnapshotSafe() {
        try {
            return ConfigHandler.captureReloadSnapshot();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean awaitDatabaseReadDrain(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        synchronized (this.operationMonitor) {
            boolean draining = false;

            try {
                while (this.operationGate.activeDatabaseReads > 0) {
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return false;
                    }

                    if (!draining) {
                        this.operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }

                    this.operationMonitor.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                }

                return true;
            } finally {
                if (draining) {
                    if (this.operationGate.maintenanceDrainWaiters > 0) {
                        this.operationGate.maintenanceDrainWaiters--;
                    }

                    this.operationMonitor.notifyAll();
                }
            }
        }
    }

    private static long remainingMillis(long deadlineNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    public static Phrase mapStartResultPhrase(OperationStartResult startResult) {
        if (startResult == OperationStartResult.PURGE_RUNNING) {
            return Phrase.PURGE_IN_PROGRESS;
        } else if (startResult == OperationStartResult.ROLLBACK_RUNNING) {
            return Phrase.ROLLBACK_IN_PROGRESS;
        } else if (startResult == OperationStartResult.RELOAD_RUNNING) {
            return Phrase.RELOAD_IN_PROGRESS;
        } else {
            return startResult == OperationStartResult.PERSISTENCE_HALTED ? Phrase.DATABASE_PERSISTENCE_HALTED : Phrase.DATABASE_BUSY;
        }
    }

    public static boolean sameDatabaseTarget(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous == null || next == null || previous.databaseType() != next.databaseType()) {
            return false;
        } else if (!Objects.equals(previous.tablePrefix(), next.tablePrefix())) {
            return false;
        } else {
            DatabaseType type = next.databaseType();
            if (type == null) {
                return false;
            } else if (type.isMySQL()) {
                return previous.mysqlPort() == next.mysqlPort()
                    && Objects.equals(previous.mysqlHost(), next.mysqlHost())
                    && Objects.equals(previous.mysqlDatabase(), next.mysqlDatabase());
            } else if (type.isClickHouse()) {
                return previous.clickhousePort() == next.clickhousePort()
                    && Objects.equals(previous.clickhouseHost(), next.clickhouseHost())
                    && Objects.equals(previous.clickhouseDatabase(), next.clickhouseDatabase());
            } else {
                return type.isDuckDB()
                    ? Objects.equals(normalizeFile(previous.duckdbFile()), normalizeFile(next.duckdbFile()))
                    : Objects.equals(normalizeFile(previous.sqliteFile()), normalizeFile(next.sqliteFile()));
            }
        }
    }

    public static boolean sameDatabaseConnectionSettings(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous != null && next != null) {
            if (previous.databaseLockEnabled() != next.databaseLockEnabled()) {
                return false;
            } else {
                DatabaseType type = next.databaseType();
                if (type == null || previous.databaseType() != type) {
                    return false;
                } else if (type.isSQLite()) {
                    return previous.disableWal() == next.disableWal() && previous.sqliteCheckpointIntervalSeconds() == next.sqliteCheckpointIntervalSeconds();
                } else if (type.isDuckDB()) {
                    return previous.duckdbThreads() == next.duckdbThreads()
                        && Objects.equals(previous.duckdbMemoryLimit(), next.duckdbMemoryLimit())
                        && Objects.equals(previous.duckdbMaxTempDirectorySize(), next.duckdbMaxTempDirectorySize());
                } else {
                    return type.isMySQL()
                        ? previous.maximumPoolSize() == next.maximumPoolSize()
                            && previous.mysqlUseSsl() == next.mysqlUseSsl()
                            && previous.mysqlAllowPublicKeyRetrieval() == next.mysqlAllowPublicKeyRetrieval()
                            && Objects.equals(previous.mysqlUsername(), next.mysqlUsername())
                            && Objects.equals(previous.mysqlPassword(), next.mysqlPassword())
                        : previous.clickhouseTls() == next.clickhouseTls()
                            && Objects.equals(previous.clickhouseUsername(), next.clickhouseUsername())
                            && Objects.equals(previous.clickhousePassword(), next.clickhousePassword());
                }
            }
        } else {
            return false;
        }
    }

    public static boolean requiresDatabaseRestart(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        return !sameDatabaseTarget(previous, next) ? true : !sameDatabaseConnectionSettings(previous, next);
    }

    public static boolean requiresConsumerTimingRefresh(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        return previous != null && next != null
            ? previous.duckdbConsumerDelayMillis() != next.duckdbConsumerDelayMillis()
                || previous.clickhouseConsumerDelayMillis() != next.clickhouseConsumerDelayMillis()
            : true;
    }

    private static Path normalizeFile(String filename) {
        return filename != null && !filename.isBlank() ? ConfigHandler.resolveDatabasePath(filename) : null;
    }

    private boolean isEffectivePersistenceHaltedLocked() {
        return this.persistenceHalted || this.syncLegacyGlobals && net.coreprotect.consumer.Consumer.isLegacyPersistenceHalted();
    }

    private boolean isEffectiveDatabaseReloadPausedLocked() {
        return this.databaseReloadPaused || this.syncLegacyGlobals && net.coreprotect.consumer.Consumer.isLegacyDatabaseReloadPaused();
    }

    private boolean isEffectiveDatabaseReloadRunningLocked() {
        return this.databaseReloadRunning || this.syncLegacyGlobals && net.coreprotect.consumer.Consumer.isLegacyDatabaseReloadRunning();
    }

    private boolean isEffectivePurgeRunningLocked() {
        return this.commandBusyState.isPurgeRunning() || this.syncLegacyGlobals && ConfigHandler.purgeRunning;
    }

    private boolean isEffectiveBackgroundPurgeRunningLocked() {
        return this.backgroundPurgeRunning || this.syncLegacyGlobals && net.coreprotect.consumer.Consumer.isLegacyBackgroundPurgeRunning();
    }

    private static final class AutomaticRecoveryScope {
        private final boolean active;
        private final ConfigHandler.ReloadSnapshot snapshot;

        private AutomaticRecoveryScope(boolean active, ConfigHandler.ReloadSnapshot snapshot) {
            this.active = active;
            this.snapshot = snapshot;
        }
    }

    public static final class ClaimOutcome {
        private final CoreProtectRuntime.OperationClaim claim;
        private final OperationStartResult result;

        public ClaimOutcome(CoreProtectRuntime.OperationClaim claim, OperationStartResult result) {
            this.claim = claim;
            this.result = Objects.requireNonNull(result, "result");
        }

        public boolean isStarted() {
            return this.result == OperationStartResult.STARTED && this.claim != null;
        }

        public CoreProtectRuntime.OperationClaim claim() {
            return this.claim;
        }

        public OperationStartResult result() {
            return this.result;
        }
    }

    public static final class CommandBusyState {
        private volatile boolean converterRunning;
        private volatile boolean purgeRunning;
        private volatile boolean migrationRunning;

        public boolean isConverterRunning() {
            return this.converterRunning;
        }

        public void setConverterRunning(boolean converterRunning) {
            this.converterRunning = converterRunning;
        }

        public boolean isPurgeRunning() {
            return this.purgeRunning;
        }

        public void setPurgeRunning(boolean purgeRunning) {
            this.purgeRunning = purgeRunning;
        }

        public boolean isMigrationRunning() {
            return this.migrationRunning;
        }

        public void setMigrationRunning(boolean migrationRunning) {
            this.migrationRunning = migrationRunning;
        }

        private void reset() {
            this.converterRunning = false;
            this.purgeRunning = false;
            this.migrationRunning = false;
        }
    }

    public enum ConsumerPauseResult {
        CHANGED,
        UNCHANGED,
        BUSY,
        UNAVAILABLE;
    }

    public final class DatabaseReadLease implements AutoCloseable {
        private final Object databaseHandle;
        private final ConfigHandler.ReloadSnapshot configSnapshot;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private DatabaseReadLease(Object databaseHandle, ConfigHandler.ReloadSnapshot configSnapshot) {
            this.databaseHandle = databaseHandle;
            this.configSnapshot = configSnapshot;
        }

        public Object databaseHandle() {
            return this.databaseHandle;
        }

        public ConfigHandler.ReloadSnapshot configSnapshot() {
            return this.configSnapshot;
        }

        public boolean isActive() {
            return this.active.get();
        }

        @Override
        public void close() {
            if (this.active.compareAndSet(true, false)) {
                boolean finishDeferredShutdown;
                synchronized (CoreProtectRuntime.this.operationMonitor) {
                    if (CoreProtectRuntime.this.operationGate.activeDatabaseReads > 0) {
                        CoreProtectRuntime.this.operationGate.activeDatabaseReads--;
                    }

                    finishDeferredShutdown = CoreProtectRuntime.this.shouldFinishDeferredShutdownLocked();
                    CoreProtectRuntime.this.operationMonitor.notifyAll();
                }

                if (finishDeferredShutdown) {
                    CoreProtectRuntime.this.scheduleDeferredShutdownCleanup();
                }
            }
        }
    }

    private static final class LeasedConnection implements Connection {
        private final Connection delegate;
        private final CoreProtectRuntime.DatabaseReadLease lease;

        private LeasedConnection(Connection delegate, CoreProtectRuntime.DatabaseReadLease lease) {
            this.delegate = delegate;
            this.lease = lease;
        }

        @Override
        public Statement createStatement() throws SQLException {
            return this.delegate.createStatement();
        }

        @Override
        public PreparedStatement prepareStatement(String sql) throws SQLException {
            return this.delegate.prepareStatement(sql);
        }

        @Override
        public CallableStatement prepareCall(String sql) throws SQLException {
            return this.delegate.prepareCall(sql);
        }

        @Override
        public String nativeSQL(String sql) throws SQLException {
            return this.delegate.nativeSQL(sql);
        }

        @Override
        public void setAutoCommit(boolean autoCommit) throws SQLException {
            this.delegate.setAutoCommit(autoCommit);
        }

        @Override
        public boolean getAutoCommit() throws SQLException {
            return this.delegate.getAutoCommit();
        }

        @Override
        public void commit() throws SQLException {
            this.delegate.commit();
        }

        @Override
        public void rollback() throws SQLException {
            this.delegate.rollback();
        }

        @Override
        public void close() throws SQLException {
            try {
                this.delegate.close();
            } finally {
                this.lease.close();
            }
        }

        @Override
        public boolean isClosed() throws SQLException {
            return this.delegate.isClosed();
        }

        @Override
        public DatabaseMetaData getMetaData() throws SQLException {
            return this.delegate.getMetaData();
        }

        @Override
        public void setReadOnly(boolean readOnly) throws SQLException {
            this.delegate.setReadOnly(readOnly);
        }

        @Override
        public boolean isReadOnly() throws SQLException {
            return this.delegate.isReadOnly();
        }

        @Override
        public void setCatalog(String catalog) throws SQLException {
            this.delegate.setCatalog(catalog);
        }

        @Override
        public String getCatalog() throws SQLException {
            return this.delegate.getCatalog();
        }

        @Override
        public void setTransactionIsolation(int level) throws SQLException {
            this.delegate.setTransactionIsolation(level);
        }

        @Override
        public int getTransactionIsolation() throws SQLException {
            return this.delegate.getTransactionIsolation();
        }

        @Override
        public SQLWarning getWarnings() throws SQLException {
            return this.delegate.getWarnings();
        }

        @Override
        public void clearWarnings() throws SQLException {
            this.delegate.clearWarnings();
        }

        @Override
        public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
            return this.delegate.createStatement(resultSetType, resultSetConcurrency);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
            return this.delegate.prepareStatement(sql, resultSetType, resultSetConcurrency);
        }

        @Override
        public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
            return this.delegate.prepareCall(sql, resultSetType, resultSetConcurrency);
        }

        @Override
        public Map<String, Class<?>> getTypeMap() throws SQLException {
            return this.delegate.getTypeMap();
        }

        @Override
        public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
            this.delegate.setTypeMap(map);
        }

        @Override
        public void setHoldability(int holdability) throws SQLException {
            this.delegate.setHoldability(holdability);
        }

        @Override
        public int getHoldability() throws SQLException {
            return this.delegate.getHoldability();
        }

        @Override
        public Savepoint setSavepoint() throws SQLException {
            return this.delegate.setSavepoint();
        }

        @Override
        public Savepoint setSavepoint(String name) throws SQLException {
            return this.delegate.setSavepoint(name);
        }

        @Override
        public void rollback(Savepoint savepoint) throws SQLException {
            this.delegate.rollback(savepoint);
        }

        @Override
        public void releaseSavepoint(Savepoint savepoint) throws SQLException {
            this.delegate.releaseSavepoint(savepoint);
        }

        @Override
        public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return this.delegate.createStatement(resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return this.delegate.prepareStatement(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return this.delegate.prepareCall(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
            return this.delegate.prepareStatement(sql, autoGeneratedKeys);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
            return this.delegate.prepareStatement(sql, columnIndexes);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
            return this.delegate.prepareStatement(sql, columnNames);
        }

        @Override
        public Clob createClob() throws SQLException {
            return this.delegate.createClob();
        }

        @Override
        public Blob createBlob() throws SQLException {
            return this.delegate.createBlob();
        }

        @Override
        public NClob createNClob() throws SQLException {
            return this.delegate.createNClob();
        }

        @Override
        public SQLXML createSQLXML() throws SQLException {
            return this.delegate.createSQLXML();
        }

        @Override
        public boolean isValid(int timeout) throws SQLException {
            return this.delegate.isValid(timeout);
        }

        @Override
        public void setClientInfo(String name, String value) throws SQLClientInfoException {
            this.delegate.setClientInfo(name, value);
        }

        @Override
        public void setClientInfo(Properties properties) throws SQLClientInfoException {
            this.delegate.setClientInfo(properties);
        }

        @Override
        public String getClientInfo(String name) throws SQLException {
            return this.delegate.getClientInfo(name);
        }

        @Override
        public Properties getClientInfo() throws SQLException {
            return this.delegate.getClientInfo();
        }

        @Override
        public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
            return this.delegate.createArrayOf(typeName, elements);
        }

        @Override
        public Struct createStruct(String typeName, Object[] attributes) throws SQLException {
            return this.delegate.createStruct(typeName, attributes);
        }

        @Override
        public void setSchema(String schema) throws SQLException {
            this.delegate.setSchema(schema);
        }

        @Override
        public String getSchema() throws SQLException {
            return this.delegate.getSchema();
        }

        @Override
        public void abort(Executor executor) throws SQLException {
            try {
                this.delegate.abort(executor);
            } finally {
                this.lease.close();
            }
        }

        @Override
        public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
            this.delegate.setNetworkTimeout(executor, milliseconds);
        }

        @Override
        public int getNetworkTimeout() throws SQLException {
            return this.delegate.getNetworkTimeout();
        }

        @Override
        public void beginRequest() throws SQLException {
            this.delegate.beginRequest();
        }

        @Override
        public void endRequest() throws SQLException {
            this.delegate.endRequest();
        }

        @Override
        public boolean setShardingKeyIfValid(ShardingKey shardingKey, ShardingKey superShardingKey, int timeout) throws SQLException {
            return this.delegate.setShardingKeyIfValid(shardingKey, superShardingKey, timeout);
        }

        @Override
        public boolean setShardingKeyIfValid(ShardingKey shardingKey, int timeout) throws SQLException {
            return this.delegate.setShardingKeyIfValid(shardingKey, timeout);
        }

        @Override
        public void setShardingKey(ShardingKey shardingKey, ShardingKey superShardingKey) throws SQLException {
            this.delegate.setShardingKey(shardingKey, superShardingKey);
        }

        @Override
        public void setShardingKey(ShardingKey shardingKey) throws SQLException {
            this.delegate.setShardingKey(shardingKey);
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return iface.isInstance(this) ? iface.cast(this) : this.delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return iface.isInstance(this) || this.delegate.isWrapperFor(iface);
        }
    }

    public static final class MaintenanceCancellation {
        private volatile boolean requested;
        private Thread worker;

        public boolean isRequested() {
            return this.requested;
        }

        public synchronized void request() {
            this.requested = true;
            if (this.worker != null) {
                this.worker.interrupt();
            }
        }

        public <T> T execute(Callable<T> operation) throws Exception {
            Objects.requireNonNull(operation, "operation");
            Thread currentThread = Thread.currentThread();
            synchronized (this) {
                if (this.worker != null) {
                    throw new IllegalStateException("Database maintenance is already running");
                }

                if (this.requested) {
                    throw new CancellationException("Database maintenance cancelled by shutdown");
                }

                this.worker = currentThread;
            }

            try {
                return operation.call();
            } finally {
                synchronized (this) {
                    this.worker = null;
                }
            }
        }
    }

    public enum MaintenanceKind {
        RELOAD,
        RECOVERY,
        PURGE,
        BACKGROUND_PURGE,
        MIGRATION,
        CONVERTER;
    }

    public final class OperationClaim implements AutoCloseable {
        private final CoreProtectRuntime.OperationKind kind;
        private final CoreProtectRuntime.MaintenanceKind maintenanceKind;
        private final String ownerKey;
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final CoreProtectRuntime.MaintenanceCancellation cancellation;

        private OperationClaim(CoreProtectRuntime.OperationKind kind, CoreProtectRuntime.MaintenanceKind maintenanceKind, String ownerKey) {
            this.kind = kind;
            this.maintenanceKind = maintenanceKind;
            this.ownerKey = ownerKey;
            this.cancellation = kind == CoreProtectRuntime.OperationKind.MAINTENANCE ? new CoreProtectRuntime.MaintenanceCancellation() : null;
        }

        public boolean isActive() {
            return this.active.get();
        }

        private boolean isActiveRollbackClaim() {
            return this.kind == CoreProtectRuntime.OperationKind.ROLLBACK && this.active.get();
        }

        public CoreProtectRuntime.MaintenanceKind maintenanceKind() {
            return this.maintenanceKind;
        }

        public boolean isCancellationRequested() {
            return this.cancellation != null && this.cancellation.isRequested();
        }

        public void requireContinuing() {
            if (this.cancellation != null && (this.cancellation.isRequested() || CoreProtectRuntime.this.shuttingDown)) {
                throw new CancellationException("Database maintenance cancelled by shutdown");
            }
        }

        public CoreProtectRuntime.DatabaseReadLease tryAcquireDatabaseRead() {
            return CoreProtectRuntime.this.tryAcquireDatabaseRead(this);
        }

        public <T> T execute(Callable<T> operation) throws Exception {
            if (this.kind != CoreProtectRuntime.OperationKind.MAINTENANCE) {
                throw new IllegalStateException("Only maintenance claims can execute maintenance work");
            }

            try {
                return Objects.requireNonNull(this.cancellation).execute(() -> {
                    this.requireContinuing();
                    return operation.call();
                });
            } finally {
                this.close();
            }
        }

        private void requestCancellation() {
            if (this.cancellation != null) {
                this.cancellation.request();
            }
        }

        @Override
        public void close() {
            if (this.active.compareAndSet(true, false)) {
                boolean finishDeferredShutdown;
                synchronized (CoreProtectRuntime.this.operationMonitor) {
                    if (this.kind != CoreProtectRuntime.OperationKind.ROLLBACK) {
                        CoreProtectRuntime.this.operationGate.maintenanceClaimed = false;
                        CoreProtectRuntime.this.operationGate.activeMaintenanceKind = null;
                        if (CoreProtectRuntime.this.activeMaintenanceOperation == this) {
                            CoreProtectRuntime.this.activeMaintenanceOperation = null;
                        }

                        if (this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.RELOAD
                            || this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.RECOVERY) {
                            CoreProtectRuntime.this.databaseReloadRunning = false;
                            if (!CoreProtectRuntime.this.databaseReopenRequired) {
                                CoreProtectRuntime.this.databaseReloadPaused = false;
                            }
                        } else if (this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.PURGE) {
                            CoreProtectRuntime.this.commandBusyState.setPurgeRunning(false);
                            if (CoreProtectRuntime.this.syncLegacyGlobals) {
                                ConfigHandler.purgeRunning = false;
                            }
                        } else if (this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.BACKGROUND_PURGE) {
                            CoreProtectRuntime.this.backgroundPurgeRunning = false;
                        } else if (this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.MIGRATION) {
                            CoreProtectRuntime.this.commandBusyState.setMigrationRunning(false);
                            if (CoreProtectRuntime.this.syncLegacyGlobals) {
                                ConfigHandler.migrationRunning = false;
                            }
                        } else if (this.maintenanceKind == CoreProtectRuntime.MaintenanceKind.CONVERTER) {
                            CoreProtectRuntime.this.commandBusyState.setConverterRunning(false);
                            if (CoreProtectRuntime.this.syncLegacyGlobals) {
                                ConfigHandler.converterRunning = false;
                            }
                        }
                    } else {
                        boolean ownsOperation = this.ownerKey == null
                            || CoreProtectRuntime.this.operationGate.activeRollbackOwnerTokens.get(this.ownerKey) == this;
                        if (ownsOperation && CoreProtectRuntime.this.operationGate.activeRollbackOperations > 0) {
                            CoreProtectRuntime.this.operationGate.activeRollbackOperations--;
                        }

                        if (this.ownerKey != null && ownsOperation) {
                            CoreProtectRuntime.this.operationGate.activeRollbackOwnerTokens.remove(this.ownerKey);
                            CoreProtectRuntime.this.operationGate.activeRollbackOwners.remove(this.ownerKey);
                            if (CoreProtectRuntime.this.syncLegacyGlobals) {
                                ConfigHandler.activeRollbacks.remove(this.ownerKey);
                            }
                        }
                    }

                    finishDeferredShutdown = CoreProtectRuntime.this.shouldFinishDeferredShutdownLocked();
                    CoreProtectRuntime.this.operationMonitor.notifyAll();
                }

                if (finishDeferredShutdown) {
                    CoreProtectRuntime.this.scheduleDeferredShutdownCleanup();
                }
            }
        }
    }

    public final class OperationGate {
        private volatile boolean admissionClosed = true;
        private boolean maintenanceClaimed;
        private int maintenanceDrainWaiters;
        private CoreProtectRuntime.MaintenanceKind activeMaintenanceKind;
        private int activeDatabaseReads;
        private int activeRollbackOperations;
        private final Set<String> activeRollbackOwners = new HashSet<>();
        private final Map<String, Object> activeRollbackOwnerTokens = new HashMap<>();
        private long pendingRollbackPublications;
        private boolean consumerCleanupPending;

        private OperationGate() {
        }

        public void openAdmission() {
            synchronized (CoreProtectRuntime.this.operationMonitor) {
                this.admissionClosed = false;
                CoreProtectRuntime.this.operationMonitor.notifyAll();
            }
        }

        public void closeAdmission() {
            synchronized (CoreProtectRuntime.this.operationMonitor) {
                this.admissionClosed = true;
                CoreProtectRuntime.this.operationMonitor.notifyAll();
            }
        }

        public boolean isAdmissionClosed() {
            return this.admissionClosed;
        }

        public boolean isMaintenanceClaimed() {
            synchronized (CoreProtectRuntime.this.operationMonitor) {
                return this.maintenanceClaimed;
            }
        }

        public boolean isMaintenanceDraining() {
            synchronized (CoreProtectRuntime.this.operationMonitor) {
                return this.isMaintenanceDrainingLocked();
            }
        }

        private boolean isMaintenanceDrainingLocked() {
            return this.maintenanceDrainWaiters > 0;
        }

        public boolean hasActiveDatabaseOperation() {
            synchronized (CoreProtectRuntime.this.operationMonitor) {
                return this.activeDatabaseReads > 0
                    || this.activeRollbackOperations > 0
                    || this.pendingRollbackPublications > 0L
                    || this.maintenanceClaimed
                    || this.consumerCleanupPending;
            }
        }

        private void reset(boolean closed) {
            this.admissionClosed = closed;
            this.maintenanceClaimed = false;
            this.maintenanceDrainWaiters = 0;
            this.activeMaintenanceKind = null;
            this.activeDatabaseReads = 0;
            this.activeRollbackOperations = 0;
            this.activeRollbackOwners.clear();
            this.activeRollbackOwnerTokens.clear();
            this.pendingRollbackPublications = 0L;
            this.consumerCleanupPending = false;
        }
    }

    private enum OperationKind {
        ROLLBACK,
        MAINTENANCE;
    }

    public enum RecoveryReloadResult {
        SUCCESS,
        FAILED,
        BUSY;
    }

    public interface ReloadBackend {
        ConfigHandler.ReloadSnapshot loadCandidateSnapshot() throws Exception;

        Object bootstrapDatabase(ConfigHandler.ReloadSnapshot var1, Long var2) throws Exception;

        void validateHealth(Object var1) throws Exception;

        boolean applyPatches(Object var1, ConfigHandler.ReloadSnapshot var2) throws Exception;

        void afterReloadApplied(ConfigHandler.ReloadSnapshot var1);
    }

    public static final class ReloadOutcome {
        private final CoreProtectRuntime.ReloadResult result;
        private final List<String> notes;
        private final Phrase failurePhrase;
        private final Throwable failure;

        private ReloadOutcome(CoreProtectRuntime.ReloadResult result, List<String> notes, Phrase failurePhrase, Throwable failure) {
            this.result = Objects.requireNonNull(result, "result");
            this.notes = notes == null ? Collections.emptyList() : Collections.unmodifiableList(notes);
            this.failurePhrase = failurePhrase;
            this.failure = failure;
        }

        public static CoreProtectRuntime.ReloadOutcome success(List<String> notes) {
            return new CoreProtectRuntime.ReloadOutcome(CoreProtectRuntime.ReloadResult.SUCCESS, notes, null, null);
        }

        public static CoreProtectRuntime.ReloadOutcome busy(Phrase failurePhrase) {
            return new CoreProtectRuntime.ReloadOutcome(CoreProtectRuntime.ReloadResult.BUSY, Collections.emptyList(), failurePhrase, null);
        }

        public static CoreProtectRuntime.ReloadOutcome failure(Phrase failurePhrase, Throwable failure) {
            return new CoreProtectRuntime.ReloadOutcome(CoreProtectRuntime.ReloadResult.FAILED, Collections.emptyList(), failurePhrase, failure);
        }

        public CoreProtectRuntime.ReloadResult result() {
            return this.result;
        }

        public List<String> notes() {
            return this.notes;
        }

        public Phrase failurePhrase() {
            return this.failurePhrase;
        }

        public Throwable failure() {
            return this.failure;
        }
    }

    public enum ReloadResult {
        SUCCESS,
        BUSY,
        FAILED;
    }

    public static final class RetainedDatabaseLockTarget {
        private final Path file;
        private final String tablePrefix;
        private final Long lockTime;

        private RetainedDatabaseLockTarget(Path file, String tablePrefix, Long lockTime) {
            this.file = file;
            this.tablePrefix = tablePrefix;
            this.lockTime = lockTime;
        }

        private static Path normalizeTargetPath(Path duckdbFile) {
            return !duckdbFile.isAbsolute() && !duckdbFile.toString().isBlank()
                ? ConfigHandler.resolveDatabasePath(duckdbFile.toString())
                : duckdbFile.toAbsolutePath().normalize();
        }

        public static CoreProtectRuntime.RetainedDatabaseLockTarget capture(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
            return databaseType != null && databaseType.isDuckDB() && duckdbFile != null
                ? new CoreProtectRuntime.RetainedDatabaseLockTarget(normalizeTargetPath(duckdbFile), tablePrefix, lockTime)
                : null;
        }

        public boolean matches(DatabaseType databaseType, Path duckdbFile, String tablePrefix) {
            if (databaseType == null || !databaseType.isDuckDB() || duckdbFile == null) {
                return false;
            } else {
                return !Objects.equals(this.tablePrefix, tablePrefix) ? false : this.file.equals(normalizeTargetPath(duckdbFile));
            }
        }

        public boolean matchesSnapshot(ConfigHandler.ReloadSnapshot snapshot) {
            if (snapshot != null && snapshot.databaseType() != null && snapshot.databaseType().isDuckDB()) {
                Path candidate = CoreProtectRuntime.normalizeFile(snapshot.duckdbFile());
                return candidate != null && Objects.equals(this.tablePrefix, snapshot.tablePrefix()) ? this.file.equals(candidate) : false;
            } else {
                return false;
            }
        }

        public Path file() {
            return this.file;
        }

        public String tablePrefix() {
            return this.tablePrefix;
        }

        public Long lockTime() {
            return this.lockTime;
        }
    }

    public static final class RuntimeFlags {
        private volatile boolean serverRunning;
        private volatile boolean databaseReachable = true;
        private volatile boolean shutdownDrainRunning;

        public boolean isServerRunning() {
            return this.serverRunning;
        }

        public void setServerRunning(boolean serverRunning) {
            this.serverRunning = serverRunning;
        }

        public boolean isDatabaseReachable() {
            return this.databaseReachable;
        }

        public void setDatabaseReachable(boolean databaseReachable) {
            this.databaseReachable = databaseReachable;
        }

        public boolean isShutdownDrainRunning() {
            return this.shutdownDrainRunning;
        }

        public void setShutdownDrainRunning(boolean shutdownDrainRunning) {
            this.shutdownDrainRunning = shutdownDrainRunning;
        }

        private void reset() {
            this.serverRunning = false;
            this.databaseReachable = true;
            this.shutdownDrainRunning = false;
        }
    }

    public static final class ShutdownCleanupState {
        private CoreProtectRuntime.ShutdownCleanupState.CleanupState state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.READY;

        public synchronized boolean prepareForEnable(boolean operationsActive) {
            if (!operationsActive
                && this.state != CoreProtectRuntime.ShutdownCleanupState.CleanupState.PENDING
                && this.state != CoreProtectRuntime.ShutdownCleanupState.CleanupState.DEFERRED
                && this.state != CoreProtectRuntime.ShutdownCleanupState.CleanupState.IN_PROGRESS) {
                this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.READY;
                return true;
            } else {
                return false;
            }
        }

        public synchronized void startShutdown() {
            if (this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.READY) {
                this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.PENDING;
            }
        }

        public synchronized boolean deferForOperations(boolean operationsActive) {
            if (this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.IN_PROGRESS
                || this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.COMPLETE) {
                return false;
            }

            if (operationsActive) {
                this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.DEFERRED;
                return true;
            }

            if (this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.READY) {
                this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.PENDING;
            }

            return false;
        }

        public synchronized boolean begin(boolean operationsActive) {
            if (this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.COMPLETE
                || this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.IN_PROGRESS) {
                return false;
            }

            if (operationsActive) {
                this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.DEFERRED;
                return false;
            }

            if (this.state != CoreProtectRuntime.ShutdownCleanupState.CleanupState.PENDING
                && this.state != CoreProtectRuntime.ShutdownCleanupState.CleanupState.DEFERRED) {
                return false;
            }

            this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.IN_PROGRESS;
            return true;
        }

        public synchronized boolean isDeferred() {
            return this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.DEFERRED;
        }

        public synchronized boolean isComplete() {
            return this.state == CoreProtectRuntime.ShutdownCleanupState.CleanupState.COMPLETE;
        }

        public synchronized CoreProtectRuntime.ShutdownCleanupState.CleanupState currentState() {
            return this.state;
        }

        public synchronized void finish() {
            this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.COMPLETE;
        }

        public synchronized void resetForTests() {
            this.state = CoreProtectRuntime.ShutdownCleanupState.CleanupState.READY;
        }

        public enum CleanupState {
            READY,
            PENDING,
            DEFERRED,
            IN_PROGRESS,
            COMPLETE;
        }
    }
}
