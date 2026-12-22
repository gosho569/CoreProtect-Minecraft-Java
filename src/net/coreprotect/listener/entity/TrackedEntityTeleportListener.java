package net.coreprotect.listener.entity;

import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityPortalExitEvent;
import org.bukkit.event.entity.EntityTeleportEvent;

public final class TrackedEntityTeleportListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityTeleport(EntityTeleportEvent event) {
        if (!event.isCancelled()) {
            Location from = event.getFrom();
            Location to = event.getTo();
            if (to != null && to.getWorld() != null) {
                if (changesWorld(from, to)) {
                    VehicleDestroyListener.cancelTntRemoval(event.getEntity());
                    EntitySpawnTracking.handleTeleport(event.getEntity(), to);
                } else if (EntitySpawnTracking.changesSection(from, to)) {
                    EntitySpawnTracking.handleSectionChange(event.getEntity(), to);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent event) {
        this.onEntityTeleport(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPortalExit(EntityPortalExitEvent event) {
        this.onEntityTeleport(event);
    }

    private static boolean changesWorld(Location from, Location to) {
        return from != null && from.getWorld() != null && to != null && to.getWorld() != null && !from.getWorld().getUID().equals(to.getWorld().getUID());
    }
}
