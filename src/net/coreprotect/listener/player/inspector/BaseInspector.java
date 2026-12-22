package net.coreprotect.listener.player.inspector;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.Database;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.LookupThrottle.Claim;
import org.bukkit.entity.Player;

public abstract class BaseInspector {
    private static final int LOOKUP_THREADS = 2;
    private static final int LOOKUP_QUEUE_SIZE = 64;
    private static final long LOOKUP_THREAD_IDLE_SECONDS = 30L;
    private static final long SHUTDOWN_WAIT_SECONDS = 5L;
    private static final long INTERRUPT_WAIT_SECONDS = 2L;
    private static final AtomicInteger lookupThreadCount = new AtomicInteger();
    private static final Set<BaseInspector.InspectorLookup> activeLookups = ConcurrentHashMap.newKeySet();
    private static volatile ThreadPoolExecutor lookupExecutor;

    public static void startLookups() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64), runnable -> {
            Thread thread = new Thread(runnable, "CoreProtect-Inspector-" + lookupThreadCount.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        lookupExecutor = executor;
    }

    protected void startInspection(Player player, BaseInspector.InspectionTask inspection) {
        Claim claim;
        try {
            claim = this.acquireInspection(player);
        } catch (BaseInspector.InspectionException e) {
            Chat.sendMessage(player, e.getMessage());
            return;
        }

        PluginChannelHandshakeListener handshakeListener = PluginChannelHandshakeListener.getInstance();
        if (handshakeListener != null) {
            handshakeListener.verifyNetworkingPermission(player);
        }

        runLookup(player, claim, () -> {
            try {
                inspection.run();
            } catch (BaseInspector.InspectionException e) {
                Chat.sendMessage(player, e.getMessage());
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        });
    }

    protected final void withStatement(Player player, BaseInspector.InspectionQuery query) throws Exception {
        try (
            Connection connection = this.getDatabaseConnection(player);
            Statement statement = connection.createStatement();
        ) {
            query.run(connection, statement);
        }
    }

    public static void runLookup(Player player, Claim claim, Runnable lookup) {
        ThreadPoolExecutor executor = lookupExecutor;

        try {
            if (executor == null) {
                throw new RejectedExecutionException();
            }

            executor.execute(new BaseInspector.InspectorLookup(player.getName(), claim, lookup));
        } catch (RejectedExecutionException e) {
            claim.close();
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        } catch (RuntimeException | Error e) {
            claim.close();
            throw e;
        }
    }

    public static void shutdown() {
        ThreadPoolExecutor executor = lookupExecutor;
        if (executor != null) {
            executor.shutdown();

            try {
                if (executor.awaitTermination(5L, TimeUnit.SECONDS)) {
                    return;
                }

                discardQueued(executor.shutdownNow());
                if (executor.awaitTermination(2L, TimeUnit.SECONDS)) {
                    return;
                }
            } catch (InterruptedException e) {
                discardQueued(executor.shutdownNow());
                Thread.currentThread().interrupt();
            }

            for (BaseInspector.InspectorLookup lookup : activeLookups) {
                Thread thread = lookup.thread;
                if (thread != null && thread.isAlive()) {
                    StackTraceElement[] stack = thread.getStackTrace();
                    String location = stack.length > 0 ? " at " + stack[0] : "";
                    Chat.console("Inspector lookup for " + lookup.playerName + " is still running on " + thread.getName() + location + " after disable.");
                }
            }
        }
    }

    private static void discardQueued(List<Runnable> queued) {
        for (Runnable runnable : queued) {
            if (runnable instanceof BaseInspector.InspectorLookup) {
                ((BaseInspector.InspectorLookup)runnable).claim.close();
            }
        }
    }

    private Claim acquireInspection(Player player) throws BaseInspector.InspectionException {
        requireInspectionAvailable();
        Claim claim = LookupThrottle.acquire(player, 100L);
        if (claim == null) {
            throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
        } else {
            return claim;
        }
    }

    private static void requireInspectionAvailable() throws BaseInspector.InspectionException {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
        }

        if (ConfigHandler.purgeRunning) {
            throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
        }

        if (Consumer.isDatabaseReloadBlocked()) {
            throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        }
    }

    protected Connection getDatabaseConnection(Player player) throws Exception {
        requireInspectionAvailable();
        if (!CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
            throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        } else {
            Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(true));
            if (connection == null) {
                throw new BaseInspector.InspectionException(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
            } else {
                return connection;
            }
        }
    }

    public static class InspectionException extends Exception {
        private static final long serialVersionUID = 1L;

        public InspectionException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    protected interface InspectionQuery {
        void run(Connection var1, Statement var2) throws Exception;
    }

    @FunctionalInterface
    protected interface InspectionTask {
        void run() throws Exception;
    }

    private static final class InspectorLookup implements Runnable {
        private final String playerName;
        private final Claim claim;
        private final Runnable lookup;
        private volatile Thread thread;

        private InspectorLookup(String playerName, Claim claim, Runnable lookup) {
            this.playerName = playerName;
            this.claim = claim;
            this.lookup = lookup;
        }

        @Override
        public void run() {
            this.thread = Thread.currentThread();
            BaseInspector.activeLookups.add(this);

            try {
                this.claim.runLookup(this.lookup);
            } finally {
                BaseInspector.activeLookups.remove(this);
            }
        }
    }
}
