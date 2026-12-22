package net.coreprotect.listener.entity;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;

public final class VehicleDestroyListener implements Listener {
    private static final Map<UUID, VehicleDestroyListener.PendingTntRemoval> pendingTntRemovals = new ConcurrentHashMap<>();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        Vehicle vehicle = event.getVehicle();
        if (!EntitySpawnTracking.isCoreProtectRemoval(vehicle.getUniqueId())) {
            String user = EntitySpawnTracking.isPlacedEntity(vehicle) && Config.getConfig(vehicle.getWorld()).ENTITY_KILLS ? getUser(event) : null;
            if (vehicle instanceof ExplosiveMinecart) {
                deferTntRemoval(vehicle, user);
            } else {
                logDestruction(vehicle, user);
            }
        }
    }

    private static void logDestruction(Vehicle vehicle, String user) {
        InventoryChangeListener.flushEntityContainer(vehicle);
        if (EntitySpawnTracking.isPlacedEntity(vehicle) && Config.getConfig(vehicle.getWorld()).ENTITY_KILLS && user != null && !user.isEmpty()) {
            Queue.queueEntityKill(user, vehicle.getLocation(), EntitySpawnTracking.serializeKillData(vehicle), vehicle.getType());
        }

        if (EntitySpawnTracking.isTrackedOrPendingIdentity(vehicle)) {
            EntityInteractionListener.flushPendingInteractions(vehicle);
            Queue.queueEntitySpawnRemoved(vehicle);
            EntitySpawnTracking.clearTracking(vehicle.getUniqueId());
        }
    }

    private static void deferTntRemoval(Vehicle vehicle, String user) {
        UUID uuid = vehicle.getUniqueId();
        VehicleDestroyListener.PendingTntRemoval pending = pendingTntRemovals.get(uuid);
        if (pending != null) {
            if (!pending.completed) {
                pending.user = user;
            }
        } else {
            VehicleDestroyListener.PendingTntRemoval removal = new VehicleDestroyListener.PendingTntRemoval(vehicle, user);
            pendingTntRemovals.put(uuid, removal);

            try {
                CoreProtect var10000 = CoreProtect.getInstance();
                VehicleDestroyListener.PendingTntRemoval e = removal;
                Scheduler.scheduleSyncDelayedTask(var10000, () -> e.completeIfDead(), () -> pendingTntRemovals.remove(uuid, removal), vehicle, 0);
            } catch (RuntimeException e) {
                pendingTntRemovals.remove(uuid, removal);
                throw e;
            }
        }
    }

    public static boolean completeTntRemoval(Vehicle vehicle) {
        VehicleDestroyListener.PendingTntRemoval removal = pendingTntRemovals.get(vehicle.getUniqueId());
        if (removal == null) {
            return false;
        }

        if (!removal.completed) {
            removal.completed = true;
            logDestruction(vehicle, removal.user);
        }

        return true;
    }

    static void logTntExplosion(ExplosiveMinecart vehicle) {
        if (!EntitySpawnTracking.isCoreProtectRemoval(vehicle.getUniqueId())) {
            deferTntRemoval(vehicle, "#tnt");
            completeTntRemoval(vehicle);
        }
    }

    public static void cancelTntRemoval(Entity entity) {
        pendingTntRemovals.remove(entity.getUniqueId());
    }

    public static void flushPendingRemovalsForShutdown() {
        if (!ConfigHandler.isFolia) {
            pendingTntRemovals.values().forEach(rec$ -> rec$.completeIfDead());
        }
    }

    private static String getUser(VehicleDestroyEvent event) {
        Entity attacker = event.getAttacker();
        EntityDamageEvent damage = event.getVehicle().getLastDamageCause();
        String user = EntityUtils.getEntityUser(attacker == null ? EntityUtils.getDamager(damage) : attacker);
        if (user == null && damage != null) {
            switch (damage.getCause()) {
                case FIRE:
                case FIRE_TICK:
                    return "#fire";
                case LAVA:
                    return "#lava";
                case BLOCK_EXPLOSION:
                case ENTITY_EXPLOSION:
                    return "#explosion";
                case MAGIC:
                    return "#magic";
                case WITHER:
                    return "#wither_effect";
                default:
                    return "#" + damage.getCause().name().toLowerCase(Locale.ROOT);
            }
        } else {
            return user;
        }
    }

    private static final class PendingTntRemoval {
        private final Vehicle vehicle;
        private String user;
        private boolean completed;

        private PendingTntRemoval(Vehicle vehicle, String user) {
            this.vehicle = vehicle;
            this.user = user;
        }

        private void completeIfDead() {
            if (VehicleDestroyListener.pendingTntRemovals.remove(this.vehicle.getUniqueId(), this) && !this.completed && this.vehicle.isDead()) {
                VehicleDestroyListener.logDestruction(this.vehicle, this.user);
            }
        }
    }
}
