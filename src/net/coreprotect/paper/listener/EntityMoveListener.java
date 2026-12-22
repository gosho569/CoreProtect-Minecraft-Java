package net.coreprotect.paper.listener;

import io.papermc.paper.event.entity.EntityMoveEvent;
import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

public final class EntityMoveListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityMove(EntityMoveEvent event) {
        if (!event.isCancelled() && event.hasChangedBlock()) {
            Location from = event.getFrom();
            Location to = event.getTo();
            if (EntitySpawnTracking.changesSection(from, to)) {
                EntitySpawnTracking.handleSectionChange(event.getEntity(), to);
            }
        }
    }
}
