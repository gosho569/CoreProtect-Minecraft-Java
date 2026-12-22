package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.ui.UiFlag;

public final class CommandArguments {
    private static final Set<String> USER_KEYS = Set.of("u:", "user:", "users:", "p:");
    private static final Set<String> LIST_KEYS = Set.of("i:", "include:", "b:", "block:", "blocks:", "item:", "items:", "type:", "e:", "exclude:");
    private static final Set<String> SINGLE_KEYS = Set.of(
        "a:",
        "action:",
        "t:",
        "time:",
        "r:",
        "radius:",
        "c:",
        "coord:",
        "coords:",
        "cord:",
        "cords:",
        "coordinate:",
        "coordinates:",
        "cordinate:",
        "cordinates:",
        "location:",
        "position:"
    );
    private static final Set<String> FILTER_KEYS = Set.of("f:", "filter:");
    private static final Set<String> PAGINATION_KEYS = Set.of("rows:", "row:", "limit:", "page:");
    private static final List<String> VALUE_KEYS = List.of(
        "a:",
        "action:",
        "b:",
        "block:",
        "blocks:",
        "c:",
        "coord:",
        "coords:",
        "cord:",
        "cords:",
        "coordinate:",
        "coordinates:",
        "cordinate:",
        "cordinates:",
        "e:",
        "exclude:",
        "f:",
        "filter:",
        "i:",
        "include:",
        "item:",
        "items:",
        "limit:",
        "location:",
        "p:",
        "page:",
        "position:",
        "r:",
        "radius:",
        "row:",
        "rows:",
        "t:",
        "time:",
        "type:",
        "u:",
        "user:",
        "users:"
    );

    private CommandArguments() {
    }

    public static CommandArguments.UiFlagResult extractUiFlags(String[] rawArgs) {
        if (rawArgs != null && rawArgs.length != 0) {
            UiFlag flag = UiFlag.DEFAULT;
            List<String> filtered = null;

            for (int i = 0; i < rawArgs.length; i++) {
                String arg = rawArgs[i];
                String trimmed = arg == null ? "" : arg.trim();
                if ("#chat".equalsIgnoreCase(trimmed)) {
                    flag = UiFlag.FORCE_CHAT;
                    if (filtered == null) {
                        filtered = new ArrayList<>(rawArgs.length);

                        for (int j = 0; j < i; j++) {
                            filtered.add(rawArgs[j]);
                        }
                    }
                } else if ("#ui".equalsIgnoreCase(trimmed)) {
                    flag = UiFlag.FORCE_UI;
                    if (filtered == null) {
                        filtered = new ArrayList<>(rawArgs.length);

                        for (int j = 0; j < i; j++) {
                            filtered.add(rawArgs[j]);
                        }
                    }
                } else if (filtered != null) {
                    filtered.add(arg);
                }
            }

            String[] resultArgs = filtered == null ? rawArgs : filtered.toArray(new String[0]);
            return new CommandArguments.UiFlagResult(resultArgs, flag);
        } else {
            return new CommandArguments.UiFlagResult(new String[0], UiFlag.DEFAULT);
        }
    }

    public static List<String> mergeSeparatedValues(List<String> args) {
        if (args != null && !args.isEmpty()) {
            List<String> merged = new ArrayList<>(args.size());
            String pendingKey = null;

            for (String raw : args) {
                String token = raw == null ? "" : raw.trim();
                if (token.isEmpty()) {
                    if (pendingKey != null) {
                        merged.add(pendingKey);
                        pendingKey = null;
                    }
                } else {
                    String normalized = normalize(token);
                    if (pendingKey != null) {
                        if (!isLookupTerminator(normalized) || isSeparatedUserValue(pendingKey, normalized)) {
                            merged.add(pendingKey + token);
                            pendingKey = null;
                            continue;
                        }

                        merged.add(pendingKey);
                        pendingKey = null;
                    }

                    if (isValueKey(normalized)) {
                        pendingKey = token;
                    } else {
                        merged.add(token);
                    }
                }
            }

            if (pendingKey != null) {
                merged.add(pendingKey);
            }

            return merged;
        } else {
            return Collections.emptyList();
        }
    }

    public static boolean isLookupTerminator(String raw) {
        String normalized = normalize(raw);
        if (!"#chat".equals(normalized) && !"#ui".equals(normalized)) {
            if (!normalized.isEmpty() && isReservedUserToken(normalized)) {
                return true;
            }

            for (String key : VALUE_KEYS) {
                if (normalized.startsWith(key)) {
                    return true;
                }
            }

            return false;
        } else {
            return true;
        }
    }

    public static List<String> valueKeys() {
        return VALUE_KEYS;
    }

    private static boolean isValueKey(String normalized) {
        return VALUE_KEYS.contains(normalized);
    }

    private static boolean isSeparatedUserValue(String key, String value) {
        return !value.startsWith("#") && USER_KEYS.contains(normalize(key)) && isReservedUserToken(value);
    }

    private static boolean isReservedUserToken(String normalized) {
        return normalized.contains(":")
            ? false
            : "#global".equals(normalized)
                || "#container".equals(normalized)
                || ActionParser.isModifier(normalized)
                || RollbackStateParser.isModifier(normalized)
                || MessageFilterParser.isLookupTerminator(normalized);
    }

    public static boolean isCountFlag(String normalized) {
        return "#count".equals(normalized) || "#sum".equals(normalized) || "count".equals(normalized) || "sum".equals(normalized);
    }

