package net.coreprotect.listener.entity;

import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.inventory.ItemStack;

public final class EntityPickupItemListener implements Listener {
    public static void onItemPickup(Player player, Location location, ItemStack itemStack) {
        if (itemStack != null && location != null && Config.getConfig(location.getWorld()).ITEM_PICKUPS) {
            int time = (int)(System.currentTimeMillis() / 1000L) + 1;
            Queue.queuePendingItems(player.getName(), location, time, 0, 3, itemStack);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onEntityPickupItem(EntityPickupItemEvent event) {
        if (event.getEntityType() == EntityType.PLAYER) {
            Player player = (Player)event.getEntity();
            Item item = event.getItem();
            ItemStack itemStack = item.getItemStack();
            if (itemStack != null) {
                int remaining = event.getRemaining();
                int pickedUp = itemStack.getAmount() - remaining;
                if (pickedUp > 0) {
                    if (remaining != 0) {
                        itemStack = itemStack.clone();
                        itemStack.setAmount(pickedUp);
                    }

                    onItemPickup(player, item.getLocation(), itemStack);
                }
            }
        }
    }
}
