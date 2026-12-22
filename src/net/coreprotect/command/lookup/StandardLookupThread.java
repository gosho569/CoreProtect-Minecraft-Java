package net.coreprotect.command.lookup;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.TeleportCommand;
import net.coreprotect.command.ui.LookupBuilderUi;
import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiInlineAction;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.command.ui.LookupResultUi.ChatLine;
import net.coreprotect.command.ui.LookupResultUi.DetailRowSpec;
import net.coreprotect.command.ui.LookupResultUi.GiveItemSpec;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.Lookup;
import net.coreprotect.database.LookupRaw;
import net.coreprotect.database.Lookup.QueryFailure;
import net.coreprotect.database.LookupRaw.CountTimeCapture;
import net.coreprotect.database.lookup.EntityInteractionLookup;
import net.coreprotect.database.lookup.SignMessageLookup;
import net.coreprotect.database.rollback.RollbackUtil.ContainerItem;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.listener.channel.PluginChannelListener;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.lookup.LookupCursor;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupPage;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.LookupSummaryPage;
import net.coreprotect.model.lookup.LookupSummaryRow;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.LookupSessionStore.Session;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.EntitySpawnTracking.LoadedEntityRadius;
import net.coreprotect.utility.LookupThrottle.Claim;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public class StandardLookupThread implements Runnable {
    private static final int SUMMARY_QUERY_TIMEOUT_SECONDS = 30;
    private static final AtomicBoolean SUMMARY_LOOKUP_ACTIVE = new AtomicBoolean(false);
    private static final DecimalFormatSymbols ROOT_DECIMAL_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.ROOT);
    private static final ThreadLocal<DecimalFormat> COORDINATE_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("#.##", ROOT_DECIMAL_SYMBOLS));
    private final CommandSender player;
    private final Command command;
    private final StandardLookupRequest request;
    private final LookupSession previousSession;
    private final Claim claim;
    private final SenderConnection senderConnection;
    private final long sessionGeneration;
    private final Session expectedStoreEntry;
    private final Integer capturedEntityContainerId;
    private final UiFlag uiFlag;
    private final String commandLabel;
    private final UiFilterDraft sourceDraft;
    private final boolean dialogMode;
    private final long requestSeq;

    public StandardLookupThread(CommandSender player, Command command, StandardLookupRequest request, LookupSession previousSession) {
        this(player, command, request, previousSession, UiContext.current(), command != null ? command.getName() : "co", null);
    }

    public StandardLookupThread(
        CommandSender player,
        Command command,
        StandardLookupRequest request,
        LookupSession previousSession,
        UiFlag uiFlag,
        String commandLabel,
        UiFilterDraft sourceDraft
    ) {
        this.player = player;
        this.command = command != null ? command : LookupCommand.commandForLabel(commandLabel);
        this.request = request;
        this.previousSession = previousSession;
        this.claim = LookupThrottle.acquire(player, 50L);
        this.senderConnection = Util.captureSenderConnection(player);
        this.uiFlag = uiFlag == null ? UiFlag.DEFAULT : uiFlag;
        this.commandLabel = commandLabel != null && !commandLabel.trim().isEmpty()
            ? commandLabel.trim()
            : (this.command != null && this.command.getName() != null && !this.command.getName().trim().isEmpty() ? this.command.getName().trim() : "co");
        this.sourceDraft = sourceDraft;
        this.dialogMode = player instanceof Player && UiDeliveryMode.resolve(player, this.uiFlag, false) == UiDeliveryMode.DIALOG;
        this.requestSeq = this.dialogMode ? UiTokenStore.nextRequestSeq((Player)player) : 0L;
        String identity = ConfigHandler.sessionIdentity(player);
        synchronized (ConfigHandler.lookupThrottle) {
            this.sessionGeneration = ConfigHandler.lookupSessionStore().generation();
            Session storeEntry = ConfigHandler.lookupSessionStore().get(identity);
            this.expectedStoreEntry = previousSession != null && storeEntry != null && storeEntry.session() == previousSession ? storeEntry : null;
            if (request != null && request.filters != null && request.filters.actions.contains(5)) {
                Integer resolved = previousSession != null ? previousSession.entityContainerId() : LookupCommand.resolveContainerEntityId(identity);
                if (resolved == null && identity != null) {
                    resolved = ConfigHandler.lookupEntityContainer.get(identity);
                }

                this.capturedEntityContainerId = resolved;
            } else {
                this.capturedEntityContainerId = null;
            }
        }
    }

    @Override
    public void run() {
        try (Scope ignored = UiContext.push(this.uiFlag)) {
            if (this.claim == null) {
                this.sendLookupThrottled();
                return;
            }

            this.claim.runLookup(this::execute);
        }
    }

    public void cancel() {
        if (this.claim != null) {
            this.claim.close();
        }
    }

    private void execute() {
        if (this.senderConnection.isConnected()) {
            List<String> rollbackUsers = this.request.filters.users;
            List<Object> blockList = this.request.filters.includedBlocks;
            Map<Object, Boolean> excludedBlocks = this.request.filters.excludedBlocks;
            List<String> excludedUsers = this.request.filters.excludedUsers;
            List<Integer> actions = this.request.filters.actions;
            EntityActionFilter entityActionFilter = this.request.filters.entityActions;
            List<String> messageFilters = this.request.filters.messages;
            Integer[] radius = this.request.scope.radius();
            long timeStart = this.request.scope.startTime;
            long timeEnd = this.request.scope.endTime;
            int page = this.request.page;
            int displayResults = this.request.pageSize;
            LookupOutputMode outputMode = this.request.outputMode;
            LookupRollbackState rollbackState = this.request.rollbackState;
            boolean summaryLookup = outputMode == LookupOutputMode.SUMMARY;
            if (summaryLookup && !SUMMARY_LOOKUP_ACTIVE.compareAndSet(false, true)) {
                this.sendLookupBusy();
            } else if (!CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
                if (summaryLookup) {
                    SUMMARY_LOOKUP_ACTIVE.set(false);
                }

                this.sendLookupBusy();
            } else {
                try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(true))) {
                    String identity = ConfigHandler.sessionIdentity(this.player);
                    boolean staleSession;
                    synchronized (ConfigHandler.lookupThrottle) {
                        Session currentStore = ConfigHandler.resolveLookupSession(identity);
                        staleSession = this.previousSession != null
                            && (
                                currentStore == null
                                    || currentStore.session() != this.previousSession
                                    || ConfigHandler.lookupSessionStore().generation() != this.sessionGeneration
                            );
                    }

                    if (staleSession) {
                        this.sendLookupBusy();
                        return;
                    }

                    int scopedWorldId = this.request.scope.explicitWorldId;
                    String pendingWorldName = this.request.scope.pendingWorldName;
                    String scopedWorldName = null;
                    if (pendingWorldName != null) {
                        if (connection == null) {
                            this.sendLookupBusy();
                            return;
                        }

                        try {
                            int historicalWorldId = WorldUtils.findHistoricalWorldId(pendingWorldName);
                            if (historicalWorldId > 0) {
                                scopedWorldId = historicalWorldId;
                                scopedWorldName = pendingWorldName;
                            }
                        } catch (SQLException e) {
                            Database.reportDatabaseFailure(e);
                            this.sendLookupBusy();
                            return;
                        }

                        if (scopedWorldId <= 0) {
                            if (this.senderConnection.isConnected()) {
                                this.deliverError(new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, pendingWorldName)).build());
                            }

                            return;
                        }
                    }

                    List<String> uuidList = new ArrayList<>();
                    Integer entityContainerId = this.capturedEntityContainerId;
                    Location finalLocation = this.request.scope.location();
                    boolean exists = false;
                    if (connection == null) {
                        this.sendLookupBusy();
                        return;
                    }

                    try (Statement statement = connection.createStatement()) {
                        if (summaryLookup) {
                            statement.setQueryTimeout(30);
                        }

                        String baduser = "";

                        for (String check : rollbackUsers) {
                            if ((check.equals("#global") || check.equals("#container")) && !actions.contains(9)) {
                                exists = true;
                            } else {
                                exists = UserStatement.findId(connection, check) >= 0;
                                if (!exists) {
                                    baduser = check;
                                    break;
                                }

                                if (actions.contains(9)) {
                                    String uuid = UserStatement.getUuid(connection, check);
                                    if (uuid != null) {
                                        uuidList.add(uuid);
                                    }
                                }
                            }
                        }

                        if (exists) {
                            for (String check : excludedUsers) {
                                if (!check.equals("#global") && !check.equals("#hopper")) {
                                    exists = UserStatement.findId(connection, check) >= 0;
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

                        if (!exists) {
                            if (this.senderConnection.isConnected()) {
                                this.claim.close();
                                this.deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.USER_NOT_FOUND, baduser));
                            }

                            return;
                        } else {
                            List<String> userList = new ArrayList<>();
                            if (!actions.contains(9)) {
                                userList = rollbackUsers;
                            }

                            int unixtimestamp = (int)(System.currentTimeMillis() / 1000L);
                            boolean restrict_world = false;
                            if (radius != null) {
                                restrict_world = true;
                            }

                            if (finalLocation == null) {
                                restrict_world = false;
                            }

                            if (scopedWorldId > 0) {
                                restrict_world = true;
                                String worldName = scopedWorldName != null ? scopedWorldName : WorldUtils.getWorldName(scopedWorldId);
                                finalLocation = new Location(
                                    Bukkit.getServer().getWorld(worldName), this.request.scope.x, this.request.scope.y, this.request.scope.z
                                );
                            } else if (finalLocation != null) {
                                World world = Bukkit.getServer().getWorld(WorldUtils.getWorldName(this.request.scope.worldId));
                                if (actions.contains(5)) {
                                    finalLocation.setWorld(world);
                                } else {
                                    finalLocation = new Location(world, this.request.scope.x, this.request.scope.y, this.request.scope.z);
                                }
                            }

                            EntityLookupContext entityContext = EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet());
                            boolean includeEntitySpawns = entityActionFilter.includesAnySpawn(actions, true);
                            boolean includeEntityContainers = entityContainerId != null
                                || actions.contains(4)
                                || LookupActions.isInventoryLookup(actions)
                                || actions.isEmpty();
                            boolean includeEntityInteractions = actions.isEmpty() || actions.contains(2);
                            if (!ConfigHandler.databaseType.isDuckDB()
                                && (includeEntitySpawns || includeEntityContainers || includeEntityInteractions)
                                && radius != null
                                && finalLocation != null
                                && finalLocation.getWorld() != null) {
                                Set<UUID> databaseCandidates = !includeEntityContainers && !includeEntityInteractions
                                    ? EntitySpawnStatement.loadActiveUuids(connection, finalLocation, radius, timeStart, timeEnd)
                                    : EntitySpawnStatement.loadActiveUuids(connection, finalLocation, radius);
                                LoadedEntityRadius loadedEntities = EntitySpawnTracking.findLoadedEntities(finalLocation, radius, databaseCandidates);
                                entityContext = EntityLookupContext.legacy(loadedEntities.getInside(), loadedEntities.getLoadedCandidates());
                            }

                            Long[] rowData = new Long[]{0L, 0L, 0L, 0L, 0L};
                            long rowMax = (long)page * displayResults;
                            long pageStart = rowMax - displayResults;
                            long rows = 0L;
                            long recordRows = 0L;
                            long oldestResultTime = 0L;
                            boolean checkRows = true;
                            LookupPage lookupPage = null;
                            List<LookupSummaryRow> summaryRows = null;
                            int branch = LookupRaw.resolveLookupBranch(actions, entityContainerId, true);
                            LookupCursor previousCursor = this.previousSession != null ? this.previousSession.cursor : null;
                            boolean consecutiveDetailCursor = outputMode == LookupOutputMode.DETAIL
                                && ConfigHandler.databaseType.isColumnar()
                                && page > 1
                                && this.previousSession != null
                                && this.previousSession.request.outputMode == LookupOutputMode.DETAIL
                                && previousCursor != null
                                && previousCursor.getPage() == page - 1
                                && previousCursor.getPageSize() == displayResults
                                && (previousCursor.getLookupBranch() < 0 || previousCursor.getLookupBranch() == branch);
                            LookupCursor cursor = consecutiveDetailCursor ? previousCursor : null;
                            if (cursor != null && cursor.getTotalRows() >= 0L) {
                                rowData = this.previousSession.rowCounts();
                                oldestResultTime = this.previousSession.oldestResultTime();
                                rows = cursor.getTotalRows();
                                rowData[4] = rows;
                                if (pageStart < rows) {
                                    checkRows = false;
                                }
                            } else if (this.previousSession != null && page > 1 && this.previousSession.request.outputMode == outputMode) {
                                rowData = this.previousSession.rowCounts();
                                oldestResultTime = this.previousSession.oldestResultTime();
                                rows = rowData[4];
                                if (outputMode == LookupOutputMode.SUMMARY) {
                                    recordRows = rowData[0];
                                }

                                if (pageStart < rows) {
                                    checkRows = false;
                                }
                            }

                            if (checkRows) {
                                if (outputMode == LookupOutputMode.SUMMARY) {
                                    rows = 0L;
                                    long[] oldestTimeOut = new long[1];

                                    try (CountTimeCapture ignored = LookupRaw.captureCountOldestTime(oldestTimeOut)) {
                                        recordRows = Lookup.countLookupRows(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            messageFilters,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            rowData,
                                            timeStart,
                                            timeEnd,
                                            restrict_world,
                                            true,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        );
                                    }

                                    oldestResultTime = oldestTimeOut[0];
                                    if (recordRows > 0L && pageStart == 0L && Lookup.supportsSummaryWindowFunctions(statement)) {
                                        LookupSummaryPage summaryPage = Lookup.performSummaryLookupPage(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            timeStart,
                                            timeEnd,
                                            (int)pageStart,
                                            displayResults,
                                            restrict_world,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        );
                                        rows = summaryPage.getTotalRows();
                                        summaryRows = summaryPage.getRows();
                                    } else if (recordRows > 0L) {
                                        rows = Lookup.countSummaryRows(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            timeStart,
                                            timeEnd,
                                            restrict_world,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        );
                                    }

                                    rowData[0] = recordRows;
                                    rowData[1] = 0L;
                                    rowData[2] = 0L;
                                    rowData[3] = 0L;
                                } else if (pageStart == 0L && outputMode == LookupOutputMode.DETAIL && ConfigHandler.databaseType.isDuckDB()) {
                                    lookupPage = Lookup.performDuckDBLookupPage(
                                        statement,
                                        this.player,
                                        uuidList,
                                        userList,
                                        blockList,
                                        excludedBlocks,
                                        excludedUsers,
                                        actions,
                                        entityActionFilter,
                                        messageFilters,
                                        entityContext,
                                        finalLocation,
                                        radius,
                                        rowData,
                                        timeStart,
                                        timeEnd,
                                        displayResults,
                                        restrict_world,
                                        true,
                                        entityContainerId,
                                        rollbackState,
                                        scopedWorldId,
                                        true
                                    );
                                    rows = lookupPage.getTotalRows();
                                    oldestResultTime = lookupPage.getOldestRowTime();
                                } else {
                                    long[] oldestTimeOut = new long[1];

                                    try (CountTimeCapture ignored = LookupRaw.captureCountOldestTime(oldestTimeOut)) {
                                        rows = Lookup.countLookupRows(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            messageFilters,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            rowData,
                                            timeStart,
                                            timeEnd,
                                            restrict_world,
                                            true,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        );
                                    }

                                    oldestResultTime = oldestTimeOut[0];
                                }

                                rowData[4] = rows;
                            }

                            if (lookupPage == null && outputMode == LookupOutputMode.DETAIL && ConfigHandler.databaseType.isColumnar() && pageStart < rows) {
                                lookupPage = Lookup.performLookupPage(
                                    statement,
                                    this.player,
                                    uuidList,
                                    userList,
                                    blockList,
                                    excludedBlocks,
                                    excludedUsers,
                                    actions,
                                    entityActionFilter,
                                    messageFilters,
                                    entityContext,
                                    finalLocation,
                                    radius,
                                    rowData,
                                    timeStart,
                                    timeEnd,
                                    (int)pageStart,
                                    displayResults,
                                    rows,
                                    cursor,
                                    restrict_world,
                                    true,
                                    entityContainerId,
                                    rollbackState,
                                    scopedWorldId,
                                    true
                                );
                            }

                            cursor = lookupPage != null ? lookupPage.getNextCursor() : null;
                            if (!this.senderConnection.isConnected()) {
                                return;
                            }

                            if (outputMode == LookupOutputMode.COUNT) {
                                Session savedEntry = this.saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                                this.claim.close();
                                this.outputRowCount(rows, savedEntry);
                                return;
                            }

                            if (outputMode != LookupOutputMode.SUMMARY || pageStart >= rows && (pageStart != 0L || recordRows <= 0L)) {
                                if (pageStart < rows) {
                                    List<String[]> lookupList = lookupPage == null
                                        ? Lookup.performPartialLookup(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            messageFilters,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            rowData,
                                            timeStart,
                                            timeEnd,
                                            (int)pageStart,
                                            displayResults,
                                            restrict_world,
                                            true,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        )
                                        : lookupPage.getRows();
                                    if (oldestResultTime <= 0L && lookupList != null) {
                                        for (String[] data : lookupList) {
                                            if (data != null && data.length > 0 && data[0] != null) {
                                                try {
                                                    long rowTime = Long.parseLong(data[0]);
                                                    if (rowTime > 0L && (oldestResultTime == 0L || rowTime < oldestResultTime)) {
                                                        oldestResultTime = rowTime;
                                                    }
                                                } catch (NumberFormatException var129) {
                                                }
                                            }
                                        }
                                    }

                                    Map<Integer, EntitySpawnRecord> entitySpawnRecords = Collections.emptyMap();
                                    Map<UUID, Location> loadedEntityLocations = Collections.emptyMap();
                                    Set<Integer> entitySpawnRowIds = new HashSet<>();

                                    for (String[] data : lookupList) {
                                        int trackingRowId = trackingRowId(data);
                                        if (trackingRowId != 0) {
                                            entitySpawnRowIds.add(trackingRowId);
                                        }
                                    }

                                    if (!entitySpawnRowIds.isEmpty()) {
                                        entitySpawnRecords = EntitySpawnStatement.loadLocationRecords(connection, entitySpawnRowIds);
                                        Set<UUID> entitySpawnUuids = new HashSet<>();

                                        for (EntitySpawnRecord record : entitySpawnRecords.values()) {
                                            entitySpawnUuids.add(record.getUuid());
                                        }

                                        try {
                                            loadedEntityLocations = EntitySpawnTracking.findLoadedLocations(entitySpawnUuids);
                                        } catch (Exception e) {
                                            ErrorReporter.report(e);
                                        }
                                    }

                                    Map<String[], StandardLookupThread.EntityDisplayLocation> entityDisplayLocations = new IdentityHashMap<>();

                                    for (String[] data : lookupList) {
                                        StandardLookupThread.EntityDisplayLocation displayLocation = resolveEntityDisplayLocation(
                                            data, entitySpawnRecords, loadedEntityLocations
                                        );
                                        if (displayLocation != null) {
                                            entityDisplayLocations.put(data, displayLocation);
                                        }
                                    }

                                    if (!this.senderConnection.isConnected()) {
                                        return;
                                    }

                                    Session savedEntry = this.saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                                    this.claim.close();
                                    String headerChatLine = Color.WHITE
                                        + "----- "
                                        + Color.DARK_AQUA
                                        + Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect" + Color.WHITE + " | " + Color.DARK_AQUA)
                                        + Color.WHITE
                                        + " -----";
                                    List<ChatLine> chatLines = this.dialogMode ? new ArrayList<>() : null;
                                    List<DetailRowSpec> rowSpecs = this.dialogMode ? new ArrayList<>() : null;
                                    boolean canGive = this.player.hasPermission("coreprotect.give");
                                    boolean canTeleport = this.player.hasPermission("coreprotect.teleport");
                                    if (this.dialogMode) {
                                        chatLines.add(ChatLine.plain(headerChatLine));
                                    } else {
                                        Chat.sendMessage(this.player, headerChatLine);
                                    }

                                    if (!actions.contains(6) && !actions.contains(7)) {
                                        if (actions.contains(8)) {
                                            for (String[] data : lookupList) {
                                                if (!this.senderConnection.isConnected()) {
                                                    return;
                                                }

                                                int time = Integer.parseInt(data[0]);
                                                String dplayer = data[1];
                                                int wid = Integer.parseInt(data[2]);
                                                int dataX = Integer.parseInt(data[3]);
                                                int dataY = Integer.parseInt(data[4]);
                                                int dataZ = Integer.parseInt(data[5]);
                                                int action = Integer.parseInt(data[6]);
                                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                                String leftPadding = computeLeftPadding(time, unixtimestamp);
                                                String tag = action != 0 ? Color.GREEN + "+" : Color.RED + "-";
                                                String sessionSelector = action != 0 ? "\u0000{1}" : "\u0000{2}";
                                                String chatRow = timeago
                                                    + " "
                                                    + tag
                                                    + " "
                                                    + Color.DARK_AQUA
                                                    + Phrase.build(Phrase.LOOKUP_LOGIN, Color.DARK_AQUA + dplayer + Color.WHITE, sessionSelector);
                                                String chatCoord = Color.WHITE
                                                    + leftPadding
                                                    + Color.GREY
                                                    + "^ "
                                                    + ChatUtils.getCoordinates(this.command.getName(), wid, dataX, dataY, dataZ, true, true);
                                                if (this.dialogMode) {
                                                    chatLines.add(ChatLine.component(chatRow));
                                                    chatLines.add(ChatLine.component(chatCoord));
                                                    String uiRow = timeago
                                                        + " "
                                                        + tag
                                                        + " "
                                                        + Color.DARK_AQUA
                                                        + Phrase.build(
                                                            Phrase.LOOKUP_LOGIN,
                                                            Color.DARK_AQUA + Chat.escapeComponentTags(dplayer) + Color.WHITE,
                                                            sessionSelector
                                                        );
                                                    UiBodyLine coordSubline = this.buildCoordinateSubline(
                                                        leftPadding, wid, dataX, dataY, dataZ, "", "", canTeleport
                                                    );
                                                    rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), null, coordSubline));
                                                } else {
                                                    Chat.sendComponent(this.player, chatRow);
                                                    Chat.sendComponent(this.player, chatCoord);
                                                }

                                                PluginChannelListener.getInstance()
                                                    .sendInfoData(
                                                        this.player, time, Phrase.LOOKUP_LOGIN, sessionSelector, dplayer, -1, dataX, dataY, dataZ, wid
                                                    );
                                            }
                                        } else if (actions.contains(9)) {
                                            Map<String, String> namesByUuid = new HashMap<>();

                                            for (String[] data : lookupList) {
                                                if (!this.senderConnection.isConnected()) {
                                                    return;
                                                }

                                                int time = Integer.parseInt(data[0]);
                                                String uuid = data[1];
                                                if (!namesByUuid.containsKey(uuid)) {
                                                    namesByUuid.put(uuid, UserStatement.getNameByUuid(connection, uuid));
                                                }

                                                String user = namesByUuid.get(uuid);
                                                String username = data[2];
                                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                                String chatRow = timeago
                                                    + " "
                                                    + Color.WHITE
                                                    + "- "
                                                    + Phrase.build(
                                                        Phrase.LOOKUP_USERNAME, Color.DARK_AQUA + user + Color.WHITE, Color.DARK_AQUA + username + Color.WHITE
                                                    );
                                                if (this.dialogMode) {
                                                    chatLines.add(ChatLine.component(chatRow));
                                                    String uiRow = timeago
                                                        + " "
                                                        + Color.WHITE
                                                        + "- "
                                                        + Phrase.build(
                                                            Phrase.LOOKUP_USERNAME,
                                                            Color.DARK_AQUA + Chat.escapeComponentTags(user) + Color.WHITE,
                                                            Color.DARK_AQUA + Chat.escapeComponentTags(username) + Color.WHITE
                                                        );
                                                    rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), null));
                                                } else {
                                                    Chat.sendComponent(this.player, chatRow);
                                                }

                                                PluginChannelListener.getInstance().sendUsernameData(this.player, time, user, username);
                                            }
                                        } else if (actions.contains(10)) {
                                            for (String[] data : lookupList) {
                                                if (!this.senderConnection.isConnected()) {
                                                    return;
                                                }

                                                int time = Integer.parseInt(data[0]);
                                                String dplayer = data[1];
                                                int wid = Integer.parseInt(data[2]);
                                                int dataX = Integer.parseInt(data[3]);
                                                int dataY = Integer.parseInt(data[4]);
                                                int dataZ = Integer.parseInt(data[5]);
                                                String message = data[6];
                                                String parsedMessage = SignMessageLookup.stripHexFormatting(message);
                                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                                String leftPadding = computeLeftPadding(time, unixtimestamp);
                                                String chatPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + dplayer + ": " + Color.WHITE;
                                                String chatCoord = Color.WHITE
                                                    + leftPadding
                                                    + Color.GREY
                                                    + "^ "
                                                    + ChatUtils.getCoordinates(this.command.getName(), wid, dataX, dataY, dataZ, true, true);
                                                if (this.dialogMode) {
                                                    chatLines.add(ChatLine.component(chatPrefix, parsedMessage));
                                                    chatLines.add(ChatLine.component(chatCoord));
                                                    String uiPrefix = timeago
                                                        + " "
                                                        + Color.WHITE
                                                        + "- "
                                                        + Color.DARK_AQUA
                                                        + Chat.escapeComponentTags(dplayer)
                                                        + ": "
                                                        + Color.WHITE;
                                                    UiBodyLine coordSubline = this.buildCoordinateSubline(
                                                        leftPadding, wid, dataX, dataY, dataZ, "", "", canTeleport
                                                    );
                                                    rowSpecs.add(new DetailRowSpec(uiPrefix, parsedMessage, Collections.emptyList(), null, coordSubline));
                                                } else {
                                                    Chat.sendComponent(this.player, chatPrefix, parsedMessage);
                                                    Chat.sendComponent(this.player, chatCoord);
                                                }

                                                PluginChannelListener.getInstance()
                                                    .sendMessageData(this.player, time, dplayer, message, true, dataX, dataY, dataZ, wid);
                                            }
                                        } else if (LookupActions.isInventoryLookup(actions)) {
                                            for (String[] data : lookupList) {
                                                if (!this.senderConnection.isConnected()) {
                                                    return;
                                                }

                                                int time = Integer.parseInt(data[0]);
                                                String dplayer = data[1];
                                                int dtype = Integer.parseInt(data[5]);
                                                int ddata = Integer.parseInt(data[6]);
                                                int daction = Integer.parseInt(data[7]);
                                                int amount = Integer.parseInt(data[10]);
                                                int wid = Integer.parseInt(data[9]);
                                                int dataX = Integer.parseInt(data[2]);
                                                int dataY = Integer.parseInt(data[3]);
                                                int dataZ = Integer.parseInt(data[4]);
                                                StandardLookupThread.EntityDisplayLocation entityLocation = entityDisplayLocations.get(data);
                                                if (entityLocation != null) {
                                                    wid = entityLocation.worldId;
                                                    dataX = entityLocation.x;
                                                    dataY = entityLocation.y;
                                                    dataZ = entityLocation.z;
                                                }

                                                String rbd = MaterialUtils.rolledBack(Integer.parseInt(data[8]), true) == 1 ? "§m" : "";
                                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                                Material blockType = ItemUtils.itemFilter(MaterialUtils.getType(dtype), Integer.parseInt(data[13]) == 0);
                                                String dname = StringUtils.nameFilter(blockType.name().toLowerCase(Locale.ROOT), ddata);
                                                byte[] metadata = data[11] == null ? null : data[11].getBytes(StandardCharsets.ISO_8859_1);
                                                String itemTooltip = ItemUtils.getEnchantments(metadata, dtype, amount);
                                                ContainerItem containerItem = ItemUtils.decodeContainerItem(metadata, dtype, amount);
                                                Integer slot = containerItem != null && containerItem.armorStand() && containerItem.slot() >= 0
                                                    ? containerItem.slot()
                                                    : null;
                                                String faceData = containerItem != null ? containerItem.faceData() : null;
                                                String dataText = faceData != null && !faceData.isEmpty()
                                                    ? faceData
                                                    : (ddata != 0 ? Integer.toString(ddata) : null);
                                                String storedBlockName = MaterialUtils.getBlockName(dtype);
                                                String tooltipType = ChatUtils.normalizeTooltipType(
                                                    storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname
                                                );
                                                String tooltip = ChatUtils.buildDetailsTooltip(itemTooltip, tooltipType, slot, dataText, !rbd.isEmpty());
                                                Integer itemId = makeGivableLookupItem(metadata, dtype, amount, blockType);
                                                String selector = "\u0000{1}";
                                                String tag = Color.WHITE + "-";
                                                boolean added = ItemTransactionActions.getInventoryActionId(daction) == 1;
                                                selector = added ? "\u0000{1}" : "\u0000{2}";
                                                tag = added ? Color.GREEN + "+" : Color.RED + "-";
                                                String coordinateInfo = entityLocation == null ? "" : entityLocation.getOriginTooltip();
                                                String chatRow = timeago
                                                    + " "
                                                    + tag
                                                    + " "
                                                    + Phrase.build(
                                                        Phrase.LOOKUP_CONTAINER,
                                                        Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd,
                                                        "x" + amount,
                                                        ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip)
                                                            + coordinateInfo
                                                            + ChatUtils.filterComponent(
                                                                canGive, ChatUtils.createGiveItemComponent(Color.GREY + "(↓)", this.command.getName(), itemId)
                                                            )
                                                            + Color.WHITE,
                                                        selector
                                                    );
                                                if (this.dialogMode) {
                                                    chatLines.add(ChatLine.component(chatRow));
                                                    String uiRow = timeago
                                                        + " "
                                                        + tag
                                                        + " "
                                                        + Phrase.build(
                                                            Phrase.LOOKUP_CONTAINER,
                                                            Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd,
                                                            "x" + amount,
                                                            ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + coordinateInfo + Color.WHITE,
                                                            selector
                                                        );
                                                    GiveItemSpec giveSpec = canGive && itemId != null ? new GiveItemSpec(itemId, dname) : null;
                                                    rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), giveSpec));
                                                } else {
                                                    Chat.sendComponent(this.player, chatRow);
                                                }

                                                PluginChannelListener.getInstance()
                                                    .sendData(
                                                        this.player,
                                                        time,
                                                        Phrase.LOOKUP_CONTAINER,
                                                        selector,
                                                        dplayer,
                                                        dname,
                                                        amount,
                                                        dataX,
                                                        dataY,
                                                        dataZ,
                                                        wid,
                                                        rbd,
                                                        true,
                                                        tag.contains("+")
                                                    );
                                            }
                                        } else {
                                            for (String[] data : lookupList) {
                                                if (!this.senderConnection.isConnected()) {
                                                    return;
                                                }

                                                int drb = Integer.parseInt(data[8]);
                                                String rbd = "";
                                                if (MaterialUtils.rolledBack(drb, actions.contains(11)) == 1) {
                                                    rbd = "§m";
                                                }

                                                int time = Integer.parseInt(data[0]);
                                                String dplayer = data[1];
                                                int dataX = Integer.parseInt(data[2]);
                                                int dataY = Integer.parseInt(data[3]);
                                                int dataZ = Integer.parseInt(data[4]);
                                                int dtype = Integer.parseInt(data[5]);
                                                int ddata = Integer.parseInt(data[6]);
                                                int daction = Integer.parseInt(data[7]);
                                                boolean entityInteraction = data[13] != null && Integer.parseInt(data[13]) == 4;
                                                boolean placedEntitySpawn = daction == 13
                                                    && EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(dtype));
                                                boolean placedEntityKill = daction == 3
                                                    && EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(dtype));
                                                int wid = Integer.parseInt(data[9]);
                                                int amount = Integer.parseInt(data[10]);
                                                StandardLookupThread.EntityDisplayLocation entityLocation = entityDisplayLocations.get(data);
                                                if (entityLocation != null) {
                                                    wid = entityLocation.worldId;
                                                    dataX = entityLocation.x;
                                                    dataY = entityLocation.y;
                                                    dataZ = entityLocation.z;
                                                }

                                                String tag = Color.WHITE + "-";
                                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                                String leftPadding = computeLeftPadding(time, unixtimestamp);
                                                String dname = "";
                                                boolean isPlayer = false;
                                                if (entityInteraction) {
                                                    dname = EntityInteractionLookup.entityName(dtype);
                                                } else if ((daction == 3 || daction == 13) && !actions.contains(11) && amount == -1) {
                                                    if (daction == 3 && dtype == 0) {
                                                        dname = UserStatement.getName(connection, ddata);
                                                        isPlayer = true;
                                                    } else {
                                                        dname = EntityUtils.getEntityType(dtype).name();
                                                    }
                                                } else {
                                                    dname = MaterialUtils.getBlockDisplayName(dtype, ddata);
                                                }

                                                if (!isPlayer && dname.indexOf(58) < 0) {
                                                    dname = dname.toLowerCase(Locale.ROOT);
                                                }

                                                dname = stripMinecraftNamespace(dname);
                                                Phrase phrase = Phrase.LOOKUP_BLOCK;
                                                String selector = "\u0000{1}";
                                                String action = "a:block";
                                                if (!actions.contains(4) && !actions.contains(5) && !actions.contains(11) && amount <= -1) {
                                                    if (entityInteraction) {
                                                        phrase = Phrase.LOOKUP_ENTITY_INTERACTION;
                                                        selector = EntityInteractionLookup.actionSelector(ddata);
                                                        action = "a:click";
                                                    } else if (daction == 13) {
                                                        phrase = placedEntitySpawn ? Phrase.LOOKUP_BLOCK : Phrase.LOOKUP_ENTITY_SPAWN;
                                                        selector = "\u0000{1}";
                                                        tag = Color.GREEN + "+";
                                                        action = placedEntitySpawn ? "a:block" : "a:spawn";
                                                    } else if (daction != 2 && daction != 3) {
                                                        phrase = Phrase.LOOKUP_BLOCK;
                                                        selector = daction != 0 ? "\u0000{1}" : "\u0000{2}";
                                                        tag = daction != 0 ? Color.GREEN + "+" : Color.RED + "-";
                                                    } else if (placedEntityKill) {
                                                        phrase = Phrase.LOOKUP_BLOCK;
                                                        selector = "\u0000{2}";
                                                        tag = Color.RED + "-";
                                                        action = "a:block";
                                                    } else {
                                                        phrase = Phrase.LOOKUP_INTERACTION;
                                                        selector = daction != 3 ? "\u0000{1}" : "\u0000{2}";
                                                        tag = daction != 3 ? Color.WHITE + "-" : Color.RED + "-";
                                                        action = daction == 2 ? "a:click" : "a:kill";
                                                    }

                                                    String tooltipType;
                                                    if (isPlayer) {
                                                        tooltipType = "minecraft:player";
                                                    } else if (!entityInteraction && (daction != 3 && daction != 13 || actions.contains(11) || amount != -1)) {
                                                        String storedBlockName = MaterialUtils.getBlockName(dtype);
                                                        tooltipType = ChatUtils.normalizeTooltipType(
                                                            storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname
                                                        );
                                                    } else {
                                                        tooltipType = EntityInteractionLookup.entityTooltipType(dtype);
                                                    }

                                                    String blockData = data.length > 12 && data[12] != null && !data[12].isEmpty() ? data[12] : null;
                                                    boolean nonEntityBlock = !entityInteraction && daction != 3 && daction != 13;
                                                    String dataText = blockData != null
                                                        ? blockData
                                                        : (nonEntityBlock && ddata > 0 ? Integer.toString(ddata) : null);
                                                    String tooltip = ChatUtils.buildDetailsTooltip(null, tooltipType, null, dataText, !rbd.isEmpty());
                                                    String chatRow = timeago
                                                        + " "
                                                        + tag
                                                        + " "
                                                        + Phrase.build(
                                                            phrase,
                                                            Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd,
                                                            ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE,
                                                            selector
                                                        );
                                                    if (this.dialogMode) {
                                                        chatLines.add(ChatLine.component(chatRow));
                                                        String uiRow = timeago
                                                            + " "
                                                            + tag
                                                            + " "
                                                            + Phrase.build(
                                                                phrase,
                                                                Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd,
                                                                ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE,
                                                                selector
                                                            );
                                                        rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), null));
                                                    } else {
                                                        Chat.sendComponent(this.player, chatRow);
                                                    }
                                                } else {
                                                    byte[] metadata = data[11] == null ? null : data[11].getBytes(StandardCharsets.ISO_8859_1);
                                                    String itemTooltip = ItemUtils.getEnchantments(metadata, dtype, amount);
                                                    ContainerItem containerItem = ItemUtils.decodeContainerItem(metadata, dtype, amount);
                                                    Integer slot = containerItem != null && containerItem.armorStand() && containerItem.slot() >= 0
                                                        ? containerItem.slot()
                                                        : null;
                                                    String faceData = containerItem != null ? containerItem.faceData() : null;
                                                    String dataText = faceData != null && !faceData.isEmpty()
                                                        ? faceData
                                                        : (ddata != 0 ? Integer.toString(ddata) : null);
                                                    String storedBlockName = MaterialUtils.getBlockName(dtype);
                                                    String tooltipType = ChatUtils.normalizeTooltipType(
                                                        storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname
                                                    );
                                                    String tooltip = ChatUtils.buildDetailsTooltip(itemTooltip, tooltipType, slot, dataText, !rbd.isEmpty());
                                                    Integer itemId = makeGivableLookupItem(
                                                        metadata, dtype, amount, ItemUtils.itemFilter(MaterialUtils.getType(dtype), true)
                                                    );
                                                    if (daction == 2 || daction == 3) {
                                                        phrase = Phrase.LOOKUP_ITEM;
                                                        selector = daction != 2 ? "\u0000{1}" : "\u0000{2}";
                                                        tag = daction != 2 ? Color.GREEN + "+" : Color.RED + "-";
                                                        action = "a:item";
                                                    } else if (daction == 4 || daction == 5) {
                                                        phrase = Phrase.LOOKUP_STORAGE;
                                                        selector = daction != 4 ? "\u0000{1}" : "\u0000{2}";
                                                        tag = daction != 4 ? Color.RED + "-" : Color.GREEN + "+";
                                                        action = "a:item";
                                                    } else if (daction != 6 && daction != 7) {
                                                        phrase = Phrase.LOOKUP_CONTAINER;
                                                        boolean added = daction == 1
                                                            || daction != 0 && ItemTransactionActions.getInventoryActionId(daction) == 1;
                                                        selector = added ? "\u0000{1}" : "\u0000{2}";
                                                        tag = added ? Color.GREEN + "+" : Color.RED + "-";
                                                        action = "a:container";
                                                    } else {
                                                        phrase = Phrase.LOOKUP_PROJECTILE;
                                                        selector = daction != 7 ? "\u0000{1}" : "\u0000{2}";
                                                        tag = Color.RED + "-";
                                                        action = "a:item";
                                                    }

                                                    String chatRow = timeago
                                                        + " "
                                                        + tag
                                                        + " "
                                                        + Phrase.build(
                                                            phrase,
                                                            Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd,
                                                            "x" + amount,
                                                            ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip)
                                                                + ChatUtils.filterComponent(
                                                                    canGive,
                                                                    ChatUtils.createGiveItemComponent(Color.GREY + "(↓)", this.command.getName(), itemId)
                                                                )
                                                                + Color.WHITE,
                                                            selector
                                                        );
                                                    if (this.dialogMode) {
                                                        chatLines.add(ChatLine.component(chatRow));
                                                        String uiRow = timeago
                                                            + " "
                                                            + tag
                                                            + " "
                                                            + Phrase.build(
                                                                phrase,
                                                                Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd,
                                                                "x" + amount,
                                                                ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE,
                                                                selector
                                                            );
                                                        GiveItemSpec giveSpec = canGive && itemId != null ? new GiveItemSpec(itemId, dname) : null;
                                                        rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), giveSpec));
                                                    } else {
                                                        Chat.sendComponent(this.player, chatRow);
                                                    }
                                                }

                                                boolean added = tag.contains("+");
                                                int packetAmount = amount >= 0 ? amount : (added ? 1 : -1);
                                                PluginChannelListener.getInstance()
                                                    .sendData(
                                                        this.player,
                                                        time,
                                                        phrase,
                                                        selector,
                                                        dplayer,
                                                        dname,
                                                        packetAmount,
                                                        dataX,
                                                        dataY,
                                                        dataZ,
                                                        wid,
                                                        rbd,
                                                        action.equals("a:container"),
                                                        added
                                                    );
                                                action = actions.size() == 0 ? " (" + action + ")" : "";
                                                String coordinates = ChatUtils.getCoordinates(this.command.getName(), wid, dataX, dataY, dataZ, true, true);
                                                String coordinateInfo = entityLocation == null ? "" : entityLocation.getOriginTooltip();
                                                String chatCoord = Color.WHITE
                                                    + leftPadding
                                                    + Color.GREY
                                                    + "^ "
                                                    + coordinates
                                                    + Color.GREY
                                                    + "§o"
                                                    + action
                                                    + coordinateInfo;
                                                if (this.dialogMode) {
                                                    chatLines.add(ChatLine.component(chatCoord));
                                                    int lastIndex = rowSpecs.size() - 1;
                                                    if (lastIndex >= 0) {
                                                        UiBodyLine coordSubline = this.buildCoordinateSubline(
                                                            leftPadding, wid, dataX, dataY, dataZ, action, coordinateInfo, canTeleport
                                                        );
                                                        rowSpecs.set(lastIndex, rowSpecs.get(lastIndex).withSubline(coordSubline));
                                                    }
                                                } else {
                                                    Chat.sendComponent(this.player, chatCoord);
                                                }
                                            }
                                        }
                                    } else {
                                        for (String[] data : lookupList) {
                                            if (!this.senderConnection.isConnected()) {
                                                return;
                                            }

                                            int time = Integer.parseInt(data[0]);
                                            String dplayer = data[1];
                                            String message = data[2];
                                            String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                            String chatPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + dplayer + ": " + Color.WHITE;
                                            if (this.dialogMode) {
                                                chatLines.add(ChatLine.component(chatPrefix, message));
                                                String uiPrefix = timeago
                                                    + " "
                                                    + Color.WHITE
                                                    + "- "
                                                    + Color.DARK_AQUA
                                                    + Chat.escapeComponentTags(dplayer)
                                                    + ": "
                                                    + Color.WHITE;
                                                rowSpecs.add(new DetailRowSpec(uiPrefix, message, Collections.emptyList(), null));
                                            } else {
                                                Chat.sendComponent(this.player, chatPrefix, message);
                                            }

                                            if (PluginChannelHandshakeListener.getInstance().isPluginChannelPlayer(this.player)) {
                                                int wid = Integer.parseInt(data[3]);
                                                int dataX = Integer.parseInt(data[4]);
                                                int dataY = Integer.parseInt(data[5]);
                                                int dataZ = Integer.parseInt(data[6]);
                                                PluginChannelListener.getInstance()
                                                    .sendMessageData(this.player, time, dplayer, message, false, dataX, dataY, dataZ, wid);
                                            }
                                        }
                                    }

                                    int total_pages = (int)Math.ceil(rows / (displayResults + 0.0));
                                    if (rows > displayResults && this.senderConnection.isConnected()) {
                                        if (actions.contains(6) || actions.contains(7) || actions.contains(9) || LookupActions.isInventoryLookup(actions)) {
                                            if (this.dialogMode) {
                                                chatLines.add(ChatLine.plain("-----"));
                                            } else {
                                                Chat.sendMessage(this.player, "-----");
                                            }
                                        }

                                        String pageNav = ChatUtils.getPageNavigation(this.command.getName(), page, total_pages);
                                        if (this.dialogMode) {
                                            chatLines.add(ChatLine.component(pageNav));
                                        } else {
                                            Chat.sendComponent(this.player, pageNav);
                                        }
                                    }

                                    if (this.dialogMode && this.senderConnection.isConnected()) {
                                        Player targetPlayer = (Player)this.player;
                                        StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
                                        LookupResultUi.deliverToEntityThread(
                                            targetPlayer,
                                            this.requestSeq,
                                            this.uiFlag,
                                            () -> LookupResultUi.showStandardResults(
                                                targetPlayer,
                                                this.commandLabel,
                                                sessionReq,
                                                savedEntry,
                                                this.sessionGeneration,
                                                this.requestSeq,
                                                null,
                                                page,
                                                displayResults,
                                                Math.max(1, total_pages),
                                                rowSpecs,
                                                chatLines,
                                                this.sourceDraft
                                            ),
                                            null
                                        );
                                    }

                                    return;
                                } else if (rows > 0L || outputMode == LookupOutputMode.SUMMARY && recordRows > 0L) {
                                    if (this.senderConnection.isConnected()) {
                                        Session savedEntry = this.saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                                        this.claim.close();
                                        if (this.dialogMode) {
                                            Player targetPlayer = (Player)this.player;
                                            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
                                            LookupResultUi.deliverToEntityThread(
                                                targetPlayer,
                                                this.requestSeq,
                                                this.uiFlag,
                                                () -> LookupResultUi.showNoResults(
                                                    targetPlayer, this.commandLabel, sessionReq, savedEntry, this.sessionGeneration, true, this.sourceDraft
                                                ),
                                                null
                                            );
                                        } else {
                                            Chat.sendMessage(
                                                this.player,
                                                Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, "\u0000{1}")
                                            );
                                        }

                                        return;
                                    }
                                } else {
                                    if (!this.senderConnection.isConnected()) {
                                        return;
                                    }

                                    Session savedEntry = this.saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                                    this.claim.close();
                                    if (this.dialogMode) {
                                        Player targetPlayer = (Player)this.player;
                                        StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
                                        LookupResultUi.deliverToEntityThread(
                                            targetPlayer,
                                            this.requestSeq,
                                            this.uiFlag,
                                            () -> LookupResultUi.showNoResults(
                                                targetPlayer, this.commandLabel, sessionReq, savedEntry, this.sessionGeneration, false, this.sourceDraft
                                            ),
                                            null
                                        );
                                    } else {
                                        Chat.sendMessage(this.player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS));
                                    }

                                    return;
                                }
                            } else {
                                if (summaryRows == null) {
                                    summaryRows = rows > 0L
                                        ? Lookup.performSummaryLookup(
                                            statement,
                                            this.player,
                                            uuidList,
                                            userList,
                                            blockList,
                                            excludedBlocks,
                                            excludedUsers,
                                            actions,
                                            entityActionFilter,
                                            entityContext,
                                            finalLocation,
                                            radius,
                                            timeStart,
                                            timeEnd,
                                            (int)pageStart,
                                            displayResults,
                                            restrict_world,
                                            entityContainerId,
                                            rollbackState,
                                            scopedWorldId,
                                            true
                                        )
                                        : Collections.emptyList();
                                }

                                if (!this.senderConnection.isConnected()) {
                                    return;
                                }

                                Session savedEntry = this.saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                                SUMMARY_LOOKUP_ACTIVE.set(false);
                                this.claim.close();
                                this.outputSummary(connection, summaryRows, rows, recordRows, savedEntry);
                                return;
                            }
                        }
                    }
                } catch (QueryFailure failure) {
                    if (failure.getCause() != null) {
                        Database.reportDatabaseFailure(failure.getCause());
                    }

                    this.sendLookupBusy();
                    return;
                } catch (Exception failure) {
                    if (failure instanceof SQLException) {
                        Database.reportDatabaseFailure(failure);
                    } else {
                        ErrorReporter.report(failure);
                    }

                    this.sendLookupBusy();
                    return;
                } finally {
                    if (summaryLookup) {
                        SUMMARY_LOOKUP_ACTIVE.set(false);
                    }
                }
            }
        }
    }

    private void sendLookupBusy() {
        if (this.senderConnection.isConnected()) {
            this.deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        }
    }

    private void sendLookupThrottled() {
        if (this.senderConnection.isConnected()) {
            this.deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
        }
    }

    private void deliverError(String message) {
        if (this.dialogMode) {
            Player targetPlayer = (Player)this.player;
            UiFilterDraft fallbackDraft = this.sourceDraft != null ? this.sourceDraft : LookupBuilderUi.draftFromRequest(this.request);
            LookupResultUi.deliverToEntityThread(targetPlayer, this.requestSeq, this.uiFlag, () -> {
                if (this.sourceDraft != null) {
                    LookupBuilderUi.open(targetPlayer, this.commandLabel, this.sourceDraft, message);
                } else {
                    LookupResultUi.showErrorCard(targetPlayer, this.commandLabel, message, fallbackDraft);
                }
            }, null);
        } else {
            Chat.sendMessage(this.player, message);
        }
    }

    private UiBodyLine buildCoordinateSubline(
        String leftPadding, int wid, int dataX, int dataY, int dataZ, String actionSuffix, String coordinateInfo, boolean canTeleport
    ) {
        String safePad = leftPadding == null ? "  " : leftPadding;
        String worldName = WorldUtils.getWorldName(wid);
        String coordsDisplay = "(x" + dataX + "/y" + dataY + "/z" + dataZ + "/" + worldName + ")";
        String safeAction = actionSuffix == null ? "" : actionSuffix;
        String safeCoordInfo = coordinateInfo == null ? "" : coordinateInfo;
        String trailing = safeAction + safeCoordInfo;
        if (!canTeleport) {
            return UiBodyLine.of(Color.WHITE + safePad + Color.GREY + "^ §o" + coordsDisplay + trailing);
        }

        DecimalFormat decimalFormat = COORDINATE_DECIMAL_FORMAT.get();
        double tx = dataX + 0.5;
        double tz = dataZ + 0.5;
        String teleportCmd = "/" + this.commandLabel + " teleport wid:" + wid + " " + decimalFormat.format(tx) + " " + dataY + " " + decimalFormat.format(tz);
        UiInlineAction coordAction = UiInlineAction.of(
            Color.GREY + "§o" + coordsDisplay,
            Color.GREY + StringUtils.hoverCommandFilter(teleportCmd),
            UiAction.callback((clicker, ignored) -> TeleportCommand.teleportFromUi(clicker, this.commandLabel, wid, tx, dataY, tz))
        );
        String suffixMarkup = trailing.isEmpty() ? null : Color.GREY + "§o" + trailing;
        return UiBodyLine.of(Color.WHITE + safePad + Color.GREY + "^ ", null, Collections.singletonList(coordAction), suffixMarkup);
    }

    static Integer makeGivableLookupItem(byte[] metadata, int dtype, int amount, Material fallbackMaterial) {
        ItemStack item = ItemUtils.getItemStack(metadata, dtype, amount);
        if (item == null && fallbackMaterial != null && !BlockUtils.isAir(fallbackMaterial) && fallbackMaterial.isItem() && amount > 0) {
            item = new ItemStack(fallbackMaterial, amount);
        }

        return ItemUtils.makeGivableItem(item);
    }

    private Session saveSession(int scopedWorldId, Long[] rowData, LookupCursor cursor, Integer entityContainerId, long oldestResultTime) {
        if (!this.senderConnection.isConnected()) {
            return null;
        }

        String name = ConfigHandler.sessionIdentity(this.player);
        long updatedAt = ConfigHandler.nextSessionTimestamp();
        StandardLookupRequest sessionRequest = this.request.forSession(scopedWorldId);
        LookupCommand.rememberExplicitCoordinates(sessionRequest, this.request);
        LookupSession session = new LookupSession(sessionRequest, rowData, cursor, updatedAt, entityContainerId, oldestResultTime);
        LookupThrottle.publish(
            name,
            () -> {
                if (this.previousSession == null) {
                    if (!ConfigHandler.lookupSessionStore().putIfCurrent(this.sessionGeneration, name, session, entityContainerId, updatedAt)) {
                        return;
                    }
                } else if (this.expectedStoreEntry != null) {
                    if (!ConfigHandler.lookupSessionStore()
                        .replaceIfCurrent(this.sessionGeneration, name, this.expectedStoreEntry, session, entityContainerId, updatedAt)) {
                        return;
                    }
                } else if (ConfigHandler.lookupSessions.get(name) != this.previousSession
                    || !ConfigHandler.lookupSessionStore().putIfCurrent(this.sessionGeneration, name, session, entityContainerId, updatedAt)) {
                    return;
                }

                ConfigHandler.lookupSessions.put(name, session);
                ConfigHandler.lookupType.put(name, 5);
                if (this.request.filters.actions.contains(5)) {
                    if (entityContainerId != null) {
                        ConfigHandler.lookupEntityContainer.put(name, entityContainerId);
                    } else {
                        ConfigHandler.lookupEntityContainer.remove(name);
                    }
                }
            }
        );
        return ConfigHandler.lookupSessionStore().get(name);
    }

    private void outputRowCount(long rows, Session savedEntry) {
        if (this.dialogMode) {
            Player targetPlayer = (Player)this.player;
            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
            LookupResultUi.deliverToEntityThread(
                targetPlayer,
                this.requestSeq,
                this.uiFlag,
                () -> LookupResultUi.showCount(
                    targetPlayer, this.commandLabel, sessionReq, savedEntry, this.sessionGeneration, this.requestSeq, rows, this.sourceDraft
                ),
                null
            );
        } else {
            String formattedRows = NumberFormat.getInstance().format(rows);
            Chat.sendMessage(
                this.player,
                Color.DARK_AQUA
                    + "CoreProtect "
                    + Color.WHITE
                    + "- "
                    + Phrase.build(Phrase.LOOKUP_ROWS_FOUND, formattedRows, rows == 1L ? "\u0000{1}" : "\u0000{2}")
            );
        }
    }

    private void outputSummary(Connection connection, List<LookupSummaryRow> summaryRows, long totalRows, long recordRows, Session savedEntry) {
        if (summaryRows.isEmpty()) {
            if (this.request.page == 1 && recordRows > 0L) {
                this.outputRowCount(recordRows, savedEntry);
            } else if (this.dialogMode) {
                Player targetPlayer = (Player)this.player;
                StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
                LookupResultUi.deliverToEntityThread(
                    targetPlayer,
                    this.requestSeq,
                    this.uiFlag,
                    () -> LookupResultUi.showNoResults(targetPlayer, this.commandLabel, sessionReq, savedEntry, this.sessionGeneration, true, this.sourceDraft),
                    null
                );
            } else {
                Chat.sendMessage(this.player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, "\u0000{1}"));
            }
        } else {
            NumberFormat numberFormat = NumberFormat.getInstance();
            String rowsFound = Phrase.build(Phrase.LOOKUP_ROWS_FOUND, numberFormat.format(recordRows), recordRows == 1L ? "\u0000{1}" : "\u0000{2}");
            String headerChat = Color.WHITE
                + "----- "
                + Color.DARK_AQUA
                + "CoreProtect"
                + Color.WHITE
                + " | "
                + Color.DARK_AQUA
                + rowsFound
                + Color.WHITE
                + " -----";
            List<ChatLine> chatLines = this.dialogMode ? new ArrayList<>() : null;
            List<DetailRowSpec> rowSpecs = this.dialogMode ? new ArrayList<>() : null;
            if (this.dialogMode) {
                chatLines.add(ChatLine.plain(headerChat));
            } else {
                Chat.sendMessage(this.player, headerChat);
            }

            for (LookupSummaryRow row : summaryRows) {
                if (!this.senderConnection.isConnected()) {
                    return;
                }

                String userName = UserStatement.getName(connection, row.getUserId());
                if (userName == null || userName.isEmpty()) {
                    userName = "unknown";
                }

                String materialName = MaterialUtils.getBlockDisplayName(row.getMaterialId(), 0);
                if (materialName == null || materialName.isEmpty()) {
                    materialName = MaterialUtils.getBlockNameShort(row.getMaterialId());
                }

                if (materialName == null || materialName.isEmpty()) {
                    materialName = "#" + row.getMaterialId();
                }

                materialName = stripMinecraftNamespace(materialName);
                long removedAmount = row.getRemovedAmount();
                long placedAmount = row.getPlacedAmount();
                long netAmount = row.getAmount();
                String formattedNetAmount = (netAmount >= 0L ? "+" : "") + numberFormat.format(netAmount);
                String chatRow = Color.DARK_AQUA
                    + userName
                    + Color.WHITE
                    + ": "
                    + Color.RED
                    + "-"
                    + numberFormat.format(removedAmount)
                    + Color.GREY
                    + " / "
                    + Color.GREEN
                    + "+"
                    + numberFormat.format(placedAmount)
                    + Color.WHITE
                    + " = "
                    + formattedNetAmount
                    + Color.WHITE
                    + " "
                    + Color.DARK_AQUA
                    + materialName
                    + Color.WHITE;
                if (this.dialogMode) {
                    chatLines.add(ChatLine.component(chatRow));
                    String uiRow = Color.DARK_AQUA
                        + Chat.escapeComponentTags(userName)
                        + Color.WHITE
                        + ": "
                        + Color.RED
                        + "-"
                        + numberFormat.format(removedAmount)
                        + Color.GREY
                        + " / "
                        + Color.GREEN
                        + "+"
                        + numberFormat.format(placedAmount)
                        + Color.WHITE
                        + " = "
                        + formattedNetAmount
                        + Color.WHITE
                        + " "
                        + Color.DARK_AQUA
                        + Chat.escapeComponentTags(materialName)
                        + Color.WHITE;
                    rowSpecs.add(new DetailRowSpec(uiRow, null, Collections.emptyList(), null));
                } else {
                    Chat.sendComponent(this.player, chatRow);
                }
            }

            int totalPages = totalRows > this.request.pageSize ? (int)Math.ceil(totalRows / (this.request.pageSize + 0.0)) : 1;
            if (totalRows > this.request.pageSize && this.senderConnection.isConnected()) {
                String pageNav = ChatUtils.getPageNavigation(this.command.getName(), this.request.page, totalPages);
                if (this.dialogMode) {
                    chatLines.add(ChatLine.component(pageNav));
                } else {
                    Chat.sendComponent(this.player, pageNav);
                }
            }

            if (this.dialogMode && this.senderConnection.isConnected()) {
                Player targetPlayer = (Player)this.player;
                StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : this.request;
                LookupResultUi.deliverToEntityThread(
                    targetPlayer,
                    this.requestSeq,
                    this.uiFlag,
                    () -> LookupResultUi.showStandardResults(
                        targetPlayer,
                        this.commandLabel,
                        sessionReq,
                        savedEntry,
                        this.sessionGeneration,
                        this.requestSeq,
                        null,
                        this.request.page,
                        this.request.pageSize,
                        Math.max(1, totalPages),
                        rowSpecs,
                        chatLines,
                        this.sourceDraft
                    ),
                    null
                );
            }
        }
    }

    static String stripMinecraftNamespace(String name) {
        return name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
    }

    private static String computeLeftPadding(int time, int now) {
        String formatted = ChatUtils.getTimeSince(time, now, false);
        int digits = 0;

        for (int i = 0; i < formatted.length(); i++) {
            char character = formatted.charAt(i);
            if (character >= '0' && character <= '9') {
                digits++;
            }
        }

        int width = 50 + digits * 6;
        return width % 4 == 0 ? " ".repeat(width / 4) : "§l" + " ".repeat(10) + Color.WHITE + " ".repeat((width - 50) / 4);
    }

    private static int trackingRowId(String[] data) {
        if (data.length > 14 && data[13] != null && data[14] != null) {
            int source = Integer.parseInt(data[13]);
            if (source == 3 || source == 4) {
                return Integer.parseInt(data[14]);
            }
        }

        return data.length > 7 && data[6] != null && data[7] != null && Integer.parseInt(data[7]) == 13 ? Integer.parseInt(data[6]) : 0;
    }

    private static StandardLookupThread.EntityDisplayLocation resolveEntityDisplayLocation(
        String[] data, Map<Integer, EntitySpawnRecord> records, Map<UUID, Location> loadedLocations
    ) {
        int trackingRowId = trackingRowId(data);
        if (trackingRowId != 0 && data.length > 14) {
            EntitySpawnRecord record = records.get(trackingRowId);
            if (record == null) {
                return null;
            }

            int currentWorldId = record.getWorldId();
            int currentX = (int)Math.floor(record.getX());
            int currentY = (int)Math.floor(record.getY());
            int currentZ = (int)Math.floor(record.getZ());
            Location loadedLocation = loadedLocations.get(record.getUuid());
            if (loadedLocation != null && loadedLocation.getWorld() != null) {
                currentWorldId = WorldUtils.getWorldId(loadedLocation.getWorld().getName());
                currentX = loadedLocation.getBlockX();
                currentY = loadedLocation.getBlockY();
                currentZ = loadedLocation.getBlockZ();
            }

            boolean interactionOrigin = data[13] != null && Integer.parseInt(data[13]) == 4;
            return new StandardLookupThread.EntityDisplayLocation(
                currentWorldId,
                currentX,
                currentY,
                currentZ,
                Integer.parseInt(data[9]),
                Integer.parseInt(data[2]),
                Integer.parseInt(data[3]),
                Integer.parseInt(data[4]),
                interactionOrigin
            );
        } else {
            return null;
        }
    }

    private static final class EntityDisplayLocation {
        private final int worldId;
        private final int x;
        private final int y;
        private final int z;
        private final int originWorldId;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean interactionOrigin;

        private EntityDisplayLocation(int worldId, int x, int y, int z, int originWorldId, int originX, int originY, int originZ, boolean interactionOrigin) {
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.originWorldId = originWorldId;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.interactionOrigin = interactionOrigin;
        }

        private String getOriginTooltip() {
            if (this.worldId == this.originWorldId && this.x == this.originX && this.y == this.originY && this.z == this.originZ) {
                return "";
            }

            Phrase originPhrase = this.interactionOrigin ? Phrase.LOOKUP_ENTITY_INTERACTION_ORIGIN : Phrase.LOOKUP_ENTITY_ORIGIN;
            return ChatUtils.getCoordinateTooltip(this.originWorldId, this.originX, this.originY, this.originZ, Phrase.build(originPhrase), true);
        }
    }
}
