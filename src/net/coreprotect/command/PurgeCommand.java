package net.coreprotect.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MaterialParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.command.ui.PurgeUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBSpatialIndex;
import net.coreprotect.database.PurgeFilter;
import net.coreprotect.database.PurgePolicy;
import net.coreprotect.database.RelationalDatabaseLock.LeaseScope;
import net.coreprotect.hikari.HikariDataSource;
import net.coreprotect.language.Phrase;
import net.coreprotect.patch.Patch;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.VersionUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

public class PurgeCommand {
    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 60000L;
    private static volatile Thread activePurgeThread;
    private static volatile Statement activePurgeStatement;
    private static volatile boolean shutdownCancellationRequested;

    public static void resetShutdownCancellation() {
        shutdownCancellationRequested = false;
    }

    public static void cancelForShutdown() {
        shutdownCancellationRequested = true;
        Database.cancelClickHousePurge();
        Statement statement = activePurgeStatement;
        if (statement != null) {
            try {
                statement.cancel();
            } catch (Exception var2) {
            }
        }

        Thread thread = activePurgeThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    public static boolean isPurgeWorkerRunning() {
        Thread thread = activePurgeThread;
        return thread != null && thread.isAlive();
    }

    private static void requirePurgeNotCancelled() throws InterruptedException {
        if (shutdownCancellationRequested || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Purge interrupted during shutdown");
        }
    }

    private static PreparedStatement preparePurgeStatement(Connection connection, String query) throws SQLException, InterruptedException {
        requirePurgeNotCancelled();
        return registerPurgeStatement(connection.prepareStatement(query));
    }

    private static Statement createPurgeStatement(Connection connection) throws SQLException, InterruptedException {
        requirePurgeNotCancelled();
        return registerPurgeStatement(connection.createStatement());
    }

    private static <T extends Statement> T registerPurgeStatement(T statement) throws InterruptedException {
        activePurgeStatement = statement;

        try {
            requirePurgeNotCancelled();
            return statement;
        } catch (InterruptedException var9) {
            InterruptedException interrupted = var9;

            try {
                statement.close();
            } catch (SQLException closeFailure) {
                interrupted.addSuppressed(closeFailure);
            } finally {
                activePurgeStatement = null;
            }

            throw var9;
        }
    }

    private static void executePurgeStatement(Connection connection, String query) throws SQLException, InterruptedException {
        try (PreparedStatement statement = preparePurgeStatement(connection, query)) {
            statement.execute();
        }
    }

    private static long executePurgeUpdate(Connection connection, String query) throws SQLException, InterruptedException {
        try (PreparedStatement statement = preparePurgeStatement(connection, query)) {
            return statement.executeUpdate();
        } finally {
            activePurgeStatement = null;
        }
    }

    static long countPurgeRows(Connection connection, String table) throws SQLException, InterruptedException {
        try (
            PreparedStatement statement = preparePurgeStatement(connection, "SELECT COUNT(*) AS count FROM " + table);
            ResultSet results = statement.executeQuery();
        ) {
            return results.next() ? results.getLong("count") : 0L;
        }
    }

    private static void reportPurgeFailure(Exception exception) throws Exception {
        if (!shutdownCancellationRequested && !Thread.currentThread().isInterrupted()) {
            ErrorReporter.report(exception);
        } else {
            throw exception;
        }
    }

    static String findUnsupportedPurgeArgument(String[] args) {
        if (args != null && args.length > 1) {
            boolean listContinuation = false;
            String emptyList = null;
            boolean hasRadius = false;
            boolean hasWorld = false;
            String coordinateArgument = null;
            String timeRangeArgument = null;

            for (int i = 1; i < args.length; i++) {
                String token = args[i] == null ? "" : args[i].trim();
                if (token.length() != 0) {
                    String argument = token.toLowerCase(Locale.ROOT);
                    if (!argument.equals("#optimize")) {
                        String materialArgument = ParserUtils.normalize(token);
                        String listValues = MaterialParser.stripIncludePrefix(materialArgument);
                        if (listValues == null) {
                            listValues = MaterialParser.stripExcludePrefix(materialArgument);
                        }

                        if (listValues != null) {
                            if (emptyList != null) {
                                return emptyList;
                            }

                            listContinuation = listValues.isBlank() || listValues.endsWith(",");
                            emptyList = hasListValue(listValues) ? null : token;
                        } else if (listContinuation && isListValue(materialArgument)) {
                            if (materialArgument.isBlank()) {
                                return emptyList == null ? token : emptyList;
                            }

                            listContinuation = materialArgument.endsWith(",");
                            if (hasListValue(materialArgument)) {
                                emptyList = null;
                            }
                        } else {
                            listContinuation = false;
                            if (hasEscapedCharacters(token)) {
                                return token;
                            }

                            int valueStart = argument.indexOf(58) + 1;
                            if (valueStart == 0) {
                                return token;
                            }

                            String prefix = argument.substring(0, valueStart);
                            String value = argument.substring(valueStart);
                            if (value.isEmpty() && i + 1 < args.length) {
                                String nextArg = args[++i];
                                value = (nextArg == null ? "" : nextArg.trim()).toLowerCase(Locale.ROOT);
                                if (hasEscapedCharacters(value) || !value.startsWith("#") && value.indexOf(58) >= 0) {
                                    return token;
                                }
                            }

                            if (value.isEmpty()) {
                                return token;
                            }

                            switch (prefix) {
                                case "a:":
                                case "action:":
                                    if (!CommandParser.parseAction(new String[]{"purge", prefix + value}).equals(Collections.singletonList(3))) {
                                        return token;
                                    }
                                    break;
                                case "t:":
                                case "time:":
                                    if (!TimeParser.isValidDuration(value)) {
                                        return token;
                                    }

                                    if (value.indexOf(45) >= 0) {
                                        timeRangeArgument = token;
                                    }
                                    break;
                                case "r:":
                                case "radius:":
                                    boolean global = WorldParser.isGlobalKeyword(value);
                                    boolean world = global || value.startsWith("#");
                                    boolean numeric = global || !world;
                                    if (value.equals("#") || world && hasWorld || numeric && hasRadius) {
                                        return token;
                                    }

                                    hasWorld |= world;
                                    hasRadius |= numeric;
                                    break;
                                default:
                                    if (LocationParser.stripCoordinatePrefix(prefix) == null || !LocationParser.isValidBlockCoordinates(value)) {
                                        return token;
                                    }

                                    coordinateArgument = token;
                            }
                        }
                    }
                }
            }

            if (coordinateArgument == null || hasRadius && LocationParser.parseRadius(args, null, new Location(null, 0.0, 0.0, 0.0)) != null) {
                if (timeRangeArgument != null) {
                    long[] time = TimeParser.parsePurgeTime(args);
                    if (time[0] == time[1] || time[1] >= System.currentTimeMillis() / 1000L) {
                        return timeRangeArgument;
                    }
                }

                return emptyList;
            } else {
                return coordinateArgument;
            }
        } else {
            return null;
        }
    }

    private static boolean hasListValue(String values) {
        return !values.replace(",", "").isBlank();
    }

    private static boolean hasEscapedCharacters(String value) {
        return value.indexOf(92) >= 0 || value.indexOf(39) >= 0;
    }

    private static boolean isListValue(String argument) {
        int separator = argument.indexOf(58);
        return separator < 0 || argument.substring(0, separator).equals("minecraft");
    }

    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        runCommand(player, "co", permission, args);
    }

