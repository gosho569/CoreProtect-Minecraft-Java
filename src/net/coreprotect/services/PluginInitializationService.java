package net.coreprotect.services;

import java.io.File;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.Metrics;
import net.coreprotect.command.CommandHandler;
import net.coreprotect.command.PurgeCommand;
import net.coreprotect.command.TabHandler;
import net.coreprotect.command.ui.UiBootstrap;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Language;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.ListenerHandler;
import net.coreprotect.listener.player.inspector.BaseInspector;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.thread.TickTimeMonitor;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Extensions;
import net.coreprotect.utility.VersionUtils;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;

public class PluginInitializationService {
    private static volatile Metrics metrics;

    private PluginInitializationService() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean initializePlugin(CoreProtect plugin) {
        CoreProtectRuntime runtime = plugin != null ? plugin.getRuntime() : null;
        if (runtime == null) {
            runtime = CoreProtectRuntime.forPlugin(plugin);
        }

        boolean start;
        try {
            CoreProtectRuntime.bindActive(runtime);
            ErrorReporter.enable();
            Language.loadPhrases();
            NetworkHandler.setServerPort(plugin.getServer().getPort());
            NetworkHandler.loadCachedLicense();
            start = VersionCheckService.performVersionChecks();
            if (!start) {
                runtime.markEnableFailed();
                ErrorReporter.abortOnStartupFailure();
                CoreProtectRuntime.unbindActive(runtime);
                return false;
            }

            if (!runtime.beginEnable()) {
                runtime.markEnableFailed();
                ErrorReporter.abortOnStartupFailure();
                CoreProtectRuntime.unbindActive(runtime);
                return false;
            }

            EntitySpawnTracking.clearSession();
            PurgeCommand.resetShutdownCancellation();
            Consumer.initialize();
            DuckDBRecovery.install(runtime);
            UiBootstrap.registerAll();
            registerCommands(plugin);
            createDataDirectory();
            start = ConfigHandler.performInitialization(true);
            if (start) {
                runtime.markEnabled();
                new ListenerHandler(plugin);
            } else {
                EntitySpawnTracking.clearSession();
                DuckDBRecovery.shutdown(runtime);
                runtime.markEnableFailed();
                ErrorReporter.abortOnStartupFailure();
                CoreProtectRuntime.unbindActive(runtime);
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
            EntitySpawnTracking.clearSession();
            DuckDBRecovery.shutdown(runtime);
            runtime.markEnableFailed();
            ErrorReporter.abortOnStartupFailure();
            CoreProtectRuntime.unbindActive(runtime);
            return false;
        } catch (Error e) {
            EntitySpawnTracking.clearSession();
            DuckDBRecovery.shutdown(runtime);
            runtime.markEnableFailed();
            ErrorReporter.abortOnStartupFailure();
            CoreProtectRuntime.unbindActive(runtime);
            throw e;
        }

        if (start) {
            displayStartupMessages(plugin);
            startBackgroundServices(plugin);
            enableMetrics(plugin);
        }

        return start;
    }

    private static void registerCommands(JavaPlugin plugin) {
        TabHandler tabHandler = new TabHandler();
        plugin.getCommand("coreprotect").setExecutor(CommandHandler.getInstance());
        plugin.getCommand("coreprotect").setTabCompleter(tabHandler);
        plugin.getCommand("core").setExecutor(CommandHandler.getInstance());
        plugin.getCommand("core").setTabCompleter(tabHandler);
        plugin.getCommand("co").setExecutor(CommandHandler.getInstance());
        plugin.getCommand("co").setTabCompleter(tabHandler);
    }

    private static void createDataDirectory() {
        File dataDirectory = new File(ConfigHandler.path);
        if (!dataDirectory.exists()) {
            dataDirectory.mkdirs();
        }
    }

    private static void displayStartupMessages(JavaPlugin plugin) {
        PluginDescriptionFile pluginDescription = plugin.getDescription();
        ChatUtils.sendConsoleComponentStartup(Bukkit.getServer().getConsoleSender(), Phrase.build(Phrase.ENABLE_SUCCESS, ConfigHandler.EDITION_NAME));
        if (ConfigHandler.databaseType.isMySQL()) {
            Chat.console(Phrase.build(Phrase.USING_MYSQL));
        } else if (ConfigHandler.databaseType.isSQLite()) {
            Chat.console(Phrase.build(Phrase.USING_SQLITE));
        } else {
            Chat.console(Phrase.build(Phrase.USING_DATABASE, ConfigHandler.databaseType.getDisplayName()));
        }

        Chat.console("--------------------");
        Chat.console(Phrase.build(Phrase.ENJOY_COREPROTECT, pluginDescription.getName()));
        Chat.console(Phrase.build(Phrase.LINK_DISCORD, "www.coreprotect.net/discord/"));
        Chat.console("--------------------");
    }

    private static void startBackgroundServices(CoreProtect plugin) {
        UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
        Scheduler.scheduleSyncDelayedTask(plugin, () -> {
            try {
                NetworkHandler.startThread(new NetworkHandler(true, true));
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        }, 0);
        TickTimeMonitor.initialize(plugin);
        CacheHandler.startThread();
        BaseInspector.startLookups();
        Consumer.startConsumer();
        EntitySpawnTracking.initializeLoadedEntities();
        Extensions.startBackgroundService();
    }

    private static void enableMetrics(JavaPlugin plugin) {
        try {
            metrics = new Metrics(plugin, 2876);
        } catch (Exception var2) {
        }
    }

    public static void disableMetrics() {
        Metrics current = metrics;
        metrics = null;
        if (current != null) {
            try {
                current.shutdown();
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }
}
