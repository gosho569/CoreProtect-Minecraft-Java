package net.coreprotect.database.rollback;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.RollbackReviewUi;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.RollbackReviewUi.SummaryData;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

public class RollbackComplete {
    public static void output(
        CommandSender user,
        Location location,
        List<String> checkUsers,
        List<Object> restrictList,
        Map<Object, Boolean> excludeList,
        List<String> excludeUserList,
        List<Integer> actionList,
        String timeString,
        Integer chunkCount,
        Double seconds,
        Integer itemCount,
        Integer blockCount,
        Integer entityCount,
        int rollbackType,
        Integer[] radius,
        boolean verbose,
        boolean restrictWorld,
        int preview
    ) {
        try {
            if (preview == 2) {
                if (user instanceof Player && UiDeliveryMode.resolve(user, false) == UiDeliveryMode.DIALOG) {
                    Player player = (Player)user;
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin != null && plugin.isEnabled()) {
                        UiFlag capturedFlag = UiContext.current();
                        SenderConnection senderConnection = Util.captureSenderConnection(player);
                        SummaryData cancelledSummary = new SummaryData(
                            preview,
                            rollbackType,
                            Phrase.build(Phrase.PREVIEW_CANCELLED),
                            List.of(UiBodyLine.of(Color.WHITE + Phrase.build(Phrase.PREVIEW_CANCELLED))),
                            location,
                            checkUsers,
                            radius,
                            restrictWorld,
                            restrictList,
                            excludeList,
                            excludeUserList,
                            actionList,
                            null
                        );
                        Scheduler.executeEntityTask(plugin, player, () -> {
                            if (senderConnection.isConnected() && CoreProtectRuntime.active().isReadyForCommand()) {
                                try (Scope ignored = UiContext.push(capturedFlag)) {
                                    if (!RollbackReviewUi.show(player, cancelledSummary, null, 0L)) {
                                        Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED));
                                    }
                                }
                            }
                        }, () -> Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED)));
                        return;
                    }
                }

                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED));
                return;
            }

            List<String> summaryLines = buildSummaryLines(
                location,
                checkUsers,
                restrictList,
                excludeList,
                excludeUserList,
                actionList,
                timeString,
                chunkCount,
                seconds,
                itemCount,
                blockCount,
                entityCount,
                rollbackType,
                radius,
                verbose,
                restrictWorld,
                preview
            );
            String users = formatUsersLabel(location, checkUsers, restrictWorld);
            if ((preview == 0 || preview == 1) && user instanceof Player && UiDeliveryMode.resolve(user, false) == UiDeliveryMode.DIALOG) {
                Player player = (Player)user;
                CoreProtect plugin = CoreProtect.getInstance();
                if (plugin != null && plugin.isEnabled()) {
                    UiFlag capturedFlag = UiContext.current();
                    SenderConnection senderConnection = Util.captureSenderConnection(player);
                    SavedRollbackStore store = ConfigHandler.savedRollbackStore();
                    List<Object> compatList = store.resolveForCommand(player, ConfigHandler.lastRollback);
                    SavedRollbackEntry expectedEntry = compatList != null ? store.entryFor(player, compatList) : null;
                    long expectedGeneration = store.generation();
                    String title = preview > 0
                        ? Phrase.build(Phrase.UI_PENDING_PREVIEW, rollbackType == 0 ? "\u0000{1}" : "\u0000{2}")
                        : Phrase.build(Phrase.ROLLBACK_COMPLETED, Chat.escapeComponentTags(users), rollbackType == 0 ? "\u0000{1}" : "\u0000{2}");
                    List<UiBodyLine> bodyLines = new ArrayList<>(summaryLines.size());

                    for (String line : summaryLines) {
                        bodyLines.add(toSummaryBodyLine(line));
                    }

                    SummaryData summaryData = new SummaryData(
                        preview,
                        rollbackType,
                        title,
                        bodyLines,
                        location,
                        checkUsers,
                        radius,
                        restrictWorld,
                        restrictList,
                        excludeList,
                        excludeUserList,
                        actionList,
                        null
                    );
                    Scheduler.executeEntityTask(plugin, player, () -> {
                        if (senderConnection.isConnected() && CoreProtectRuntime.active().isReadyForCommand()) {
                            try (Scope ignored = UiContext.push(capturedFlag)) {
                                if (!RollbackReviewUi.show(player, summaryData, expectedEntry, expectedGeneration)) {
                                    sendChatSummary(user, summaryLines, preview);
                                }
                            }
                        }
                    }, () -> sendChatSummary(user, summaryLines, preview));
                    return;
                }
            }

            sendChatSummary(user, summaryLines, preview);
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static UiBodyLine toSummaryBodyLine(String line) {
        if (line == null) {
            return UiBodyLine.of("");
        }

        int sep = line.indexOf(": ");
        int sepLen = 2;
        if (sep < 0) {
            sep = line.indexOf("：");
            sepLen = 1;
        }

        int firstQuote = line.indexOf(34);
        if (sep <= 0 || sep >= 40 || firstQuote >= 0 && firstQuote <= sep) {
            return UiBodyLine.of(Color.WHITE + Chat.escapeComponentTags(line));
        }

        String key = line.substring(0, sep + 1);
        String val = line.substring(sep + sepLen).trim();
        return UiBodyLine.row(Color.GREY + Chat.escapeComponentTags(key), Color.WHITE + Chat.escapeComponentTags(val));
    }

    private static void sendChatSummary(CommandSender user, List<String> summaryLines, int preview) {
        Chat.sendMessage(user, "-----");

        for (String line : summaryLines) {
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + line);
        }

        Chat.sendMessage(user, "-----");
        if (preview > 0) {
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PLEASE_SELECT, "/co apply", "/co cancel"));
        }
    }

    private static String formatUsersLabel(Location location, List<String> checkUsers, boolean restrictWorld) {
        StringBuilder usersBuilder = new StringBuilder();

        for (String value : checkUsers) {
            if (usersBuilder.length() == 0) {
                usersBuilder.append(value);
            } else {
                usersBuilder.append(", ").append(value);
            }
        }

        String users = usersBuilder.toString();
        if (users.equals("#global") && restrictWorld && location != null && location.getWorld() != null) {
            users = "#" + location.getWorld().getName();
        }

        return users;
    }

    private static List<String> buildSummaryLines(
        Location location,
        List<String> checkUsers,
        List<Object> restrictList,
        Map<Object, Boolean> excludeList,
        List<String> excludeUserList,
        List<Integer> actionList,
        String timeString,
        Integer chunkCount,
        Double seconds,
        Integer itemCount,
        Integer blockCount,
        Integer entityCount,
        int rollbackType,
        Integer[] radius,
        boolean verbose,
        boolean restrictWorld,
        int preview
    ) {
        List<String> lines = new ArrayList<>();
        String users = formatUsersLabel(location, checkUsers, restrictWorld);
        if (preview > 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, "\u0000{3}"));
        } else if (rollbackType == 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, "\u0000{1}"));
        } else if (rollbackType == 1) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, "\u0000{2}"));
        }

        if (preview == 1 || rollbackType == 0 || rollbackType == 1) {
            lines.add(Phrase.build(Phrase.ROLLBACK_TIME, timeString));
        }

        if (radius != null) {
            int worldedit = radius[7];
            if (worldedit == 0) {
                Integer rollbackRadius = radius[0];
                lines.add(Phrase.build(Phrase.ROLLBACK_RADIUS, rollbackRadius.toString(), rollbackRadius == 1 ? "\u0000{1}" : "\u0000{2}"));
            } else {
                lines.add(Phrase.build(Phrase.ROLLBACK_SELECTION, "#worldedit"));
            }
        }

        if (restrictWorld && radius == null && location != null && location.getWorld() != null) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, location.getWorld().getName(), "\u0000{1}"));
        }

        if (LookupActions.isInventoryLookup(actionList)) {
            if (actionList.contains(0)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+inventory", "\u0000{2}"));
            } else if (actionList.contains(1)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-inventory", "\u0000{2}"));
            } else {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "inventory", "\u0000{2}"));
            }
        } else if (actionList.contains(4)) {
            if (actionList.contains(0)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-container", "\u0000{2}"));
            } else if (actionList.contains(1)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+container", "\u0000{2}"));
            } else {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "container", "\u0000{2}"));
            }
        } else if (actionList.contains(10)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "sign", "\u0000{2}"));
        } else if (actionList.contains(0) && actionList.contains(1)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "block", "\u0000{2}"));
        } else if (actionList.contains(0)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-block", "\u0000{2}"));
        } else if (actionList.contains(1)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+block", "\u0000{2}"));
        }

        if (actionList.contains(3) && actionList.contains(13)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "kill, spawn", "\u0000{2}"));
        } else if (actionList.contains(3)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "kill", "\u0000{2}"));
        } else if (actionList.contains(13)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "spawn", "\u0000{2}"));
        }

        if (restrictList.size() > 0) {
            StringBuilder restrictTargets = new StringBuilder();
            boolean material = false;
            boolean item = false;
            boolean entity = false;
            int targetCount = 0;

            for (Object restrictTarget : restrictList) {
                String targetName = "";
                if (restrictTarget instanceof Material) {
                    targetName = ((Material)restrictTarget).name().toLowerCase(Locale.ROOT);
                    item = !item ? !((Material)restrictTarget).isBlock() : item;
                    material = true;
                } else if (restrictTarget instanceof String) {
                    targetName = ((String)restrictTarget).toLowerCase(Locale.ROOT);
                    material = true;
                } else if (restrictTarget instanceof EntityType) {
                    targetName = ((EntityType)restrictTarget).name().toLowerCase(Locale.ROOT);
                    entity = true;
                }

                if (targetCount == 0) {
                    restrictTargets.append(targetName);
                } else {
                    restrictTargets.append(", ").append(targetName);
                }

                targetCount++;
            }

            String targetType = "\u0000{3}";
            if (material && !item && !entity) {
                targetType = "\u0000{1}";
            } else if (material && item && !entity) {
                targetType = "\u0000{3}";
            } else if (entity && !material) {
                targetType = "\u0000{2}";
            }

            lines.add(Phrase.build(Phrase.ROLLBACK_INCLUDE, restrictTargets.toString(), "\u0000{1}", targetType, targetCount == 1 ? "\u0000{1}" : "\u0000{2}"));
        }

        if (excludeList.size() > 0) {
            StringBuilder excludeTargets = new StringBuilder();
            boolean material = false;
            boolean item = false;
            boolean entity = false;
            int excludeCount = 0;

            for (Entry<Object, Boolean> entry : excludeList.entrySet()) {
                Object excludeTarget = entry.getKey();
                Boolean excludeTargetInternal = entry.getValue();
                if (!Boolean.TRUE.equals(excludeTargetInternal)
                    && (
                        !LookupActions.isInventoryLookup(actionList)
                            || !excludeTarget.equals(Material.FIRE) && !excludeTarget.equals(Material.WATER) && !excludeTarget.equals(Material.FARMLAND)
                    )) {
                    String targetName = "";
                    if (excludeTarget instanceof Material) {
                        targetName = ((Material)excludeTarget).name().toLowerCase(Locale.ROOT);
                        item = !item ? !((Material)excludeTarget).isBlock() : item;
                        material = true;
                    } else if (excludeTarget instanceof String) {
                        targetName = ((String)excludeTarget).toLowerCase(Locale.ROOT);
                        material = true;
                    } else if (excludeTarget instanceof EntityType) {
                        targetName = ((EntityType)excludeTarget).name().toLowerCase(Locale.ROOT);
                        entity = true;
                    }

                    if (excludeCount == 0) {
                        excludeTargets.append(targetName);
                    } else {
                        excludeTargets.append(", ").append(targetName);
                    }

                    excludeCount++;
                }
            }

            String targetType = "\u0000{3}";
            if (material && !item && !entity) {
                targetType = "\u0000{1}";
            } else if (material && item && !entity) {
                targetType = "\u0000{3}";
            } else if (entity && !material) {
                targetType = "\u0000{2}";
            }

            if (excludeCount > 0) {
                lines.add(
                    Phrase.build(Phrase.ROLLBACK_INCLUDE, excludeTargets.toString(), "\u0000{2}", targetType, excludeCount == 1 ? "\u0000{1}" : "\u0000{2}")
                );
            }
        }

        if (excludeUserList.size() > 0) {
            StringBuilder excludeUsers = new StringBuilder();
            int excludeCount = 0;

            for (String excludeUser : excludeUserList) {
                if (!LookupActions.isInventoryLookup(actionList) || !excludeUser.equals("#hopper")) {
                    if (excludeCount == 0) {
                        excludeUsers.append(excludeUser);
                    } else {
                        excludeUsers.append(", ").append(excludeUser);
                    }

                    excludeCount++;
                }
            }

            if (excludeCount > 0) {
                lines.add(Phrase.build(Phrase.ROLLBACK_EXCLUDED_USERS, excludeUsers.toString(), excludeCount == 1 ? "\u0000{1}" : "\u0000{2}"));
            }
        }

        StringBuilder modifiedData = new StringBuilder();
        Integer modifyCount = 0;
        if (actionList.contains(5)) {
            modifiedData.append(Phrase.build(Phrase.AMOUNT_ITEM, NumberFormat.getInstance().format(itemCount), itemCount == 1 ? "\u0000{1}" : "\u0000{2}"));
            modifyCount = modifyCount + 1;
        } else {
            if (itemCount > 0 || actionList.contains(4)) {
                modifiedData.append(Phrase.build(Phrase.AMOUNT_ITEM, NumberFormat.getInstance().format(itemCount), itemCount == 1 ? "\u0000{1}" : "\u0000{2}"));
                modifyCount = modifyCount + 1;
            }

            if (entityCount > 0) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }

                modifiedData.append(
                    Phrase.build(Phrase.AMOUNT_ENTITY, NumberFormat.getInstance().format(entityCount), entityCount == 1 ? "\u0000{1}" : "\u0000{2}")
                );
                modifyCount = modifyCount + 1;
            }

            if (blockCount > 0 || !actionList.contains(4) || preview > 0) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }

                modifiedData.append(
                    Phrase.build(Phrase.AMOUNT_BLOCK, NumberFormat.getInstance().format(blockCount), blockCount == 1 ? "\u0000{1}" : "\u0000{2}")
                );
                modifyCount = modifyCount + 1;
            }
        }

        StringBuilder modifiedDataVerbose = new StringBuilder();
        if (verbose && preview == 0 && !actionList.contains(11)) {
            if (chunkCount > -1 && modifyCount < 3) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }

                modifiedData.append(
                    Phrase.build(Phrase.AMOUNT_CHUNK, NumberFormat.getInstance().format(chunkCount), chunkCount == 1 ? "\u0000{1}" : "\u0000{2}")
                );
                modifyCount = modifyCount + 1;
            } else if (chunkCount > 1) {
                modifiedDataVerbose.append(
                    Phrase.build(Phrase.AMOUNT_CHUNK, NumberFormat.getInstance().format(chunkCount), chunkCount == 1 ? "\u0000{1}" : "\u0000{2}")
                );
            }
        }

        lines.add(Phrase.build(Phrase.ROLLBACK_MODIFIED, modifiedData.toString(), preview == 0 ? "\u0000{1}" : "\u0000{2}"));
        if (modifiedDataVerbose.length() > 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_MODIFIED, modifiedDataVerbose.toString(), preview == 0 ? "\u0000{1}" : "\u0000{2}"));
        }

        if (preview == 0) {
            BigDecimal decimalSeconds = new BigDecimal(seconds).setScale(1, RoundingMode.HALF_EVEN);
            lines.add(
                Phrase.build(
                    Phrase.ROLLBACK_LENGTH,
                    decimalSeconds.stripTrailingZeros().toPlainString(),
                    decimalSeconds.doubleValue() == 1.0 ? "\u0000{1}" : "\u0000{2}"
                )
            );
        }

        return lines;
    }
}
