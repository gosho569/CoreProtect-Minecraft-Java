package net.coreprotect.command.parser;

import java.util.ArrayList;
import java.util.List;
import net.coreprotect.config.Config;
import net.coreprotect.model.action.EntityActionFilter;

public class ActionParser {
    private static final String[] ACTION_PREFIXES = new String[]{"action:", "a:"};

    public static String[] parsePage(String[] argumentArray) {
        if (argumentArray.length == 2) {
            String raw = argumentArray[1];
            String cleaned = ParserUtils.stripQuotesAndBackslashes(raw);
            String normalized = ParserUtils.normalize(raw);
            String stripped = ParserUtils.stripPrefixPreservingCase(cleaned, normalized, "page:");
            if (stripped != null) {
                String[] copy = (String[])argumentArray.clone();
                copy[1] = stripped;
                return copy;
            }
        }

        return argumentArray;
    }

    public static List<Integer> parseAction(String[] inputArguments) {
        return parseAction(inputArguments, false);
    }

    public static List<Integer> parseAction(String[] inputArguments, boolean allowMultiple) {
        return parseActions(inputArguments, allowMultiple).getActions();
    }

    public static ActionParser.ParseResult parseActions(String[] inputArguments, boolean allowMultiple) {
        List<Integer> result = new ArrayList<>();
        EntityActionFilter entityActionFilter = EntityActionFilter.DEFAULT;
        int next = 0;

        for (int index = 1; index < inputArguments.length; index++) {
            String argument = ParserUtils.normalize(inputArguments[index]);
            if (next == 1 && MessageFilterParser.isLookupTerminator(argument)) {
                return invalidAction();
            }

            if (ParserUtils.equalsAny(argument, ACTION_PREFIXES)) {
                next = 1;
            } else {
                String stripped = ParserUtils.stripPrefix(argument, ACTION_PREFIXES);
                if (next != 1 && stripped == null) {
                    next = 0;
                } else {
                    String actionSpec = stripped != null ? stripped : argument;
                    result.clear();
                    entityActionFilter = EntityActionFilter.NONE;
                    if (actionSpec.startsWith("#")) {
                        actionSpec = actionSpec.substring(1);
                    }

                    if (allowMultiple && actionSpec.contains(",")) {
                        for (String action : actionSpec.split(",", -1)) {
                            if (!action.isEmpty()) {
                                ActionParser.ParseResult parsedAction = parseActions(new String[]{"lookup", "a:" + action}, false);
                                List<Integer> selectedActions = parsedAction.getActions();
                                if (selectedActions.contains(-1)) {
                                    return invalidAction();
                                }

                                if (!result.isEmpty() && lookupFamily(result.get(0)) != lookupFamily(selectedActions.get(0))) {
                                    return new ActionParser.ParseResult(List.of(-1), EntityActionFilter.NONE, action);
                                }

                                result.addAll(selectedActions);
                                entityActionFilter = entityActionFilter.merge(parsedAction.getEntityActionFilter());
                            }
                        }

                        if (result.isEmpty()) {
                            return invalidAction();
                        }

                        next = 0;
                    } else {
                        entityActionFilter = applySingleAction(actionSpec, result);
                        if (result.contains(-1)) {
                            return invalidAction();
                        }

                        next = 0;
                    }
                }
            }
        }

        return next == 1 ? invalidAction() : new ActionParser.ParseResult(result, entityActionFilter);
    }

    private static ActionParser.ParseResult invalidAction() {
        return new ActionParser.ParseResult(List.of(-1), EntityActionFilter.NONE);
    }

    private static int lookupFamily(int action) {
        switch (action) {
            case 1:
            case 2:
            case 3:
            case 13:
                return 0;
            case 4:
            case 5:
            case 6:
            case 8:
            case 9:
            case 10:
            case 12:
            default:
                return action;
            case 7:
                return 6;
            case 11:
                return 4;
        }
    }