    public static String findUnknownKeyValueArgument(String[] args, boolean allowMessageFilter, boolean allowPaginationKeys) {
        if (args != null && args.length > 1) {
            CommandArguments.KeyContinuation continuation = CommandArguments.KeyContinuation.NONE;
            int index = 1;

            String raw;
            while (true) {
                if (index >= args.length) {
                    return null;
                }

                raw = args[index];
                String normalized = normalize(raw);
                label125:
                if (!normalized.isEmpty()) {
                    if (continuation == CommandArguments.KeyContinuation.LIST) {
                        if (!startsWithKey(normalized, VALUE_KEYS)) {
                            continuation = normalized.endsWith(",") ? CommandArguments.KeyContinuation.LIST : CommandArguments.KeyContinuation.NONE;
                            break label125;
                        }

                        continuation = CommandArguments.KeyContinuation.NONE;
                    } else if (continuation == CommandArguments.KeyContinuation.USER) {
                        if (!isLookupTerminator(normalized)) {
                            continuation = normalized.endsWith(",") ? CommandArguments.KeyContinuation.USER : CommandArguments.KeyContinuation.NONE;
                            break label125;
                        }

                        continuation = CommandArguments.KeyContinuation.NONE;
                    } else if (continuation == CommandArguments.KeyContinuation.SINGLE_RADIUS) {
                        continuation = CommandArguments.KeyContinuation.NONE;
                        if (!startsWithKey(normalized, VALUE_KEYS) && (normalized.indexOf(58) < 0 || normalized.startsWith("#"))) {
                            break label125;
                        }
                    } else if (continuation == CommandArguments.KeyContinuation.SINGLE_PAGE) {
                        continuation = CommandArguments.KeyContinuation.NONE;
                        if (!startsWithKey(normalized, VALUE_KEYS) && (normalized.indexOf(58) < 0 || isPageRowsPair(normalized))) {
                            break label125;
                        }
                    } else if (continuation == CommandArguments.KeyContinuation.SINGLE) {
                        continuation = CommandArguments.KeyContinuation.NONE;
                        if (!startsWithKey(normalized, VALUE_KEYS) && normalized.indexOf(58) < 0) {
                            break label125;
                        }
                    }

                    if (normalized.indexOf(58) >= 0) {
                        String matchedPrefix = findMatchingPrefix(normalized, USER_KEYS);
                        if (matchedPrefix != null) {
                            String value = normalized.substring(matchedPrefix.length());
                            if (value.isEmpty() || value.endsWith(",")) {
                                continuation = CommandArguments.KeyContinuation.USER;
                            }
                        } else {
                            matchedPrefix = findMatchingPrefix(normalized, LIST_KEYS);
                            if (matchedPrefix != null) {
                                String value = normalized.substring(matchedPrefix.length());
                                if (value.isEmpty() || value.endsWith(",")) {
                                    continuation = CommandArguments.KeyContinuation.LIST;
                                }
                            } else {
                                matchedPrefix = findMatchingPrefix(normalized, SINGLE_KEYS);
                                if (matchedPrefix != null) {
                                    if (normalized.length() == matchedPrefix.length()) {
                                        continuation = !matchedPrefix.equals("r:") && !matchedPrefix.equals("radius:")
                                            ? CommandArguments.KeyContinuation.SINGLE
                                            : CommandArguments.KeyContinuation.SINGLE_RADIUS;
                                    }
                                } else if (!allowMessageFilter || findMatchingPrefix(normalized, FILTER_KEYS) == null) {
                                    if (!allowPaginationKeys) {
                                        break;
                                    }

                                    matchedPrefix = findMatchingPrefix(normalized, PAGINATION_KEYS);
                                    if (matchedPrefix == null) {
                                        break;
                                    }

                                    if (normalized.length() == matchedPrefix.length()) {
                                        continuation = "page:".equals(matchedPrefix)
                                            ? CommandArguments.KeyContinuation.SINGLE_PAGE
                                            : CommandArguments.KeyContinuation.SINGLE;
                                    }
                                }
                            }
                        }
                    }
                }

                index++;
            }

            return raw.trim();
        } else {
            return null;
        }
    }

    private static boolean isPageRowsPair(String normalized) {
        int colon = normalized.indexOf(58);
        return colon > 0 && colon < normalized.length() - 1 && normalized.indexOf(58, colon + 1) < 0
            ? isAsciiDigits(normalized, 0, colon) && isAsciiDigits(normalized, colon + 1, normalized.length())
            : false;
    }

    private static boolean isAsciiDigits(String value, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }

        return start < end;
    }

    private static boolean startsWithKey(String normalized, Iterable<String> keys) {
        return findMatchingPrefix(normalized, keys) != null;
    }

    private static String findMatchingPrefix(String normalized, Iterable<String> prefixes) {
        for (String prefix : prefixes) {
            if (normalized.startsWith(prefix)) {
                return prefix;
            }
        }

        return null;
    }

    static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replace("\\", "").replace("'", "");
    }

    private enum KeyContinuation {
        NONE,
        LIST,
        USER,
        SINGLE,
        SINGLE_PAGE,
        SINGLE_RADIUS;
    }

    public static final class UiFlagResult {
        public final String[] args;
        public final UiFlag flag;

        public UiFlagResult(String[] args, UiFlag flag) {
            this.args = args == null ? new String[0] : args;
            this.flag = flag == null ? UiFlag.DEFAULT : flag;
        }
    }
}
