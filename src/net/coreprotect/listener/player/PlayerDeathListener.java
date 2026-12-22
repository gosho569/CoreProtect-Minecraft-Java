package net.coreprotect.listener.player;

import java.util.List;
import java.util.Map;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;

public final class PlayerDeathListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onPlayerDeath(PlayerDeathEvent event) {
        if (!event.getKeepInventory()) {
            Entity entity = event.getEntity();
            if (entity instanceof Player) {
                Location location = entity.getLocation();
                if (location != null && location.getWorld() != null && Config.getConfig(location.getWorld()).ITEM_DROPS) {
                    String user = ((Player)entity).getName();
                    List<ItemStack> items = event.getDrops();
                    if (items != null && !items.isEmpty()) {
                        int time = (int)(System.currentTimeMillis() / 1000L) + 1;
                        Queue.queuePendingItems(user, location, time, 0, Map.of(2, items));
                    }
                }
            }
        }
    }
}
