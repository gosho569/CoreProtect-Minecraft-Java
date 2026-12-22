package net.coreprotect;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import net.coreprotect.api.BlockAPI;
import net.coreprotect.api.EntityAPI;
import net.coreprotect.api.InventoryAPI;
import net.coreprotect.api.ItemAPI;
import net.coreprotect.api.LookupOptions;
import net.coreprotect.api.MessageAPI;
import net.coreprotect.api.QueueLookup;
import net.coreprotect.api.SessionLookup;
import net.coreprotect.api.SignAPI;
import net.coreprotect.api.UsernameAPI;
import net.coreprotect.api.result.BlockResult;
import net.coreprotect.api.result.ContainerResult;
import net.coreprotect.api.result.EntityResult;
import net.coreprotect.api.result.InventoryResult;
import net.coreprotect.api.result.ItemResult;
import net.coreprotect.api.result.MessageResult;
import net.coreprotect.api.result.SessionResult;
import net.coreprotect.api.result.SignResult;
import net.coreprotect.api.result.UsernameResult;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.database.Database;
import net.coreprotect.database.Lookup;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.Util;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public class CoreProtectAPI extends Queue {
    private static final int API_VERSION = 13;
    private static final AtomicLong API_ROLLBACK_SEQUENCE = new AtomicLong();
    private final CoreProtect plugin;

    public CoreProtectAPI() {
        this(null);
    }

    public CoreProtectAPI(CoreProtect plugin) {
        this.plugin = plugin;
    }

    private static Map<Object, Boolean> parseList(List<Object> list) {
        Map<Object, Boolean> result = new HashMap<>();
        if (list != null) {
            for (Object value : list) {
                if (value instanceof Integer) {
                    value = MaterialUtils.getType((Integer)value);
                }

                if (value instanceof Material || value instanceof EntityType || value instanceof String) {
                    result.put(value, false);
                }
            }
        }

        return result;
    }

    private static boolean isSupportedLegacyAction(Integer action, int lookup) {
        return action != null && (action == 0 || action == 1 || action == 2 || lookup == 1 && action == 4 || action == 3 || action == 13);
    }

    public int APIVersion() {
        return 13;
    }

    public List<String[]> blockLookup(Block block, int time) {
        return this.isEnabled() ? BlockAPI.performLookup(block, time) : null;
    }

    public List<BlockResult> blockLookup(Block block, LookupOptions options) {
        return this.isEnabled() ? BlockAPI.performLookup(block, options) : null;
    }

    public List<BlockResult> blockLookup(LookupOptions options) {
        return this.isEnabled() ? BlockAPI.performLookup(options) : null;
    }

    public List<EntityResult> entityLookup(LookupOptions options) {
        return this.isEnabled() ? EntityAPI.performLookup(options) : null;
    }

    public List<String[]> queueLookup(Block block) {
        return QueueLookup.performLookup(block);
    }

    public List<ContainerResult> containerLookup(Location location, int time) {
        return this.isEnabled() ? BlockAPI.performContainerLookup(location, time) : null;
    }

    public List<ContainerResult> containerLookup(LookupOptions options) {
        return this.isEnabled() ? BlockAPI.performContainerLookup(options) : null;
    }

    public List<ItemResult> itemLookup(LookupOptions options) {
        return this.isEnabled() ? ItemAPI.performLookup(options) : null;
    }

    public List<InventoryResult> inventoryLookup(LookupOptions options) {
        return this.isEnabled() ? InventoryAPI.performLookup(options) : null;
    }

    public List<String[]> sessionLookup(String user, int time) {
        return SessionLookup.performLookup(user, time);
    }

    public List<SessionResult> sessionLookup(LookupOptions options) {
        return this.isEnabled() ? SessionLookup.performLookup(options) : null;
    }

    public List<UsernameResult> usernameLookup(String user, int time) {
        return this.isEnabled() ? UsernameAPI.performLookup(user, time) : null;
    }

    public List<UsernameResult> usernameLookup(LookupOptions options) {
        return this.isEnabled() ? UsernameAPI.performLookup(options) : null;
    }

    public List<MessageResult> chatLookup(String user, int time) {
        return this.isEnabled() ? MessageAPI.performChatLookup(user, time) : null;
    }

    public List<MessageResult> chatLookup(LookupOptions options) {
        return this.isEnabled() ? MessageAPI.performChatLookup(options) : null;
    }

    public List<MessageResult> commandLookup(String user, int time) {
        return this.isEnabled() ? MessageAPI.performCommandLookup(user, time) : null;
    }

    public List<MessageResult> commandLookup(LookupOptions options) {
        return this.isEnabled() ? MessageAPI.performCommandLookup(options) : null;
    }

    public List<SignResult> signLookup(Location location, int time) {
        return this.isEnabled() ? SignAPI.performLookup(location, time) : null;
    }

    public List<SignResult> signLookup(LookupOptions options) {
        return this.isEnabled() ? SignAPI.performLookup(options) : null;
    }

    public boolean hasPlaced(String user, Block block, int time, int offset) {
        return this.hasBlockAction(user, block, time, offset, 1);
    }

    public boolean hasRemoved(String user, Block block, int time, int offset) {
        return this.hasBlockAction(user, block, time, offset, 0);
    }

    private boolean hasBlockAction(String user, Block block, int time, int offset, int action) {
        if (this.isEnabled() && user != null && !user.isBlank() && block != null) {
            long timestamp = this.getCurrentTimeMillis();
            long offsetTime = timestamp - offset * 1000L;
            List<String[]> check = this.blockLookup(block, time);
            if (check == null) {
                return false;
            }

            for (String[] value : check) {
                CoreProtectAPI.ParseResult result = this.parseResult(value);
                if (user.equalsIgnoreCase(result.getPlayer()) && result.getActionId() == action && result.getTimestamp() <= offsetTime) {
                    return true;
                }
            }

            return false;
        } else {
            return false;
        }
    }

    protected long getCurrentTimeMillis() {
        return System.currentTimeMillis();
    }

    public boolean isEnabled() {
        return Config.getGlobal().API_ENABLED && (this.plugin == null || this.plugin.isEnabled());
    }

    public boolean logChat(Player player, String message) {
        if (this.isEnabledForPlayer(player) && message != null && !message.isBlank() && !message.startsWith("/")) {
            String actor = player.getName();
            return actor != null && !actor.isBlank() && !ConfigHandler.isBlacklisted(actor) && !Consumer.isPersistenceHalted()
                ? Queue.queuePlayerChat(player, message, System.currentTimeMillis() / 1000L, false)
                : false;
        } else {
            return false;
        }
    }

    public boolean logCommand(Player player, String command) {
        if (this.isEnabledForPlayer(player) && command != null) {
            String content = command.trim();
            if (!content.startsWith("/")) {
                return false;
            }

            String actor = player.getName();
            if (actor != null && !actor.isBlank() && !ConfigHandler.isCommandBlacklisted(actor, content) && !Consumer.isPersistenceHalted()) {
                Location location = player.getLocation();
                World world = location == null ? null : location.getWorld();
                if (world == null) {
                    return false;
                }

                Config config = Config.getConfig(world);
                return config != null && config.PLAYER_COMMANDS && queuePlayerCommand(player, content, System.currentTimeMillis() / 1000L, location);
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    public boolean logInteraction(String user, Location location) {
        if (this.isEnabled() && isValidUserAndLocation(user, location)) {
            Block block = location.getBlock();
            Queue.queuePlayerInteraction(user, block.getLocation(), block.getType(), block.getBlockData().getAsString());
            return true;
        } else {
            return false;
        }
    }

    public boolean logContainerTransaction(String user, Location location) {
        return this.isEnabled() && isValidUserAndLocation(user, location) ? InventoryChangeListener.inventoryTransaction(user, location, null) : false;
    }

    public boolean logContainerTransaction(String user, Location location, ItemStack item, String action) {
        if (this.isEnabled() && isValidUserAndLocation(user, location) && isValidTransactionItem(item) && !Consumer.isPersistenceHalted()) {
            Material itemType = item.getType();
            if (!ConfigHandler.isBlacklisted(user) && !ConfigHandler.isFilterBlacklisted(user, getMaterialKey(itemType))) {
                Location clonedLocation = location.clone();
                Location capturedLocation = clonedLocation != null ? clonedLocation : location;
                ItemStack clonedItem = item.clone();
                ItemStack capturedItem = clonedItem != null ? clonedItem : item;
                int parsedAction = parseContainerAction(action);
                World world = capturedLocation.getWorld();
                if (ConfigHandler.isFolia
                    && PaperAdapter.ADAPTER != null
                    && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, capturedLocation.getBlockX() >> 4, capturedLocation.getBlockZ() >> 4)) {
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin != null && plugin.isEnabled()) {
                        Scheduler.runTask(plugin, () -> {
                            if (this.isEnabled() && !Consumer.isPersistenceHalted()) {
                                queueContainerItemTransaction(user, capturedLocation, capturedItem, parsedAction);
                            }
                        }, capturedLocation);
                        return true;
                    } else {
                        return false;
                    }
                } else {
                    return queueContainerItemTransaction(user, capturedLocation, capturedItem, parsedAction);
                }
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    public boolean logItemTransaction(String user, Location location, ItemStack item, String action) {
        if (this.isEnabled() && isValidUserAndLocation(user, location) && isValidTransactionItem(item) && !Consumer.isPersistenceHalted()) {
            Material itemType = item.getType();
            if (!ConfigHandler.isBlacklisted(user) && !ConfigHandler.isFilterBlacklisted(user, getMaterialKey(itemType))) {
                int parsedAction = ItemTransactionActions.parseAction(action);
                return Queue.queueSpecifiedItemTransaction(user, location, item, parsedAction);
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    public boolean logPlacement(String user, BlockState blockState) {
        if (this.isEnabled() && isValidUserAndBlockState(user, blockState)) {
            Queue.queueBlockPlace(user, blockState, blockState.getType(), null, blockState.getType(), -1, 0, blockState.getBlockData().getAsString());
            return true;
        } else {
            return false;
        }
    }

    public boolean logPlacement(String user, Location location, Material type, BlockData blockData) {
        if (type != null && this.isEnabled() && isValidUserAndLocation(user, location)) {
            BlockState blockState = location.getBlock().getState();
            String blockDataString = blockData == null ? null : blockData.getAsString();
            Queue.queueBlockPlace(user, blockState, type, null, type, -1, 0, blockDataString);
            return true;
        } else {
            return false;
        }
    }

    public boolean logPlacement(String user, Location location, BlockData blockData) {
        return blockData != null && this.logPlacement(user, location, blockData.getMaterial(), blockData);
    }

    @Deprecated
    public boolean logPlacement(String user, Location location, Material type, byte data) {
        if (type != null && this.isEnabled() && isValidUserAndLocation(user, location)) {
            Queue.queueBlockPlace(user, location.getBlock().getState(), type, null, type, data, 1, null);
            return true;
        } else {
            return false;
        }
    }

    public boolean logRemoval(String user, BlockState blockState) {
        if (this.isEnabled() && isValidUserAndBlockState(user, blockState)) {
            Queue.queueBlockBreak(user, blockState, blockState.getType(), blockState.getBlockData().getAsString(), 0);
            return true;
        } else {
            return false;
        }
    }

    public boolean logRemoval(String user, Location location, Material type, BlockData blockData) {
        if (type != null && this.isEnabled() && isValidUserAndLocation(user, location)) {
            String blockDataString = blockData == null ? null : blockData.getAsString();
            Block block = location.getBlock();
            if (block.getType() == type) {
                Database.containerBreakCheck(user, type, block, null, location);
            }

            Queue.queueBlockBreak(user, block.getState(), type, blockDataString, 0);
            return true;
        } else {
            return false;
        }
    }

    public boolean logRemoval(String user, Location location, BlockData blockData) {
        return blockData != null && this.logRemoval(user, location, blockData.getMaterial(), blockData);
    }

    @Deprecated
    public boolean logRemoval(String user, Location location, Material type, byte data) {
        if (type != null && type.isBlock() && this.isEnabled() && isValidUserAndLocation(user, location)) {
            Queue.queueBlockBreak(user, location.getBlock().getState(), type, type.createBlockData().getAsString(), data);
            return true;
        } else {
            return false;
        }
    }

    public CoreProtectAPI.ParseResult parseResult(String[] results) {
        return new CoreProtectAPI.ParseResult(results);
    }

    public List<String[]> performLookup(
        int time,
        List<String> restrictUsers,
        List<String> excludeUsers,
        List<Object> restrictBlocks,
        List<Object> excludeBlocks,
        List<Integer> actionList,
        int radius,
        Location radiusLocation
    ) {
        return !this.isEnabled()
            ? null
            : this.processData(
                time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 0, 1, -1, -1, false
            );
    }

    @Deprecated
    public List<String[]> performLookup(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        return !this.isEnabled() ? null : this.processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 1, -1, -1, false);
    }

    public List<String[]> performPartialLookup(
        int time,
        List<String> restrictUsers,
        List<String> excludeUsers,
        List<Object> restrictBlocks,
        List<Object> excludeBlocks,
        List<Integer> actionList,
        int radius,
        Location radiusLocation,
        int limitOffset,
        int limitCount
    ) {
        return !this.isEnabled()
            ? null
            : this.processData(
                time,
                radius,
                radiusLocation,
                parseList(restrictBlocks),
                parseList(excludeBlocks),
                restrictUsers,
                excludeUsers,
                actionList,
                0,
                1,
                limitOffset,
                limitCount,
                true
            );
    }

    @Deprecated
    public List<String[]> performPartialLookup(
        String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude, int limitOffset, int limitCount
    ) {
        return !this.isEnabled()
            ? null
            : this.processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 1, limitOffset, limitCount, true);
    }

    public void performPurge(int time) {
        if (time > 0 && this.isEnabled()) {
            Server server = Bukkit.getServer();
            if (server != null) {
                Runnable purge = () -> {
                    if (this.isEnabled()) {
                        server.dispatchCommand(server.getConsoleSender(), "co purge t:" + time + "s");
                    }
                };
                if (!ConfigHandler.isFolia && server.isPrimaryThread()) {
                    purge.run();
                } else {
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin != null) {
                        Scheduler.runTask(plugin, purge);
                    }
                }
            }
        }
    }

    public List<String[]> performRestore(
        int time,
        List<String> restrictUsers,
        List<String> excludeUsers,
        List<Object> restrictBlocks,
        List<Object> excludeBlocks,
        List<Integer> actionList,
        int radius,
        Location radiusLocation
    ) {
        return !this.isEnabled()
            ? null
            : this.processData(
                time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 1, 2, -1, -1, false
            );
    }

    @Deprecated
    public List<String[]> performRestore(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        return !this.isEnabled() ? null : this.processData(user, time, radius, location, parseList(restrict), parseList(exclude), 1, 2, -1, -1, false);
    }

    public List<String[]> performRollback(
        int time,
        List<String> restrictUsers,
        List<String> excludeUsers,
        List<Object> restrictBlocks,
        List<Object> excludeBlocks,
        List<Integer> actionList,
        int radius,
        Location radiusLocation
    ) {
        return !this.isEnabled()
            ? null
            : this.processData(
                time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 0, 2, -1, -1, false
            );
    }

    @Deprecated
    public List<String[]> performRollback(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        return !this.isEnabled() ? null : this.processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 2, -1, -1, false);
    }

    private List<String[]> processData(
        int time,
        int radius,
        Location location,
        Map<Object, Boolean> restrictBlocksMap,
        Map<Object, Boolean> excludeBlocks,
        List<String> restrictUsers,
        List<String> excludeUsers,
        List<Integer> actionList,
        int action,
        int lookup,
        int offset,
        int rowCount,
        boolean useLimit
    ) {
        boolean restrictWorld = location != null;
        if ((!restrictWorld || location.isWorldLoaded()) && (restrictWorld || radius <= 0)) {
            List<String[]> result = new ArrayList<>();
            List<String> uuids = new ArrayList<>();
            restrictUsers = restrictUsers == null ? new ArrayList<>() : new ArrayList<>(restrictUsers);
            restrictUsers.removeIf(Objects::isNull);
            restrictUsers.replaceAll(user -> "#global".equalsIgnoreCase(user) ? "#global" : user);
            excludeUsers = excludeUsers == null ? new ArrayList<>() : new ArrayList<>(excludeUsers);
            excludeUsers.removeIf(Objects::isNull);
            boolean explicitActions = actionList != null && !actionList.isEmpty();
            actionList = actionList == null ? new ArrayList<>() : new ArrayList<>(actionList);
            if (explicitActions) {
                actionList.removeIf(actionListItem -> !isSupportedLegacyAction(actionListItem, lookup));
                if (actionList.isEmpty()) {
                    return result;
                }
            }

            List<Object> restrictBlocks = new ArrayList<>(restrictBlocksMap.keySet());
            if (actionList.isEmpty() && !restrictBlocks.isEmpty()) {
                boolean addedMaterial = false;
                boolean addedEntity = false;

                for (Object argBlock : restrictBlocks) {
                    if (argBlock instanceof Material && !addedMaterial) {
                        actionList.add(0);
                        actionList.add(1);
                        addedMaterial = true;
                    } else if (argBlock instanceof EntityType && !addedEntity) {
                        actionList.add(3);
                        addedEntity = true;
                    }
                }
            }

            if (actionList.isEmpty()) {
                actionList.add(0);
                actionList.add(1);
            }

            if (restrictUsers.isEmpty()) {
                restrictUsers.add("#global");
            }

            long timestamp = System.currentTimeMillis() / 1000L;
            long startTime = timestamp - time;
            long endTime = 0L;
            if (radius < 1 && restrictUsers.contains("#global")) {
                return null;
            }

            if (lookup != 1 && Bukkit.isPrimaryThread()) {
                Chat.console(Phrase.build(Phrase.PRIMARY_THREAD_ERROR));
                return result;
            }

            Integer[] argRadius = null;
            if (radius > 0) {
                int x = location.getBlockX();
                int z = location.getBlockZ();
                int xMin = Util.clampCoordinate((long)x - radius);
                int xMax = Util.clampCoordinate((long)x + radius);
                int zMin = Util.clampCoordinate((long)z - radius);
                int zMax = Util.clampCoordinate((long)z + radius);
                argRadius = new Integer[]{radius, xMin, xMax, null, null, zMin, zMax, 0};
            }

            if (lookup == 1 && CoreProtectRuntime.isReadGated() && !CoreProtectRuntime.active().canAcquireUnscopedRead()) {
                return result;
            }

            try (Connection connection = lookup == 1
                    ? CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(false, 1000))
                    : Database.getConnection(false, 1000)) {
                if (connection == null) {
                    return result;
                }

                try (Statement statement = connection.createStatement()) {
                    if (lookup == 1) {
                        if (useLimit) {
                            result = Lookup.performPartialLookup(
                                statement,
                                null,
                                uuids,
                                restrictUsers,
                                restrictBlocks,
                                excludeBlocks,
                                excludeUsers,
                                actionList,
                                location,
                                argRadius,
                                null,
                                startTime,
                                endTime,
                                offset,
                                rowCount,
                                restrictWorld,
                                true
                            );
                        } else {
                            result = Lookup.performLookup(
                                statement,
                                null,
                                uuids,
                                restrictUsers,
                                restrictBlocks,
                                excludeBlocks,
                                excludeUsers,
                                actionList,
                                location,
                                argRadius,
                                startTime,
                                endTime,
                                restrictWorld,
                                true
                            );
                        }
                    } else {
                        String rollbackKey = "#api-" + API_ROLLBACK_SEQUENCE.incrementAndGet();
                        if (Consumer.claimRollback(rollbackKey) == OperationStartResult.STARTED) {
                            try {
                                boolean verbose = false;
                                result = Rollback.performRollbackRestore(
                                    statement,
                                    null,
                                    uuids,
                                    restrictUsers,
                                    null,
                                    restrictBlocks,
                                    excludeBlocks,
                                    excludeUsers,
                                    actionList,
                                    location,
                                    argRadius,
                                    startTime,
                                    endTime,
                                    restrictWorld,
                                    false,
                                    verbose,
                                    action,
                                    0
                                );
                            } finally {
                                Consumer.releaseRollback(rollbackKey);
                            }
                        } else {
                            ErrorReporter.report(
                                new IllegalStateException("API rollback skipped: another database operation is active or persistence is halted"),
                                ConfigHandler.EDITION_BRANCH.contains("-dev")
                            );
                        }
                    }
                }
            } catch (Exception e) {
                ErrorReporter.report(e);
            }

            return result;
        } else {
            return null;
        }
    }

    @Deprecated
    private List<String[]> processData(
        String user,
        int time,
        int radius,
        Location location,
        Map<Object, Boolean> restrictBlocks,
        Map<Object, Boolean> excludeBlocks,
        int action,
        int lookup,
        int offset,
        int rowCount,
        boolean useLimit
    ) {
        ArrayList<String> restrictUsers = new ArrayList<>();
        if (user != null) {
            restrictUsers.add(user);
        }

        return this.processData(time, radius, location, restrictBlocks, excludeBlocks, restrictUsers, null, null, action, lookup, offset, rowCount, useLimit);
    }

    public void testAPI() {
        Chat.console(Phrase.build(Phrase.API_TEST));
    }

    private boolean isEnabledForPlayer(Player player) {
        return this.isEnabled() && player != null;
    }

    private static boolean isValidUserAndLocation(String user, Location location) {
        if (user != null && !user.isBlank() && location != null) {
            try {
                return location.getWorld() != null;
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    private static boolean isValidTransactionItem(ItemStack item) {
        if (item != null && item.getAmount() > 0) {
            Material itemType = item.getType();
            return itemType != null && !BlockUtils.isAir(itemType);
        } else {
            return false;
        }
    }

    private static String getMaterialKey(Material material) {
        return material.getKey() == null ? material.name() : material.getKey().toString();
    }

    private static int parseContainerAction(String action) {
        if (action == null) {
            return 0;
        }

        String normalized = action.trim().toLowerCase(Locale.ROOT);
        return !"add".equals(normalized) && !"container_add".equals(normalized) ? 0 : 1;
    }

    private static boolean queueContainerItemTransaction(String user, Location location, ItemStack item, int action) {
        Block block = location.getBlock();
        Material containerType = block != null && block.getType() != null ? block.getType() : Material.CHEST;
        if (!ConfigHandler.isBlacklisted(user) && !ConfigHandler.isFilterBlacklisted(user, getMaterialKey(containerType))) {
            ItemStack[] empty = new ItemStack[0];
            ItemStack[] items = new ItemStack[]{item};
            InventoryChangeListener.flushCapturedContainerTransactions(location);
            return action == 1
                ? tryQueueSpecifiedContainerTransaction(user, location, containerType, null, empty, items)
                : tryQueueSpecifiedContainerTransaction(user, location, containerType, null, items, empty);
        } else {
            return false;
        }
    }

    private static boolean isValidUserAndBlockState(String user, BlockState blockState) {
        if (user != null && !user.isBlank() && blockState != null) {
            try {
                return blockState.getWorld() != null;
            } catch (IllegalArgumentException | IllegalStateException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    public static class ParseResult extends net.coreprotect.api.result.ParseResult {
        public ParseResult(String[] data) {
            super(data);
        }
    }
}
