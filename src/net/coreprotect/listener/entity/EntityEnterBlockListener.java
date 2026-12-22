package net.coreprotect.listener.entity;

import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityEnterBlockEvent;

public final class EntityEnterBlockListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityEnterBlock(EntityEnterBlockEvent event) {
        if (!event.isCancelled()) {
            EntitySpawnTracking.preserveHiveOccupant(event.getEntity());
        }
    }
}
