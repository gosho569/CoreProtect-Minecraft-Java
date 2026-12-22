package net.coreprotect;

import java.io.File;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.PluginInitializationService;
import net.coreprotect.services.ShutdownService;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class CoreProtect extends JavaPlugin {
    private static CoreProtect instance;
    private final CoreProtectAPI api = new CoreProtectAPI(this);
    private volatile CoreProtectRuntime runtime = CoreProtectRuntime.forPlugin(this);

    public static CoreProtect getInstance() {
        return instance;
    }

    public CoreProtectAPI getAPI() {
        return this.api;
    }

    public CoreProtectRuntime getRuntime() {
        return this.runtime;
    }

    @Override
    public void onEnable() {
        instance = this;
        if (this.runtime == null) {
            this.runtime = CoreProtectRuntime.forPlugin(this);
        }

        ConfigHandler.path = this.getDataFolder().getPath() + File.separator;
        boolean initialized = PluginInitializationService.initializePlugin(this);
        if (!initialized) {
            Chat.console(Phrase.build(Phrase.ENABLE_FAILED, ConfigHandler.EDITION_NAME));
            this.getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        CoreProtectRuntime activeRuntime = this.runtime;
        if (activeRuntime != null) {
            activeRuntime.beginShutdown();
        }

        try {
            ShutdownService.safeShutdown(this);
            ErrorReporter.shutdownAndDrain(2000L);
        } finally {
            if (activeRuntime != null) {
                activeRuntime.markEnableFailed();
                activeRuntime.completeLegacyShutdownCleanup();
                CoreProtectRuntime.unbindActive(activeRuntime);
            }
        }
    }

    public boolean isAdvancedChestsEnabled() {
        Plugin advancedChests = this.getServer().getPluginManager().getPlugin("AdvancedChests");
        return advancedChests != null && advancedChests.isEnabled();
    }
}
