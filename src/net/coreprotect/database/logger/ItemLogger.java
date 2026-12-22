package net.coreprotect.database.logger;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.statement.ItemStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.event.CoreProtectPreLogEvent;
import net.coreprotect.event.CoreProtectPreLogEvent.Action;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.serialize.ItemMetaHandler;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

public class ItemLogger {
    public static final int ITEM_REMOVE = 0;
    public static final int ITEM_ADD = 1;
    public static final int ITEM_DROP = 2;
    public static final int ITEM_PICKUP = 3;
    public static final int ITEM_REMOVE_ENDER = 4;
    public static final int ITEM_ADD_ENDER = 5;
    public static final int ITEM_THROW = 6;
    public static final int ITEM_SHOOT = 7;
    public static final int ITEM_BREAK = 8;
    public static final int ITEM_DESTROY = 9;
    public static final int ITEM_CREATE = 10;
    public static final int ITEM_SELL = 11;
    public static final int ITEM_BUY = 12;

    private ItemLogger() {
        throw new IllegalStateException("Database class");
    }

    public static void log(ConsumerWriteBatch preparedStmt, int batchCount, Location location, int offset, String user) {
        try {
            if (ConfigHandler.isBlacklisted(user)) {
                return;
            }

            prepare(location, offset, user).log(preparedStmt, batchCount, user);
        } catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }

    public static ItemLogger.PreparedTransaction prepare(Location location, int offset, String user) {
        String key = getLoggingId(user, location);
        ItemStack[][] items = new ItemStack[][]{
            take(ConfigHandler.itemsPickup, key),
            take(ConfigHandler.itemsDrop, key),
            take(ConfigHandler.itemsThrown, key),
            take(ConfigHandler.itemsShot, key),
            take(ConfigHandler.itemsBreak, key),
            take(ConfigHandler.itemsDestroy, key),
            take(ConfigHandler.itemsCreate, key),
            take(ConfigHandler.itemsSell, key),
            take(ConfigHandler.itemsBuy, key)
        };
        return new ItemLogger.PreparedTransaction(location, (int)(System.currentTimeMillis() / 1000L) - offset, items);
    }

    public static String getLoggingId(String user, Location location) {
        World world = location.getWorld();
        UUID worldId = world == null ? null : world.getUID();
        String worldKey = worldId == null ? (world == null ? "" : world.getName()) : worldId.toString();
        return StringUtils.normalizeUsername(user).toLowerCase(Locale.ROOT)
            + "."
            + location.getBlockX()
            + "."
            + location.getBlockY()
            + "."
            + location.getBlockZ()
            + "."
            + worldKey;
    }

    public static Map<String, List<ItemStack>> pendingItems(int action) {
        switch (action) {
            case 2:
                return ConfigHandler.itemsDrop;
            case 3:
                return ConfigHandler.itemsPickup;
            case 4:
            case 5:
            default:
                throw new IllegalArgumentException("Unsupported pending item action " + action);
            case 6:
                return ConfigHandler.itemsThrown;
            case 7:
                return ConfigHandler.itemsShot;
            case 8:
                return ConfigHandler.itemsBreak;
            case 9:
                return ConfigHandler.itemsDestroy;
            case 10:
                return ConfigHandler.itemsCreate;
            case 11:
                return ConfigHandler.itemsSell;
            case 12:
                return ConfigHandler.itemsBuy;
        }
    }

    private static ItemStack[] take(Map<String, List<ItemStack>> source, String key) {
        List<ItemStack> values = source.remove(key);
        return values == null ? new ItemStack[0] : values.toArray(new ItemStack[0]);
    }

    public static ItemLogger.PreparedTransaction prepareSpecifiedTransaction(Location location, ItemStack item, int action) {
        ItemStack clonedItem = item == null ? null : item.clone();
        ItemStack capturedItem = clonedItem != null ? clonedItem : item;
        return new ItemLogger.PreparedTransaction(location, (int)(System.currentTimeMillis() / 1000L), new int[]{action}, new ItemStack[][]{{capturedItem}});
    }

