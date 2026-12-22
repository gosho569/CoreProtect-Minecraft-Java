package net.coreprotect.command;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.Map.Entry;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.coreprotect.command.lookup.BlockLookupThread;
import net.coreprotect.command.lookup.ChestTransactionLookupThread;
import net.coreprotect.command.lookup.EntityInteractionLookupThread;
import net.coreprotect.command.lookup.LookupWorker;
import net.coreprotect.command.lookup.StandardLookupThread;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.command.ui.LookupBuilderUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.PageRequest;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.InspectSessionStore.InspectSession;
import net.coreprotect.model.lookup.LookupSessionStore.Session;
import net.coreprotect.model.lookup.StandardLookupRequest.Filters;
import net.coreprotect.model.lookup.StandardLookupRequest.Origin;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

public class LookupCommand {
    private static final String PAGE_PREFIX = "page:";
    private static final Map<StandardLookupRequest, String> EXPLICIT_COORDINATES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<StandardLookupRequest, String> EXPLICIT_TIME = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<StandardLookupRequest, Integer> EXPLICIT_ROWS = Collections.synchronizedMap(new WeakHashMap<>());
    public static final int DEFAULT_TWO_LINE_ROWS = 4;
    public static final int DEFAULT_SINGLE_LINE_ROWS = 7;
    public static final int DEFAULT_INSPECTOR_ROWS = 7;
    public static final int DEFAULT_SUMMARY_ROWS = 8;
    public static final int MIN_UI_ROWS = 1;
    public static final int MAX_UI_ROWS = 15;
    public static final Map<Integer, String> LOOKUP_ACTION_PERMISSIONS = Map.of(
        2,
        "coreprotect.lookup.click",
        3,
        "coreprotect.lookup.kill",
        13,
        "coreprotect.lookup.spawn",
        6,
        "coreprotect.lookup.chat",
        7,
        "coreprotect.lookup.command",
        8,
        "coreprotect.lookup.session",
        9,
        "coreprotect.lookup.username",
        10,
        "coreprotect.lookup.sign"
    );

    protected static void runPage(CommandSender player, Command command, String label, boolean permission, String[] subArgs) {
        String[] safeSubArgs = subArgs == null ? new String[0] : subArgs;
        String[] fullArgs = new String[safeSubArgs.length + 1];
        fullArgs[0] = "page";
        System.arraycopy(safeSubArgs, 0, fullArgs, 1, safeSubArgs.length);
        runCommand(player, command, label, permission, fullArgs);
    }

    public static void runCommand(CommandSender player, Command command, boolean permission, String[] args) {
        runCommand(player, command, resolveLabel(null, command), permission, args);
    }