    private static EntityActionFilter applySingleAction(String argument, List<Integer> result) {
        if (argument.equals("broke")
            || argument.equals("break")
            || argument.equals("remove")
            || argument.equals("destroy")
            || argument.equals("block-break")
            || argument.equals("block-remove")
            || argument.equals("-block")
            || argument.equals("-blocks")
            || argument.equals("block-")) {
            result.add(0);
            return EntityActionFilter.ALIASED;
        }

        if (argument.equals("placed")
            || argument.equals("place")
            || argument.equals("block-place")
            || argument.equals("+block")
            || argument.equals("+blocks")
            || argument.equals("block+")) {
            result.add(1);
            return EntityActionFilter.ALIASED;
        }

        if (!argument.equals("block")
            && !argument.equals("blocks")
            && !argument.equals("block-change")
            && !argument.equals("change")
            && !argument.equals("changes")) {
            if (argument.equals("click")
                || argument.equals("clicks")
                || argument.equals("interact")
                || argument.equals("interaction")
                || argument.equals("player-interact")
                || argument.equals("player-interaction")
                || argument.equals("player-click")) {
                result.add(2);
            } else if (!argument.equals("death")
                && !argument.equals("deaths")
                && !argument.equals("entity-death")
                && !argument.equals("entity-deaths")
                && !argument.equals("kill")
                && !argument.equals("kills")
                && !argument.equals("entity-kill")
                && !argument.equals("entity-kills")) {
                if (argument.equals("spawn") || argument.equals("spawns") || argument.equals("entity-spawn") || argument.equals("entity-spawns")) {
                    result.add(13);
                    return EntityActionFilter.SPAWNED;
                }

                if (argument.equals("container")
                    || argument.equals("container-change")
                    || argument.equals("containers")
                    || argument.equals("chest")
                    || argument.equals("transaction")
                    || argument.equals("transactions")) {
                    result.add(4);
                } else if (argument.equals("-container") || argument.equals("container-") || argument.equals("remove-container")) {
                    result.add(4);
                    result.add(0);
                } else if (argument.equals("+container")
                    || argument.equals("container+")
                    || argument.equals("container-add")
                    || argument.equals("add-container")) {
                    result.add(4);
                    result.add(1);
                } else if (argument.equals("chat") || argument.equals("chats") || argument.equals("message") || argument.equals("messages")) {
                    result.add(6);
                } else if (argument.equals("command") || argument.equals("commands")) {
                    result.add(7);
                } else if (argument.equals("logins")
                    || argument.equals("login")
                    || argument.equals("+session")
                    || argument.equals("+sessions")
                    || argument.equals("session+")
                    || argument.equals("+connection")
                    || argument.equals("connection+")) {
                    result.add(8);
                    result.add(1);
                } else if (argument.equals("logout")
                    || argument.equals("logouts")
                    || argument.equals("-session")
                    || argument.equals("-sessions")
                    || argument.equals("session-")
                    || argument.equals("-connection")
                    || argument.equals("connection-")) {
                    result.add(8);
                    result.add(0);
                } else if (argument.equals("session") || argument.equals("sessions") || argument.equals("connection") || argument.equals("connections")) {
                    result.add(8);
                } else if (argument.equals("username")
                    || argument.equals("usernames")
                    || argument.equals("user")
                    || argument.equals("users")
                    || argument.equals("name")
                    || argument.equals("names")
                    || argument.equals("uuid")
                    || argument.equals("uuids")
                    || argument.equals("username-change")
                    || argument.equals("username-changes")
                    || argument.equals("name-change")
                    || argument.equals("name-changes")) {
                    result.add(9);
                } else if (argument.equals("sign") || argument.equals("signs")) {
                    result.add(10);
                } else if (argument.equals("inv") || argument.equals("inventory") || argument.equals("inventories")) {
                    result.add(4);
                    result.add(11);
                } else if (argument.equals("-inv")
                    || argument.equals("inv-")
                    || argument.equals("-inventory")
                    || argument.equals("inventory-")
                    || argument.equals("-inventories")) {
                    result.add(4);
                    result.add(11);
                    result.add(1);
                } else if (argument.equals("+inv")
                    || argument.equals("inv+")
                    || argument.equals("+inventory")
                    || argument.equals("inventory+")
                    || argument.equals("+inventories")) {
                    result.add(4);
                    result.add(11);
                    result.add(0);
                } else if (argument.equals("item") || argument.equals("items")) {
                    result.add(11);
                } else if (argument.equals("-item")
                    || argument.equals("item-")
                    || argument.equals("-items")
                    || argument.equals("items-")
                    || argument.equals("drop")
                    || argument.equals("drops")
                    || argument.equals("deposit")
                    || argument.equals("deposits")
                    || argument.equals("deposited")) {
                    result.add(11);
                    result.add(0);
                } else if (!argument.equals("+item")
                    && !argument.equals("item+")
                    && !argument.equals("+items")
                    && !argument.equals("items+")
                    && !argument.equals("pickup")
                    && !argument.equals("pickups")
                    && !argument.equals("withdraw")
                    && !argument.equals("withdraws")
                    && !argument.equals("withdrew")) {
                    result.add(-1);
                } else {
                    result.add(11);
                    result.add(1);
                }
            } else {
                result.add(3);
            }

            return EntityActionFilter.NONE;
        } else {
            result.add(0);
            result.add(1);
            return EntityActionFilter.ALIASED;
        }
    }

