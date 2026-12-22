package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import net.coreprotect.command.ApplyCommand;
import net.coreprotect.command.CancelCommand;
import net.coreprotect.command.UndoCommand;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

public final class RollbackReviewUi {
    private RollbackReviewUi() {
    }

    public static boolean show(Player player, RollbackReviewUi.SummaryData summary, SavedRollbackEntry expectedEntry, long expectedGeneration) {
        if (player == null || summary == null) {
            return false;
        }

        if (PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = RollbackBuilderUi.resolveLabel(summary.label, player);
            UiScreen.Builder screen = UiScreen.builder(summary.title);
            screen.columns(2);
            screen.body(summary.bodyLines);
            if (summary.preview == 1) {
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_APPLY_PREVIEW),
                        UiAction.callback((clickedPlayer, ignored) -> handlePreviewAction(clickedPlayer, expectedEntry, expectedGeneration, true))
                    )
                );
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_CANCEL_PREVIEW),
                        UiAction.callback((clickedPlayer, ignored) -> handlePreviewAction(clickedPlayer, expectedEntry, expectedGeneration, false))
                    )
                );
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_ADJUST_FILTERS),
                        UiAction.callback((clickedPlayer, ignored) -> handleAdjustFilters(clickedPlayer, safeLabel, summary, expectedEntry, expectedGeneration))
                    )
                );
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((clickedPlayer, ignored) -> {
                    if (!UiNavigation.openMenu(clickedPlayer, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(clickedPlayer);
                    }
                })));
            } else if (summary.preview == 2) {
                boolean canOpenBuilder = summary.rollbackType == 1 ? player.hasPermission("coreprotect.restore") : player.hasPermission("coreprotect.rollback");
                if (canOpenBuilder) {
                    screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ADJUST_FILTERS), UiAction.callback((clickedPlayer, ignored) -> {
                        if (!UiNavigation.openRollbackBuilder(clickedPlayer, safeLabel, summary.rollbackType == 1, buildBuilderDraft(summary, expectedEntry))) {
                            PaperAdapter.ADAPTER.closeUi(clickedPlayer);
                        }
                    })));
                }

                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((clickedPlayer, ignored) -> {
                    if (!UiNavigation.openMenu(clickedPlayer, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(clickedPlayer);
                    }
                })));
            } else {
                boolean hasRollbackPerm = player.hasPermission("coreprotect.rollback") || player.hasPermission("coreprotect.restore");
                if (expectedEntry != null && !expectedEntry.isPreview() && hasRollbackPerm) {
                    screen.addButton(
                        UiButton.of(
                            Phrase.build(Phrase.UI_ACTION_UNDO),
                            UiAction.callback(
                                (clickedPlayer, ignored) -> UndoCommand.openConfirmation(clickedPlayer, safeLabel, expectedEntry, expectedGeneration)
                            )
                        )
                    );
                }

                if (player.hasPermission("coreprotect.lookup")) {
                    screen.addButton(
                        UiButton.of(
                            Phrase.build(Phrase.UI_ACTION_LOOKUP_AREA),
                            UiAction.callback(
                                (clickedPlayer, ignored) -> UiNavigation.openLookupBuilder(
                                    clickedPlayer, safeLabel, buildLookupAreaDraft(summary, expectedEntry)
                                )
                            )
                        )
                    );
                }

                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((clickedPlayer, ignored) -> UiNavigation.openMenu(clickedPlayer, safeLabel))
                    )
                );
            }

            screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null));
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    public static boolean showError(Player player, String title, String errorMessage, String label) {
        if (player == null) {
            return false;
        }

        if (PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = RollbackBuilderUi.resolveLabel(label, player);
            UiScreen.Builder screen = UiScreen.builder(title == null ? Phrase.build(Phrase.UI_TITLE_MENU) : title);
            screen.columns(2);
            if (errorMessage != null && !errorMessage.isBlank()) {
                for (String line : RollbackBuilderUi.splitBannerLines(errorMessage)) {
                    screen.addBody(UiBodyLine.of(Color.RED, line));
                }
            }

            screen.addButton(
                UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((clickedPlayer, ignored) -> UiNavigation.openMenu(clickedPlayer, safeLabel)))
            );
            screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null));
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    private static void handlePreviewAction(Player player, SavedRollbackEntry expectedEntry, long expectedGeneration, boolean apply) {
        if (!player.hasPermission("coreprotect.rollback") && !player.hasPermission("coreprotect.restore")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
        } else {
            SavedRollbackStore store = ConfigHandler.savedRollbackStore();
            List<Object> currentCompat = store.resolveForCommand(player, ConfigHandler.lastRollback);
            SavedRollbackEntry currentEntry = currentCompat != null ? store.entryFor(player, currentCompat) : null;
            if (expectedEntry == null
                || store.generation() != expectedGeneration
                || currentCompat == null
                || currentCompat != expectedEntry.compatList()
                || currentEntry != expectedEntry
                || !expectedEntry.isPreview()
                || !store.isOriginCurrent(player, currentCompat)) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, "\u0000{1}"));
                PaperAdapter.ADAPTER.closeUi(player);
            } else if (!CoreProtectRuntime.checkCommandReadiness(player, true)) {
                PaperAdapter.ADAPTER.closeUi(player);
            } else {
                PaperAdapter.ADAPTER.closeUi(player);
                if (apply) {
                    ApplyCommand.applySavedPreview(player, null, currentCompat);
                } else {
                    CancelCommand.cancelPreview(player, null, currentCompat);
                }
            }
        }
    }

    private static void handleAdjustFilters(
        Player player, String label, RollbackReviewUi.SummaryData summary, SavedRollbackEntry expectedEntry, long expectedGeneration
    ) {
        boolean restore = summary.rollbackType == 1;
        String requiredPerm = restore ? "coreprotect.restore" : "coreprotect.rollback";
        if (!player.hasPermission(requiredPerm)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
        } else {
            UiFilterDraft builderDraft = buildBuilderDraft(summary, expectedEntry);
            SavedRollbackStore store = ConfigHandler.savedRollbackStore();
            List<Object> currentCompat = store.resolveForCommand(player, ConfigHandler.lastRollback);
            SavedRollbackEntry currentEntry = currentCompat != null ? store.entryFor(player, currentCompat) : null;
            if (expectedEntry != null
                && store.generation() == expectedGeneration
                && currentCompat != null
                && currentCompat == expectedEntry.compatList()
                && currentEntry == expectedEntry
                && expectedEntry.isPreview()
                && store.isOriginCurrent(player, currentCompat)
                && CoreProtectRuntime.checkCommandReadiness(player, true, ignoredx -> {})) {
                try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_CHAT)) {
                    CancelCommand.cancelPreview(player, null, currentCompat);
                }
            }

            if (!UiNavigation.openRollbackBuilder(player, label, restore, builderDraft)) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
        }
    }

    private static UiFilterDraft buildBuilderDraft(RollbackReviewUi.SummaryData summary, SavedRollbackEntry expectedEntry) {
        boolean verbose = Config.getGlobal() != null && Config.getGlobal().VERBOSE;
        if (expectedEntry != null && expectedEntry.compatList() != null && expectedEntry.compatList().size() >= 3) {
            Object rawArgs = expectedEntry.compatList().get(2);
            if (rawArgs instanceof String[]) {
                UiFilterDraft parsed = RollbackBuilderUi.draftFromArgs((String[])rawArgs);
                verbose = parsed.verbose();
            }
        }

        return buildLookupAreaDraft(summary, expectedEntry).toBuilder().preview(true).verbose(verbose).build();
    }

    private static UiFilterDraft buildLookupAreaDraft(RollbackReviewUi.SummaryData summary, SavedRollbackEntry expectedEntry) {
        String[] savedArgs = null;
        if (expectedEntry != null && expectedEntry.compatList() != null && expectedEntry.compatList().size() >= 3) {
            Object rawArgs = expectedEntry.compatList().get(2);
            if (rawArgs instanceof String[]) {
                savedArgs = (String[])rawArgs;
            }
        }

        UiFilterDraft.Builder draft = savedArgs != null ? RollbackBuilderUi.draftFromArgs(savedArgs).toBuilder() : UiFilterDraft.builder();
        draft.preview(false);
        draft.verbose(false);
        if (savedArgs == null) {
            List<String> users = new ArrayList<>();

            for (String user : summary.checkUsers) {
                if (user != null && !user.isEmpty() && !"#global".equalsIgnoreCase(user)) {
                    users.add(user);
                }
            }

            if (!users.isEmpty()) {
                draft.users(String.join(",", users));
            }

            String inferredAction = inferActionName(summary.actionList);
            if (!inferredAction.isEmpty()) {
                draft.action(inferredAction);
            }

            String include = formatTargetList(summary.restrictList);
            if (!include.isEmpty()) {
                draft.include(include);
            }

            String exclude = formatExcludedTargets(summary.excludeList, summary.excludeUserList, summary.actionList);
            if (!exclude.isEmpty()) {
                draft.exclude(exclude);
            }
        }

        UiFilterDraft current = draft.build();
        if (current.radius().isEmpty()) {
            if (summary.radius != null && summary.radius.length >= 8 && summary.radius[7] != null && summary.radius[7] == 0 && summary.radius[0] != null) {
                draft.radius(String.valueOf(summary.radius[0]));
            } else if (summary.radius != null && summary.radius.length >= 8 && summary.radius[7] != null && summary.radius[7] != 0) {
                draft.radius("#worldedit");
            } else if (summary.restrictWorld && summary.location != null && summary.location.getWorld() != null) {
                draft.radius("#" + summary.location.getWorld().getName());
            }
        }

        if (current.coordinates().isEmpty() && summary.location != null) {
            draft.coordinates(summary.location.getBlockX() + "," + summary.location.getBlockY() + "," + summary.location.getBlockZ());
        }

        return draft.build();
    }

    private static String inferActionName(List<Integer> actionList) {
        if (actionList == null || actionList.isEmpty()) {
            return "";
        }

        if (LookupActions.isInventoryLookup(actionList)) {
            if (actionList.contains(0)) {
                return "+inventory";
            } else {
                return actionList.contains(1) ? "-inventory" : "inventory";
            }
        } else if (actionList.contains(4)) {
            if (actionList.contains(0)) {
                return "-container";
            } else {
                return actionList.contains(1) ? "+container" : "container";
            }
        } else if (actionList.contains(10)) {
            return "sign";
        } else if (actionList.contains(0) && actionList.contains(1)) {
            return "block";
        } else if (actionList.contains(0)) {
            return "-block";
        } else if (actionList.contains(1)) {
            return "+block";
        } else if (actionList.contains(3)) {
            return "kill";
        } else {
            return actionList.contains(13) ? "spawn" : "";
        }
    }

    private static String formatTargetList(List<Object> targets) {
        if (targets != null && !targets.isEmpty()) {
            List<String> names = new ArrayList<>(targets.size());

            for (Object target : targets) {
                if (target instanceof Material) {
                    names.add(((Material)target).name().toLowerCase(Locale.ROOT));
                } else if (target instanceof EntityType) {
                    names.add(((EntityType)target).name().toLowerCase(Locale.ROOT));
                } else if (target instanceof String) {
                    names.add(((String)target).toLowerCase(Locale.ROOT));
                }
            }

            return String.join(",", names);
        } else {
            return "";
        }
    }

    private static String formatExcludedTargets(Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList) {
        List<String> names = new ArrayList<>();
        if (excludeList != null) {
            for (Entry<Object, Boolean> entry : excludeList.entrySet()) {
                if (!Boolean.TRUE.equals(entry.getValue())) {
                    Object target = entry.getKey();
                    if (!LookupActions.isInventoryLookup(actionList)
                        || !target.equals(Material.FIRE) && !target.equals(Material.WATER) && !target.equals(Material.FARMLAND)) {
                        if (target instanceof Material) {
                            names.add(((Material)target).name().toLowerCase(Locale.ROOT));
                        } else if (target instanceof EntityType) {
                            names.add(((EntityType)target).name().toLowerCase(Locale.ROOT));
                        } else if (target instanceof String) {
                            names.add(((String)target).toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }

        if (excludeUserList != null) {
            for (String user : excludeUserList) {
                if ((!LookupActions.isInventoryLookup(actionList) || !"#hopper".equals(user)) && user != null && !user.isEmpty()) {
                    names.add(user);
                }
            }
        }

        return String.join(",", names);
    }

    public static final class SummaryData {
        private final int preview;
        private final int rollbackType;
        private final String title;
        private final List<UiBodyLine> bodyLines;
        private final Location location;
        private final List<String> checkUsers;
        private final Integer[] radius;
        private final boolean restrictWorld;
        private final List<Object> restrictList;
        private final Map<Object, Boolean> excludeList;
        private final List<String> excludeUserList;
        private final List<Integer> actionList;
        private final String label;

        public SummaryData(
            int preview,
            int rollbackType,
            String title,
            List<UiBodyLine> bodyLines,
            Location location,
            List<String> checkUsers,
            Integer[] radius,
            boolean restrictWorld,
            List<Object> restrictList,
            Map<Object, Boolean> excludeList,
            List<String> excludeUserList,
            List<Integer> actionList,
            String label
        ) {
            this.preview = preview;
            this.rollbackType = rollbackType;
            this.title = title == null ? "" : title;
            this.bodyLines = bodyLines != null && !bodyLines.isEmpty() ? List.copyOf(bodyLines) : Collections.emptyList();
            this.location = location;
            this.checkUsers = checkUsers == null ? Collections.emptyList() : List.copyOf(checkUsers);
            this.radius = radius == null ? null : (Integer[])radius.clone();
            this.restrictWorld = restrictWorld;
            this.restrictList = restrictList == null ? Collections.emptyList() : List.copyOf(restrictList);
            this.excludeList = excludeList != null && !excludeList.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(excludeList))
                : Collections.emptyMap();
            this.excludeUserList = excludeUserList == null ? Collections.emptyList() : List.copyOf(excludeUserList);
            this.actionList = actionList == null ? Collections.emptyList() : List.copyOf(actionList);
            this.label = label;
        }
    }
}