    public static void runCommand(CommandSender player, Command command, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, command, label, permission, flagResult.args);
                }

                return;
            }

            args = flagResult.args;
        }

        String safeLabel = resolveLabel(label, command);
        if (args == null || args.length == 0) {
            Chat.sendMessage(
                player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>")
            );
        } else if (!handlePagination(player, command, safeLabel, permission, args)) {
            if (args.length != 1 || !isLookupCommandAlias(args[0])) {
                StandardLookupRequest request = prepareStandardLookup(player, safeLabel, permission, args, null);
                if (request != null) {
                    try {
                        startStandardLookup(player, command, request, null, safeLabel, null);
                    } catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            } else if (!permission) {
                sendNoPermission(player);
            } else if (checkMaintenance(player)) {
                if (!(player instanceof Player)
                    || UiDeliveryMode.resolve(player, false) != UiDeliveryMode.DIALOG
                    || !LookupBuilderUi.open((Player)player, safeLabel, null, null)) {
                    Chat.sendMessage(
                        player,
                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>")
                    );
                }
            }
        }
    }

    private static boolean isLookupCommandAlias(String token) {
        return token != null && ("lookup".equalsIgnoreCase(token) || "l".equalsIgnoreCase(token));
    }

    public static StandardLookupRequest prepareStandardLookup(CommandSender player, String label, boolean permission, String[] args, Consumer<String> errorSink) {
        String safeLabel = resolveLabel(label, null);
        if (player == null) {
            return null;
        }

        if (args != null && args.length != 0) {
            int resultc = args.length;
            MessageFilterParser.ParseResult messageFilterResult = CommandParser.parseMessageFilters(args);
            args = messageFilterResult.getArguments();
            List<String> argFilters = messageFilterResult.getFilters();
            String unknownArgument = CommandParser.findUnknownKeyValueArgument(args, true, true);
            if (unknownArgument != null) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unknownArgument));
                return null;
            }

            boolean coordsValid = errorSink == null
                ? CommandParser.validateCoordinates(player, args)
                : CommandParser.validateCoordinates(player, args, errorSink);
            if (!coordsValid) {
                return null;
            }

            TimeParser.ParsedTime requestedTime = TimeParser.parseDurationArguments(args);
            if (requestedTime.invalidArgument() != null) {
                if (requestedTime.isInvalidTimeRange()) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_TIME_RANGE, "t:1d-1h"));
                } else {
                    emitError(
                        player,
                        errorSink,
                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, requestedTime.invalidArgument())
                    );
                }

                return null;
            } else {
                String worldFilterName = WorldParser.parseWorldFilterName(args, true);
                int argWid = 0;
                String pendingWorldName = null;
                if (worldFilterName != null && !worldFilterName.isEmpty()) {
                    argWid = ConfigHandler.worlds.getOrDefault(worldFilterName, -1);
                    if (argWid <= 0 && (!CoreProtectRuntime.hasBoundActiveRuntime() || CoreProtectRuntime.active().isReadyForCommand())) {
                        argWid = WorldUtils.matchWorld("#" + worldFilterName);
                        if (argWid <= 0
                            || ConfigHandler.databaseType != null
                                && ConfigHandler.databaseType.isClickHouse()
                                && !ConfigHandler.worlds.containsKey(worldFilterName)) {
                            pendingWorldName = worldFilterName;
                        }
                    }
                }

                Location lo = LocationParser.parseLocation(player, args, argWid);
                List<String> argUsers = CommandParser.parseUsers(args);
                Integer[] argRadius = CommandParser.parseRadius(args, player, lo);
                ActionParser.ParseResult actionResult = CommandParser.parseActions(args, true);
                String incompatibleAction = actionResult.getIncompatibleAction();
                if (incompatibleAction != null) {
                    emitError(
                        player,
                        errorSink,
                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "a:" + incompatibleAction)
                    );
                    return null;
                }

                List<Integer> argAction = actionResult.getActions();
                EntityActionFilter argEntityActionFilter = actionResult.getEntityActionFilter();
                List<Object> argBlocks = errorSink == null
                    ? CommandParser.parseRestricted(player, args, argAction)
                    : CommandParser.parseRestricted(player, args, argAction, errorSink);
                Map<Object, Boolean> argExclude = errorSink == null
                    ? CommandParser.parseExcluded(player, args, argAction)
                    : CommandParser.parseExcluded(player, args, argAction, errorSink);
                List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
                long[] argTime = requestedTime.sortedSeconds();
                long startTime = argTime[0];
                long endTime = argTime[1];
                PageRequest filteredPage = PageRequest.extractFilteredPage(
                    args.length > 1 ? Arrays.asList(args).subList(1, args.length) : Collections.emptyList()
                );
                if (filteredPage == null) {
                    emitError(
                        player,
                        errorSink,
                        Color.DARK_AQUA
                            + "CoreProtect "
                            + Color.WHITE
                            + "- "
                            + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>")
                    );
                    return null;
                }

                int parseRows = filteredPage.rows;
                boolean summary = CommandParser.parseSummary(args);
                LookupOutputMode outputMode = summary
                    ? LookupOutputMode.SUMMARY
                    : (CommandParser.parseCount(args) ? LookupOutputMode.COUNT : LookupOutputMode.DETAIL);
                RollbackStateParser.ParseResult rollbackStateResult = CommandParser.parseRollbackState(args);
                LookupRollbackState rollbackState = rollbackStateResult.getState();
                boolean worldedit = CommandParser.parseWorldEdit(args);
                boolean forceglobal = worldFilterName != null || CommandParser.parseForceGlobal(args);
                if (argBlocks == null || argExclude == null || argExcludeUsers == null) {
                    return null;
                }

                if (rollbackStateResult.isConflicting()) {
                    emitError(
                        player,
                        errorSink,
                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "#rolledback + #restored")
                    );
                    return null;
                }

                boolean validTargets = errorSink == null
                    ? CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, true)
                    : CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, true, errorSink);
                if (!validTargets) {
                    return null;
                }

                if ("".equals(worldFilterName)) {
                    emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldFilterName)).build());
                    return null;
                }

                boolean pageLookup = isTextOrSessionLookup(argAction);
                if (permission || !args[0].equalsIgnoreCase("near") && pageLookup && player.hasPermission("coreprotect.inspect")) {
                    if (!checkMaintenance(player, errorSink)) {
                        return null;
                    }

                    if (resultc < 2) {
                        emitError(
                            player,
                            errorSink,
                            Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>")
                        );
                        return null;
                    }

                    if (argAction.contains(-1)) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_ACTION));
                        return null;
                    }

                    if (rollbackState == LookupRollbackState.ANY
                        || !argAction.contains(6) && !argAction.contains(7) && !argAction.contains(8) && !argAction.contains(9) && !argAction.contains(10)) {
                        if (messageFilterResult.isSpecified()) {
                            if (messageFilterResult.hasInvalidLength()) {
                                emitError(
                                    player,
                                    errorSink,
                                    Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MESSAGE_FILTER_TOO_SHORT, Integer.toString(3))
                                );
                                return null;
                            }

                            boolean messageLookup = !argAction.isEmpty() && argAction.stream().allMatch(action -> action == 6 || action == 7);
                            boolean signLookup = !argAction.isEmpty() && argAction.stream().allMatch(action -> action == 10);
                            if (!messageLookup && !signLookup) {
                                emitError(
                                    player,
                                    errorSink,
                                    Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "f:<filter>")
                                );
                                return null;
                            }
                        }

                        if (worldedit && argRadius == null) {
                            emitError(
                                player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_SELECTION, "WorldEdit")
                            );
                            return null;
                        }

                        if (argRadius != null && argRadius[0] == -1) {
                            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
                            return null;
                        }

                        if (!checkLookupThrottle(player, errorSink)) {
                            return null;
                        }

                        boolean nearCommand = args[0].equalsIgnoreCase("near");
                        if (nearCommand && !player.hasPermission("coreprotect.lookup.near")) {
                            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                            return null;
                        }

                        boolean hasContainer = argUsers.contains("#container");
                        String explicitCoordinateSpec = extractCoordinateSpec(args);
                        boolean hasExplicitCoords = explicitCoordinateSpec != null;
                        boolean customNearScope = nearCommand
                            && (
                                hasExplicitCoords
                                    || hasContainer
                                    || worldFilterName != null
                                    || worldedit
                                    || forceglobal
                                    || argRadius == null
                                    || !isExactNearDefaultRadius(lo, argRadius)
                            );
                        if (customNearScope && !player.hasPermission("coreprotect.lookup")) {
                            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                            return null;
                        }

                        boolean boundedNear = nearCommand && !customNearScope;
                        if ((!boundedNear || !argAction.isEmpty()) && !hasLookupActionPermissions(player, argAction)) {
                            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                            return null;
                        }

                        if (!nearCommand || hasContainer || lo != null && lo.getWorld() != null) {
                            if (pageLookup) {
                                if (argAction.contains(9) && (argRadius != null || worldFilterName != null || worldedit)) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "r:")
                                    );
                                    return null;
                                }

                                if (argBlocks.size() > 0) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "i:")
                                    );
                                    return null;
                                }

                                if (argExclude.size() > 0) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "e:")
                                    );
                                    return null;
                                }
                            }

                            if (startTime > 0L || argRadius != null || pageLookup || argBlocks.size() <= 0 && argUsers.size() <= 0) {
                                if (LookupActions.isInventoryLookup(argAction)) {
                                    if (argUsers.size() == 0) {
                                        emitError(
                                            player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER)
                                        );
                                        return null;
                                    }

                                    argExclude.put(Material.FIRE, false);
                                    argExclude.put(Material.WATER, false);
                                    argExclude.put(Material.FARMLAND, false);
                                    argExcludeUsers.add("#hopper");
                                }

                                int fallbackRows = defaultStandardLookupRows(outputMode, argAction);
                                int defaultRows = outputMode == LookupOutputMode.SUMMARY
                                    ? 8
                                    : configuredOrFallbackRows(player, lo, worldFilterName, argWid, pendingWorldName, fallbackRows);
                                int rows = limitRows(player, parseRows > 0 ? parseRows : defaultRows);
                                int requestedPage = filteredPage.page;
                                if ((long)requestedPage * rows > 2147483647L) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA
                                            + "CoreProtect "
                                            + Color.WHITE
                                            + "- "
                                            + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>")
                                    );
                                    return null;
                                }

                                int g = 1;
                                if (argUsers.contains("#global") && argRadius == null) {
                                    g = 0;
                                }

                                if (g == 1 && (pageLookup || argBlocks.size() > 0 || argUsers.size() > 0 || argUsers.size() == 0 && argRadius != null)) {
                                    Integer MAX_RADIUS = Config.getGlobal().MAX_RADIUS;
                                    if (argRadius != null) {
                                        int radiusValue = argRadius[0];
                                        if (radiusValue > MAX_RADIUS && MAX_RADIUS > 0) {
                                            emitError(
                                                player,
                                                errorSink,
                                                Color.DARK_AQUA
                                                    + "CoreProtect "
                                                    + Color.WHITE
                                                    + "- "
                                                    + Phrase.build(Phrase.MAXIMUM_RADIUS, MAX_RADIUS.toString(), "\u0000{1}")
                                            );
                                            emitError(
                                                player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.GLOBAL_LOOKUP)
                                            );
                                            return null;
                                        }
                                    }

                                    if (argUsers.size() == 0) {
                                        argUsers.add("#global");
                                    }

                                    List<String> rollbackusers = argUsers;
                                    int c = 0;

                                    for (String ruser : rollbackusers) {
                                        if (Bukkit.getServer() != null) {
                                            for (Player p : Bukkit.getServer().matchPlayer(ruser)) {
                                                if (p.getName().equalsIgnoreCase(ruser)) {
                                                    rollbackusers.set(c, p.getName());
                                                }
                                            }
                                        }

                                        c++;
                                        if (LookupActions.isInventoryLookup(argAction) && ruser.startsWith("#")) {
                                            emitError(
                                                player,
                                                errorSink,
                                                Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, ruser)
                                            );
                                            return null;
                                        }
                                    }

                                    int x = 0;
                                    int y = 0;
                                    int z = 0;
                                    int wid = 0;
                                    if (lo != null) {
                                        x = lo.getBlockX();
                                        z = lo.getBlockZ();
                                        if (lo.getWorld() != null && pendingWorldName == null) {
                                            wid = WorldUtils.getWorldId(lo.getWorld().getName());
                                        }
                                    }

                                    if (rollbackusers.size() == 1 && rollbackusers.contains("#global") && argAction.contains(9)) {
                                        emitError(
                                            player,
                                            errorSink,
                                            Color.DARK_AQUA
                                                + "CoreProtect "
                                                + Color.WHITE
                                                + "- "
                                                + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l a:username u:<user>")
                                        );
                                        return null;
                                    }

                                    if (rollbackusers.contains("#container")) {
                                        if (argAction.contains(6)
                                            || argAction.contains(7)
                                            || argAction.contains(8)
                                            || argAction.contains(9)
                                            || argAction.contains(10)
                                            || argAction.contains(11)) {
                                            emitError(
                                                player,
                                                errorSink,
                                                Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, "#container")
                                            );
                                            return null;
                                        }

                                        net.coreprotect.model.lookup.StandardLookupRequest.Scope container = containerScope(player.getName());
                                        if (container == null) {
                                            emitError(
                                                player,
                                                errorSink,
                                                Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER)
                                            );
                                            return null;
                                        }

                                        if (!player.hasPermission("coreprotect.lookup.container")) {
                                            emitError(
                                                player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION)
                                            );
                                            return null;
                                        }

                                        x = container.x;
                                        y = container.y;
                                        z = container.z;
                                        wid = container.worldId;
                                        lo = container.location();
                                        if (lo == null) {
                                            lo = new Location(null, x, y, z);
                                        }

                                        argAction.add(5);
                                        argRadius = null;
                                        argWid = 0;
                                        pendingWorldName = null;
                                    }

                                    long now = System.currentTimeMillis() / 1000L;
                                    long timeStart = startTime > 0L ? now - startTime : 0L;
                                    long timeEnd = endTime > 0L ? now - endTime : 0L;
                                    Filters filters = new Filters(
                                        rollbackusers, argBlocks, argExclude, argExcludeUsers, argAction, argEntityActionFilter, argFilters
                                    );
                                    net.coreprotect.model.lookup.StandardLookupRequest.Scope scope = new net.coreprotect.model.lookup.StandardLookupRequest.Scope(
                                        lo, x, y, z, wid, argWid, pendingWorldName, timeStart, timeEnd, argRadius
                                    );
                                    Origin origin = nearCommand ? Origin.NEAR : (permission ? Origin.LOOKUP : Origin.INSPECT);
                                    boolean requiresLookupPermission = origin == Origin.LOOKUP || customNearScope;
                                    StandardLookupRequest request = new StandardLookupRequest(
                                        filters, scope, requestedPage, rows, outputMode, rollbackState, origin, requiresLookupPermission
                                    );
                                    if (hasExplicitCoords) {
                                        EXPLICIT_COORDINATES.put(request, explicitCoordinateSpec);
                                    }

                                    String explicitTimeSpec = extractTimeSpec(args);
                                    if (explicitTimeSpec != null && !explicitTimeSpec.isEmpty()) {
                                        EXPLICIT_TIME.put(request, explicitTimeSpec);
                                    }

                                    if (parseRows > 0 && rows > 0) {
                                        EXPLICIT_ROWS.put(request, rows);
                                    }

                                    return request;
                                } else if (argUsers.size() == 0 && argBlocks.size() == 0 && (argWid > 0 || forceglobal)) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_USER, "\u0000{1}")
                                    );
                                    return null;
                                } else if (argUsers.size() == 0 && argBlocks.size() == 0 && argRadius == null) {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_USER, "\u0000{2}")
                                    );
                                    return null;
                                } else {
                                    emitError(
                                        player,
                                        errorSink,
                                        Color.DARK_AQUA
                                            + "CoreProtect "
                                            + Color.WHITE
                                            + "- "
                                            + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>")
                                    );
                                    return null;
                                }
                            } else {
                                emitError(
                                    player,
                                    errorSink,
                                    Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, "\u0000{1}")
                                );
                                return null;
                            }
                        } else {
                            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_PLAYERS));
                            return null;
                        }
                    } else {
                        emitError(
                            player,
                            errorSink,
                            Color.DARK_AQUA
                                + "CoreProtect "
                                + Color.WHITE
                                + "- "
                                + Phrase.build(Phrase.INCOMPATIBLE_ACTION, rollbackState == LookupRollbackState.ROLLED_BACK ? "#rolledback" : "#restored")
                        );
                        return null;
                    }
                } else {
                    emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
                    return null;
                }
            }
        } else {
            emitError(
                player,
                errorSink,
                Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>")
            );
            return null;
        }
    }

    private static void emitError(CommandSender player, Consumer<String> errorSink, String message) {
        if (message != null) {
            if (errorSink != null) {
                errorSink.accept(message);
            } else if (player != null) {
                Chat.sendMessage(player, message);
            }
        }
    }

    public static String explicitCoordinatesFor(StandardLookupRequest request) {
        return request == null ? null : EXPLICIT_COORDINATES.get(request);
    }

    public static String explicitTimeFor(StandardLookupRequest request) {
        return request == null ? null : EXPLICIT_TIME.get(request);
    }

    public static int explicitRowsFor(StandardLookupRequest request) {
        if (request == null) {
            return 0;
        }

        Integer explicit = EXPLICIT_ROWS.get(request);
        return explicit != null && explicit > 0 ? explicit : 0;
    }

    public static void rememberExplicitCoordinates(StandardLookupRequest target, StandardLookupRequest source) {
        if (target != null && source != null && target != source) {
            String coords = EXPLICIT_COORDINATES.get(source);
            if (coords != null) {
                EXPLICIT_COORDINATES.put(target, coords);
            }

            String timeSpec = EXPLICIT_TIME.get(source);
            if (timeSpec != null) {
                EXPLICIT_TIME.put(target, timeSpec);
            }

            Integer explicitRows = EXPLICIT_ROWS.get(source);
            if (explicitRows != null) {
                EXPLICIT_ROWS.put(target, explicitRows);
            }
        }
    }

    public static void rememberExplicitRows(StandardLookupRequest target, int rows) {
        if (target != null && rows > 0) {
            EXPLICIT_ROWS.put(target, rows);
        }
    }

    public static boolean isSingleLineStandardLookup(List<Integer> actions) {
        return actions != null && (actions.contains(6) || actions.contains(7) || actions.contains(9) || LookupActions.isInventoryLookup(actions));
    }

    public static int defaultStandardLookupRows(LookupOutputMode outputMode, List<Integer> actions) {
        if (outputMode == LookupOutputMode.SUMMARY) {
            return 8;
        } else {
            return isSingleLineStandardLookup(actions) ? 7 : 4;
        }
    }

    public static void rememberExplicitCoordinates(StandardLookupRequest target, String coords) {
        if (target != null && coords != null && !coords.isEmpty()) {
            EXPLICIT_COORDINATES.put(target, coords);
        }
    }

    public static void rememberExplicitTime(StandardLookupRequest target, String timeSpec) {
        if (target != null && timeSpec != null && !timeSpec.isEmpty()) {
            EXPLICIT_TIME.put(target, timeSpec);
        }
    }

    private static boolean isTextOrSessionLookup(List<Integer> actions) {
        return actions.contains(6) || actions.contains(7) || actions.contains(8) || actions.contains(9) || actions.contains(10);
    }

    public static boolean hasLookupActionPermissions(CommandSender player, List<Integer> actions) {
        if (player != null && actions != null) {
            boolean inspectedContainer = actions.contains(5);
            boolean blocks = !isTextOrSessionLookup(actions)
                && (actions.isEmpty() || inspectedContainer && actions.size() == 1 || actions.contains(0) || actions.contains(1));
            if (blocks && !player.hasPermission("coreprotect.lookup.block")) {
                return false;
            }

            boolean container = actions.contains(4);
            boolean item = actions.contains(11);
            if ((inspectedContainer || container && !item) && !player.hasPermission("coreprotect.lookup.container")) {
                return false;
            }

            if (item && !player.hasPermission(container ? "coreprotect.lookup.inventory" : "coreprotect.lookup.item")) {
                return false;
            }

            for (Entry<Integer, String> permission : LOOKUP_ACTION_PERMISSIONS.entrySet()) {
                if (actions.contains(permission.getKey()) && !player.hasPermission(permission.getValue())) {
                    return false;
                }
            }

            return true;
        } else {
            return false;
        }
    }

    private static boolean hasCoordinateFlag(String[] args) {
        return extractCoordinateSpec(args) != null;
    }

    private static String extractCoordinateSpec(String[] args) {
        if (args == null) {
            return null;
        }

        String lastSpec = null;

        for (int index = 1; index < args.length; index++) {
            String stripped = LocationParser.stripCoordinatePrefix(ParserUtils.normalize(args[index]));
            if (stripped != null) {
                if (stripped.isEmpty() && index + 1 < args.length) {
                    lastSpec = ParserUtils.normalize(args[++index]);
                } else {
                    lastSpec = stripped;
                }
            }
        }

        return lastSpec;
    }

    private static String extractTimeSpec(String[] args) {
        if (args == null) {
            return null;
        }

        List<String> merged = CommandArguments.mergeSeparatedValues(Arrays.asList(args));
        String lastTime = null;

        for (int index = 1; index < merged.size(); index++) {
            String raw = merged.get(index);
            if (raw != null) {
                String trimmed = raw.trim();
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (lower.startsWith("t:")) {
                    lastTime = trimmed.substring(2).trim().replaceAll("\\s+", "");
                } else if (lower.startsWith("time:")) {
                    lastTime = trimmed.substring(5).trim().replaceAll("\\s+", "");
                }
            }
        }

        return lastTime;
    }

    private static boolean isExactNearDefaultRadius(Location lo, Integer[] radius) {
        return lo != null
            && lo.getWorld() != null
            && radius != null
            && radius.length >= 7
            && radius[0] == 5
            && Objects.equals(radius[1], Util.clampCoordinate(lo.getBlockX() - 5L))
            && Objects.equals(radius[2], Util.clampCoordinate(lo.getBlockX() + 5L))
            && Objects.equals(radius[3], Util.clampCoordinate(lo.getBlockY() - 5L))
            && Objects.equals(radius[4], Util.clampCoordinate(lo.getBlockY() + 5L))
            && Objects.equals(radius[5], Util.clampCoordinate(lo.getBlockZ() - 5L))
            && Objects.equals(radius[6], Util.clampCoordinate(lo.getBlockZ() + 5L));
    }

    public static boolean canResumeStandardLookup(Player player, StandardLookupRequest request) {
        return canResumeStandardLookup((CommandSender)player, request);
    }

    public static boolean canResumeStandardLookup(CommandSender player, StandardLookupRequest request) {
        if (player == null || request == null) {
            return false;
        } else if (request.origin != Origin.NEAR) {
            String permission = request.origin == Origin.INSPECT ? "coreprotect.inspect" : "coreprotect.lookup";
            return player.hasPermission(permission) && hasLookupActionPermissions(player, request.filters.actions);
        } else if (!player.hasPermission("coreprotect.lookup.near")) {
            return false;
        } else {
            return request.requiresLookupPermission
                ? player.hasPermission("coreprotect.lookup") && hasLookupActionPermissions(player, request.filters.actions)
                : request.filters.actions.isEmpty() || hasLookupActionPermissions(player, request.filters.actions);
        }
    }

    private static boolean requireInspectPermission(CommandSender player, Consumer<String> errorSink) {
        if (player.hasPermission("coreprotect.inspect")) {
            return true;
        }

        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        return false;
    }

    private static void sendNoPermission(CommandSender player) {
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
    }

    private static boolean handlePagination(CommandSender player, Command command, String label, boolean permission, String[] args) {
        List<String> subArgs = args.length > 1 ? Arrays.asList(args).subList(1, args.length) : Collections.emptyList();
        PageRequest page = PageRequest.fromArgs(subArgs);
        String commandKey = args[0] == null ? "" : args[0];
        String argument = args.length > 1 && args[1] != null ? args[1].trim() : "";
        boolean explicitPage = (args.length == 2 || isPaginationOnlyTokens(subArgs)) && argument.regionMatches(true, 0, "page:", 0, "page:".length());
        if (commandKey.equalsIgnoreCase("page")
            || commandKey.equalsIgnoreCase("pg")
            || explicitPage
            || page.pageOnly
            || args.length == 2 && looksLikePage(argument)) {
            if (!permission && !player.hasPermission("coreprotect.inspect") && !player.hasPermission("coreprotect.lookup.near")) {
                Chat.sendMessage(player, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
                return true;
            }

            if (!page.pageOnly) {
                sendPageUsage(player, label);
            } else if (checkMaintenance(player) && checkLookupThrottle(player)) {
                resumeLookup(player, command, label, page, "near".equalsIgnoreCase(commandKey));
            }

            return true;
        } else {
            return false;
        }
    }

    private static boolean isPaginationOnlyTokens(List<String> subArgs) {
        if (subArgs.isEmpty()) {
            return false;
        }

        List<String> merged = CommandArguments.mergeSeparatedValues(subArgs);
        if (merged.isEmpty()) {
            return false;
        }

        for (String raw : merged) {
            String lower = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (!lower.isEmpty() && !lower.startsWith("page:") && !lower.startsWith("rows:") && !lower.startsWith("row:") && !lower.startsWith("limit:")) {
                return false;
            }
        }

        return true;
    }

    private static boolean looksLikePage(String argument) {
        if (argument.isEmpty()) {
            return true;
        }

        int separator = argument.indexOf(58);
        if (separator >= 0 && Character.isDigit(argument.charAt(0))) {
            return true;
        }

        int end = separator >= 0 ? separator : argument.length();

        for (int i = 0; i < end; i++) {
            char c = argument.charAt(i);
            if (Character.isLetter(c) || c == '_') {
                return false;
            }
        }

        return true;
    }

    private static void resumeLookup(CommandSender player, Command command, String label, PageRequest page, boolean suppressInspect) {
        String name = ConfigHandler.sessionIdentity(player);
        Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSession inspectSession = suppressInspect ? null : ConfigHandler.resolveInspectSession(name);
        if (lookupSession == null && inspectSession == null) {
            if (page.page <= 0) {
                sendPageUsage(player, label);
            } else {
                sendNoSavedLookup(player);
            }
        } else if (inspectSession != null && (lookupSession == null || shouldUseInspect(lookupSession, inspectSession, name))) {
            int type = inspectSession.type();
            if (type == 9) {
                resumeEntityInteractionLookup(player, command, page, name, inspectSession, -1L, null);
            } else if (type != 1 && type != 2 && type != 3 && type != 7 && type != 8) {
                sendNoSavedLookup(player);
            } else {
                resumeBlockLookup(player, command, page, inspectSession, name, -1L, null);
            }
        } else {
            LookupSession session = lookupSession.session();
            if (!canResumeStandardLookup(player, session.request)) {
                sendNoPermission(player);
            } else {
                int targetPage = page.page > 0 ? page.page : Math.max(1, session.request.page);
                int rows = pageRows(player, page, session.request.pageSize, null);
                if (rows != 0) {
                    if ((long)targetPage * rows > 2147483647L) {
                        sendPageUsage(player, label);
                    } else {
                        StandardLookupRequest pagedRequest = session.request.forPage(targetPage, rows);
                        rememberExplicitCoordinates(pagedRequest, session.request);
                        if (page.rows > 0) {
                            rememberExplicitRows(pagedRequest, rows);
                        }

                        startStandardLookup(player, command, pagedRequest, session, label, null);
                    }
                }
            }
        }
    }

    public static boolean resumeStandardLookupFromUi(
        Player player,
        String label,
        Session expectedStoreEntry,
        long expectedGeneration,
        int targetPage,
        int targetRows,
        LookupOutputMode overrideMode,
        UiFilterDraft sourceDraft,
        Consumer<String> errorSink
    ) {
        if (player == null) {
            return false;
        }

        String safeLabel = resolveLabel(label, null);
        String name = ConfigHandler.sessionIdentity(player);
        Session currentStore;
        synchronized (ConfigHandler.lookupThrottle) {
            if (expectedGeneration >= 0L && ConfigHandler.lookupSessionStore().generation() != expectedGeneration) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }

            currentStore = ConfigHandler.resolveLookupSession(name);
            if (currentStore == null
                || expectedStoreEntry != null && currentStore != expectedStoreEntry && currentStore.session() != expectedStoreEntry.session()) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
        }

        LookupSession session = currentStore.session();
        if (!canResumeStandardLookup(player, session.request)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }

        if (checkMaintenance(player, errorSink) && checkLookupThrottle(player, errorSink)) {
            int effectivePage = Math.max(1, targetPage);
            int effectiveRows = limitRows(player, targetRows > 0 ? targetRows : session.request.pageSize);
            if (effectiveRows <= 0) {
                int fallback = defaultStandardLookupRows(session.request.outputMode, session.request.filters.actions);
                effectiveRows = session.request.outputMode == LookupOutputMode.SUMMARY ? 8 : Config.lookupRows(player.getWorld(), fallback);
            }

            if ((long)effectivePage * effectiveRows > 2147483647L) {
                emitError(
                    player,
                    errorSink,
                    Color.DARK_AQUA
                        + "CoreProtect "
                        + Color.WHITE
                        + "- "
                        + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>")
                );
                return false;
            }

            LookupSession previousSession;
            StandardLookupRequest nextRequest;
            if (overrideMode != null && overrideMode != session.request.outputMode) {
                StandardLookupRequest req = session.request;
                int fallback = defaultStandardLookupRows(overrideMode, req.filters.actions);
                int defaultForMode = overrideMode == LookupOutputMode.SUMMARY
                    ? 8
                    : configuredOrFallbackRows(player, req.scope.location(), null, req.scope.explicitWorldId, req.scope.pendingWorldName, fallback);
                int resolvedRows = Math.max(1, targetRows > 0 ? targetRows : defaultForMode);
                nextRequest = new StandardLookupRequest(
                    req.filters,
                    req.scope,
                    effectivePage,
                    limitRows(player, resolvedRows),
                    overrideMode,
                    req.rollbackState,
                    req.origin,
                    req.requiresLookupPermission
                );
                previousSession = null;
            } else {
                nextRequest = session.request.forPage(effectivePage, effectiveRows);
                previousSession = session;
            }

            rememberExplicitCoordinates(nextRequest, session.request);
            if (targetRows > 0 && targetRows != session.request.pageSize) {
                rememberExplicitRows(nextRequest, nextRequest.pageSize);
            }

            try (Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
                startStandardLookup(player, commandForLabel(safeLabel), nextRequest, previousSession, safeLabel, sourceDraft);
            }

            return true;
        } else {
            return false;
        }
    }

    public static boolean resumeInspectSessionFromUi(
        Player player, String label, int targetPage, int targetRows, long expectedInspectGeneration, Consumer<String> errorSink
    ) {
        if (player == null) {
            return false;
        }

        if (!player.hasPermission("coreprotect.inspect")) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }

        String safeLabel = resolveLabel(label, null);
        String name = ConfigHandler.sessionIdentity(player);
        InspectSession inspectSession;
        synchronized (ConfigHandler.lookupThrottle) {
            if (expectedInspectGeneration >= 0L && ConfigHandler.inspectSessionStore().generation() != expectedInspectGeneration) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }

            inspectSession = ConfigHandler.resolveInspectSession(name);
            if (inspectSession == null) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
        }

        if (checkMaintenance(player, errorSink) && checkLookupThrottle(player, errorSink)) {
            int effectivePage = targetPage > 0 ? targetPage : Math.max(1, inspectSession.page());
            List<String> pageTokens = targetRows > 0
                ? Arrays.asList("page:" + effectivePage, "rows:" + targetRows)
                : Collections.singletonList("page:" + effectivePage);
            PageRequest page = PageRequest.fromArgs(pageTokens);
            Command resolvedCommand = commandForLabel(safeLabel);

            try (Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
                int type = inspectSession.type();
                if (type == 9) {
                    return resumeEntityInteractionLookup(player, resolvedCommand, page, name, inspectSession, expectedInspectGeneration, errorSink);
                } else if (type != 1 && type != 2 && type != 3 && type != 7 && type != 8) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                } else {
                    return resumeBlockLookup(player, resolvedCommand, page, inspectSession, name, expectedInspectGeneration, errorSink);
                }
            }
        } else {
            return false;
        }
    }

    private static boolean shouldUseInspect(Session lookupSession, InspectSession inspectSession, String name) {
        if (inspectSession.updatedAt() > lookupSession.updatedAt()) {
            return true;
        } else {
            return inspectSession.updatedAt() < lookupSession.updatedAt() ? false : !Integer.valueOf(5).equals(ConfigHandler.lookupType.get(name));
        }
    }

    private static boolean resumeEntityInteractionLookup(
        CommandSender player,
        Command command,
        PageRequest page,
        String name,
        InspectSession inspectSession,
        long expectedInspectGeneration,
        Consumer<String> errorSink
    ) {
        Integer entity = inspectSession.entitySpawnRowId() != null ? inspectSession.entitySpawnRowId() : ConfigHandler.lookupEntityInteraction.get(name);
        if (entity == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }

        if (!requireInspectPermission(player, errorSink)) {
            return false;
        }

        String history = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
        String[] data = history != null ? history.split("\\.", -1) : null;
        int defaultRows = 0;
        if (data != null && data.length == 6 && "9".equals(data[4])) {
            defaultRows = parsePositiveInt(data[5]);
        }

        if (defaultRows <= 0) {
            defaultRows = fallbackEntityInteractionRows(player, data);
        }

        int rows = pageRows(player, page, defaultRows, errorSink);
        if (rows <= 0) {
            return false;
        }

        int savedPage = inspectSession.page() > 0 ? inspectSession.page() : ConfigHandler.lookupPage.getOrDefault(name, 1);
        int targetPage = page.page > 0 ? page.page : Math.max(1, savedPage);
        long inspectGeneration = expectedInspectGeneration >= 0L ? expectedInspectGeneration : ConfigHandler.inspectSessionStore().generation();
        boolean fromStore = ConfigHandler.inspectSessionStore().get(name) == inspectSession;
        UiFlag capturedFlag = UiContext.current();
        LookupWorker lookup;
        synchronized (ConfigHandler.lookupThrottle) {
            if (inspectGeneration != ConfigHandler.inspectSessionStore().generation()) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }

            if (fromStore) {
                if (ConfigHandler.inspectSessionStore().get(name) != inspectSession) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
            } else if (!entity.equals(ConfigHandler.lookupEntityInteraction.get(name)) || !Objects.equals(history, ConfigHandler.lookupCommand.get(name))) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }

            String updatedHistory;
            if (data != null && data.length == 6 && "9".equals(data[4])) {
                data[5] = Integer.toString(rows);
                updatedHistory = String.join(".", data);
            } else {
                updatedHistory = "0.0.0.0.9." + rows;
            }

            InspectSession updatedInspect = inspectSession.withPageAndRows(targetPage, rows, updatedHistory, ConfigHandler.nextSessionTimestamp());
            if (fromStore) {
                if (!ConfigHandler.inspectSessionStore().replaceIfCurrent(inspectGeneration, name, inspectSession, updatedInspect)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
            } else if (!ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, updatedInspect)) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }

            ConfigHandler.lookupType.put(name, 9);
            ConfigHandler.lookupPage.put(name, targetPage);
            ConfigHandler.lookupCommand.put(name, updatedHistory);
            ConfigHandler.lookupEntityInteraction.put(name, entity);
            if (expectedInspectGeneration < 0L && capturedFlag == UiFlag.DEFAULT) {
                lookup = new EntityInteractionLookupThread(player, command, targetPage, rows);
            } else {
                lookup = new EntityInteractionLookupThread(player, command, targetPage, rows, inspectGeneration, capturedFlag);
            }
        }

        lookup.start();
        return true;
    }

    private static int fallbackEntityInteractionRows(CommandSender player, String[] data) {
        int rows = 0;
        if (data != null && data.length >= 4) {
            int wid = parsePositiveInt(data[3]);
            if (wid > 0) {
                String worldName = WorldUtils.getWorldName(wid);
                if (worldName != null && !worldName.isEmpty()) {
                    rows = lookupRowsForWorldName(worldName, 7);
                }
            }
        }

        if (rows <= 0) {
            rows = Config.lookupRows(player instanceof Player ? ((Player)player).getWorld() : null, 7);
        }

        return rows > 0 ? rows : 7;
    }

    public static int configuredOrFallbackRows(CommandSender player, Location lo, String worldFilterName, int argWid, String pendingWorldName, int fallbackRows) {
        int rows;
        if (pendingWorldName != null || lo == null || lo.getWorld() == null || worldFilterName != null && !worldFilterName.isEmpty()) {
            if (worldFilterName != null && !worldFilterName.isEmpty()) {
                String resolvedWorldName = argWid > 0 ? WorldUtils.getWorldName(argWid) : null;
                if (resolvedWorldName == null || resolvedWorldName.isEmpty()) {
                    resolvedWorldName = pendingWorldName != null ? pendingWorldName : worldFilterName;
                }

                rows = lookupRowsForWorldName(resolvedWorldName, fallbackRows);
            } else {
                rows = Config.lookupRows(player instanceof Player ? ((Player)player).getWorld() : null, fallbackRows);
            }
        } else {
            rows = Config.lookupRows(lo.getWorld(), fallbackRows);
        }

        return rows > 0 ? rows : fallbackRows;
    }

    private static int lookupRowsForWorldName(String worldName, int fallbackRows) {
        if (worldName != null && !worldName.isEmpty()) {
            World targetWorld = Bukkit.getServer() != null ? Bukkit.getServer().getWorld(worldName) : null;
            return targetWorld != null ? Config.lookupRows(targetWorld, fallbackRows) : Config.lookupRows(Config.getConfig(worldName), fallbackRows);
        } else {
            return Config.lookupRows((World)null, fallbackRows);
        }
    }

    private static boolean resumeBlockLookup(
        CommandSender player,
        Command command,
        PageRequest page,
        InspectSession inspectSession,
        String name,
        long expectedInspectGeneration,
        Consumer<String> errorSink
    ) {
        int type = inspectSession.type();
        String history = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
        if (history == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }

        if (!requireInspectPermission(player, errorSink)) {
            return false;
        }

        String[] data = history.split("\\.", -1);
        int rowIndex = type == 1 ? 7 : 5;
        if (data.length <= rowIndex) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }

        try {
            int x = Integer.parseInt(data[0]);
            int y = Integer.parseInt(data[1]);
            int z = Integer.parseInt(data[2]);
            String worldName = WorldUtils.getWorldName(Integer.parseInt(data[3]));
            int rows = pageRows(player, page, Integer.parseInt(data[rowIndex]), errorSink);
            if (rows == 0) {
                return false;
            }

            int savedPage = inspectSession.page() > 0 ? inspectSession.page() : ConfigHandler.lookupPage.getOrDefault(name, 1);
            int targetPage = page.page > 0 ? page.page : Math.max(1, savedPage);
            World world = Bukkit.getServer().getWorld(worldName);
            if (world == null) {
                emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldName)).build());
                return false;
            }

            long inspectGeneration = expectedInspectGeneration >= 0L ? expectedInspectGeneration : ConfigHandler.inspectSessionStore().generation();
            UiFlag capturedFlag = UiContext.current();
            boolean useLegacyConstructor = expectedInspectGeneration < 0L && capturedFlag == UiFlag.DEFAULT;
            Supplier<LookupWorker> worker;
            if (type == 1) {
                Location location = containerHistoryLocation(world, x, y, z, data);
                worker = useLegacyConstructor
                    ? () -> new ChestTransactionLookupThread(player, command, location, targetPage, rows)
                    : () -> new ChestTransactionLookupThread(player, command, location, targetPage, rows, inspectGeneration, capturedFlag);
            } else {
                Integer entitySpawnRowId = type == 2 && data.length > 6 ? Integer.valueOf(data[6]) : null;
                Block block = world.getBlockAt(x, y, z);
                BlockState blockState = block.getState();
                worker = useLegacyConstructor
                    ? () -> new BlockLookupThread(player, command, block, blockState, targetPage, rows, type, entitySpawnRowId)
                    : () -> new BlockLookupThread(player, command, block, blockState, targetPage, rows, type, entitySpawnRowId, inspectGeneration, capturedFlag);
            }

            boolean fromStore = ConfigHandler.inspectSessionStore().get(name) == inspectSession;
            LookupWorker lookup;
            synchronized (ConfigHandler.lookupThrottle) {
                if (inspectGeneration != ConfigHandler.inspectSessionStore().generation()) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }

                if (fromStore) {
                    if (ConfigHandler.inspectSessionStore().get(name) != inspectSession) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                        return false;
                    }
                } else if (!history.equals(ConfigHandler.lookupCommand.get(name))) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }

                data[rowIndex] = Integer.toString(rows);
                String updatedHistory = String.join(".", data);
                InspectSession updatedInspect = inspectSession.withPageAndRows(targetPage, rows, updatedHistory, ConfigHandler.nextSessionTimestamp());
                if (fromStore) {
                    if (!ConfigHandler.inspectSessionStore().replaceIfCurrent(inspectGeneration, name, inspectSession, updatedInspect)) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                        return false;
                    }
                } else if (!ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, updatedInspect)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }

                ConfigHandler.lookupType.put(name, type);
                ConfigHandler.lookupPage.put(name, targetPage);
                ConfigHandler.lookupCommand.put(name, updatedHistory);
                if (type == 1 && inspectSession.entitySpawnRowId() != null) {
                    ConfigHandler.lookupEntityContainer.put(name, inspectSession.entitySpawnRowId());
                }

                lookup = worker.get();
            }

            lookup.start();
            return true;
        } catch (NumberFormatException e) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
    }

    private static boolean checkMaintenance(CommandSender player) {
        return checkMaintenance(player, null);
    }

    public static boolean checkMaintenance(CommandSender player, Consumer<String> errorSink) {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        }

        if (ConfigHandler.purgeRunning) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return false;
        }

        if (errorSink == null) {
            if (!CoreProtectRuntime.checkCommandReadiness(player, false)) {
                return false;
            }
        } else if (!CoreProtectRuntime.checkCommandReadiness(player, false, errorSink)) {
            return false;
        }

        return true;
    }

    private static boolean checkLookupThrottle(CommandSender player) {
        return checkLookupThrottle(player, null);
    }

    public static boolean checkLookupThrottle(CommandSender player, Consumer<String> errorSink) {
        if (CommandThrottle.isThrottled(player, 50L)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
            return false;
        } else {
            return true;
        }
    }

    private static void sendPageUsage(CommandSender player, String label) {
        Chat.sendMessage(
            player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + label + " page <page>")
        );
    }

    public static Command commandForLabel(String label) {
        String safeLabel = resolveLabel(label, null);
        return new Command(safeLabel) {
            @Override
            public boolean execute(CommandSender sender, String commandLabel, String[] commandArgs) {
                return false;
            }
        };
    }

    private static String resolveLabel(String label, Command command) {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        } else {
            return command != null && command.getName() != null && !command.getName().trim().isEmpty() ? command.getName().trim() : "co";
        }
    }

    private static void sendNoSavedLookup(CommandSender player) {
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
    }

    public static boolean hasContainerHistory(String name) {
        Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
        boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
        return lookupHasContainer || inspectHasContainer;
    }

    static net.coreprotect.model.lookup.StandardLookupRequest.Scope containerScope(String name) {
        Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
        boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
        if (!lookupHasContainer && !inspectHasContainer) {
            return null;
        }

        if (!lookupHasContainer || inspectHasContainer && lookupSession.updatedAt() <= inspectSession.updatedAt()) {
            String input = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
            if (input == null) {
                return null;
            }

            String[] coordinates = input.split("\\.");
            if (coordinates.length < 4) {
                return null;
            }

            int x = Integer.parseInt(coordinates[0]);
            int y = Integer.parseInt(coordinates[1]);
            int z = Integer.parseInt(coordinates[2]);
            Location location = containerHistoryLocation(null, x, y, z, coordinates);
            return new net.coreprotect.model.lookup.StandardLookupRequest.Scope(location, x, y, z, Integer.parseInt(coordinates[3]), 0, null, 0L, 0L, null);
        } else {
            return lookupSession.request().scope;
        }
    }

    public static Integer resolveContainerEntityId(String name) {
        if (name != null && !name.isEmpty()) {
            Session lookupSession = ConfigHandler.resolveLookupSession(name);
            InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
            boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
            boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
            if (!lookupHasContainer || inspectHasContainer && lookupSession.updatedAt() <= inspectSession.updatedAt()) {
                return inspectHasContainer ? inspectSession.entitySpawnRowId() : ConfigHandler.lookupEntityContainer.get(name);
            } else {
                return lookupSession.entityContainerId();
            }
        } else {
            return null;
        }
    }

    private static Location containerHistoryLocation(World world, int x, int y, int z, String[] coordinates) {
        if (coordinates.length < 7) {
            return new Location(world, x, y, z);
        }

        double centerX = ((long)x + Integer.parseInt(coordinates[4])) / 2.0;
        double centerY = ((long)y + Integer.parseInt(coordinates[5])) / 2.0;
        double centerZ = ((long)z + Integer.parseInt(coordinates[6])) / 2.0;
        return new Location(world, centerX, centerY, centerZ);
    }

    private static void startStandardLookup(CommandSender player, Command command, StandardLookupRequest request, LookupSession session) {
        startStandardLookup(player, command, request, session, resolveLabel(null, command), null);
    }

    public static void startStandardLookup(
        CommandSender player, Command command, StandardLookupRequest request, LookupSession session, String label, UiFilterDraft sourceDraft
    ) {
        UiFlag capturedFlag = UiContext.current();
        UiDeliveryMode deliveryMode = UiDeliveryMode.resolve(player, capturedFlag, false);
        if (deliveryMode == UiDeliveryMode.CHAT) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- §o" + Phrase.build(Phrase.LOOKUP_SEARCHING));
        }

        StandardLookupThread lookup = deliveryMode == UiDeliveryMode.CHAT && capturedFlag == UiFlag.DEFAULT && sourceDraft == null
            ? new StandardLookupThread(player, command, request, session)
            : new StandardLookupThread(player, command, request, session, capturedFlag, resolveLabel(label, command), sourceDraft);

        try {
            new Thread(lookup).start();
        } catch (RuntimeException | Error e) {
            lookup.cancel();
            throw e;
        }
    }

    private static boolean isAsciiDigits(String value) {
        if (value != null && !value.isEmpty()) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }

            return true;
        } else {
            return false;
        }
    }

    static int parsePositiveInt(String input) {
        if (!isAsciiDigits(input)) {
            return 0;
        }

        try {
            return Integer.parseInt(input);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int limitRows(CommandSender player, int rows) {
        return Math.min(rows, player instanceof ConsoleCommandSender ? 1000 : 100);
    }

    private static int pageRows(CommandSender player, PageRequest page, int defaultRows, Consumer<String> errorSink) {
        int rows = limitRows(player, page.rows > 0 ? page.rows : defaultRows);
        if (rows <= 0) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return 0;
        } else {
            return rows;
        }
    }
}
