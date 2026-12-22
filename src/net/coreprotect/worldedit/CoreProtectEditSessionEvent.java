package net.coreprotect.worldedit;

import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.EditSession.Stage;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Bukkit;

public class CoreProtectEditSessionEvent {
    private static volatile boolean initialized = false;
    private static volatile boolean isFAWE = false;
    private static final CoreProtectEditSessionEvent event = new CoreProtectEditSessionEvent();

    public static boolean isInitialized() {
        return initialized;
    }

    public static boolean isFAWE() {
        return isFAWE;
    }

    @Subscribe
    public void onEditSessionEvent(EditSessionEvent event) {
        if (event.getActor() != null && event.getWorld() != null && event.getStage() == Stage.BEFORE_CHANGE) {
            if (isFAWE) {
                event.setExtent(FastAsyncWorldEditLogger.wrap(event.getActor(), event.getWorld(), event.getExtent()));
            } else {
                event.setExtent(new CoreProtectLogger(event.getActor(), event.getWorld(), event.getExtent()));
            }
        }
    }

    public static synchronized void register() {
        if (!isInitialized()) {
            try {
                isFAWE = Bukkit.getServer().getPluginManager().getPlugin("FastAsyncWorldEdit") != null;
                WorldEdit.getInstance().getEventBus().register(event);
                initialized = true;
                ConfigHandler.worldeditEnabled = true;
            } catch (Exception | LinkageError var1) {
            }

            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                try {
                    if (isInitialized()) {
                        Chat.console(Phrase.build(Phrase.INTEGRATION_SUCCESS, isFAWE() ? "FastAsyncWorldEdit" : "WorldEdit", "\u0000{1}"));
                    } else {
                        Chat.console(Phrase.build(Phrase.INTEGRATION_ERROR, isFAWE() ? "FastAsyncWorldEdit" : "WorldEdit", "\u0000{1}"));
                    }
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            });
        }
    }

    public static synchronized void unregister() {
        if (isInitialized()) {
            try {
                WorldEdit.getInstance().getEventBus().unregister(event);
                initialized = false;
                ConfigHandler.worldeditEnabled = false;
                Chat.console(Phrase.build(Phrase.INTEGRATION_SUCCESS, isFAWE() ? "FastAsyncWorldEdit" : "WorldEdit", "\u0000{2}"));
            } catch (Exception | LinkageError e) {
                Chat.console(Phrase.build(Phrase.INTEGRATION_ERROR, isFAWE() ? "FastAsyncWorldEdit" : "WorldEdit", "\u0000{2}"));
            }
        }
    }
}
