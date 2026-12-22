package net.coreprotect.listener.entity;

import net.coreprotect.config.Config;
import net.coreprotect.thread.CacheHandler;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;

public final class EntitySpawnListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onEntitySpawn(EntitySpawnEvent event) {
        if (event.getEntityType() == EntityType.FALLING_BLOCK) {
            Location location = event.getLocation();
            if (location.getWorld() != null) {
                if (Config.getConfig(location.getWorld()).BLOCK_MOVEMENT) {
                    int timestamp = (int)(System.currentTimeMillis() / 1000L);
                    CacheHandler.fallingBlockSpawnCache.put(event.getEntity().getUniqueId().toString(), new Object[]{timestamp, location.clone()});
                }
            }
        }
    }
}
