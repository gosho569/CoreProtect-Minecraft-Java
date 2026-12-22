package net.coreprotect.command;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiButton;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiNavigation;
import net.coreprotect.command.ui.UiScreen;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.command.ui.UiScreen.Builder;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.LookupThrottle.Claim;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class ReloadCommand {
    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, permission, flagResult.args);
                }

                return;
            }

            args = flagResult.args;
        }

        if (permission) {
            if (args != null && args.length > 1) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, args[1]));
                return;
            }

            if (!checkReloadGuards(player)) {
                return;
            }

            Claim claim = LookupThrottle.acquire(player, 100L);
            if (claim == null) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
                return;
            }

            UiFlag capturedFlag = UiContext.current();
            boolean deliverUiCompletion = player instanceof Player && UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG;
            SenderConnection senderConnection = deliverUiCompletion ? Util.captureSenderConnection((Player)player) : null;

            try {
                new Thread(() -> {
                    try (Scope ignored = UiContext.push(capturedFlag)) {
                        boolean reloaded = performReload(player, claim::close);
                        if (deliverUiCompletion && senderConnection != null) {
                            CoreProtect plugin = CoreProtect.getInstance();
                            if (plugin != null && plugin.isEnabled()) {
                                Player targetPlayer = (Player)player;
                                Scheduler.executeEntityTask(plugin, targetPlayer, () -> {
                                    if (senderConnection.isConnected()) {
                                        try (Scope uiScope = UiContext.push(capturedFlag)) {
                                            showReloadComplete(targetPlayer, "co", reloaded);
                                        }
                                    }
                                }, null);
                            }
                        }
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    } finally {
                        claim.close();
                    }
                }).start();
            } catch (RuntimeException | Error e) {
                claim.close();
                throw e;
            }
        } else {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        }
    }

    public static boolean openConfirmation(Player player, String label) {
        if (player == null) {
            return false;
        }

        if (!player.hasPermission("coreprotect.reload")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }

            return false;
        } else if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        } else if (!checkReloadGuards(player)) {
            PaperAdapter.ADAPTER.closeUi(player);
            return false;
        } else {
            String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
            String token = UiTokenStore.issueToken(player, "reload");
            if (token == null) {
                PaperAdapter.ADAPTER.closeUi(player);
                return false;
            } else {
                Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_CONFIRM_RELOAD));
                screen.columns(2);
                screen.addBody(Color.WHITE + Phrase.build(Phrase.HELP_RELOAD_COMMAND));
                screen.addBody(Color.RED + Phrase.build(Phrase.UI_NOTE_RELOAD_PAUSE));
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CONFIRM), UiAction.callback((confirmedPlayer, ignored) -> {
                    if (!confirmedPlayer.hasPermission("coreprotect.reload")) {
                        Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                        PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                    } else if (!UiTokenStore.consumeToken(confirmedPlayer, token, "reload")) {
                        Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                        PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                    } else if (!checkReloadGuards(confirmedPlayer)) {
                        PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                    } else {
                        PaperAdapter.ADAPTER.closeUi(confirmedPlayer);

                        try (Scope ignored2 = UiContext.push(UiFlag.FORCE_UI)) {
                            runCommand(confirmedPlayer, true, new String[]{"reload"});
                        }
                    }
                })));
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((backPlayer, ignored) -> {
                    if (!UiNavigation.openMenu(backPlayer, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(backPlayer);
                    }
                })));
                screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, 150, null));
                return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
            }
        }
    }

    private static boolean showReloadComplete(Player player, String label, boolean reloaded) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
            Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_RELOAD_COMPLETE)).columns(2);
            screen.addBody(UiBodyLine.of(reloaded ? Color.WHITE : Color.RED, Phrase.build(reloaded ? Phrase.RELOAD_SUCCESS : Phrase.RELOAD_FAILED)));
            if (player.hasPermission("coreprotect.status")) {
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_TITLE_STATUS), UiAction.callback((p, r) -> StatusCommand.openFromUi(p, safeLabel))));
            }

            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((p, r) -> {
                if (!UiNavigation.openMenu(p, safeLabel)) {
                    PaperAdapter.ADAPTER.closeUi(p);
                }
            })));
            screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null));
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    private static boolean checkReloadGuards(CommandSender player) {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        } else if (ConfigHandler.purgeRunning) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return false;
        } else if (Consumer.isDatabaseReloadRunning()) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_IN_PROGRESS));
            return false;
        } else {
            return CoreProtectRuntime.checkCommandReadiness(player, false);
        }
    }

    static boolean performReload(CommandSender player) throws InterruptedException {
        return performReload(player, null);
    }

    static boolean performReload(CommandSender player, Runnable beforeCompletionOutput) throws InterruptedException {
        return CoreProtectRuntime.active().performLegacyReload(player, beforeCompletionOutput);
    }
}
