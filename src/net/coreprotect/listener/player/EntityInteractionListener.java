package net.coreprotect.listener.player;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Map.Entry;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.model.entity.EntityInteraction;
import net.coreprotect.model.entity.EntityInteractionAction;
import net.coreprotect.model.entity.EntityInteractionOrigin;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Location;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;

public final class EntityInteractionListener implements Listener {
    private static final int MAX_PENDING_INTERACTIONS = 4096;
    private static final long STALE_INTERACTION_NANOS = 1000000000L;
    private static final Map<EntityInteractionListener.InteractionKey, EntityInteractionListener.PendingInteraction> pendingInteractions = new LinkedHashMap<>();
    private static long nextCleanup;

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (!(event instanceof PlayerArmorStandManipulateEvent)) {
            Player player = event.getPlayer();
            Entity entity = event.getRightClicked();
            if (shouldLog(player, entity)) {
                this.capture(player, entity, EntityInteractionAction.GENERIC, isLeashed(entity));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerShearEntity(PlayerShearEntityEvent event) {
        Player player = event.getPlayer();
        Entity entity = event.getEntity();
        if (shouldLog(player, entity)) {
            this.capture(player, entity, EntityInteractionAction.SHEAR, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerLeashEntity(PlayerLeashEntityEvent event) {
        Player player = event.getPlayer();
        Entity entity = event.getEntity();
        if (shouldLog(player, entity)) {
            this.capture(player, entity, EntityInteractionAction.LEASH, false);
        }
    }

    private void capture(Player player, Entity entity, EntityInteractionAction action, boolean unleashCandidate) {
        EntityInteractionListener.InteractionKey key = new EntityInteractionListener.InteractionKey(player.getUniqueId(), entity.getUniqueId());
        int eventTime = (int)(System.currentTimeMillis() / 1000L);
        Location currentLocation = entity.getLocation();
        EntityInteractionOrigin origin = EntitySpawnTracking.getOrCreateInteractionOrigin(entity);
        if (origin != null && currentLocation.getWorld() != null) {
            EntityInteraction snapshot = new EntityInteraction(entity.getUniqueId(), entity.getType(), origin, currentLocation, action, null, eventTime);
            boolean scheduleFlush = false;
            long now = System.nanoTime();
            flushStaleInteractions(now);
            EntityInteractionListener.PendingInteraction interaction;
            synchronized (pendingInteractions) {
                if (!ConfigHandler.serverRunning || ConfigHandler.shutdownDrainRunning) {
                    return;
                }

                interaction = pendingInteractions.get(key);
                if (interaction == null) {
                    if (pendingInteractions.size() >= 4096) {
                        return;
                    }

                    boolean promotion;
                    try {
                        promotion = EntitySpawnTracking.beginDatabaseIdentityPromotion(entity);
                    } catch (RuntimeException e) {
                        ErrorReporter.report(e);
                        return;
                    }

                    interaction = new EntityInteractionListener.PendingInteraction(
                        player.getName(), entity, snapshot.withIdentityPromotion(promotion), unleashCandidate, now
                    );
                    pendingInteractions.put(key, interaction);
                    scheduleFlush = true;
                } else {
                    interaction.merge(action, unleashCandidate);
                }
            }

            if (scheduleFlush) {
                EntityInteractionListener.PendingInteraction scheduledInteraction = interaction;

                try {
                    Scheduler.scheduleSyncDelayedTask(
                        CoreProtect.getInstance(), () -> flush(key, scheduledInteraction), () -> discard(key, scheduledInteraction), entity, 1
                    );
                } catch (RuntimeException e) {
                    discard(key, scheduledInteraction);
                }
            }
        }
    }

    public static void flushPendingInteractions(Entity entity) {
        if (entity != null) {
            List<EntityInteractionListener.PendingFlush> interactions = new ArrayList<>();
            UUID entityId = entity.getUniqueId();
            synchronized (pendingInteractions) {
                Iterator<Entry<EntityInteractionListener.InteractionKey, EntityInteractionListener.PendingInteraction>> iterator = pendingInteractions.entrySet()
                    .iterator();

                while (iterator.hasNext()) {
                    Entry<EntityInteractionListener.InteractionKey, EntityInteractionListener.PendingInteraction> entry = iterator.next();
                    if (entry.getKey().entityId.equals(entityId)) {
                        EntityInteractionListener.PendingFlush flush = entry.getValue().prepareFlush(false);
                        if (flush != null) {
                            interactions.add(flush);
                            iterator.remove();
                        }
                    }
                }
            }

            for (EntityInteractionListener.PendingFlush interaction : interactions) {
                interaction.publish();
            }
        }
    }

    public static void flushPendingInteractions() {
        List<EntityInteractionListener.PendingFlush> interactions = new ArrayList<>();
        synchronized (pendingInteractions) {
            Iterator<EntityInteractionListener.PendingInteraction> iterator = pendingInteractions.values().iterator();

            while (iterator.hasNext()) {
                EntityInteractionListener.PendingFlush flush = iterator.next().prepareFlush(false);
                if (flush != null) {
                    interactions.add(flush);
                    iterator.remove();
                }
            }

            nextCleanup = 0L;
        }

        for (EntityInteractionListener.PendingFlush interaction : interactions) {
            interaction.publish();
        }
    }

    private static void flush(EntityInteractionListener.InteractionKey key, EntityInteractionListener.PendingInteraction interaction) {
        EntityInteractionListener.PendingFlush flush;
        synchronized (pendingInteractions) {
            if (pendingInteractions.get(key) != interaction) {
                return;
            }

            flush = interaction.prepareFlush(true);
            if (flush == null) {
                return;
            }

            pendingInteractions.remove(key);
        }

        flush.publish();
    }

    private static void discard(EntityInteractionListener.InteractionKey key, EntityInteractionListener.PendingInteraction interaction) {
        boolean removed;
        synchronized (pendingInteractions) {
            removed = pendingInteractions.remove(key, interaction);
        }

        if (removed) {
            interaction.cancelPromotion();
        }
    }

    private static void flushStaleInteractions(long now) {
        List<EntityInteractionListener.PendingFlush> stale = new ArrayList<>();
        synchronized (pendingInteractions) {
            if (now < nextCleanup) {
                return;
            }

            nextCleanup = now + 1000000000L;
            Iterator<EntityInteractionListener.PendingInteraction> iterator = pendingInteractions.values().iterator();

            while (iterator.hasNext()) {
                EntityInteractionListener.PendingInteraction interaction = iterator.next();
                if (now - interaction.createdAt >= 1000000000L) {
                    EntityInteractionListener.PendingFlush flush = interaction.prepareFlush(false);
                    if (flush != null) {
                        iterator.remove();
                        stale.add(flush);
                    }
                }
            }
        }

        for (EntityInteractionListener.PendingFlush interaction : stale) {
            interaction.publish();
        }
    }

    private static boolean shouldLog(Player player, Entity entity) {
        return !Boolean.TRUE.equals(ConfigHandler.inspecting.get(player.getName()))
            && Config.getConfig(player.getWorld()).PLAYER_INTERACTIONS
            && !(entity instanceof Player)
            && !(entity instanceof ArmorStand)
            && !(entity instanceof ItemFrame);
    }

    private static boolean isLeashed(Entity entity) {
        return !(entity instanceof LivingEntity) ? false : ((LivingEntity)entity).isLeashed();
    }

    private static final class InteractionKey {
        private final UUID playerId;
        private final UUID entityId;

        private InteractionKey(UUID playerId, UUID entityId) {
            this.playerId = playerId;
            this.entityId = entityId;
        }

        @Override
        public boolean equals(Object object) {
            if (this == object) {
                return true;
            }

            if (!(object instanceof EntityInteractionListener.InteractionKey)) {
                return false;
            }

            EntityInteractionListener.InteractionKey other = (EntityInteractionListener.InteractionKey)object;
            return this.playerId.equals(other.playerId) && this.entityId.equals(other.entityId);
        }

        @Override
        public int hashCode() {
            return 31 * this.playerId.hashCode() + this.entityId.hashCode();
        }
    }

    private static final class PendingFlush {
        private final String user;
        private final EntityInteraction interaction;
        private final long reservation;

        private PendingFlush(String user, EntityInteraction interaction, long reservation) {
            this.user = user;
            this.interaction = interaction;
            this.reservation = reservation;
        }

        private void publish() {
            try {
                Queue.queueReservedEntityInteraction(this.user, this.interaction, this.reservation);
            } catch (RuntimeException e) {
                ErrorReporter.report(e);
            }
        }
    }

    private static final class PendingInteraction {
        private final String user;
        private final Entity entity;
        private final EntityInteraction interaction;
        private final long createdAt;
        private EntityInteractionAction action;
        private boolean unleashCandidate;

        private PendingInteraction(String user, Entity entity, EntityInteraction interaction, boolean unleashCandidate, long createdAt) {
            this.user = user;
            this.entity = entity;
            this.interaction = interaction;
            this.action = interaction.getAction();
            this.unleashCandidate = unleashCandidate;
            this.createdAt = createdAt;
        }

        private void merge(EntityInteractionAction action, boolean unleashCandidate) {
            if (action != EntityInteractionAction.GENERIC) {
                this.action = action;
            }

            this.unleashCandidate |= unleashCandidate;
        }

        private EntityInteractionListener.PendingFlush prepareFlush(boolean resolveUnleash) {
            try {
                EntityInteractionAction resolvedAction = this.action;
                if (resolvedAction == EntityInteractionAction.GENERIC
                    && resolveUnleash
                    && this.unleashCandidate
                    && this.entity.isValid()
                    && !EntityInteractionListener.isLeashed(this.entity)) {
                    resolvedAction = EntityInteractionAction.UNLEASH;
                }

                EntityInteraction queuedInteraction = this.interaction.withAction(resolvedAction);
                return new EntityInteractionListener.PendingFlush(this.user, queuedInteraction, Queue.reserveEntityInteractionQueue());
            } catch (RuntimeException e) {
                ErrorReporter.report(e);
                return null;
            }
        }

        private void cancelPromotion() {
            if (this.interaction.hasIdentityPromotion()) {
                EntitySpawnTracking.cancelDatabaseIdentityPromotion(this.interaction.getEntityUuid(), this.interaction.getCurrentLocation());
            }
        }
    }
}
