package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Map.Entry;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.ActionParser.ParseResult;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.StandardLookupRequest.Filters;
import net.coreprotect.model.lookup.StandardLookupRequest.Origin;
import net.coreprotect.model.lookup.StandardLookupRequest.Scope;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

public final class LookupBuilderUi {
    private static final Map<Integer, String> PERMISSION_ACTION_KEYS = orderedPermissionActions();

    private LookupBuilderUi() {
    }

    public static String formatCommandPreview(String label, UiFilterDraft draft) {
        String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
        String[] args = synthesizeArgs(draft, 1, 0);
        return "/" + safeLabel + " " + String.join(" ", args);
    }

    private static Map<Integer, String> orderedPermissionActions() {
        Map<Integer, String> map = new LinkedHashMap<>();
        map.put(2, "click");
        map.put(3, "kill");
        map.put(13, "spawn");
        map.put(6, "chat");
        map.put(7, "command");
        map.put(8, "session");
        map.put(9, "username");
        map.put(10, "sign");
        return Collections.unmodifiableMap(map);
    }

    public static boolean open(Player player, String label) {
        return open(player, label, null, null, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft) {
        return open(player, label, draft, null, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft, String errorMessage) {
        return open(player, label, draft, errorMessage, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft, String errorMessage, Runnable onBack) {
        UiFilterDraft effectiveDraft = draft == null ? UiFilterDraft.EMPTY : draft;
        return openHub(player, label, effectiveDraft, errorMessage, onBack);
    }

    private static boolean openHub(Player player, String label, UiFilterDraft effectiveDraft, String errorMessage, Runnable onBack) {
        if (player != null && UiDeliveryMode.resolve(player, UiContext.current(), false) == UiDeliveryMode.DIALOG) {
            String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
            boolean hasLookup = player.hasPermission("coreprotect.lookup");
            boolean hasNear = player.hasPermission("coreprotect.lookup.near");
            if (effectiveDraft.nearMode() ? hasNear || hasLookup : hasLookup) {
                List<UiInput.Option> actionOptions = buildActionOptions(player, effectiveDraft.action(), effectiveDraft.nearMode());
                if (actionOptions.isEmpty()) {
                    if (PaperAdapter.ADAPTER != null) {
                        PaperAdapter.ADAPTER.closeUi(player);
                    }

                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    return false;
                } else {
                    String commandPreview = formatCommandPreview(safeLabel, effectiveDraft);
                    UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP)).columns(3);
                    screen.addBody(buildPreviewLine(commandPreview));
                    if (errorMessage != null && !errorMessage.trim().isEmpty()) {
                        for (String line : errorMessage.split("\n")) {
                            String clean = stripCoreProtectPrefix(line).trim();
                            if (!clean.isEmpty()) {
                                screen.addBody(UiBodyLine.of(Color.RED, clean));
                            }
                        }
                    }

                    boolean allowSpatialScope = hasLookup;
                    LookupFilterEditors.Host editorHost = LookupFilterEditors.Host.lookup(safeLabel, onBack);
                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_USERS), compactCsvBadge(effectiveDraft.users())),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_USERS), effectiveDraft.users(), Phrase.build(Phrase.UI_MODE_ALL)),
                            UiAction.callback((p, r) -> LookupFilterEditors.openUsersEditor(p, editorHost, effectiveDraft, null, null))
                        )
                    );
                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_TIME), effectiveDraft.time()),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_TIME), effectiveDraft.time(), Phrase.build(Phrase.UI_ACTION_ANY_TIME)),
                            UiAction.callback((p, r) -> LookupFilterEditors.openTimeEditor(p, editorHost, effectiveDraft, null, null, null))
                        )
                    );
                    if (allowSpatialScope) {
                        screen.addButton(
                            UiButton.of(
                                formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_RADIUS), effectiveDraft.radius()),
                                filterTooltip(Phrase.build(Phrase.UI_FIELD_RADIUS), effectiveDraft.radius(), "-"),
                                UiAction.callback((p, r) -> LookupFilterEditors.openRadiusEditor(p, editorHost, effectiveDraft, null, null, null))
                            )
                        );
                    }

                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_ACTION), effectiveDraft.action()),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_ACTION), effectiveDraft.action(), Phrase.build(Phrase.UI_MODE_ALL)),
                            UiAction.callback((p, r) -> LookupFilterEditors.openActionEditor(p, editorHost, effectiveDraft))
                        )
                    );
                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_INCLUDE), compactCsvBadge(effectiveDraft.include())),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_INCLUDE), effectiveDraft.include(), Phrase.build(Phrase.UI_MODE_ALL)),
                            UiAction.callback((p, r) -> LookupFilterEditors.openIncludeEditor(p, editorHost, effectiveDraft, null, null))
                        )
                    );
                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_EXCLUDE), compactCsvBadge(effectiveDraft.exclude())),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_EXCLUDE), effectiveDraft.exclude(), "-"),
                            UiAction.callback((p, r) -> LookupFilterEditors.openExcludeEditor(p, editorHost, effectiveDraft, null, null))
                        )
                    );
                    if (allowSpatialScope) {
                        screen.addButton(
                            UiButton.of(
                                formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_COORDINATES), effectiveDraft.coordinates()),
                                filterTooltip(
                                    Phrase.build(Phrase.UI_FIELD_COORDINATES), effectiveDraft.coordinates(), Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS)
                                ),
                                UiAction.callback((p, r) -> LookupFilterEditors.openCoordinatesEditor(p, editorHost, effectiveDraft, null, null))
                            )
                        );
                    }

                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_TEXT), effectiveDraft.filter()),
                            filterTooltip(Phrase.build(Phrase.UI_FIELD_FILTER), effectiveDraft.filter(), "-"),
                            UiAction.callback((p, r) -> LookupFilterEditors.openTextFilterEditor(p, editorHost, effectiveDraft, null, null))
                        )
                    );
                    String outputSummary = describeOutputSummary(effectiveDraft);
                    screen.addButton(
                        UiButton.of(
                            formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_OUTPUT), compactOutputBadge(effectiveDraft)),
                            filterTooltip(Phrase.build(Phrase.UI_FILTER_OUTPUT), outputSummary, Phrase.build(Phrase.UI_MODE_DETAIL)),
                            UiAction.callback((p, r) -> LookupFilterEditors.openOutputEditor(p, editorHost, effectiveDraft, null, null))
                        )
                    );
                    screen.addButton(
                        UiButton.of(
                            Color.GREEN + Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP),
                            Color.GREY + commandPreview,
                            UiAction.callback((p, r) -> submitDraft(p, safeLabel, effectiveDraft, onBack))
                        )
                    );
                    UiFilterDraft clearDraft = effectiveDraft.nearMode() ? UiFilterDraft.builder().nearMode(true).build() : UiFilterDraft.EMPTY;
                    screen.addButton(
                        UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR_ALL), UiAction.callback((p, r) -> openHub(p, safeLabel, clearDraft, null, onBack)))
                    );
                    screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
                        if (onBack != null) {
                            onBack.run();
                        } else {
                            if (!UiNavigation.openMenu(p, safeLabel) && PaperAdapter.ADAPTER != null) {
                                PaperAdapter.ADAPTER.closeUi(p);
                            }
                        }
                    })));
                    screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null));
                    return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
                }
            } else {
                if (PaperAdapter.ADAPTER != null) {
                    PaperAdapter.ADAPTER.closeUi(player);
                }

                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return false;
            }
        } else {
            return false;
        }
    }

    private static UiBodyLine buildPreviewLine(String commandPreview) {
        return buildPreviewLine(Phrase.build(Phrase.UI_LABEL_LOOKUP, "\u0000"), commandPreview);
    }

    static UiBodyLine buildPreviewLine(String template, String commandPreview) {
        int split = template.indexOf(0);
        String prefix = split >= 0 ? template.substring(0, split) : template + " ";
        String suffix = split >= 0 && split + 1 < template.length() ? template.substring(split + 1) : null;
        UiInlineAction copySpan = UiInlineAction.of(
            Color.WHITE + commandPreview, Color.GREY + Phrase.build(Phrase.UI_ACTION_COPY_COMMAND), UiAction.suggestOrCopy(commandPreview)
        );
        return UiBodyLine.of(Color.DARK_AQUA + prefix, null, List.of(copySpan), suffix != null && !suffix.isEmpty() ? Color.DARK_AQUA + suffix : null);
    }

    static String formatToggleButtonLabel(String baseLabel, boolean enabled) {
        String state = Phrase.build(Phrase.UI_STATE_TOGGLE, enabled ? "\u0000{1}" : "\u0000{2}");
        String color = enabled ? Color.DARK_AQUA : Color.GREY;
        int remaining = 16 - baseLabel.length() - 2;
        return remaining >= state.length() ? baseLabel + ": " + color + state : color + baseLabel + (enabled ? " •" : "");
    }

    static String formatFilterButtonLabel(String baseLabel, String compactValue) {
        if (compactValue != null && !compactValue.isEmpty()) {
            int remaining = 16 - baseLabel.length() - 2;
            if (remaining >= 4) {
                String shown = compactValue.length() <= remaining ? compactValue : compactValue.substring(0, remaining - 1) + "…";
                return baseLabel + ": " + Color.DARK_AQUA + shown;
            } else {
                return Color.DARK_AQUA + baseLabel + " •";
            }
        } else {
            return baseLabel;
        }
    }

    static String compactCsvBadge(String csv) {
        if (csv != null && !csv.trim().isEmpty()) {
            String[] parts = csv.split(",");
            List<String> items = new ArrayList<>(parts.length);

            for (String part : parts) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    items.add(trimmed);
                }
            }

            if (items.isEmpty()) {
                return "";
            } else {
                return items.size() == 1 ? items.get(0) : "(" + items.size() + ")";
            }
        } else {
            return "";
        }
    }

    private static String compactOutputBadge(UiFilterDraft draft) {
        List<String> parts = new ArrayList<>(3);
        String mode = draft.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(mode)) {
            parts.add("#summary");
        } else if (LookupOutputMode.COUNT.name().equals(mode)) {
            parts.add("#count");
        }

        if (!draft.rollbackState().isEmpty()) {
            parts.add(draft.rollbackState());
        }

        if (draft.rows() > 0) {
            parts.add("rows:" + draft.rows());
        }

        if (parts.isEmpty()) {
            return "";
        } else {
            return parts.size() == 1 ? parts.get(0) : "(" + parts.size() + ")";
        }
    }

    private static String describeOutputSummary(UiFilterDraft draft) {
        List<String> parts = new ArrayList<>(3);
        String mode = draft.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(mode)) {
            parts.add(Phrase.build(Phrase.UI_MODE_SUMMARY));
        } else if (LookupOutputMode.COUNT.name().equals(mode)) {
            parts.add(Phrase.build(Phrase.UI_MODE_COUNT));
        }

        if ("#rolledback".equalsIgnoreCase(draft.rollbackState())) {
            parts.add(Phrase.build(Phrase.UI_MODE_ROLLED_BACK));
        } else if ("#restored".equalsIgnoreCase(draft.rollbackState())) {
            parts.add(Phrase.build(Phrase.UI_MODE_NOT_ROLLED_BACK));
        }

        if (draft.rows() > 0) {
            parts.add("rows:" + draft.rows());
        }

        return String.join(" · ", parts);
    }

    static String filterTooltip(String fieldLabel, String currentValue, String emptyFallback) {
        String shown = currentValue != null && !currentValue.isEmpty() ? currentValue : emptyFallback;
        return Color.DARK_AQUA + fieldLabel + "\n" + Color.GREY + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + shown);
    }

    private static void submitDraft(Player player, String label, UiFilterDraft submitted, Runnable onBack) {
        String[] args = synthesizeArgs(submitted, 1, 0);
        List<String> errors = new ArrayList<>();
        boolean hasLookupPerm = player.hasPermission("coreprotect.lookup") || submitted.nearMode() && player.hasPermission("coreprotect.lookup.near");

        try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
            StandardLookupRequest request = LookupCommand.prepareStandardLookup(player, label, hasLookupPerm, args, errors::add);
            if (request == null) {
                String errorBanner = errors.isEmpty() ? Phrase.build(Phrase.INVALID_PARAMETER, "") : String.join("\n", errors);
                openHub(player, label, submitted, errorBanner, onBack);
                return;
            }

            LookupCommand.startStandardLookup(player, LookupCommand.commandForLabel(label), request, null, label, submitted);
        }
    }

    static int parseBoundedRows(String raw) {
        if (raw != null && !raw.isEmpty() && raw.length() <= 4) {
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c < '0' || c > '9') {
                    return -1;
                }
            }

            try {
                int val = Integer.parseInt(raw);
                return val >= 1 && val <= 15 ? val : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        } else {
            return -1;
        }
    }

    public static String[] synthesizeArgs(UiFilterDraft draft) {
        return synthesizeArgs(draft, 1, 0);
    }

    public static String[] synthesizeArgs(UiFilterDraft draft, int page, int rows) {
        UiFilterDraft safe = draft == null ? UiFilterDraft.EMPTY : draft;
        List<String> args = new ArrayList<>();
        args.add(safe.nearMode() ? "near" : "lookup");
        String users = normalizeUsers(safe.users());
        if (!users.isEmpty()) {
            args.add("u:" + users);
        }

        String time = normalizeTime(safe.time());
        if (!time.isEmpty()) {
            args.add("t:" + time);
        }

        String radius = normalizeRadius(safe.radius());
        if (!radius.isEmpty() && !"default".equalsIgnoreCase(radius)) {
            args.add("r:" + radius);
        }

        String coordinates = normalizeCoordinates(safe.coordinates());
        if (!coordinates.isEmpty()) {
            args.add("c:" + coordinates);
        }

        String rollbackState = safe.rollbackState().trim();
        if (!rollbackState.isEmpty()) {
            args.add(rollbackState);
        }

        String action = stripOptionalPrefix(safe.action(), "action:", "a:").trim();
        if (!action.isEmpty()) {
            args.add("a:" + action);
        }

        String include = normalizeInclude(safe.include());
        if (!include.isEmpty()) {
            args.add("i:" + include);
        }

        String exclude = normalizeExclude(safe.exclude());
        if (!exclude.isEmpty()) {
            args.add("e:" + exclude);
        }

        String filter = normalizeFilter(safe.filter());
        if (!filter.isEmpty()) {
            args.add("f:" + filter);
        }

        String viewMode = safe.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(viewMode)) {
            args.add("#summary");
        } else if (LookupOutputMode.COUNT.name().equals(viewMode)) {
            args.add("#count");
        }

        if (page > 1) {
            args.add("page:" + page);
        }

        int effectiveRows = rows > 0 ? rows : safe.rows();
        if (effectiveRows > 0) {
            args.add("rows:" + effectiveRows);
        }

        return args.toArray(new String[0]);
    }

    public static List<UiInput.Option> buildActionOptions(Player player, String selectedAction, boolean nearMode) {
        if (player == null) {
            return Collections.emptyList();
        }

        String selected = selectedAction == null ? "" : selectedAction.trim();
        List<LookupBuilderUi.OptionSpec> specs = new ArrayList<>();
        boolean canBlock = player.hasPermission("coreprotect.lookup.block");
        boolean canContainer = player.hasPermission("coreprotect.lookup.container");
        boolean canInventory = player.hasPermission("coreprotect.lookup.inventory");
        boolean canItem = player.hasPermission("coreprotect.lookup.item");
        if (canBlock || nearMode) {
            specs.add(new LookupBuilderUi.OptionSpec("", Phrase.build(Phrase.UI_MODE_ALL)));
        }

        if (canBlock) {
            specs.add(new LookupBuilderUi.OptionSpec("block", "block"));
            specs.add(new LookupBuilderUi.OptionSpec("+block", "+block"));
            specs.add(new LookupBuilderUi.OptionSpec("-block", "-block"));
        }

        if (canContainer) {
            specs.add(new LookupBuilderUi.OptionSpec("container", "container"));
            specs.add(new LookupBuilderUi.OptionSpec("+container", "+container"));
            specs.add(new LookupBuilderUi.OptionSpec("-container", "-container"));
        }

        if (canInventory) {
            specs.add(new LookupBuilderUi.OptionSpec("inventory", "inventory"));
            specs.add(new LookupBuilderUi.OptionSpec("+inventory", "+inventory"));
            specs.add(new LookupBuilderUi.OptionSpec("-inventory", "-inventory"));
        }

        if (canItem) {
            specs.add(new LookupBuilderUi.OptionSpec("item", "item"));
            specs.add(new LookupBuilderUi.OptionSpec("+item", "+item"));
            specs.add(new LookupBuilderUi.OptionSpec("-item", "-item"));
        }

        for (Entry<Integer, String> entry : PERMISSION_ACTION_KEYS.entrySet()) {
            String permission = LookupCommand.LOOKUP_ACTION_PERMISSIONS.get(entry.getKey());
            if (permission != null && player.hasPermission(permission)) {
                String actionKey = entry.getValue();
                specs.add(new LookupBuilderUi.OptionSpec(actionKey, actionKey));
            }
        }

        boolean matchedSelected = false;

        for (LookupBuilderUi.OptionSpec spec : specs) {
            if (spec.id.equalsIgnoreCase(selected)) {
                matchedSelected = true;
                break;
            }
        }

        if (!matchedSelected && !selected.isEmpty()) {
            ParseResult parsed = ActionParser.parseActions(new String[]{"lookup", "a:" + selected}, true);
            List<Integer> actions = parsed.getActions();
            if (parsed.getIncompatibleAction() == null && !actions.contains(-1) && LookupCommand.hasLookupActionPermissions(player, actions)) {
                specs.add(new LookupBuilderUi.OptionSpec(selected, selected));
                matchedSelected = true;
            }
        }

        if (specs.isEmpty()) {
            return Collections.emptyList();
        }

        List<UiInput.Option> options = new ArrayList<>(specs.size());

        for (int i = 0; i < specs.size(); i++) {
            LookupBuilderUi.OptionSpec spec = specs.get(i);
            boolean initial = matchedSelected ? spec.id.equalsIgnoreCase(selected) : i == 0;
            options.add(UiInput.option(spec.id, spec.display, initial));
        }

        return options;
    }

    static List<UiInput.Option> buildRollbackStateOptions(String selectedState) {
        String normalized = selectedState == null ? "" : selectedState.trim().toLowerCase(Locale.ROOT);
        boolean rolledBack = "#rolledback".equals(normalized) || "rolledback".equals(normalized) || "#rb".equals(normalized);
        boolean restored = "#restored".equals(normalized) || "restored".equals(normalized) || "#active".equals(normalized);
        boolean any = !rolledBack && !restored;
        List<UiInput.Option> options = new ArrayList<>(3);
        options.add(UiInput.option("", Phrase.build(Phrase.UI_MODE_ALL), any));
        options.add(UiInput.option("#rolledback", Phrase.build(Phrase.UI_MODE_ROLLED_BACK), rolledBack));
        options.add(UiInput.option("#restored", Phrase.build(Phrase.UI_MODE_NOT_ROLLED_BACK), restored));
        return options;
    }

    static List<UiInput.Option> buildViewModeOptions(String selectedMode) {
        String normalized = selectedMode == null ? "" : selectedMode.trim().toUpperCase(Locale.ROOT);
        boolean isSummary = LookupOutputMode.SUMMARY.name().equals(normalized);
        boolean isCount = LookupOutputMode.COUNT.name().equals(normalized);
        boolean isDetail = !isSummary && !isCount;
        List<UiInput.Option> options = new ArrayList<>(3);
        options.add(UiInput.option(LookupOutputMode.DETAIL.name(), Phrase.build(Phrase.UI_MODE_DETAIL), isDetail));
        options.add(UiInput.option(LookupOutputMode.SUMMARY.name(), Phrase.build(Phrase.UI_MODE_SUMMARY), isSummary));
        options.add(UiInput.option(LookupOutputMode.COUNT.name(), Phrase.build(Phrase.UI_MODE_COUNT), isCount));
        return options;
    }

    public static UiFilterDraft draftFromRequest(StandardLookupRequest request) {
        if (request == null) {
            return UiFilterDraft.EMPTY;
        }

        Scope scope = request.scope;
        Filters filters = request.filters;
        Integer[] radiusArr = scope != null ? scope.radius() : null;
        String radius = formatRadius(scope, filters);
        String users = "";
        if (filters != null && filters.users != null && !filters.users.isEmpty()) {
            if (filters.users.size() == 1 && "#global".equals(filters.users.get(0)) && radiusArr != null) {
                users = "";
            } else {
                users = String.join(",", filters.users);
            }
        }

        String explicitTime = LookupCommand.explicitTimeFor(request);
        String time = explicitTime != null && !explicitTime.isEmpty() ? explicitTime : (scope != null ? formatTimeRange(scope.startTime, scope.endTime) : "");
        String coordinates = "";
        String explicitCoords = LookupCommand.explicitCoordinatesFor(request);
        if (explicitCoords != null && !explicitCoords.isEmpty()) {
            coordinates = explicitCoords;
        }

        String rollbackState = "";
        if (request.rollbackState == LookupRollbackState.ROLLED_BACK) {
            rollbackState = "#rolledback";
        } else if (request.rollbackState == LookupRollbackState.NOT_ROLLED_BACK) {
            rollbackState = "#restored";
        }

        String action = filters != null ? formatActionString(filters.actions) : "";
        String include = filters != null ? formatTargets(filters.includedBlocks) : "";
        String exclude = filters != null ? formatExcluded(filters.excludedBlocks.keySet(), filters.excludedUsers, filters.actions) : "";
        String filter = filters != null && filters.messages != null ? String.join(",", filters.messages) : "";
        String viewMode = request.outputMode != null ? request.outputMode.name() : LookupOutputMode.DETAIL.name();
        int explicitRows = LookupCommand.explicitRowsFor(request);
        return UiFilterDraft.builder()
            .users(users)
            .time(time)
            .radius(radius)
            .coordinates(coordinates)
            .rollbackState(rollbackState)
            .action(action)
            .include(include)
            .exclude(exclude)
            .filter(filter)
            .viewMode(viewMode)
            .rows(explicitRows >= 1 && explicitRows <= 15 ? explicitRows : 0)
            .nearMode(request.origin == Origin.NEAR)
            .build();
    }

    private static String formatRadius(Scope scope, Filters filters) {
        if (scope == null) {
            return "";
        }

        Integer[] r = scope.radius();
        if (r != null && r.length >= 7) {
            if (r.length >= 8 && r[7] != null && r[7] != 0) {
                return "#worldedit";
            }

            int rx = (int)Math.max(0L, ((long)r[2].intValue() - r[1].intValue()) / 2L);
            int rz = (int)Math.max(0L, ((long)r[6].intValue() - r[5].intValue()) / 2L);
            if (r[3] != null && r[4] != null) {
                int ry = (int)Math.max(0L, ((long)r[4].intValue() - r[3].intValue()) / 2L);
                return rx == rz ? rx + "x" + ry : rx + "x" + ry + "x" + rz;
            }

            if (rx == rz) {
                return Integer.toString(rx);
            }

            int max = r[0] != null && r[0] > 0 ? r[0] : Math.max(rx, rz);
            return Integer.toString(max);
        } else if (scope.pendingWorldName != null && !scope.pendingWorldName.isEmpty()) {
            return "#" + scope.pendingWorldName;
        } else if (scope.explicitWorldId > 0) {
            String worldName = WorldUtils.getWorldName(scope.explicitWorldId);
            return worldName != null && !worldName.isEmpty() ? "#" + worldName : "#global";
        } else {
            return filters != null && filters.users != null && filters.users.contains("#global") ? "#global" : "";
        }
    }

    private static String formatTimeRange(long startTime, long endTime) {
        if (startTime <= 0L) {
            return "";
        } else {
            long now = System.currentTimeMillis() / 1000L;
            long startAgo = Math.max(1L, now - startTime);
            if (endTime <= 0L) {
                return formatDuration(startAgo);
            } else {
                long endAgo = Math.max(1L, now - endTime);
                if (startAgo > endAgo) {
                    return formatDuration(startAgo) + "-" + formatDuration(endAgo);
                } else {
                    return endAgo > startAgo ? formatDuration(endAgo) + "-" + formatDuration(startAgo) : formatDuration(startAgo);
                }
            }
        }
    }

    private static String formatDuration(long totalSeconds) {
        long remaining = Math.max(1L, totalSeconds);
        StringBuilder out = new StringBuilder();
        long[] unitSeconds = new long[]{31536000L, 2592000L, 604800L, 86400L, 3600L, 60L, 1L};
        String[] unitSuffixes = new String[]{"y", "mo", "w", "d", "h", "m", "s"};

        for (int i = 0; i < unitSeconds.length; i++) {
            long count = remaining / unitSeconds[i];
            if (count > 0L) {
                out.append(count).append(unitSuffixes[i]);
                remaining %= unitSeconds[i];
            }
        }

        return out.length() == 0 ? "1s" : out.toString();
    }

    private static String formatActionString(List<Integer> actions) {
        if (actions != null && !actions.isEmpty()) {
            List<Integer> filtered = new ArrayList<>(actions.size());

            for (Integer action : actions) {
                if (action != null && action != 5) {
                    filtered.add(action);
                }
            }

            if (filtered.isEmpty()) {
                return "";
            }

            boolean hasBreak = filtered.contains(0);
            boolean hasPlace = filtered.contains(1);
            boolean hasContainer = filtered.contains(4);
            boolean hasItem = filtered.contains(11);
            if (filtered.size() == 2 && hasBreak && hasPlace) {
                return "block";
            }

            if (filtered.size() == 1 && hasPlace) {
                return "+block";
            }

            if (filtered.size() == 1 && hasBreak) {
                return "-block";
            }

            if (hasContainer && hasItem) {
                if (filtered.contains(1)) {
                    return "-inventory";
                }

                if (filtered.contains(0)) {
                    return "+inventory";
                }

                if (filtered.size() == 2) {
                    return "inventory";
                }
            }

            if (hasContainer && !hasItem) {
                if (filtered.contains(1)) {
                    return "+container";
                }

                if (filtered.contains(0)) {
                    return "-container";
                }

                if (filtered.size() == 1) {
                    return "container";
                }
            }

            if (hasItem && !hasContainer) {
                if (filtered.contains(1)) {
                    return "+item";
                }

                if (filtered.contains(0)) {
                    return "-item";
                }

                if (filtered.size() == 1) {
                    return "item";
                }
            }

            if (filtered.contains(8)) {
                if (filtered.contains(1)) {
                    return "+session";
                }

                if (filtered.contains(0)) {
                    return "-session";
                }

                if (filtered.size() == 1) {
                    return "session";
                }
            }

            if (filtered.size() == 1) {
                String key = PERMISSION_ACTION_KEYS.get(filtered.get(0));
                if (key != null) {
                    return key;
                }
            }

            List<String> parts = new ArrayList<>();

            for (Integer action : filtered) {
                String name = LookupActions.getActionString(action);
                if (!"unknown".equals(name)) {
                    parts.add("place".equals(name) ? "+block" : ("break".equals(name) ? "-block" : name));
                }
            }

            return String.join(",", parts);
        } else {
            return "";
        }
    }

    private static String formatTargets(List<Object> targets) {
        if (targets != null && !targets.isEmpty()) {
            List<String> parts = new ArrayList<>(targets.size());

            for (Object target : targets) {
                String token = formatTargetToken(target);
                if (token != null && !token.isEmpty()) {
                    parts.add(token);
                }
            }

            return String.join(",", parts);
        } else {
            return "";
        }
    }

    private static String formatExcluded(Set<Object> excludedBlocks, List<String> excludedUsers, List<Integer> actions) {
        boolean inventoryLookup = actions != null && LookupActions.isInventoryLookup(actions);
        List<String> parts = new ArrayList<>();
        if (excludedBlocks != null) {
            for (Object target : excludedBlocks) {
                if (!inventoryLookup || target != Material.FIRE && target != Material.WATER && target != Material.FARMLAND) {
                    String token = formatTargetToken(target);
                    if (token != null && !token.isEmpty()) {
                        parts.add(token);
                    }
                }
            }
        }

        if (excludedUsers != null) {
            for (String user : excludedUsers) {
                if ((!inventoryLookup || !"#hopper".equals(user)) && user != null && !user.isEmpty()) {
                    parts.add(user);
                }
            }
        }

        return String.join(",", parts);
    }

    private static String formatTargetToken(Object target) {
        if (target instanceof Material) {
            return ((Material)target).name().toLowerCase(Locale.ROOT);
        } else if (target instanceof EntityType) {
            return ((EntityType)target).name().toLowerCase(Locale.ROOT);
        } else if (target instanceof String) {
            String text = (String)target;
            return text.startsWith("minecraft:") ? text.substring("minecraft:".length()) : text;
        } else {
            return null;
        }
    }

    static String normalizeUsers(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "users:", "user:", "u:", "p:"));
    }

    static String normalizeTime(String raw) {
        return stripOptionalPrefix(raw, "time:", "t:").trim().replaceAll("\\s+", "");
    }

    static String normalizeRadius(String raw) {
        return stripOptionalPrefix(raw, "radius:", "r:").trim();
    }

    static String normalizeCoordinates(String raw) {
        return stripOptionalPrefix(
                raw, "coordinates:", "coordinate:", "cordinates:", "cordinate:", "position:", "location:", "coords:", "coord:", "cords:", "cord:", "c:"
            )
            .trim();
    }

    static String normalizeInclude(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "include:", "blocks:", "block:", "items:", "item:", "type:", "i:", "b:"));
    }

    static String normalizeExclude(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "exclude:", "e:"));
    }

    static String normalizeFilter(String raw) {
        return stripOptionalPrefix(raw, "filter:", "f:").trim();
    }

    private static String stripOptionalPrefix(String raw, String... prefixes) {
        if (raw == null) {
            return "";
        }

        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }

        return trimmed;
    }

    private static String normalizeCsv(String raw) {
        if (raw != null && !raw.trim().isEmpty()) {
            String trimmed = raw.trim();
            String[] parts = trimmed.contains(",") ? trimmed.split(",") : trimmed.split("\\s+");
            List<String> tokens = new ArrayList<>(parts.length);

            for (String part : parts) {
                String token = part.trim();
                if (!token.isEmpty()) {
                    tokens.add(token);
                }
            }

            return String.join(",", tokens);
        } else {
            return "";
        }
    }

    static String stripCoreProtectPrefix(String message) {
        if (message == null) {
            return "";
        }

        String coloredPrefix = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ";
        if (message.startsWith(coloredPrefix)) {
            return message.substring(coloredPrefix.length());
        }

        String plainPrefix = "CoreProtect - ";
        return message.startsWith(plainPrefix) ? message.substring(plainPrefix.length()) : message;
    }

    private static final class OptionSpec {
        private final String id;
        private final String display;

        private OptionSpec(String id, String display) {
            this.id = id;
            this.display = display;
        }
    }
}