    public static boolean parseCount(String[] inputArguments) {
        for (int index = 1; index < inputArguments.length; index++) {
            if (isCountFlag(ParserUtils.normalize(inputArguments[index]))) {
                return true;
            }
        }

        return false;
    }

    public static boolean parseSummary(String[] inputArguments) {
        for (int index = 1; index < inputArguments.length; index++) {
            if (isSummaryFlag(ParserUtils.normalize(inputArguments[index]))) {
                return true;
            }
        }

        return false;
    }

    public static int parseNoisy(String[] inputArguments) {
        int noisy = Config.getGlobal().VERBOSE ? 1 : 0;

        for (int index = 1; index < inputArguments.length; index++) {
            String argument = ParserUtils.normalize(inputArguments[index]);
            if (isVerboseFlag(argument)) {
                noisy = 1;
            } else if (isSilentFlag(argument)) {
                noisy = 0;
            }
        }

        return noisy;
    }

    public static int parsePreview(String[] inputArguments) {
        int result = 0;

        for (int index = 1; index < inputArguments.length; index++) {
            String argument = ParserUtils.normalize(inputArguments[index]);
            if (isPreviewNormalized(argument)) {
                result = 1;
            } else if (isPreviewCancelNormalized(argument)) {
                result = 2;
            }
        }

        return result;
    }

    public static boolean isPreviewArgument(String rawArgument) {
        return isPreviewNormalized(ParserUtils.normalize(rawArgument));
    }

    public static boolean isModifier(String rawArgument) {
        String normalized = ParserUtils.normalize(rawArgument);
        return isCountFlag(normalized)
            || isSummaryFlag(normalized)
            || isVerboseFlag(normalized)
            || isSilentFlag(normalized)
            || isPreviewNormalized(normalized)
            || isPreviewCancelNormalized(normalized);
    }

    private static boolean isCountFlag(String normalized) {
        return normalized.equals("#count") || normalized.equals("#sum") || normalized.equals("count") || normalized.equals("sum");
    }

    private static boolean isSummaryFlag(String normalized) {
        return normalized.equals("#summary");
    }

    private static boolean isVerboseFlag(String normalized) {
        return normalized.equals("n")
            || normalized.equals("noisy")
            || normalized.equals("v")
            || normalized.equals("verbose")
            || normalized.equals("#v")
            || normalized.equals("#verbose");
    }

    private static boolean isSilentFlag(String normalized) {
        return normalized.equals("#silent") || normalized.equals("silent");
    }

    private static boolean isPreviewNormalized(String normalized) {
        return normalized.equals("#preview") || normalized.equals("preview");
    }

    private static boolean isPreviewCancelNormalized(String normalized) {
        return normalized.equals("#preview_cancel")
            || normalized.equals("#preview-cancel")
            || normalized.equals("preview_cancel")
            || normalized.equals("preview-cancel");
    }

    public static final class ParseResult {
        private final List<Integer> actions;
        private final EntityActionFilter entityActionFilter;
        private final String incompatibleAction;

        private ParseResult(List<Integer> actions, EntityActionFilter entityActionFilter) {
            this(actions, entityActionFilter, null);
        }

        private ParseResult(List<Integer> actions, EntityActionFilter entityActionFilter, String incompatibleAction) {
            this.actions = actions;
            this.entityActionFilter = entityActionFilter;
            this.incompatibleAction = incompatibleAction;
        }

        public List<Integer> getActions() {
            return this.actions;
        }

        public EntityActionFilter getEntityActionFilter() {
            return this.entityActionFilter;
        }

        public String getIncompatibleAction() {
            return this.incompatibleAction;
        }
    }
}
