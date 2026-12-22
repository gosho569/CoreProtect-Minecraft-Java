package net.coreprotect.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.patch.Patch;
import net.coreprotect.services.BuildMetadata;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.SystemUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.VersionUtils;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;

public class StatusCommand {
    public static void openFromUi(Player player, String label) {
        if (player != null) {
            if (!player.hasPermission("coreprotect.status")) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                if (PaperAdapter.ADAPTER != null) {
                    PaperAdapter.ADAPTER.closeUi(player);
                }
            } else {
                try (Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
                    runCommand(player, label, true, new String[]{"status"});
                }
            }
        }
    }

    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        runCommand(player, null, permission, args);
    }

    protected static void runCommand(CommandSender player, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, label, permission, flagResult.args);
                }

                return;
            }

            args = flagResult.args;
        }

        if (!permission) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            closeUiOnForcedUi(player);
        } else if (args != null && args.length > 1) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, args[1]));
            closeUiOnForcedUi(player);
        } else {
            CoreProtect instance = CoreProtect.getInstance();
            if (instance == null) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.CORE_NOT_READY));
                closeUiOnForcedUi(player);
            } else if (!CoreProtectRuntime.checkCommandReadiness(player, false)) {
                closeUiOnForcedUi(player);
            } else if (instance.getServer() == null) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.SERVER_NOT_READY));
                closeUiOnForcedUi(player);
            } else {
                PluginDescriptionFile description = instance.getDescription();
                boolean worldEditEnabled = ConfigHandler.worldeditEnabled;
                boolean worldEditInstalled = instance.getServer().getPluginManager() != null
                    && instance.getServer().getPluginManager().getPlugin("WorldEdit") != null;
                World world = player instanceof Player ? ((Player)player).getWorld() : null;
                boolean includesSenderCommand = world != null && Config.getConfig(world).PLAYER_COMMANDS;
                UiFlag capturedFlag = UiContext.current();
                String safeLabel = resolveLabel(label, player);
                long requestSeq = player instanceof Player && UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG
                    ? UiTokenStore.nextRequestSeq((Player)player)
                    : 0L;
                new Thread(() -> {
                    try (Scope ignored = UiContext.push(capturedFlag)) {
                        sendStatus(player, description, worldEditEnabled, worldEditInstalled, includesSenderCommand, safeLabel, capturedFlag, requestSeq);
                    }
                }).start();
            }
        }
    }

    private static void sendStatus(
        CommandSender player, PluginDescriptionFile description, boolean worldEditEnabled, boolean worldEditInstalled, boolean includesSenderCommand
    ) {
        sendStatus(player, description, worldEditEnabled, worldEditInstalled, includesSenderCommand, resolveLabel(null, player), UiContext.current(), 0L);
    }

    private static void sendStatus(
        CommandSender player,
        PluginDescriptionFile description,
        boolean worldEditEnabled,
        boolean worldEditInstalled,
        boolean includesSenderCommand,
        String safeLabel,
        UiFlag capturedFlag,
        long requestSeq
    ) {
        try {
            String versionCheck = "";
            if (Config.getGlobal().CHECK_UPDATES) {
                NetworkHandler.refreshUpdatesIfStale();
                String latestVersion = NetworkHandler.latestVersion();
                String latestEdgeVersion = NetworkHandler.latestEdgeVersion();
                if (latestVersion != null) {
                    versionCheck = " (" + Phrase.build(Phrase.LATEST_VERSION, "v" + latestVersion) + ")";
                } else if (latestEdgeVersion != null && !VersionUtils.isCommunityEdition()) {
                    versionCheck = " (" + Phrase.build(Phrase.LATEST_VERSION, "v" + latestEdgeVersion) + ")";
                }
            }

            String editionTitle = "CoreProtect" + (VersionUtils.isCommunityEdition() ? " Community Edition" : "");
            String headerLine = Color.WHITE + "----- " + Color.DARK_AQUA + editionTitle + Color.WHITE + " -----";
            String version = description != null && description.getVersion() != null ? description.getVersion() : BuildMetadata.pluginVersion();
            if (version == null) {
                version = "";
            }

            String versionSuffix = version.isEmpty() ? "" : " v" + version;
            String versionLine = Color.DARK_AQUA
                + Phrase.build(Phrase.STATUS_VERSION, Color.WHITE, ConfigHandler.EDITION_NAME + versionSuffix + ".")
                + versionCheck;
            String donationKey = NetworkHandler.donationKey();
            String licenseLine;
            if (donationKey != null) {
                licenseLine = Color.DARK_AQUA
                    + Phrase.build(Phrase.STATUS_LICENSE, Color.WHITE, Phrase.build(Phrase.VALID_DONATION_KEY))
                    + " ("
                    + donationKey
                    + ")";
            } else {
                licenseLine = Color.DARK_AQUA
                    + Phrase.build(Phrase.STATUS_LICENSE, Color.WHITE, Phrase.build(Phrase.INVALID_DONATION_KEY))
                    + Color.GREY
                    + "§o ("
                    + Phrase.build(Phrase.CHECK_CONFIG)
                    + ")";
            }

            DatabaseType databaseType = ConfigHandler.databaseType;
            String firstVersion = databaseType != null && !databaseType.isClickHouse() ? Patch.getFirstVersion() : "";
            if (firstVersion.length() > 0) {
                firstVersion = " (" + Phrase.build(Phrase.FIRST_VERSION, firstVersion) + ")";
            }

            String databaseName;
            if (databaseType != null) {
                databaseName = databaseType.getDisplayName();
            } else {
                databaseName = CoreProtectRuntime.active().hasOpenDatabase()
                    ? Phrase.build(Phrase.STATUS_INITIALIZED)
                    : Phrase.build(Phrase.STATUS_NOT_INITIALIZED);
            }

            if (Consumer.isPersistenceHalted() || DuckDBRecovery.isHalted()) {
                databaseName = databaseName + " " + Color.RED + Phrase.build(Phrase.STATUS_DATABASE_STATE, "\u0000{1}") + Color.WHITE;
            } else if (!ConfigHandler.databaseReachable || CoreProtectRuntime.active().isDatabaseReopenRequired() || DuckDBRecovery.isPending()) {
                databaseName = databaseName + " " + Color.RED + Phrase.build(Phrase.STATUS_DATABASE_STATE, "\u0000{2}") + Color.WHITE;
            }

            String databaseLine = Color.DARK_AQUA + Phrase.build(Phrase.STATUS_DATABASE, Color.WHITE, databaseName) + firstVersion;
            String worldEditLine = null;
            if (worldEditEnabled) {
                worldEditLine = Color.DARK_AQUA + Phrase.build(Phrase.STATUS_INTEGRATION, Color.WHITE, "WorldEdit", "\u0000{1}");
            } else if (worldEditInstalled) {
                worldEditLine = Color.DARK_AQUA + Phrase.build(Phrase.STATUS_INTEGRATION, Color.WHITE, "WorldEdit", "\u0000{2}");
            }

            String consumerLine = null;

            try {
                if (!Consumer.isRunning()) {
                    consumerLine = Color.DARK_AQUA + Phrase.build(Phrase.STATUS_CONSUMER, Color.WHITE, Phrase.build(Phrase.STATUS_NOT_RUNNING), "\u0000{2}");
                } else {
                    int consumerCount = 0;
                    int currentConsumerSize = Process.getCurrentConsumerSize();
                    if (currentConsumerSize == 0) {
                        consumerCount = Consumer.getConsumerSize(0) + Consumer.getConsumerSize(1);
                    } else {
                        int consumerId = Consumer.currentConsumer == 1 ? 1 : 0;
                        consumerCount = Consumer.getConsumerSize(consumerId) + currentConsumerSize;
                    }

                    if (consumerCount >= 1 && includesSenderCommand) {
                        consumerCount--;
                    }

                    consumerLine = Color.DARK_AQUA
                        + Phrase.build(Phrase.STATUS_CONSUMER, Color.WHITE, String.format("%,d", consumerCount), consumerCount == 1 ? "\u0000{1}" : "\u0000{2}");
                }
            } catch (Exception e) {
                ErrorReporter.report(e);
            }

            long autoPurgeRowsPurged = ConfigHandler.autoPurgeRowsPurged.get();
            String autoPurgeLine = Color.DARK_AQUA
                + Phrase.build(
                    Phrase.STATUS_AUTO_PURGE, Color.WHITE, String.format("%,d", autoPurgeRowsPurged), autoPurgeRowsPurged == 1L ? "\u0000{1}" : "\u0000{2}"
                );
            String systemLine = null;

            try {
                String cpuInfo = "x" + Runtime.getRuntime().availableProcessors() + " " + Phrase.build(Phrase.CPU_CORES);
                if (ConfigHandler.processorInfo != null) {
                    String modelName = ConfigHandler.processorInfo.getName();
                    if (modelName.contains(" CPU")) {
                        String[] split = modelName.split(" CPU")[0].split(" ");
                        modelName = split[split.length - 1];
                    } else if (modelName.contains(" Processor")) {
                        String[] split = modelName.split(" Processor")[0].split(" ");
                        modelName = split[split.length - 1];
                    }

                    String cpuSpeed = String.valueOf(ConfigHandler.processorInfo.getMaxFrequency());
                    double speedVal = Long.valueOf(cpuSpeed).longValue() / 1.0E9;
                    if (speedVal < 0.01 && SystemUtils.isAppleSilicon()) {
                        Double appleSiliconSpeed = SystemUtils.getAppleSiliconSpeed();
                        if (appleSiliconSpeed != null) {
                            speedVal = appleSiliconSpeed;
                        }
                    }

                    cpuSpeed = String.format("%.2f", speedVal);
                    if (speedVal >= 0.01) {
                        cpuInfo = "x" + Runtime.getRuntime().availableProcessors() + " " + cpuSpeed + "GHz " + modelName + ".";
                    }
                }

                Runtime runtime = Runtime.getRuntime();
                String usedRAM = formatHeapBytes(runtime.totalMemory() - runtime.freeMemory());
                String totalRAM = formatHeapBytes(runtime.maxMemory());
                String systemInformation = Phrase.build(Phrase.RAM_STATS, usedRAM, totalRAM);
                if (cpuInfo.length() > 0) {
                    systemInformation = cpuInfo + " (" + systemInformation + ")";
                }

                systemLine = Color.DARK_AQUA + Phrase.build(Phrase.STATUS_SYSTEM, Color.WHITE, systemInformation);
            } catch (Exception e) {
                ErrorReporter.report(e);
            }

            if (player instanceof Player && UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG) {
                Player targetPlayer = (Player)player;
                List<UiBodyLine> body = new ArrayList<>();
                body.add(toStatusRow(versionLine));
                body.add(toStatusRow(licenseLine));
                body.add(toStatusRow(databaseLine));
                if (worldEditLine != null) {
                    body.add(toStatusRow(worldEditLine));
                }

                if (consumerLine != null) {
                    body.add(toStatusRow(consumerLine));
                }

                body.add(toStatusRow(autoPurgeLine));
                if (systemLine != null) {
                    body.add(toStatusRow(systemLine));
                }

                body.add(toStatusRow(Color.DARK_AQUA + Phrase.build(Phrase.LINK_DISCORD, Color.WHITE, "www.coreprotect.net/discord/")));
                body.add(toStatusRow(Color.DARK_AQUA + Phrase.build(Phrase.LINK_PATREON, Color.WHITE, "www.patreon.com/coreprotect/")));
                String finalDatabaseLine = databaseLine;
                String finalWorldEditLine = worldEditLine;
                String finalConsumerLine = consumerLine;
                String finalSystemLine = systemLine;
                dispatchStatusDialog(
                    targetPlayer,
                    editionTitle,
                    body,
                    safeLabel,
                    capturedFlag,
                    requestSeq,
                    () -> emitChatStatus(
                        player, headerLine, versionLine, licenseLine, finalDatabaseLine, finalWorldEditLine, finalConsumerLine, autoPurgeLine, finalSystemLine
                    )
                );
                return;
            }

            emitChatStatus(player, headerLine, versionLine, licenseLine, databaseLine, worldEditLine, consumerLine, autoPurgeLine, systemLine);
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void dispatchStatusDialog(
        Player player, String title, List<UiBodyLine> body, String label, UiFlag capturedFlag, long requestSeq, Runnable chatFallback
    ) {
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin != null && plugin.isEnabled()) {
            SenderConnection connection = Util.captureSenderConnection(player);
            Scheduler.executeEntityTask(plugin, player, () -> {
                if (connection.isConnected()) {
                    if (!CoreProtectRuntime.hasBoundActiveRuntime() || CoreProtectRuntime.active().isReadyForCommand()) {
                        if (requestSeq <= 0L || UiTokenStore.isLatestRequest(player, requestSeq)) {
                            try (Scope ignored = UiContext.push(capturedFlag)) {
                                if (!showStatusScreen(player, title, body, label)) {
                                    chatFallback.run();
                                }
                            }
                        }
                    }
                }
            }, chatFallback);
        } else {
            chatFallback.run();
        }
    }

    private static boolean showStatusScreen(Player player, String title, List<UiBodyLine> body, String label) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = resolveLabel(label, player);
            Builder screen = UiScreen.builder(title).body(body).columns(2).closeOnAction(false);
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_REFRESH), UiAction.callback((p, r) -> openFromUi(p, safeLabel))));
            if (player.hasPermission("coreprotect.reload")) {
                screen.addButton(
                    UiButton.of(Phrase.build(Phrase.UI_ACTION_RELOAD_CONFIG), UiAction.callback((p, r) -> ReloadCommand.openConfirmation(p, safeLabel)))
                );
            }

            screen.addButton(UiButton.of("Discord", "https://www.coreprotect.net/discord/", UiAction.openUrl("https://www.coreprotect.net/discord/")));
            screen.addButton(UiButton.of("Patreon", "https://www.patreon.com/coreprotect/", UiAction.openUrl("https://www.patreon.com/coreprotect/")));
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

    private static UiBodyLine toStatusRow(String line) {
        if (line == null) {
            return UiBodyLine.of("");
        }

        int sep = line.indexOf(58);
        if (sep < 0) {
            sep = line.indexOf(65306);
        }

        if (sep > 0 && sep < 40) {
            String key = line.substring(0, sep + 1);
            String rest = line.substring(sep + 1);
            return UiBodyLine.row(key, stripLeadingSpaceAfterFormatting(rest));
        } else {
            return UiBodyLine.of(line);
        }
    }

    private static String stripLeadingSpaceAfterFormatting(String text) {
        int i = 0;

        while (i + 1 < text.length() && text.charAt(i) == 167) {
            i += 2;
        }

        return i < text.length() && text.charAt(i) == ' ' ? text.substring(0, i) + text.substring(i + 1) : text;
    }

    private static void emitChatStatus(
        CommandSender player,
        String headerLine,
        String versionLine,
        String licenseLine,
        String databaseLine,
        String worldEditLine,
        String consumerLine,
        String autoPurgeLine,
        String systemLine
    ) {
        Chat.sendMessage(player, headerLine);
        Chat.sendMessage(player, versionLine);
        Chat.sendMessage(player, licenseLine);
        Chat.sendMessage(player, databaseLine);
        if (worldEditLine != null) {
            Chat.sendMessage(player, worldEditLine);
        }

        if (consumerLine != null) {
            Chat.sendMessage(player, consumerLine);
        }

        Chat.sendMessage(player, autoPurgeLine);
        if (systemLine != null) {
            Chat.sendMessage(player, systemLine);
        }

        Chat.sendLink(player, Color.DARK_AQUA, Phrase.LINK_DISCORD, Color.WHITE, "www.coreprotect.net/discord/", "https://www.coreprotect.net/discord/");
        Chat.sendLink(player, Color.DARK_AQUA, Phrase.LINK_PATREON, Color.WHITE, "www.patreon.com/coreprotect/", "https://www.patreon.com/coreprotect/");
    }

    private static void closeUiOnForcedUi(CommandSender sender) {
        if (UiContext.current() == UiFlag.FORCE_UI && sender instanceof Player && PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi((Player)sender);
        }
    }

    private static String resolveLabel(String label, CommandSender sender) {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        }

        if (sender instanceof Player) {
            if (sender.hasPermission("coreprotect.co")) {
                return "co";
            }

            if (sender.hasPermission("coreprotect.core")) {
                return "core";
            }

            if (sender.hasPermission("coreprotect.coreprotect")) {
                return "coreprotect";
            }
        }

        return "co";
    }

    static String formatHeapBytes(long bytes) {
        return String.format(Locale.ROOT, "%.2f", bytes / 1.0737418E9F);
    }
}
