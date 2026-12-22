package net.coreprotect.database.logger;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.statement.BlockStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.event.CoreProtectPreLogEvent;
import net.coreprotect.event.CoreProtectPreLogEvent.Action;
import net.coreprotect.utility.BlockTypeUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Location;
import org.bukkit.Material;

public class PlayerInteractLogger {
    private PlayerInteractLogger() {
        throw new IllegalStateException("Database class");
    }

    public static void log(ConsumerWriteBatch preparedStmt, int batchCount, String user, Location location, Material blockType, String blockData) {
        try {
            String blockKey = BlockTypeUtils.getBlockDataKey(blockData);
            if (blockType != null && blockKey.length() > 0) {
                Material blockDataType = MaterialUtils.getType(blockKey);
                if (BlockTypeUtils.isAir(blockKey) || blockDataType != null && !blockDataType.equals(blockType)) {
                    blockKey = blockType.getKey().toString();
                    blockData = null;
                }
            }

            if (blockKey.length() == 0 && blockType != null) {
                blockKey = blockType.getKey().toString();
            }

            if (blockKey.length() == 0) {
                return;
            }

            if (BlockTypeUtils.isAir(blockKey) || ConfigHandler.isBlacklisted(user) || ConfigHandler.isFilterBlacklisted(user, blockKey)) {
                return;
            }

            CoreProtectPreLogEvent event = LoggerPreLog.fire(user, location, Action.PLAYER_INTERACTION, 2, blockType, null, null);
            if (event == null || ConfigHandler.isFilterBlacklisted(event.getUser(), blockKey)) {
                return;
            }

            int type = MaterialUtils.getBlockId(blockKey, true);
            int userId = UserStatement.getId(preparedStmt, event.getUser(), true);
            Location eventLocation = event.getLocation();
            int wid = WorldUtils.getWorldId(eventLocation.getWorld().getName());
            int time = (int)(System.currentTimeMillis() / 1000L);
            int x = eventLocation.getBlockX();
            int y = eventLocation.getBlockY();
            int z = eventLocation.getBlockZ();
            int data = 0;
            BlockStatement.insert(preparedStmt, batchCount, time, userId, wid, x, y, z, type, data, null, blockData, 2, 0);
        } catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }
}
