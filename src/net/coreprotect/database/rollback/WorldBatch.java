package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import net.coreprotect.CoreProtect;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

public final class WorldBatch<T> {
    public static final long WATCHDOG_INTERVAL_MILLIS = 250L;
    private static final ScheduledExecutorService WATCHDOG_SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "coreprotect-rollback-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private final CompletableFuture<T> completion;
    private final RollbackDiagnostics diagnostics;
    private final BooleanSupplier externalCancelled;
    private final Plugin plugin;
    private final boolean pluginEnabledAtStart;
    private final Server server;
    private final boolean stoppingAtStart;
    private final CoreProtectRuntime runtime;
    private final boolean runtimeActiveAtStart;
    private final List<WorldBatch.TrackedWorld> trackedWorlds;
    private final AtomicBoolean aborted = new AtomicBoolean();
    private final ScheduledFuture<?> watchdog;

    public WorldBatch(CompletableFuture<T> completion, Collection<World> worlds, RollbackDiagnostics diagnostics, BooleanSupplier externalCancelled) {
        this.completion = completion;
        this.diagnostics = diagnostics;
        this.externalCancelled = externalCancelled;
        this.plugin = CoreProtect.getInstance();
        this.pluginEnabledAtStart = safeIsPluginEnabled(this.plugin);
        this.server = safeServer();
        this.stoppingAtStart = safeIsServerStopping(this.server);
        this.runtime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        this.runtimeActiveAtStart = this.runtime != null && !this.runtime.isShuttingDown() && !this.runtime.isAdmissionClosed();
        this.trackedWorlds = captureTrackedWorlds(this.server, worlds);
        this.watchdog = WATCHDOG_SCHEDULER.scheduleWithFixedDelay(this::checkLiveness, 250L, 250L, TimeUnit.MILLISECONDS);
        completion.whenComplete((ignored, error) -> this.watchdog.cancel(false));
    }

    public boolean canRun() {
        if (!this.aborted.get() && !this.completion.isDone()) {
            this.checkLiveness();
            return !this.aborted.get() && !this.completion.isDone();
        } else {
            return false;
        }
    }

    public boolean isAborted() {
        return this.aborted.get();
    }

    public boolean isWatchdogDone() {
        return this.watchdog.isDone();
    }

    public T await(long stallTimeoutMillis, IntSupplier progressSupplier) throws InterruptedException, ExecutionException, TimeoutException {
        int lastProgress = progressSupplier != null ? progressSupplier.getAsInt() : 0;
        long lastProgressTimeNanos = System.nanoTime();
        long stallTimeoutNanos = stallTimeoutMillis > 0L ? TimeUnit.MILLISECONDS.toNanos(stallTimeoutMillis) : 0L;

        while (true) {
            try {
                return this.completion.get(250L, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                this.checkLiveness();
                if (this.completion.isDone()) {
                    return this.completion.get();
                }

                if (progressSupplier != null) {
                    int currentProgress = progressSupplier.getAsInt();
                    if (currentProgress != lastProgress) {
                        lastProgress = currentProgress;
                        lastProgressTimeNanos = System.nanoTime();
                    } else if (stallTimeoutNanos > 0L && System.nanoTime() - lastProgressTimeNanos >= stallTimeoutNanos) {
                        throw timeout;
                    }
                } else if (stallTimeoutNanos > 0L && System.nanoTime() - lastProgressTimeNanos >= stallTimeoutNanos) {
                    throw timeout;
                }
            }
        }
    }

    void checkLiveness() {
        if (this.aborted.get() || this.completion.isDone()) {
            this.watchdog.cancel(false);
        } else if (this.externalCancelled != null && this.externalCancelled.getAsBoolean()) {
            this.abort("Rollback or restore cancelled", null, new CancellationException("Rollback cancelled"), false);
        } else if (this.pluginEnabledAtStart && !safeIsPluginEnabled(this.plugin)) {
            String message = "Plugin disabled before rollback completed";
            this.abort(message, null, new IllegalStateException(message), true);
        } else if (!this.stoppingAtStart && safeIsServerStopping(this.server)) {
            String message = "Server stopped before rollback completed";
            this.abort(message, null, new IllegalStateException(message), true);
        } else if (!this.runtimeActiveAtStart || !this.runtime.isShuttingDown() && !this.runtime.isAdmissionClosed()) {
            if (this.server != null) {
                for (WorldBatch.TrackedWorld tracked : this.trackedWorlds) {
                    if (safeGetWorld(this.server, tracked.uid) == null) {
                        String message = "World stopped before rollback completed";
                        this.abort(message, tracked.name, new IllegalStateException(message + ": " + tracked.name), true);
                        return;
                    }
                }
            }
        } else {
            String message = "Plugin shutdown started before rollback completed";
            this.abort(message, null, new IllegalStateException(message), true);
        }
    }

    private void abort(String reason, String worldName, Throwable failure, boolean reportDiagnostics) {
        if (this.aborted.compareAndSet(false, true)) {
            try {
                if (reportDiagnostics && this.diagnostics != null) {
                    this.diagnostics.report(reason, worldName, failure);
                }
            } finally {
                this.completion.completeExceptionally(failure);
                this.watchdog.cancel(false);
            }
        }
    }

    private static List<WorldBatch.TrackedWorld> captureTrackedWorlds(Server server, Collection<World> worlds) {
        if (server != null && worlds != null && !worlds.isEmpty()) {
            List<WorldBatch.TrackedWorld> result = new ArrayList<>();

            for (World world : worlds) {
                if (world != null) {
                    try {
                        UUID uid = world.getUID();
                        if (uid != null && server.getWorld(uid) == world) {
                            result.add(new WorldBatch.TrackedWorld(uid, world.getName()));
                        }
                    } catch (RuntimeException | LinkageError var6) {
                    }
                }
            }

            return result.isEmpty() ? Collections.emptyList() : result;
        } else {
            return Collections.emptyList();
        }
    }

    private static Server safeServer() {
        try {
            return Bukkit.getServer();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static boolean safeIsPluginEnabled(Plugin plugin) {
        if (plugin == null) {
            return false;
        }

        try {
            return plugin.isEnabled();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean safeIsServerStopping(Server server) {
        if (server != null && PaperAdapter.ADAPTER != null) {
            try {
                return PaperAdapter.ADAPTER.isStopping(server);
            } catch (RuntimeException | LinkageError ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    private static World safeGetWorld(Server server, UUID uid) {
        try {
            return server.getWorld(uid);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static final class TrackedWorld {
        private final UUID uid;
        private final String name;

        private TrackedWorld(UUID uid, String name) {
            this.uid = uid;
            this.name = name;
        }
    }
}
