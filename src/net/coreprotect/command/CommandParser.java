package net.coreprotect.command;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.GivableItemIdParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MaterialParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.UserParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Hanging;
import org.bukkit.plugin.PluginManager;

public class CommandParser {
    protected static String[] parsePage(String[] argumentArray) {
        return ActionParser.parsePage(argumentArray);
    }

    protected static List<Integer> parseAction(String[] inputArguments) {
        return ActionParser.parseAction(inputArguments);
    }

    protected static List<Integer> parseAction(String[] inputArguments, boolean allowMultiple) {
        return ActionParser.parseAction(inputArguments, allowMultiple);
    }

    protected static ActionParser.ParseResult parseActions(String[] inputArguments, boolean allowMultiple) {
        return ActionParser.parseActions(inputArguments, allowMultiple);
    }

    protected static MessageFilterParser.ParseResult parseMessageFilters(String[] inputArguments) {
        return MessageFilterParser.parse(inputArguments);
    }

    protected static RollbackStateParser.ParseResult parseRollbackState(String[] inputArguments) {
        return RollbackStateParser.parse(inputArguments);
    }

    protected static Location parseCoordinates(Location location, String[] inputArguments, int worldId) {
        return LocationParser.parseCoordinates(location, inputArguments, worldId);
    }

    protected static boolean parseCount(String[] inputArguments) {
        return ActionParser.parseCount(inputArguments);
    }

    protected static boolean parseSummary(String[] inputArguments) {
        return ActionParser.parseSummary(inputArguments);
    }

    protected static Map<Object, Boolean> parseExcluded(CommandSender player, String[] inputArguments, List<Integer> argAction) {
        return MaterialParser.parseExcluded(player, inputArguments, argAction);
    }

    public static Map<Object, Boolean> parseExcluded(CommandSender player, String[] inputArguments, List<Integer> argAction, Consumer<String> errorSink) {
        return MaterialParser.parseExcluded(player, inputArguments, argAction, errorSink);
    }

    protected static List<String> parseExcludedUsers(CommandSender player, String[] inputArguments) {
        return UserParser.parseExcludedUsers(player, inputArguments);
    }

    protected static boolean parseForceGlobal(String[] inputArguments) {
        return WorldParser.parseForceGlobal(inputArguments);
    }

    protected static Location parseLocation(CommandSender user, String[] argumentArray) {
        return LocationParser.parseLocation(user, argumentArray);
    }

    static String findUnknownKeyValueArgument(String[] args, boolean allowMessageFilter, boolean allowPaginationKeys) {
        return CommandArguments.findUnknownKeyValueArgument(args, allowMessageFilter, allowPaginationKeys);
    }

    static boolean validateCoordinates(CommandSender player, String[] args) {
        return validateCoordinates(player, args, defaultErrorSink(player));
    }

