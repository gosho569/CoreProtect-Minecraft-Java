package net.coreprotect.command;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.ui.RollbackBuilderUi;
import net.coreprotect.command.ui.RollbackReviewUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.consumer.Consumer.RollbackClaim;
import net.coreprotect.database.ContainerRollback;
import net.coreprotect.database.Database;
import net.coreprotect.database.lookup.PlayerLookup;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.SavedOrigin;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.RollbackRowSnapshot.Builder;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.LookupThrottle.Claim;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class RollbackRestoreCommand {
    public static void runCommand(
        CommandSender player, Command command, boolean permission, String[] args, Location argLocation, long forceStart, long forceEnd
    ) {
        runCommand(player, command, permission, args, argLocation, forceStart, forceEnd, null);
    }

    public static void runCommand(
        CommandSender player,
        Command command,
        boolean permission,
        String[] args,
        Location argLocation,
        long forceStart,
        long forceEnd,
        List<Object> savedRollback
    ) {
        if (args == null) {
            args = new String[0];
        }

        CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
        args = flagResult.args;
        UiFlag activeFlag = UiContext.current();
        if (activeFlag == UiFlag.DEFAULT && flagResult.flag != UiFlag.DEFAULT) {
            activeFlag = flagResult.flag;
        }

        try (Scope ignored = UiContext.push(activeFlag)) {
            if (args.length == 1 && savedRollback == null && forceStart == 0L && forceEnd == 0L) {
                if (!permission) {
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    return;
                }

                if (player instanceof Player && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG) {
                    boolean restore = isRestoreCommand(args[0]);
                    String label = resolveLabel(command, (Player)player);
                    if (RollbackBuilderUi.open((Player)player, label, restore, null, null)) {
                        return;
                    }
                }
            }

            RollbackRestoreCommand.PreparedRollback prepared = validateAndPrepare(
                player, permission, args, argLocation, forceStart, forceEnd, savedRollback, null
            );
            if (prepared == null) {
                return;
            }

            executePreparedRollback(player, command, prepared, activeFlag);
        }
    }

    public static boolean validateForUi(CommandSender player, boolean permission, String[] args, Consumer<String> errorSink) {
        return validateAndPrepare(player, permission, args, null, 0L, 0L, null, errorSink) != null;
    }

    public static RollbackRestoreCommand.PreparedRollback validateAndPrepare(
        CommandSender player,
        boolean permission,
        String[] args,
        Location argLocation,
        long forceStart,
        long forceEnd,
        List<Object> savedRollback,
        Consumer<String> errorSink
    ) {
        boolean useDefaultChat = errorSink == null;
        Consumer<String> sink = useDefaultChat ? msg -> Chat.sendMessage(player, msg) : errorSink;
        if (args == null) {
            args = new String[0];
        }

        String lookupOnlyFlag = findLookupOnlyFlag(args);
        if (lookupOnlyFlag != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, lookupOnlyFlag));
            return null;
        }

        String unknownArgument = CommandParser.findUnknownKeyValueArgument(args, false, false);
        if (unknownArgument != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unknownArgument));
            return null;
        }

        boolean validCoords = useDefaultChat ? CommandParser.validateCoordinates(player, args) : CommandParser.validateCoordinates(player, args, sink);
        if (!validCoords) {
            return null;
        }

        TimeParser.ParsedTime requestedTime = TimeParser.parseDurationArguments(args);
        if (requestedTime.invalidArgument() != null) {
            if (requestedTime.isInvalidTimeRange()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_TIME_RANGE, "t:1d-1h"));
            } else {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, requestedTime.invalidArgument()));
            }

            return null;
        } else {
            Location lo = argLocation != null ? argLocation : CommandParser.parseLocation(player, args);
            List<String> argUuids = new ArrayList<>();
            List<String> argUsers = CommandParser.parseUsers(args);
            Integer[] argRadius = CommandParser.parseRadius(args, player, lo);
            int argNoisy = CommandParser.parseNoisy(args);
            ActionParser.ParseResult actionResult = CommandParser.parseActions(args, false);
            List<Integer> argAction = actionResult.getActions();
            EntityActionFilter argEntityActionFilter = actionResult.getEntityActionFilter();
            List<Object> argBlocks = useDefaultChat
                ? CommandParser.parseRestricted(player, args, argAction)
                : CommandParser.parseRestricted(player, args, argAction, sink);
            Map<Object, Boolean> argExclude = useDefaultChat
                ? CommandParser.parseExcluded(player, args, argAction)
                : CommandParser.parseExcluded(player, args, argAction, sink);
            List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
            String ts = requestedTime.description();
            long[] argTime = requestedTime.sortedSeconds();
            long startTime = argTime[0];
            long endTime = argTime[1];
            int argWid = CommandParser.parseWorld(args, true, true);
            boolean worldedit = CommandParser.parseWorldEdit(args);
            boolean forceglobal = CommandParser.parseForceGlobal(args);
            int preview = CommandParser.parsePreview(args);
            String corecommand = args.length > 0 && args[0] != null ? args[0].toLowerCase(Locale.ROOT) : "";
            if (argBlocks != null && argExclude != null && argExcludeUsers != null) {
                boolean validCombo = useDefaultChat
                    ? CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, false)
                    : CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, false, sink);
                if (!validCombo) {
                    return null;
                }

                if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
                    return null;
                }

                if (ConfigHandler.purgeRunning) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
                    return null;
                }

                boolean ready = useDefaultChat
                    ? CoreProtectRuntime.checkCommandReadiness(player, true)
                    : CoreProtectRuntime.checkCommandReadiness(player, true, sink);
                if (!ready) {
                    return null;
                }

                if (argWid == -1) {
                    String worldName = CommandParser.parseWorldName(args, true);
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.WORLD_NOT_FOUND, worldName));
                    return null;
                }

                if (preview > 0 && !(player instanceof Player)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_IN_GAME));
                    return null;
                }

                if (preview > 0 && argAction.contains(10)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                    return null;
                }

                if (argAction.contains(-1)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_ACTION));
                    return null;
                }

                if (worldedit && argRadius == null) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_SELECTION, "WorldEdit"));
                    return null;
                }

                if (argRadius != null && argRadius[0] == -1) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
                    return null;
                }

                if (ConfigHandler.activeRollbacks.get(player.getName()) != null) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_IN_PROGRESS));
                    return null;
                }

                if (CommandThrottle.isThrottled(player, 100L)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
                    return null;
                }

                if (!permission) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    return null;
                }

                int finalAction = isRestoreCommand(corecommand) ? 1 : 0;
                int DEFAULT_RADIUS = Config.getGlobal().DEFAULT_RADIUS;
                boolean exactEntityContainer = argUsers.contains("#container")
                    && (savedRollback != null || LookupCommand.resolveContainerEntityId(player.getName()) != null);
                if ((player instanceof Player || player instanceof BlockCommandSender)
                    && argRadius == null
                    && DEFAULT_RADIUS > 0
                    && !forceglobal
                    && !argAction.contains(11)
                    && !argAction.contains(5)
                    && !exactEntityContainer) {
                    Location location = lo;
                    int xmin = Util.clampCoordinate((long)location.getBlockX() - DEFAULT_RADIUS);
                    int xmax = Util.clampCoordinate((long)location.getBlockX() + DEFAULT_RADIUS);
                    int zmin = Util.clampCoordinate((long)location.getBlockZ() - DEFAULT_RADIUS);
                    int zmax = Util.clampCoordinate((long)location.getBlockZ() + DEFAULT_RADIUS);
                    argRadius = new Integer[]{DEFAULT_RADIUS, xmin, xmax, null, null, zmin, zmax, 0};
                }

                int g = 1;
                if (argUsers.contains("#global") && argRadius == null) {
                    g = 0;
                }

                if (argUsers.size() == 0 && (argWid > 0 || forceglobal) && argRadius == null) {
                    if (finalAction == 0) {
                        sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_USER, "\u0000{1}"));
                    } else {
                        sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_USER, "\u0000{2}"));
                    }

                    return null;
                } else {
                    if (LookupActions.isInventoryLookup(argAction)) {
                        if (argUsers.size() == 0 || argUsers.stream().anyMatch(user -> user != null && user.startsWith("#"))) {
                            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER));
                            return null;
                        }

                        argExclude.put(Material.FIRE, false);
                        argExclude.put(Material.WATER, false);
                        argExclude.put(Material.FARMLAND, false);
                        argExcludeUsers.add("#hopper");
                    } else if (!argAction.contains(4)
                        && !argAction.contains(10)
                        && Config.getGlobal().EXCLUDE_TNT
                        && !argExclude.containsKey(Material.TNT)
                        && !argBlocks.contains(Material.TNT)) {
                        argExclude.put(Material.TNT, true);
                    }

                    if (g == 1 && (argUsers.size() > 0 || argUsers.size() == 0 && argRadius != null)) {
                        Integer MAX_RADIUS = Config.getGlobal().MAX_RADIUS;
                        if (argRadius != null) {
                            int radiusValue = argRadius[0];
                            if (radiusValue > MAX_RADIUS && MAX_RADIUS > 0) {
                                sink.accept(
                                    Color.DARK_AQUA
                                        + "CoreProtect "
                                        + Color.WHITE
                                        + "- "
                                        + Phrase.build(Phrase.MAXIMUM_RADIUS, MAX_RADIUS.toString(), finalAction == 0 ? "\u0000{2}" : "\u0000{3}")
                                );
                                sink.accept(
                                    Color.DARK_AQUA
                                        + "CoreProtect "
                                        + Color.WHITE
                                        + "- "
                                        + Phrase.build(Phrase.GLOBAL_ROLLBACK, "r:#global", finalAction == 0 ? "\u0000{1}" : "\u0000{2}")
                                );
                                return null;
                            }
                        }

                        if (argAction.size() > 0) {
                            if (argAction.contains(4)) {
                                if (argUsers.contains("#global") || argUsers.size() == 0 && argRadius == null) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER));
                                    return null;
                                }

                                if (preview > 0) {
                                    sink.accept(
                                        Color.DARK_AQUA
                                            + "CoreProtect "
                                            + Color.WHITE
                                            + "- "
                                            + Phrase.build(Phrase.PREVIEW_TRANSACTION, !argAction.contains(11) ? "\u0000{1}" : "\u0000{2}")
                                    );
                                    return null;
                                }
                            }

                            if (argAction.contains(8)
                                || argAction.contains(11) && !argAction.contains(4)
                                || !argAction.contains(0)
                                    && !argAction.contains(1)
                                    && !argAction.contains(3)
                                    && !argAction.contains(13)
                                    && !argAction.contains(4)
                                    && !argAction.contains(10)) {
                                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                                return null;
                            }
                        }

                        if (argUsers.size() == 0) {
                            argUsers.add("#global");
                        }

                        List<String> rollbackusers = argUsers;
                        int c = 0;

                        for (String ruser : rollbackusers) {
                            for (Player p : Bukkit.getServer().matchPlayer(ruser)) {
                                if (p.getName().equalsIgnoreCase(ruser)) {
                                    ruser = p.getName();
                                    rollbackusers.set(c, ruser);
                                }
                            }

                            c++;
                            if (LookupActions.isInventoryLookup(argAction)) {
                                Player onlineUser = Bukkit.getServer().getPlayer(ruser);
                                if (onlineUser == null || !onlineUser.isOnline()) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.USER_OFFLINE, ruser));
                                    return null;
                                }
                            }
                        }

                        SavedRollbackEntry savedEntry = savedRollback != null ? ConfigHandler.savedRollbackStore().entryFor(player, savedRollback) : null;
                        RollbackRowSnapshot preResolvedSnapshot = savedEntry != null ? savedEntry.snapshot() : null;
                        Integer resolvedContainerEntityId = savedEntry != null ? savedEntry.containerEntityId() : null;
                        if (rollbackusers.contains("#container")) {
                            if (argAction.contains(11)) {
                                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, "#container"));
                                return null;
                            }

                            if (savedRollback != null) {
                                if (preview > 0) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_TRANSACTION, "\u0000{1}"));
                                    return null;
                                }

                                if (preResolvedSnapshot != null) {
                                    if (preResolvedSnapshot.entityContainerRowIds().length > 0 && preResolvedSnapshot.containerRowIds().length == 0) {
                                        if (resolvedContainerEntityId == null) {
                                            resolvedContainerEntityId = 0;
                                        }
                                    } else if (preResolvedSnapshot.containerRowIds().length > 0) {
                                        resolvedContainerEntityId = null;
                                    }
                                }

                                boolean requiresSavedLocation = preResolvedSnapshot == null
                                    ? resolvedContainerEntityId == null
                                    : !preResolvedSnapshot.isEmpty() && preResolvedSnapshot.containerRowIds().length > 0;
                                if (requiresSavedLocation && lo == null) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER));
                                    return null;
                                }

                                argAction.add(5);
                                argRadius = null;
                                argWid = 0;
                            } else {
                                net.coreprotect.model.lookup.StandardLookupRequest.Scope container = LookupCommand.containerScope(player.getName());
                                if (container == null) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER));
                                    return null;
                                }

                                if (preview > 0) {
                                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_TRANSACTION, "\u0000{1}"));
                                    return null;
                                }

                                String containerWorldName = WorldUtils.getWorldName(container.worldId);
                                World containerWorld = Bukkit.getServer().getWorld(containerWorldName);
                                if (containerWorld == null) {
                                    sink.accept(
                                        Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.WORLD_NOT_FOUND, containerWorldName)
                                    );
                                    return null;
                                }

                                argAction.add(5);
                                argRadius = null;
                                argWid = 0;
                                lo = container.location();
                                if (lo == null) {
                                    lo = new Location(containerWorld, container.x, container.y, container.z);
                                } else {
                                    lo.setWorld(containerWorld);
                                }

                                resolvedContainerEntityId = LookupCommand.resolveContainerEntityId(player.getName());
                            }
                        }

                        if (startTime <= 0L) {
                            if (finalAction == 0) {
                                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, "\u0000{2}"));
                            } else {
                                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, "\u0000{3}"));
                            }

                            return null;
                        } else {
                            long unixtimestamp = System.currentTimeMillis() / 1000L;
                            long timeStart = unixtimestamp - startTime;
                            long timeEnd = endTime > 0L ? unixtimestamp - endTime : (preview == 1 ? unixtimestamp : 0L);
                            if (forceStart > 0L) {
                                timeStart = forceStart;
                                timeEnd = forceEnd;
                            }

                            return new RollbackRestoreCommand.PreparedRollback(
                                args,
                                savedRollback,
                                finalAction,
                                argNoisy,
                                ts,
                                argUuids,
                                rollbackusers,
                                argBlocks,
                                argExclude,
                                argExcludeUsers,
                                lo,
                                argWid,
                                argRadius,
                                argAction,
                                argEntityActionFilter,
                                preview,
                                resolvedContainerEntityId,
                                timeStart,
                                timeEnd
                            );
                        }
                    } else {
                        if (finalAction == 0) {
                            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_RADIUS, "\u0000{1}"));
                        } else {
                            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_RADIUS, "\u0000{2}"));
                        }

                        return null;
                    }
                }
            } else {
                return null;
            }
        }
    }

    private static void executePreparedRollback(
        final CommandSender player, final Command command, RollbackRestoreCommand.PreparedRollback prepared, final UiFlag capturedFlag
    ) {
        try {
            final CommandSender player2 = player;
            final int finalAction = prepared.finalAction;
            final int noisy = prepared.noisy;
            final String rtime = prepared.timeString;
            final List<String> uuidList = prepared.uuids;
            final List<String> rollbackusers2 = prepared.rollbackUsers;
            final List<Object> blist = prepared.restrictBlocks;
            final Map<Object, Boolean> elist = prepared.excludeBlocks;
            final List<String> euserlist = prepared.excludeUsers;
            final Location locationFinal = prepared.location;
            final int finalArgWid = prepared.worldId;
            final Integer[] radius = prepared.radius;
            final List<Integer> finalArgAction = prepared.actionList;
            final EntityActionFilter finalEntityActionFilter = prepared.entityActionFilter;
            final String[] finalArgs = prepared.args;
            final int finalPreview = prepared.preview;
            final Integer finalContainerEntityId = prepared.containerEntityId;
            final long finalTimeStart = prepared.timeStart;
            final long finalTimeEnd = prepared.timeEnd;
            final List<Object> savedRollback = prepared.savedRollback;
            final SavedOrigin operationOrigin = SavedOrigin.capture(player, ConfigHandler.savedRollbackStore().generation());
            final SenderConnection senderConnection = Util.captureSenderConnection(player2);
            OperationStartResult startResult = net.coreprotect.consumer.Consumer.claimRollback(player.getName(), finalPreview == 0);
            if (startResult != OperationStartResult.STARTED) {
                Phrase phrase = startResult == OperationStartResult.PURGE_RUNNING
                    ? Phrase.PURGE_IN_PROGRESS
                    : (
                        startResult == OperationStartResult.PERSISTENCE_HALTED
                            ? Phrase.DATABASE_PERSISTENCE_HALTED
                            : (startResult == OperationStartResult.RELOAD_RUNNING ? Phrase.DATABASE_BUSY : Phrase.ROLLBACK_IN_PROGRESS)
                    );
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase));
                return;
            }

            RollbackClaim rollbackClaim = net.coreprotect.consumer.Consumer.consumeRollbackClaim(player.getName());
            AtomicBoolean rollbackReleased = new AtomicBoolean(false);

            final Runnable releaseRollback = () -> {
                if (rollbackReleased.compareAndSet(false, true)) {
                    if (rollbackClaim != null) {
                        rollbackClaim.release();
                    } else {
                        net.coreprotect.consumer.Consumer.releaseRollback(player2.getName());
                    }
                }
            };

            class BasicThread2 implements Runnable {
                @Override
                public void run() {
                    try (Scope ignored = UiContext.push(capturedFlag)) {
                        Claim claim = LookupThrottle.acquire(player, 100L);
                        if (claim == null) {
                            releaseRollback.run();
                            RollbackRestoreCommand.reportAsyncError(
                                player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.COMMAND_THROTTLED)
                            );
                            return;
                        }

                        RollbackRowSnapshot replaySnapshot = savedRollback != null
                            ? ConfigHandler.savedRollbackStore().snapshotFor(player2, savedRollback)
                            : null;
                        if (savedRollback != null
                            && (
                                !operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())
                                    || !ConfigHandler.savedRollbackStore().isOriginCurrent(player2, savedRollback)
                            )) {
                            releaseRollback.run();
                            claim.close();
                            return;
                        }

                        if (replaySnapshot != null && !replaySnapshot.isEmpty()) {
                            net.coreprotect.consumer.Consumer.awaitPendingRollbackPublications(
                                5000L,
                                () -> !ConfigHandler.savedRollbackStore().isOriginCurrent(player2, savedRollback)
                                    || !operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())
                            );
                            if (!operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())) {
                                releaseRollback.run();
                                claim.close();
                                return;
                            }
                        }

                        try (
                            Connection connection = Database.getConnection(false, 1000);
                            Statement statement = connection == null ? null : connection.createStatement();
                        ) {
                            int action = finalAction;
                            Location location = locationFinal;
                            if (connection != null) {
                                String baduser = "";
                                boolean exists = false;

                                for (String check : rollbackusers2) {
                                    if (!check.equals("#global") && !check.equals("#container")) {
                                        exists = PlayerLookup.playerExists(connection, check);
                                        if (!exists) {
                                            baduser = check;
                                            break;
                                        }
                                    } else {
                                        exists = true;
                                    }
                                }

                                if (exists) {
                                    for (String check : euserlist) {
                                        if (!check.equals("#global") && !check.equals("#hopper")) {
                                            exists = PlayerLookup.playerExists(connection, check);
                                            if (!exists) {
                                                baduser = check;
                                                break;
                                            }
                                        } else if (check.equals("#global")) {
                                            baduser = "#global";
                                            exists = false;
                                        }
                                    }
                                }

                                if (exists) {
                                    boolean restrictWorld = false;
                                    if (radius != null) {
                                        restrictWorld = true;
                                    }

                                    if (location == null) {
                                        restrictWorld = false;
                                    }

                                    if (finalArgWid > 0) {
                                        restrictWorld = true;
                                        String worldName = WorldUtils.getWorldName(finalArgWid);
                                        World world = Bukkit.getServer().getWorld(worldName);
                                        if (world == null) {
                                            RollbackRestoreCommand.reportAsyncError(
                                                player2,
                                                command,
                                                capturedFlag,
                                                senderConnection,
                                                finalArgs,
                                                finalAction,
                                                savedRollback,
                                                Phrase.build(Phrase.WORLD_NOT_FOUND, worldName)
                                            );
                                            return;
                                        }

                                        location = new Location(world, 0.0, 0.0, 0.0);
                                    }

                                    boolean verbose = false;
                                    if (noisy == 1) {
                                        verbose = true;
                                    }

                                    String users = "";

                                    for (String value : rollbackusers2) {
                                        if (users.length() == 0) {
                                            users = value + "";
                                        } else {
                                            users = users + ", " + value;
                                        }
                                    }

                                    if (users.equals("#global") && restrictWorld) {
                                        String worldLabel = location != null && location.getWorld() != null
                                            ? location.getWorld().getName()
                                            : WorldUtils.getWorldName(finalArgWid);
                                        users = "#" + worldLabel;
                                    }

                                    String userLabel = users;
                                    BooleanSupplier admission = null;
                                    if (savedRollback != null) {
                                        admission = () -> {
                                            if (operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())
                                                && RollbackRestoreCommand.consumeSavedRollback(player2, savedRollback)) {
                                                RollbackRestoreCommand.sendStarted(player2, userLabel, finalPreview, action);
                                                return true;
                                            } else {
                                                Chat.sendMessage(
                                                    player2, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED)
                                                );
                                                return false;
                                            }
                                        };
                                    } else {
                                        RollbackRestoreCommand.sendStarted(player2, userLabel, finalPreview, action);
                                    }

                                    Builder snapshotBuilder = finalPreview == 0 ? RollbackRowSnapshot.builder() : null;
                                    Runnable releaseBeforeCompletion = () -> {
                                        try {
                                            if (finalPreview < 2) {
                                                List<Object> list = new ArrayList<>();
                                                list.add(finalTimeStart);
                                                list.add(finalTimeEnd);
                                                list.add(finalArgs);
                                                list.add(locationFinal);
                                                RollbackRowSnapshot capturedSnapshot = snapshotBuilder != null ? snapshotBuilder.build() : null;
                                                SavedRollbackEntry entry = new SavedRollbackEntry(
                                                    list, operationOrigin, finalPreview == 1, capturedSnapshot, finalContainerEntityId
                                                );
                                                ConfigHandler.savedRollbackStore().rememberIfCurrent(player2, entry, ConfigHandler.lastRollback);
                                            }
                                        } finally {
                                            releaseRollback.run();
                                            claim.close();
                                        }
                                    };
                                    if (RollbackRestoreCommand.shouldUseContainerRollback(finalArgAction, replaySnapshot, finalContainerEntityId, location)) {
                                        if (replaySnapshot == null && snapshotBuilder == null) {
                                            ContainerRollback.performContainerRollbackRestore(
                                                statement,
                                                player2,
                                                uuidList,
                                                rollbackusers2,
                                                rtime,
                                                blist,
                                                elist,
                                                euserlist,
                                                finalArgAction,
                                                location,
                                                radius,
                                                finalTimeStart,
                                                finalTimeEnd,
                                                restrictWorld,
                                                false,
                                                verbose,
                                                action,
                                                admission,
                                                null,
                                                null,
                                                releaseBeforeCompletion
                                            );
                                        } else {
                                            ContainerRollback.performContainerRollbackRestore(
                                                statement,
                                                player2,
                                                uuidList,
                                                rollbackusers2,
                                                rtime,
                                                blist,
                                                elist,
                                                euserlist,
                                                finalArgAction,
                                                location,
                                                radius,
                                                finalTimeStart,
                                                finalTimeEnd,
                                                restrictWorld,
                                                false,
                                                verbose,
                                                action,
                                                admission,
                                                replaySnapshot,
                                                snapshotBuilder,
                                                releaseBeforeCompletion
                                            );
                                        }
                                    } else if (replaySnapshot == null && snapshotBuilder == null) {
                                        Rollback.performRollbackRestore(
                                            statement,
                                            player2,
                                            uuidList,
                                            rollbackusers2,
                                            rtime,
                                            blist,
                                            elist,
                                            euserlist,
                                            finalArgAction,
                                            finalEntityActionFilter,
                                            location,
                                            radius,
                                            finalTimeStart,
                                            finalTimeEnd,
                                            restrictWorld,
                                            false,
                                            verbose,
                                            action,
                                            finalPreview,
                                            admission,
                                            null,
                                            null,
                                            releaseBeforeCompletion
                                        );
                                    } else {
                                        Rollback.performRollbackRestore(
                                            statement,
                                            player2,
                                            uuidList,
                                            rollbackusers2,
                                            rtime,
                                            blist,
                                            elist,
                                            euserlist,
                                            finalArgAction,
                                            finalEntityActionFilter,
                                            location,
                                            radius,
                                            finalTimeStart,
                                            finalTimeEnd,
                                            restrictWorld,
                                            false,
                                            verbose,
                                            action,
                                            finalPreview,
                                            admission,
                                            replaySnapshot,
                                            snapshotBuilder,
                                            releaseBeforeCompletion
                                        );
                                    }
                                } else {
                                    RollbackRestoreCommand.reportAsyncError(
                                        player2,
                                        command,
                                        capturedFlag,
                                        senderConnection,
                                        finalArgs,
                                        finalAction,
                                        savedRollback,
                                        Phrase.build(Phrase.USER_NOT_FOUND, baduser)
                                    );
                                }
                            } else {
                                RollbackRestoreCommand.reportAsyncError(
                                    player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.DATABASE_BUSY)
                                );
                            }
                        } catch (Exception e) {
                            ErrorReporter.report(e);
                        } finally {
                            releaseRollback.run();
                            claim.close();
                        }
                    }
                }
            }

            try {
                new Thread(new BasicThread2()).start();
            } catch (RuntimeException | Error e) {
                releaseRollback.run();
                throw e;
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void reportAsyncError(
        CommandSender sender,
        Command command,
        UiFlag capturedFlag,
        SenderConnection senderConnection,
        String[] finalArgs,
        int finalAction,
        List<Object> savedRollback,
        String plainMessage
    ) {
        String fullMessage = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + plainMessage;
        if (sender instanceof Player && UiDeliveryMode.resolve(sender, capturedFlag, false) == UiDeliveryMode.DIALOG) {
            Player player = (Player)sender;
            String label = resolveLabel(command, player);
            Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                if (senderConnection.isConnected() && CoreProtectRuntime.active().isReadyForCommand()) {
                    try (Scope ignored = UiContext.push(capturedFlag)) {
                        boolean shown;
                        if (savedRollback == null) {
                            UiFilterDraft draft = RollbackBuilderUi.draftFromArgs(finalArgs);
                            shown = RollbackBuilderUi.open(player, label, finalAction == 1, draft, plainMessage);
                        } else {
                            String title = Phrase.build(finalAction == 1 ? Phrase.UI_TITLE_PERFORM_RESTORE : Phrase.UI_TITLE_PERFORM_ROLLBACK);
                            shown = RollbackReviewUi.showError(player, title, plainMessage, label);
                        }

                        if (!shown) {
                            Chat.sendMessage(player, fullMessage);
                        }
                    }
                }
            }, null);
        } else {
            Chat.sendMessage(sender, fullMessage);
        }
    }

    private static boolean isRestoreCommand(String commandName) {
        if (commandName == null) {
            return false;
        }

        String lower = commandName.toLowerCase(Locale.ROOT);
        return lower.equals("restore") || lower.equals("rs") || lower.equals("re");
    }

    private static String resolveLabel(Command command, Player player) {
        if (player != null) {
            if (player.hasPermission("coreprotect.co")) {
                return "co";
            }

            if (player.hasPermission("coreprotect.core")) {
                return "core";
            }

            if (player.hasPermission("coreprotect.coreprotect")) {
                return "coreprotect";
            }
        }

        return command != null && command.getName() != null && !command.getName().trim().isEmpty() ? command.getName().trim() : "co";
    }

    private static void sendStarted(CommandSender sender, String users, int preview, int action) {
        String prefix = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ";
        if (preview == 2) {
            Chat.sendMessage(sender, prefix + Phrase.build(Phrase.PREVIEW_CANCELLING));
        } else {
            String selector = preview == 1 ? "\u0000{3}" : (action == 0 ? "\u0000{1}" : "\u0000{2}");
            Chat.sendMessage(sender, prefix + Phrase.build(Phrase.ROLLBACK_STARTED, users, selector));
        }
    }

    private static boolean shouldUseContainerRollback(
        List<Integer> actionList, RollbackRowSnapshot replaySnapshot, Integer savedContainerEntityId, Location location
    ) {
        if (!actionList.contains(5)) {
            return false;
        }

        if (replaySnapshot != null) {
            if (replaySnapshot.isEmpty()) {
                return location != null && location.getWorld() != null && savedContainerEntityId == null;
            }

            if (replaySnapshot.entityContainerRowIds().length > 0 && replaySnapshot.containerRowIds().length == 0) {
                return false;
            }

            if (replaySnapshot.containerRowIds().length > 0) {
                return true;
            }
        }

        return savedContainerEntityId == null;
    }

    private static boolean consumeSavedRollback(CommandSender sender, List<Object> savedRollback) {
        return ConfigHandler.savedRollbackStore().consumeIfCurrent(sender, savedRollback, ConfigHandler.lastRollback);
    }

    private static String findLookupOnlyFlag(String[] args) {
        if (args == null) {
            return null;
        }

        for (int index = 1; index < args.length; index++) {
            String raw = args[index];
            String argument = ParserUtils.normalize(raw);
            if (argument.equals("#count")
                || argument.equals("#sum")
                || argument.equals("#summary")
                || argument.equals("count")
                || argument.equals("sum")
                || RollbackStateParser.isModifier(argument)) {
                return raw.trim();
            }
        }

        return null;
    }

    public static final class PreparedRollback {
        private final String[] args;
        private final List<Object> savedRollback;
        private final int finalAction;
        private final int noisy;
        private final String timeString;
        private final List<String> uuids;
        private final List<String> rollbackUsers;
        private final List<Object> restrictBlocks;
        private final Map<Object, Boolean> excludeBlocks;
        private final List<String> excludeUsers;
        private final Location location;
        private final int worldId;
        private final Integer[] radius;
        private final List<Integer> actionList;
        private final EntityActionFilter entityActionFilter;
        private final int preview;
        private final Integer containerEntityId;
        private final long timeStart;
        private final long timeEnd;

        private PreparedRollback(
            String[] args,
            List<Object> savedRollback,
            int finalAction,
            int noisy,
            String timeString,
            List<String> uuids,
            List<String> rollbackUsers,
            List<Object> restrictBlocks,
            Map<Object, Boolean> excludeBlocks,
            List<String> excludeUsers,
            Location location,
            int worldId,
            Integer[] radius,
            List<Integer> actionList,
            EntityActionFilter entityActionFilter,
            int preview,
            Integer containerEntityId,
            long timeStart,
            long timeEnd
        ) {
            this.args = args;
            this.savedRollback = savedRollback;
            this.finalAction = finalAction;
            this.noisy = noisy;
            this.timeString = timeString;
            this.uuids = uuids;
            this.rollbackUsers = rollbackUsers;
            this.restrictBlocks = restrictBlocks;
            this.excludeBlocks = excludeBlocks;
            this.excludeUsers = excludeUsers;
            this.location = location;
            this.worldId = worldId;
            this.radius = radius;
            this.actionList = actionList;
            this.entityActionFilter = entityActionFilter;
            this.preview = preview;
            this.containerEntityId = containerEntityId;
            this.timeStart = timeStart;
            this.timeEnd = timeEnd;
        }
    }
}
