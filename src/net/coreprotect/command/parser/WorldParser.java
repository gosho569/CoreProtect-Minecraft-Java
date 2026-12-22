package net.coreprotect.command.parser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.config.ConfigHandler.CacheType;
import net.coreprotect.utility.WorldUtils;

public class WorldParser {
    private static final String[] RADIUS_PREFIXES = new String[]{"radius:", "r:"};

    public static int parseWorld(String[] inputArguments, boolean processWorldEdit, boolean requireLoaded) {
        int worldId = 0;

        for (String value : extractRadiusValues(inputArguments, true)) {
            String lower = value.toLowerCase(Locale.ROOT);
            if (isGlobalReset(lower, processWorldEdit)) {
                worldId = 0;
            } else if (lower.startsWith("#")) {
                String worldName = value.substring(1).trim();
                worldId = requireLoaded ? -1 : ConfigHandler.worlds.getOrDefault(worldName, -1);
                if (worldId == -1) {
                    worldId = WorldUtils.matchWorld(lower);
                }

                if (worldId == -1 && !requireLoaded && !worldName.isEmpty()) {
                    worldId = ConfigHandler.resolveIdentifierId(CacheType.WORLDS, worldName, false);
                }
            }
        }

        return worldId;
    }

    public static String parseWorldName(String[] inputArguments, boolean processWorldEdit) {
        String worldName = parseWorldFilterName(inputArguments, processWorldEdit);
        return worldName == null ? "" : worldName;
    }

    public static String parseWorldFilterName(String[] inputArguments, boolean processWorldEdit) {
        String worldName = null;

        for (String value : extractRadiusValues(inputArguments, true)) {
            if (isGlobalReset(value.toLowerCase(Locale.ROOT), processWorldEdit)) {
                worldName = null;
            } else if (value.startsWith("#")) {
                worldName = value.substring(1).trim();
            }
        }

        return worldName;
    }

    public static boolean parseWorldEdit(String[] inputArguments) {
        for (String value : extractRadiusValues(inputArguments, false)) {
            if (isWorldEditToken(value)) {
                return true;
            }
        }

        return false;
    }

    public static boolean parseForceGlobal(String[] inputArguments) {
        boolean result = false;

        for (String value : extractRadiusValues(inputArguments, true)) {
            String lower = value.toLowerCase(Locale.ROOT);
            if (isGlobalKeyword(lower)) {
                result = true;
            } else if (lower.startsWith("#") && !isWorldEditToken(lower)) {
                if (WorldUtils.matchWorld(lower) > 0) {
                    result = true;
                } else {
                    String worldName = value.substring(1).trim();
                    if (!worldName.isEmpty() && ConfigHandler.worlds.getOrDefault(worldName, -1) > 0) {
                        result = true;
                    }
                }
            }
        }

        return result;
    }

    private static List<String> extractRadiusValues(String[] inputArguments, boolean preserveCase) {
        List<String> values = new ArrayList<>();
        int next = 0;

        for (int index = 1; index < inputArguments.length; index++) {
            String cleaned = ParserUtils.stripQuotesAndBackslashes(inputArguments[index]);
            String normalized = cleaned.toLowerCase(Locale.ROOT);
            if (ParserUtils.equalsAny(normalized, RADIUS_PREFIXES)) {
                next = 2;
            } else {
                String stripped = preserveCase
                    ? ParserUtils.stripPrefixPreservingCase(cleaned, normalized, RADIUS_PREFIXES)
                    : ParserUtils.stripPrefix(normalized, RADIUS_PREFIXES);
                if (next != 2 && stripped == null) {
                    next = 0;
                } else {
                    values.add(stripped != null ? stripped : (preserveCase ? cleaned : normalized));
                    next = 0;
                }
            }
        }

        return values;
    }

    private static boolean isWorldEditToken(String lower) {
        return lower.equals("#worldedit") || lower.equals("#we");
    }

    public static boolean isGlobalKeyword(String lower) {
        return lower.equals("#global") || lower.equals("global") || lower.equals("off") || lower.equals("-1") || lower.equals("none") || lower.equals("false");
    }

    private static boolean isGlobalReset(String lower, boolean processWorldEdit) {
        return processWorldEdit && isWorldEditToken(lower) || isGlobalKeyword(lower);
    }
}