    public static boolean validateCoordinates(CommandSender player, String[] args, Consumer<String> errorSink) {
        String invalid = LocationParser.findInvalidCoordinateArgument(args);
        if (invalid == null) {
            return true;
        }

        if (errorSink != null) {
            errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, invalid));
        }

        return false;
    }

    protected static int parseNoisy(String[] inputArguments) {
        return ActionParser.parseNoisy(inputArguments);
    }

    protected static int parsePreview(String[] inputArguments) {
        return ActionParser.parsePreview(inputArguments);
    }

    protected static Integer[] parseRadius(String[] inputArguments, CommandSender user, Location location) {
        Integer[] result = LocationParser.parseRadius(inputArguments, user, location);
        if (result == null && WorldParser.parseWorldEdit(inputArguments)) {
            Server server = user != null ? user.getServer() : null;
            PluginManager pluginManager = server != null ? server.getPluginManager() : null;
            if (pluginManager != null && pluginManager.getPlugin("WorldEdit") != null) {
                Integer[] worldEditResult = WorldEditHandler.runWorldEditCommand(user);
                if (worldEditResult != null) {
                    result = worldEditResult;
                }
            }
        }

        return result;
    }

    protected static List<Object> parseRestricted(CommandSender player, String[] inputArguments, List<Integer> argAction) {
        return MaterialParser.parseRestricted(player, inputArguments, argAction);
    }

    public static List<Object> parseRestricted(CommandSender player, String[] inputArguments, List<Integer> argAction, Consumer<String> errorSink) {
        return MaterialParser.parseRestricted(player, inputArguments, argAction, errorSink);
    }

    protected static long[] parseTime(String[] inputArguments) {
        return TimeParser.parseTime(inputArguments);
    }

    protected static String parseTimeString(String[] inputArguments) {
        return TimeParser.parseTimeString(inputArguments);
    }

    protected static int parseRows(String[] inputArguments) {
        return TimeParser.parseRows(inputArguments);
    }

    protected static int parseWorld(String[] inputArguments, boolean processWorldEdit, boolean requireLoaded) {
        return WorldParser.parseWorld(inputArguments, processWorldEdit, requireLoaded);
    }

    protected static boolean parseWorldEdit(String[] inputArguments) {
        return WorldParser.parseWorldEdit(inputArguments);
    }

    protected static String parseWorldName(String[] inputArguments, boolean processWorldEdit) {
        return WorldParser.parseWorldName(inputArguments, processWorldEdit);
    }

    protected static Map<String, Set<Material>> getTags() {
        return MaterialParser.getTags();
    }

    protected static boolean checkTags(String argument) {
        return MaterialParser.checkTags(argument);
    }

    protected static boolean checkTags(String argument, Map<Object, Boolean> list) {
        return MaterialParser.checkTags(argument, list);
    }

    protected static boolean checkTags(String argument, List<Object> list) {
        return MaterialParser.checkTags(argument, list);
    }

    protected static List<String> parseUsers(String[] inputArguments) {
        return UserParser.parseUsers(inputArguments);
    }

    protected static Integer parseGivableItemId(String[] inputArguments) {
        return GivableItemIdParser.parseGivableItemId(inputArguments);
    }

    protected static boolean validateTargetCombination(
        CommandSender player,
        Iterable<Object> restricted,
        Iterable<Object> excluded,
        List<Integer> argAction,
        EntityActionFilter entityActionFilter,
        boolean lookup
    ) {
        return validateTargetCombination(player, restricted, excluded, argAction, entityActionFilter, lookup, defaultErrorSink(player));
    }

    public static boolean validateTargetCombination(
        CommandSender player,
        Iterable<Object> restricted,
        Iterable<Object> excluded,
        List<Integer> argAction,
        EntityActionFilter entityActionFilter,
        boolean lookup,
        Consumer<String> errorSink
    ) {
        boolean[] flags = new boolean[2];
        if (!scanTargets(restricted, argAction, entityActionFilter, lookup, true, flags, errorSink)
            || !scanTargets(excluded, argAction, entityActionFilter, lookup, !lookup, flags, errorSink)) {
            return false;
        }

        if (flags[0] && flags[1]) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_INCLUDE_COMBO));
            }

            return false;
        } else {
            return true;
        }
    }

    private static Consumer<String> defaultErrorSink(CommandSender player) {
        return player == null ? null : msg -> Chat.sendMessage(player, msg);
    }

    private static boolean scanTargets(
        Iterable<Object> targets,
        List<Integer> argAction,
        EntityActionFilter entityActionFilter,
        boolean allowInteraction,
        boolean inferEntityActions,
        boolean[] flags,
        Consumer<String> errorSink
    ) {
        boolean blockAction = argAction.contains(0) || argAction.contains(1);

        for (Object arg : targets) {
            if (arg instanceof Material || arg instanceof String) {
                flags[0] = true;
            } else if (arg instanceof EntityType) {
                EntityType entityType = (EntityType)arg;
                if (!blockAction || !isBlockCompatibleEntity(entityType)) {
                    flags[1] = true;
                }

                if (argAction.isEmpty()) {
                    if (inferEntityActions) {
                        argAction.add(3);
                        argAction.add(13);
                    }
                } else if (!isAllowedEntityForAction(argAction, entityActionFilter, allowInteraction, entityType)) {
                    if (errorSink != null) {
                        errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_INCLUDE_COMBO));
                    }

                    return false;
                }
            }
        }

        return true;
    }

    private static boolean isAllowedEntityForAction(
        List<Integer> argAction, EntityActionFilter entityActionFilter, boolean allowInteraction, EntityType entityType
    ) {
        if (allowInteraction && argAction.contains(2)) {
            return true;
        } else {
            return !entityActionFilter.includesSpawnedEntity(argAction, true) && !entityActionFilter.includesKilledEntity(argAction, true)
                ? (entityActionFilter.includesPlacedSpawn(argAction, true) || entityActionFilter.includesVehicleKill(argAction, true))
                    && isBlockCompatibleEntity(entityType)
                : true;
        }
    }

    private static boolean isBlockCompatibleEntity(EntityType entityType) {
        if (entityType == null) {
            return false;
        } else if (!EntitySpawnTracking.isPlacedEntityType(entityType) && entityType != EntityType.ARMOR_STAND && entityType != EntityType.END_CRYSTAL) {
            Class<? extends Entity> entityClass = entityType.getEntityClass();
            return entityClass != null && (ArmorStand.class.isAssignableFrom(entityClass) || Hanging.class.isAssignableFrom(entityClass));
        } else {
            return true;
        }
    }
}
