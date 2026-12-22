package net.coreprotect.database.logger;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.statement.EntityInteractionStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.event.CoreProtectPreLogEvent;
import net.coreprotect.event.CoreProtectPreLogEvent.Action;
import net.coreprotect.model.entity.EntityInteraction;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Location;

public final class EntityInteractionLogger {
    private EntityInteractionLogger() {
        throw new IllegalStateException("Database class");
    }

    public static EntityInteractionLogger.LogContext prepare(String user, EntityInteraction interaction) {
        if (interaction != null
            && !ConfigHandler.isBlacklisted(user)
            && !ConfigHandler.isFilterBlacklisted(user, interaction.getEntityType().getKey().toString())) {
            Location currentLocation = interaction.getCurrentLocation();
            CoreProtectPreLogEvent event = LoggerPreLog.fire(
                user, currentLocation, Action.ENTITY_INTERACTION, 2, null, interaction.getEntityType(), interaction.getAction().name()
            );
            if (event != null && !ConfigHandler.isFilterBlacklisted(event.getUser(), interaction.getEntityType().getKey().toString())) {
                Location eventLocation = event.getLocation();
                Location locationOverride = LoggerPreLog.samePosition(currentLocation, eventLocation) ? null : eventLocation.clone();
                return new EntityInteractionLogger.LogContext(event.getUser(), locationOverride);
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    public static boolean log(ConsumerWriteBatch batch, EntitySpawnIdentity identity, EntityInteraction interaction, EntityInteractionLogger.LogContext context) throws Exception {
        Location currentLocation = interaction.getCurrentLocation();
        boolean identityActive = EntityInteractionStatement.checkpoint(batch, identity, currentLocation);
        Location override = context.locationOverride;
        int worldId = override == null ? identity.getOriginalWorldId() : WorldUtils.getWorldId(override.getWorld().getName());
        int x = override == null ? identity.getOriginalX() : override.getBlockX();
        int y = override == null ? identity.getOriginalY() : override.getBlockY();
        int z = override == null ? identity.getOriginalZ() : override.getBlockZ();
        int userId = UserStatement.getId(batch, context.user, true);
        EntityInteractionStatement.insert(batch, interaction.getTime(), userId, identity, worldId, x, y, z, interaction);
        return identityActive;
    }

    public static final class LogContext {
        private final String user;
        private final Location locationOverride;

        private LogContext(String user, Location locationOverride) {
            this.user = user;
            this.locationOverride = locationOverride;
        }
    }
}