    protected static void runCommand(CommandSender player, String label, boolean permission, String[] args) {
        String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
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
            if (!permission) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }

            if (args.length <= 1
                && player instanceof Player
                && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG
                && PurgeUi.open((Player)player, safeLabel, null)) {
                return;
            }

            PurgeCommand.PreparedPurge prepared = validateAndPrepare(player, safeLabel, permission, args, null);
            if (prepared == null) {
                return;
            }

            if (player instanceof Player && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG) {
                if (!PurgeUi.openConfirmation((Player)player, safeLabel, prepared, null) && ((Player)player).isOnline()) {
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_FAILED));
                }

                return;
            }

            executePreparedPurge(player, prepared, activeFlag);
        }
    }

    public static PurgeCommand.PreparedPurge validateAndPrepare(
        CommandSender player, String label, boolean permission, String[] args, Consumer<String> errorSink
    ) {
        boolean useDefaultChat = errorSink == null;
        Consumer<String> sink = useDefaultChat ? msg -> Chat.sendMessage(player, msg) : errorSink;
        String safeLabel = label != null && !label.trim().isEmpty() ? label.trim() : "co";
        if (args == null) {
            args = new String[0];
        }

        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return null;
        }

        if (ConfigHandler.purgeRunning || isPurgeWorkerRunning()) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return null;
        }

        if (!permission) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }

        boolean ready = useDefaultChat
            ? CoreProtectRuntime.checkCommandReadiness(player, false)
            : CoreProtectRuntime.checkCommandReadiness(player, false, sink);
        if (!ready) {
            return null;
        }

        if (args.length <= 1) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time>"));
            return null;
        }

        String unsupportedArgument = findUnsupportedPurgeArgument(args);
        if (unsupportedArgument != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unsupportedArgument));
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " help purge"));
            return null;
        }

        Location location = CommandParser.parseLocation(player, args);
        Integer[] argRadius = LocationParser.parseRadius(args, player, location != null ? location : new Location(null, 0.0, 0.0, 0.0));
        List<Integer> argAction = CommandParser.parseAction(args);
        List<Object> argBlocks = useDefaultChat
            ? CommandParser.parseRestricted(player, args, argAction)
            : CommandParser.parseRestricted(player, args, argAction, sink);
        Map<Object, Boolean> argExclude = useDefaultChat
            ? CommandParser.parseExcluded(player, args, argAction)
            : CommandParser.parseExcluded(player, args, argAction, sink);
        List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
        long[] argTime = TimeParser.parsePurgeTime(args);
        int argWid = CommandParser.parseWorld(args, false, false);
        List<Integer> supportedActions = List.of(3);
        long startTime = argTime[0];
        long endTime = argTime[1];
        if (argBlocks != null && argExclude != null && argExcludeUsers != null) {
            for (String raw : args) {
                String argument = ParserUtils.normalize(raw);
                if (argBlocks.isEmpty() && MaterialParser.stripIncludePrefix(argument) != null
                    || argExclude.isEmpty() && argExcludeUsers.isEmpty() && MaterialParser.stripExcludePrefix(argument) != null) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, raw));
                    return null;
                }
            }

            if (startTime == 0L && endTime == 0L) {
                sink.accept(
                    Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time>")
                );
                return null;
            }

            if (CommandParser.parseWorldEdit(args)) {
                sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
                return null;
            }

            if (argRadius != null && argRadius[0] == -1) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
                return null;
            }

            int maxRadius = Config.getGlobal().MAX_RADIUS;
            if (argRadius != null && maxRadius > 0 && argRadius[0] > maxRadius) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MAXIMUM_PURGE_RADIUS, Integer.toString(maxRadius)));
                return null;
            }

            if (argRadius != null && (location == null || location.getWorld() == null)) {
                sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
                return null;
            }

            if (argWid == -1) {
                String worldName = CommandParser.parseWorldName(args, false);
                sink.accept(new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldName)).build());
                return null;
            }

            if (player instanceof Player && endTime < 2592000L) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_MINIMUM_TIME, "30", "\u0000{1}"));
                return null;
            }

            if (endTime < 86400L) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_MINIMUM_TIME, "24", "\u0000{2}"));
                return null;
            }

            for (int action : argAction) {
                if (!supportedActions.contains(action)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                    return null;
                }
            }

            StringBuilder restrict = new StringBuilder();
            List<Integer> includeBlockIds = new ArrayList<>();
            List<Integer> includeEntityIds = new ArrayList<>();
            boolean hasBlock = false;
            boolean entity = false;
            int restrictCount = 0;
            if (argBlocks.size() > 0) {
                for (Object restrictTarget : argBlocks) {
                    String targetName = "";
                    if (restrictTarget instanceof Material) {
                        targetName = ((Material)restrictTarget).name();
                        int blockId = MaterialUtils.getBlockId(targetName, false);
                        if (blockId >= 0) {
                            includeBlockIds.add(blockId);
                        }

                        int legacyId = BukkitAdapter.ADAPTER.getLegacyBlockId((Material)restrictTarget);
                        if (legacyId > 0) {
                            includeBlockIds.add(legacyId);
                        }

                        targetName = ((Material)restrictTarget).name().toLowerCase(Locale.ROOT);
                        hasBlock = true;
                    } else if (restrictTarget instanceof EntityType) {
                        EntityType type = (EntityType)restrictTarget;
                        targetName = type.name().toLowerCase(Locale.ROOT);
                        includeEntityIds.addAll(EntityUtils.getEntityIds(type));
                        entity = true;
                    } else if (restrictTarget instanceof String) {
                        int blockId = MaterialUtils.getBlockId((String)restrictTarget, false);
                        if (blockId >= 0) {
                            includeBlockIds.add(blockId);
                        }

                        targetName = ((String)restrictTarget).toLowerCase(Locale.ROOT);
                        hasBlock = true;
                    }

                    if (restrictCount == 0) {
                        restrict.append(targetName);
                    } else {
                        restrict.append(", ").append(targetName);
                    }

                    restrictCount++;
                }

                if (includeBlockIds.isEmpty() && includeEntityIds.isEmpty()) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "i:" + restrict));
                    return null;
                }
            }

            List<Integer> excludeEntityIds = new ArrayList<>();
            StringBuilder exclude = new StringBuilder();

            for (Object excludeTarget : argExclude.keySet()) {
                if (!(excludeTarget instanceof EntityType)) {
                    sink.accept(
                        Color.DARK_AQUA
                            + "CoreProtect "
                            + Color.WHITE
                            + "- "
                            + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + excludeTarget.toString().toLowerCase(Locale.ROOT))
                    );
                    return null;
                }

                EntityType type = (EntityType)excludeTarget;
                String targetName = type.name().toLowerCase(Locale.ROOT);
                List<Integer> ids = EntityUtils.getEntityIds(type);
                if (ids.isEmpty() && ConfigHandler.databaseType.isMySQL() && !Config.getGlobal().DATABASE_LOCK) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + targetName));
                    return null;
                }

                excludeEntityIds.addAll(ids);
                exclude.append(exclude.length() == 0 ? "" : ", ").append(targetName);
            }

            if (!argExclude.isEmpty() && excludeEntityIds.isEmpty()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + exclude));
                return null;
            }

            if (!argExcludeUsers.isEmpty()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + argExcludeUsers.get(0)));
                return null;
            }

            boolean killsOnly = argAction.contains(3);
            boolean entityFilter = entity || killsOnly || !excludeEntityIds.isEmpty();
            boolean excludeWithoutKills = !excludeEntityIds.isEmpty() && hasBlock && !entity;
            if (killsOnly && hasBlock
                || excludeWithoutKills
                || (entityFilter || argRadius != null) && ConfigHandler.databaseType.isClickHouse()
                || hasBlock && !PurgePolicy.supportsBlockRestriction("block")) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                return null;
            }

            if (argRadius != null && !hasBlock && !entity && !killsOnly) {
                sink.accept(
                    Color.DARK_AQUA
                        + "CoreProtect "
                        + Color.WHITE
                        + "- "
                        + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time> r:<radius> i:<include>")
                );
                return null;
            }

            boolean optimizeCheck = false;

            for (String arg : args) {
                if (arg != null && arg.trim().equalsIgnoreCase("#optimize")) {
                    optimizeCheck = true;
                    break;
                }
            }

            int purgeWorldId = argWid <= 0 && argRadius != null ? WorldUtils.getWorldId(location.getWorld().getName()) : argWid;
            if (argRadius != null && purgeWorldId <= 0) {
                sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
                return null;
            }

            if (net.coreprotect.consumer.Consumer.isDatabaseReloadRunning()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
                return null;
            }

            String restrictSelector = "\u0000{1}";
            if (hasBlock && entity) {
                restrictSelector = "\u0000{3}";
            } else if (entity) {
                restrictSelector = "\u0000{2}";
            }

            String worldName = argWid > 0 ? CommandParser.parseWorldName(args, false) : (argRadius != null ? location.getWorld().getName() : "#global");
            String timeDescription = TimeParser.parseTimeString(args);
            return new PurgeCommand.PreparedPurge(
                (String[])args.clone(),
                startTime,
                endTime,
                purgeWorldId,
                argRadius,
                List.copyOf(includeBlockIds),
                List.copyOf(includeEntityIds),
                List.copyOf(excludeEntityIds),
                killsOnly,
                optimizeCheck,
                worldName,
                restrictCount,
                restrict.toString(),
                restrictSelector,
                exclude.toString(),
                timeDescription
            );
        } else {
            return null;
        }
    }

    public static void executePreparedPurge(CommandSender player, PurgeCommand.PreparedPurge prepared, UiFlag flag) {
        if (prepared != null) {
            long now = System.currentTimeMillis() / 1000L;
            PurgeFilter filter = new PurgeFilter(
                prepared.startTime > 0L ? now - prepared.startTime : 0L,
                now - prepared.endTime,
                prepared.purgeWorldId,
                prepared.radius,
                prepared.includeBlockIds,
                prepared.includeEntityIds,
                prepared.excludeEntityIds,
                prepared.killsOnly
            );
            Runnable announce = () -> announcePurge(
                player,
                prepared.worldName,
                prepared.radius,
                prepared.restrictCount,
                prepared.restrictTargets,
                prepared.restrictKind,
                prepared.excludeEntityIds,
                prepared.excludeTargets
            );
            UiFlag capturedFlag = flag != null ? flag : UiContext.current();
            boolean deliverUiCompletion = player instanceof Player && UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG;
            SenderConnection senderConnection = deliverUiCompletion ? Util.captureSenderConnection((Player)player) : null;
            new Thread(
                    () -> {
                        try (Scope ignored = UiContext.push(capturedFlag)) {
                            PurgeCommand.PurgeOutcome outcome = runPurgeWithOutcome(player, filter, prepared.optimize, announce);
                            if (deliverUiCompletion && outcome != null && senderConnection != null) {
                                CoreProtect plugin = CoreProtect.getInstance();
                                if (plugin != null && plugin.isEnabled()) {
                                    Player targetPlayer = (Player)player;
                                    Scheduler.executeEntityTask(
                                        plugin,
                                        targetPlayer,
                                        () -> {
                                            if (senderConnection.isConnected()) {
                                                try (Scope uiScope = UiContext.push(capturedFlag)) {
                                                    PurgeUi.showStatusCard(
                                                        targetPlayer, "co", Phrase.build(Phrase.UI_TITLE_PURGE_COMPLETE), outcome.success, outcome.lines
                                                    );
                                                }
                                            }
                                        },
                                        null
                                    );
                                }
                            }
                        }
                    }
                )
                .start();
        }
    }

    static void runPurge(CommandSender player, PurgeFilter filter, boolean optimize, Runnable announce) {
        runPurgeWithOutcome(player, filter, optimize, announce);
    }

    private static PurgeCommand.PurgeOutcome runPurgeWithOutcome(CommandSender player, PurgeFilter filter, boolean optimize, Runnable announce) {
        boolean purgeClaimed = false;
        boolean consumerPaused = false;
        boolean duckTransaction = false;
        boolean duckPurgeStarted = false;
        AtomicBoolean duckCommitAttempted = new AtomicBoolean();
        boolean duckRollbackSucceeded = false;
        boolean maintenanceLocked = false;
        boolean resumePersistence = true;
        boolean handoffStarted = false;
        boolean mysqlPurgeStarted = false;
        boolean mysqlDeletesCompleted = false;
        long removed = 0L;
        Connection connection = null;
        Statement transactionStatement = null;
        Path sqliteTemporary = null;

        try {
            requirePurgeNotCancelled();
            if (net.coreprotect.consumer.Consumer.isPersistenceHalted()) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeCommand.PurgeOutcome(false, List.of(msg));
            }

            for (int i = 0; i <= 5; i++) {
                requirePurgeNotCancelled();
                connection = Database.getConnection(false, 500);
                if (connection != null) {
                    break;
                }

                Thread.sleep(1000L);
            }

            if (connection == null) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeCommand.PurgeOutcome(false, List.of(msg));
            }

            requirePurgeNotCancelled();
            OperationStartResult startResult = net.coreprotect.consumer.Consumer.claimPurge();
            if (startResult != OperationStartResult.STARTED) {
                Phrase phrase = startResult == OperationStartResult.PURGE_RUNNING
                    ? Phrase.PURGE_IN_PROGRESS
                    : (
                        startResult == OperationStartResult.RELOAD_RUNNING
                            ? Phrase.DATABASE_BUSY
                            : (startResult == OperationStartResult.PERSISTENCE_HALTED ? Phrase.DATABASE_PERSISTENCE_HALTED : Phrase.ROLLBACK_IN_PROGRESS)
                    );
                String msg = Phrase.build(phrase);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeCommand.PurgeOutcome(false, List.of(msg));
            }

            purgeClaimed = true;
            activePurgeThread = Thread.currentThread();
            requirePurgeNotCancelled();
            announce.run();

            while (!net.coreprotect.consumer.Consumer.isPauseAcknowledged() && !net.coreprotect.consumer.Consumer.isPersistenceHalted()) {
                Thread.sleep(1L);
            }

            if (net.coreprotect.consumer.Consumer.isPersistenceHalted()) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeCommand.PurgeOutcome(false, List.of(msg));
            }

            net.coreprotect.consumer.Consumer.setMaintenancePaused(true);
            consumerPaused = true;
            requirePurgeNotCancelled();
            if (ConfigHandler.databaseType.isClickHouse()) {
                connection.close();
                connection = null;
                removed = purgeClickHouse(player, filter, optimize);
                EntitySpawnTracking.invalidateDatabaseVerification();
                String successMsg = Phrase.build(Phrase.PURGE_SUCCESS);
                String rowsMsg = Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1L ? "\u0000{1}" : "\u0000{2}");
                Chat.sendGlobalMessage(player, successMsg);
                sendPurgeRows(player, removed);
                return new PurgeCommand.PurgeOutcome(true, List.of(successMsg, rowsMsg));
            }

            boolean abort = false;
            String retainedPrefix = ConfigHandler.prefix;

            try (
                AutoCloseable boundLock = Database.bindLockConnection(connection);
                LeaseScope leaseScope = Database.beginInProcessLeaseWork();
            ) {
                if (ConfigHandler.databaseType.isSQLite()) {
                    sqliteTemporary = sqliteTempDatabase();
                    attachSQLitePurgeDatabase(connection, sqliteTemporary);
                    retainedPrefix = "tmp_db." + ConfigHandler.prefix;
                }

                Integer[] lastVersion = Patch.getDatabaseVersion(connection, true);
                boolean newVersion = VersionUtils.newVersion(lastVersion, VersionUtils.getInternalPluginVersion());
                if (newVersion && !ConfigHandler.EDITION_BRANCH.contains("-dev")) {
                    String msg = Phrase.build(Phrase.PURGE_FAILED);
                    Chat.sendGlobalMessage(player, msg);
                    return new PurgeCommand.PurgeOutcome(false, List.of(msg));
                }

                if (ConfigHandler.databaseType.isDuckDB()) {
                    transactionStatement = createPurgeStatement(connection);
                    Database.beginTransaction(transactionStatement, ConfigHandler.databaseType);
                    duckPurgeStarted = true;
                    duckTransaction = true;
                }

                if (ConfigHandler.databaseType.isSQLite()) {
                    PurgeCommand.SQLiteRebuild rebuild = rebuildSQLiteTables(connection, player, filter, retainedPrefix);
                    removed = rebuild.removed;
                    abort = rebuild.aborted;
                } else {
                    mysqlPurgeStarted = ConfigHandler.databaseType.isMySQL();
                    removed = deleteRelationalRows(connection, player, filter);
                }

                if (ConfigHandler.databaseType.isMySQL() && optimize) {
                    removed += sweepMySqlOrphans(connection, filter);
                }

                if (!abort) {
                    removed += deleteOrphanedEntityRows(connection, retainedPrefix, filter);
                }

                mysqlDeletesCompleted = mysqlPurgeStarted;
                if (mysqlDeletesCompleted && optimize) {
                    optimizeMySqlTables(connection, player);
                }

                if (duckTransaction) {
                    activePurgeStatement = transactionStatement;
                    requirePurgeNotCancelled();
                    if (!Database.commitTransactionChecked(transactionStatement, ConfigHandler.databaseType, () -> duckCommitAttempted.set(true))) {
                        throw new SQLException("Unable to commit DuckDB purge transaction");
                    }

                    duckTransaction = false;
                    duckCommitAttempted.set(true);
                    DuckDBSpatialIndex.invalidate(connection, ConfigHandler.prefix);
                    duckPurgeStarted = false;
                    duckCommitAttempted.set(false);
                    requirePurgeNotCancelled();

                    try {
                        transactionStatement.execute("CHECKPOINT");
                    } catch (SQLException e) {
                        if (!shutdownCancellationRequested) {
                            ErrorReporter.report(e);
                        }
                    }

                    transactionStatement.close();
                    transactionStatement = null;
                }

                if (leaseScope != null) {
                    leaseScope.close(connection);
                }
            }

            connection.close();
            connection = null;
            requirePurgeNotCancelled();

            try {
                net.coreprotect.consumer.Consumer.lockDatabaseMaintenanceInterruptibly();
                maintenanceLocked = true;
                if (!Database.awaitConnectionDrain(60000L)) {
                    throw new SQLException("Timed out waiting for active database connections before purge handoff");
                }

                requirePurgeNotCancelled();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw exception;
            }

            if (abort) {
                resumePersistence = false;
                handoffStarted = true;
                ConfigHandler.loadDatabase();
                handoffStarted = false;
                resumePersistence = true;
                String abortedMsg = Phrase.build(Phrase.PURGE_ABORTED);
                Chat.sendGlobalMessage(player, Color.RED + abortedMsg);
                return new PurgeCommand.PurgeOutcome(false, List.of(abortedMsg));
            }

            resumePersistence = false;
            handoffStarted = true;
            if (ConfigHandler.databaseType.isSQLite()) {
                Database.closeConnection();
                replaceSQLiteDatabase(sqliteTemporary);
                sqliteTemporary = null;
            }

            ConfigHandler.loadDatabase();
            handoffStarted = false;
            resumePersistence = true;
            EntitySpawnTracking.invalidateDatabaseVerification();
            String successMsg = Phrase.build(Phrase.PURGE_SUCCESS);
            String rowsMsg = Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1L ? "\u0000{1}" : "\u0000{2}");
            Chat.sendGlobalMessage(player, successMsg);
            sendPurgeRows(player, removed);
            return new PurgeCommand.PurgeOutcome(true, List.of(successMsg, rowsMsg));
        } catch (Exception e) {
            boolean shutdownCancelled = shutdownCancellationRequested || e instanceof InterruptedException;
            boolean reloadRequired = false;
            if (duckTransaction && transactionStatement != null) {
                duckRollbackSucceeded = Database.rollbackTransaction(transactionStatement, ConfigHandler.databaseType);
            }

            if (ConfigHandler.databaseType.isDuckDB() && requiresDuckDatabaseReload(duckPurgeStarted, duckCommitAttempted.get(), duckRollbackSucceeded)) {
                DuckDBSpatialIndex.reset();
                net.coreprotect.consumer.Consumer.requireDatabaseReload();
                ConfigHandler.databaseReachable = false;
                resumePersistence = false;
                reloadRequired = true;
            }

            if (handoffStarted) {
                net.coreprotect.consumer.Consumer.requireDatabaseReload();
                ConfigHandler.databaseReachable = false;
                reloadRequired = true;
            }

            if (shutdownCancelled) {
                Thread.currentThread().interrupt();
                return null;
            }

            List<String> failureLines = new ArrayList<>();
            if (mysqlPurgeStarted) {
                EntitySpawnTracking.invalidateDatabaseVerification();
            }

            if (mysqlDeletesCompleted) {
                String msg = Phrase.build(Phrase.PURGE_MAINTENANCE_FAILED);
                Chat.sendGlobalMessage(player, msg);
                sendPurgeRows(player, removed);
                failureLines.add(msg);
                failureLines.add(Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1L ? "\u0000{1}" : "\u0000{2}"));
            } else {
                String msg = Phrase.build(mysqlPurgeStarted ? Phrase.PURGE_INCOMPLETE : Phrase.PURGE_FAILED);
                Chat.sendGlobalMessage(player, msg);
                failureLines.add(msg);
            }

            if (reloadRequired) {
                String reloadMsg = Phrase.build(Phrase.RELOAD_FAILED);
                Chat.sendGlobalMessage(player, reloadMsg);
                failureLines.add(reloadMsg);
            }

            ErrorReporter.report(e);
            return new PurgeCommand.PurgeOutcome(false, failureLines);
        } finally {
            if (transactionStatement != null) {
                try {
                    transactionStatement.close();
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }

            boolean connectionClosed = connection == null;
            if (!connectionClosed) {
                try {
                    connection.close();
                    connectionClosed = true;
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }

            if (sqliteTemporary != null && connectionClosed) {
                try {
                    Files.deleteIfExists(sqliteTemporary);
                } catch (IOException e) {
                    ErrorReporter.report(e);
                }
            }

            if (maintenanceLocked) {
                net.coreprotect.consumer.Consumer.unlockDatabaseMaintenance();
            }

            if (consumerPaused && resumePersistence && !net.coreprotect.consumer.Consumer.isPersistenceHalted()) {
                net.coreprotect.consumer.Consumer.setMaintenancePaused(false);
            }

            if (purgeClaimed) {
                net.coreprotect.consumer.Consumer.releasePurge();
            }

            if (activePurgeThread == Thread.currentThread()) {
                activePurgeStatement = null;
                activePurgeThread = null;
            }
        }
    }

    private static void sendPurgeRows(CommandSender player, long removed) {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1L ? "\u0000{1}" : "\u0000{2}"));
    }

    private static void announcePurge(
        CommandSender player,
        String worldName,
        Integer[] radius,
        int restrictCount,
        String restrictTargets,
        String restrictKind,
        List<Integer> excludeEntityIds,
        String excludeTargets
    ) {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_STARTED, worldName));
        if (radius != null) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.ROLLBACK_RADIUS, radius[0].toString(), radius[0] == 1 ? "\u0000{1}" : "\u0000{2}"));
        }

        if (restrictCount > 0) {
            Chat.sendGlobalMessage(
                player, Phrase.build(Phrase.ROLLBACK_INCLUDE, restrictTargets, "\u0000{1}", restrictKind, restrictCount == 1 ? "\u0000{1}" : "\u0000{2}")
            );
        }

        if (!excludeEntityIds.isEmpty()) {
            Chat.sendGlobalMessage(
                player,
                Phrase.build(Phrase.ROLLBACK_INCLUDE, excludeTargets, "\u0000{2}", "\u0000{2}", excludeEntityIds.size() == 1 ? "\u0000{1}" : "\u0000{2}")
            );
        }

        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_NOTICE_1));
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_NOTICE_2));
    }

    private static long purgeClickHouse(CommandSender player, PurgeFilter filter, boolean optimize) throws Exception {
        if (optimize) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_OPTIMIZING));
        }

        requirePurgeNotCancelled();
        return Database.purgeClickHouse(filter.startTime(), filter.endTime(), filter.worldId(), filter.blockTypes(), optimize);
    }

    private static PurgeCommand.SQLiteRebuild rebuildSQLiteTables(Connection connection, CommandSender player, PurgeFilter purgeFilter, String purgePrefix) throws Exception {
        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();

            try {
                String query = "DROP TABLE IF EXISTS " + purgePrefix + table;
                executePurgeStatement(connection, query);
            } catch (Exception e) {
                reportPurgeFailure(e);
            }
        }

        Database.createDatabaseTables(purgePrefix, false, null, ConfigHandler.databaseType, true);
        long removed = 0L;

        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            String tableName = table.replace('_', ' ');
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_PROCESSING, tableName));
            String columns = "";

            try (
                Statement columnStatement = createPurgeStatement(connection);
                ResultSet results = columnStatement.executeQuery("SELECT * FROM " + purgePrefix + table);
            ) {
                ResultSetMetaData metadata = results.getMetaData();

                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    if (!columns.isEmpty()) {
                        columns = columns + ",";
                    }

                    columns = columns + metadata.getColumnName(i);
                }
            }

            String insertColumns = "";
            String selectColumns = columns;
            if (table.equals("block")) {
                insertColumns = "(rowid," + columns + ")";
                selectColumns = "rowid," + columns;
            }

            boolean error = false;
            if (!table.equals("database_lock")) {
                try {
                    String timeLimit = "";
                    if (table.equals("entity")) {
                        timeLimit = " WHERE " + purgeFilter.entityRetainCondition(purgePrefix + "block", ConfigHandler.prefix);
                    } else {
                        String retainCondition = purgeFilter.retainCondition(table, ConfigHandler.prefix);
                        if (retainCondition != null) {
                            timeLimit = " WHERE " + retainCondition;
                        }
                    }

                    String query = "INSERT INTO "
                        + purgePrefix
                        + table
                        + insertColumns
                        + " SELECT "
                        + selectColumns
                        + " FROM "
                        + ConfigHandler.prefix
                        + table
                        + timeLimit;
                    executePurgeStatement(connection, query);
                } catch (Exception e) {
                    error = true;
                    reportPurgeFailure(e);
                }
            }

            if (error) {
                requirePurgeNotCancelled();
                Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_ERROR, tableName));
                Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_REPAIRING));

                try {
                    String query = "DELETE FROM " + purgePrefix + table;
                    executePurgeStatement(connection, query);
                } catch (Exception e) {
                    reportPurgeFailure(e);
                }

                try {
                    String query = "REINDEX " + ConfigHandler.prefix + table;
                    executePurgeStatement(connection, query);
                } catch (Exception e) {
                    reportPurgeFailure(e);
                }

                try {
                    String index = " NOT INDEXED";
                    String query = "INSERT INTO "
                        + purgePrefix
                        + table
                        + insertColumns
                        + " SELECT "
                        + selectColumns
                        + " FROM "
                        + ConfigHandler.prefix
                        + table
                        + index;
                    executePurgeStatement(connection, query);
                } catch (Exception e) {
                    reportPurgeFailure(e);
                    return new PurgeCommand.SQLiteRebuild(removed, true);
                }

                try {
                    if (table.equals("entity")) {
                        String var31 = purgeFilter.deleteUnreferencedEntities(purgePrefix + "entity", purgePrefix + "block", ConfigHandler.prefix);
                        executePurgeStatement(connection, var31);
                    } else {
                        String purgeCondition = purgeFilter.deleteCondition(table, ConfigHandler.prefix);
                        if (purgeCondition != null) {
                            String var32 = "DELETE FROM " + purgePrefix + table + " WHERE " + purgeCondition;
                            executePurgeStatement(connection, var32);
                        }
                    }
                } catch (Exception e) {
                    reportPurgeFailure(e);
                    return new PurgeCommand.SQLiteRebuild(removed, true);
                }
            }

            if (PurgePolicy.isPurgeable(table) || table.equals("entity_spawn")) {
                try {
                    removed += countPurgeRows(connection, ConfigHandler.prefix + table) - countPurgeRows(connection, purgePrefix + table);
                } catch (Exception e) {
                    reportPurgeFailure(e);
                }
            }

            Database.renewRelationalLockOnConnection(connection);
        }

        return new PurgeCommand.SQLiteRebuild(removed, false);
    }

    static long deleteRelationalRows(Connection connection, CommandSender player, PurgeFilter purgeFilter) throws SQLException, InterruptedException {
        long removed = 0L;

        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_PROCESSING, table.replace('_', ' ')));
            String purgeCondition = purgeFilter.deleteCondition(table, ConfigHandler.prefix);
            if (purgeCondition != null) {
                String query = "DELETE FROM " + ConfigHandler.prefix + table + " WHERE " + purgeCondition;
                if (table.equals("block") && purgeFilter.removesKills() && !purgeFilter.purgesEntitiesByTime()) {
                    String entityQuery = purgeFilter.deleteEntitiesOfPurgedKills(ConfigHandler.databaseType, ConfigHandler.prefix);
                    if (ConfigHandler.databaseType.isMySQL()) {
                        removed += deleteMySqlKillRows(connection, entityQuery, query);
                        Database.renewRelationalLockOnConnection(connection);
                        continue;
                    }

                    removed += executePurgeUpdate(connection, entityQuery);
                }

                removed += executePurgeUpdate(connection, query);
                Database.renewRelationalLockOnConnection(connection);
            }
        }

        return removed;
    }

    private static long deleteMySqlKillRows(Connection connection, String entityQuery, String blockQuery) throws SQLException, InterruptedException {
        boolean restoredAfterRollback = false;

        try {
            connection.setAutoCommit(false);

            long removed;
            try {
                removed = executePurgeUpdate(connection, entityQuery) + executePurgeUpdate(connection, blockQuery);
                requirePurgeNotCancelled();
                connection.commit();
            } catch (SQLException | InterruptedException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                    connection.setAutoCommit(true);
                    restoredAfterRollback = true;
                } catch (SQLException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }

                throw failure;
            }

            connection.setAutoCommit(true);
            return removed;
        } catch (SQLException | InterruptedException | RuntimeException | Error failure) {
            if (!restoredAfterRollback) {
                evictMySqlPurgeConnection(connection, failure);
            }

            throw failure;
        }
    }

    private static void evictMySqlPurgeConnection(Connection connection, Throwable failure) {
        HikariDataSource pool = ConfigHandler.hikariDataSource;
        if (pool != null) {
            try {
                pool.evictConnection(connection);
            } catch (RuntimeException evictionFailure) {
                failure.addSuppressed(evictionFailure);
            }
        }
    }

    private static long sweepMySqlOrphans(Connection connection, PurgeFilter purgeFilter) throws SQLException, InterruptedException {
        try {
            for (String sweepQuery : PurgeFilter.mysqlOrphanSweepSetup(ConfigHandler.prefix)) {
                executePurgeStatement(connection, sweepQuery);
            }

            long removed = executePurgeUpdate(connection, purgeFilter.mysqlOrphanSweepDelete(ConfigHandler.prefix));
            executePurgeStatement(connection, PurgeFilter.mysqlOrphanSweepTeardown(ConfigHandler.prefix));
            return removed;
        } catch (SQLException | InterruptedException | RuntimeException | Error failure) {
            evictMySqlPurgeConnection(connection, failure);
            throw failure;
        }
    }

    static long deleteOrphanedEntityRows(Connection connection, String retainedPrefix, PurgeFilter filter) throws Exception {
        requirePurgeNotCancelled();
        String query = "UPDATE "
            + retainedPrefix
            + "entity_spawn SET kill_rowid=NULL WHERE kill_rowid IS NOT NULL AND NOT EXISTS (SELECT 1 FROM "
            + retainedPrefix
            + "entity WHERE "
            + retainedPrefix
            + "entity.rowid="
            + retainedPrefix
            + "entity_spawn.kill_rowid)";
        executePurgeUpdate(connection, query);
        requirePurgeNotCancelled();
        query = "UPDATE "
            + retainedPrefix
            + "entity_spawn SET block_rowid=NULL WHERE block_rowid IS NOT NULL AND NOT EXISTS (SELECT 1 FROM "
            + retainedPrefix
            + "block WHERE "
            + retainedPrefix
            + "block.rowid="
            + retainedPrefix
            + "entity_spawn.block_rowid)";
        executePurgeUpdate(connection, query);
        requirePurgeNotCancelled();
        query = "DELETE FROM " + retainedPrefix + "entity_spawn WHERE " + filter.unreferencedSpawnCondition(retainedPrefix);
        return executePurgeUpdate(connection, query);
    }

    private static void optimizeMySqlTables(Connection connection, CommandSender player) throws Exception {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_OPTIMIZING));

        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            String query = "OPTIMIZE LOCAL TABLE " + ConfigHandler.prefix + table;
            executePurgeStatement(connection, query);
            Database.renewRelationalLockOnConnection(connection);
        }
    }

    private static Path sqliteTempDatabase() {
        return Path.of(ConfigHandler.path + ConfigHandler.sqlite + ".tmp");
    }

    static void attachSQLitePurgeDatabase(Connection connection, Path temporary) throws IOException, SQLException, InterruptedException {
        Files.deleteIfExists(temporary);

        try (PreparedStatement statement = preparePurgeStatement(connection, "ATTACH DATABASE ? AS tmp_db")) {
            statement.setString(1, temporary.toString());
            statement.execute();
        }
    }

    static boolean requiresDuckDatabaseReload(boolean purgeStarted, boolean commitAttempted, boolean rollbackSucceeded) {
        return purgeStarted && (commitAttempted || !rollbackSucceeded);
    }

    private static void replaceSQLiteDatabase(Path temporary) throws IOException {
        Path database = Path.of(ConfigHandler.path + ConfigHandler.sqlite);
        Files.move(temporary, database, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public static final class PreparedPurge {
        private final String[] args;
        private final long startTime;
        private final long endTime;
        private final int purgeWorldId;
        private final Integer[] radius;
        private final List<Integer> includeBlockIds;
        private final List<Integer> includeEntityIds;
        private final List<Integer> excludeEntityIds;
        private final boolean killsOnly;
        private final boolean optimize;
        private final String worldName;
        private final int restrictCount;
        private final String restrictTargets;
        private final String restrictKind;
        private final String excludeTargets;
        private final String timeDescription;

        private PreparedPurge(
            String[] args,
            long startTime,
            long endTime,
            int purgeWorldId,
            Integer[] radius,
            List<Integer> includeBlockIds,
            List<Integer> includeEntityIds,
            List<Integer> excludeEntityIds,
            boolean killsOnly,
            boolean optimize,
            String worldName,
            int restrictCount,
            String restrictTargets,
            String restrictKind,
            String excludeTargets,
            String timeDescription
        ) {
            this.args = args;
            this.startTime = startTime;
            this.endTime = endTime;
            this.purgeWorldId = purgeWorldId;
            this.radius = radius == null ? null : (Integer[])radius.clone();
            this.includeBlockIds = includeBlockIds;
            this.includeEntityIds = includeEntityIds;
            this.excludeEntityIds = excludeEntityIds;
            this.killsOnly = killsOnly;
            this.optimize = optimize;
            this.worldName = worldName == null ? "#global" : worldName;
            this.restrictCount = restrictCount;
            this.restrictTargets = restrictTargets == null ? "" : restrictTargets;
            this.restrictKind = restrictKind;
            this.excludeTargets = excludeTargets == null ? "" : excludeTargets;
            this.timeDescription = timeDescription == null ? "" : timeDescription;
        }

        public String[] args() {
            return (String[])this.args.clone();
        }

        public Integer[] radius() {
            return this.radius == null ? null : (Integer[])this.radius.clone();
        }

        public boolean killsOnly() {
            return this.killsOnly;
        }

        public boolean optimize() {
            return this.optimize;
        }

        public String worldName() {
            return this.worldName;
        }

        public int restrictCount() {
            return this.restrictCount;
        }

        public String restrictTargets() {
            return this.restrictTargets;
        }

        public String excludeTargets() {
            return this.excludeTargets;
        }

        public String timeDescription() {
            return this.timeDescription;
        }
    }

    private static final class PurgeOutcome {
        final boolean success;
        final List<String> lines;

        PurgeOutcome(boolean success, List<String> lines) {
            this.success = success;
            this.lines = lines;
        }
    }

    private static final class SQLiteRebuild {
        private final long removed;
        private final boolean aborted;

        private SQLiteRebuild(long removed, boolean aborted) {
            this.removed = removed;
            this.aborted = aborted;
        }
    }
}