    protected static void logTransaction(
        ConsumerWriteBatch preparedStmt, int batchCount, int offset, String user, Location location, ItemStack[] items, int action
    ) {
        logTransaction(preparedStmt, batchCount, offset, user, location, items, action, null, null);
    }

    protected static void logTransaction(
        ConsumerWriteBatch preparedStmt, int batchCount, int offset, String user, Location location, ItemStack[] items, int action, Integer preparedTime
    ) {
        logTransaction(preparedStmt, batchCount, offset, user, location, items, action, preparedTime, null);
    }

    protected static void logTransaction(
        ConsumerWriteBatch preparedStmt,
        int batchCount,
        int offset,
        String user,
        Location location,
        ItemStack[] items,
        int action,
        Integer preparedTime,
        String containerKey
    ) {
        try {
            if (items != null && !ConfigHandler.isBlacklisted(user) && (containerKey == null || !ConfigHandler.isFilterBlacklisted(user, containerKey))) {
                for (ItemStack item : items) {
                    Material itemType = item == null ? null : item.getType();
                    if (item != null && item.getAmount() > 0 && itemType != null && !BlockUtils.isAir(itemType)) {
                        String itemKey = itemType.getKey().toString();
                        if (!ConfigHandler.isFilterBlacklisted(user, itemKey)) {
                            CoreProtectPreLogEvent event = LoggerPreLog.fire(user, location, Action.ITEM_TRANSACTION, action, itemType, null, null);
                            if (event != null
                                && (containerKey == null || !ConfigHandler.isFilterBlacklisted(event.getUser(), containerKey))
                                && !ConfigHandler.isFilterBlacklisted(event.getUser(), itemKey)) {
                                List<List<Map<String, Object>>> data = ItemMetaHandler.serialize(item, null, null, 0);
                                if (data.isEmpty()) {
                                    data = null;
                                }

                                int userId = UserStatement.getId(preparedStmt, event.getUser(), true);
                                Location eventLocation = event.getLocation();
                                int wid = WorldUtils.getWorldId(eventLocation.getWorld().getName());
                                int time = preparedTime == null ? (int)(System.currentTimeMillis() / 1000L) - offset : preparedTime;
                                int x = eventLocation.getBlockX();
                                int y = eventLocation.getBlockY();
                                int z = eventLocation.getBlockZ();
                                int typeId = MaterialUtils.getBlockId(itemType.name(), true);
                                int amount = item.getAmount();
                                ItemStatement.insert(preparedStmt, batchCount, time, userId, wid, x, y, z, typeId, data, amount, action);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }

    public static final class PreparedTransaction {
        private static final int[] ACTIONS = new int[]{3, 2, 6, 7, 8, 9, 10, 11, 12};
        private final Location location;
        private final int time;
        private final int[] actions;
        private final ItemStack[][] items;

        private PreparedTransaction(Location location, int time, ItemStack[][] items) {
            this(location, time, ACTIONS, items);
        }

        private PreparedTransaction(Location location, int time, int[] actions, ItemStack[][] items) {
            this.location = cloneLocation(location);
            this.time = time;
            this.actions = actions;
            this.items = items;
        }

        public void log(ConsumerWriteBatch batch, int batchCount, String user) {
            if (!ConfigHandler.isBlacklisted(user)) {
                for (int index = 0; index < this.items.length; index++) {
                    ItemStack[] group = ItemUtils.getContainerState(this.items[index]);
                    ItemUtils.mergeItems(null, group);
                    ItemLogger.logTransaction(batch, batchCount, 0, user, cloneLocation(this.location), group, this.actions[index], this.time);
                }
            }
        }

        private static Location cloneLocation(Location location) {
            if (location == null) {
                return null;
            }

            Location cloned = location.clone();
            return cloned != null ? cloned : location;
        }
    }
}
