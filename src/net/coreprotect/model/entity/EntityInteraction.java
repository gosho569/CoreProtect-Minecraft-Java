package net.coreprotect.model.entity;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;

public final class EntityInteraction {
    private static final int MAX_IDENTITY_RESOLUTION_ATTEMPTS = 3;
    private final UUID entityUuid;
    private final EntityType entityType;
    private final EntityInteractionOrigin origin;
    private final Location currentLocation;
    private final EntityInteractionAction action;
    private final byte[] metadata;
    private final int time;
    private final int identityResolutionAttempts;
    private final boolean identityPromotion;

    public EntityInteraction(
        UUID entityUuid, EntityType entityType, EntityInteractionOrigin origin, Location currentLocation, EntityInteractionAction action, byte[] metadata
    ) {
        this(entityUuid, entityType, origin, currentLocation, action, metadata, (int)(System.currentTimeMillis() / 1000L));
    }

    public EntityInteraction(
        UUID entityUuid,
        EntityType entityType,
        EntityInteractionOrigin origin,
        Location currentLocation,
        EntityInteractionAction action,
        byte[] metadata,
        int time
    ) {
        this(entityUuid, entityType, origin, currentLocation, action, metadata, time, 0, false);
    }

    private EntityInteraction(
        UUID entityUuid,
        EntityType entityType,
        EntityInteractionOrigin origin,
        Location currentLocation,
        EntityInteractionAction action,
        byte[] metadata,
        int time,
        int identityResolutionAttempts,
        boolean identityPromotion
    ) {
        if (entityUuid != null && entityType != null && origin != null && currentLocation != null && currentLocation.getWorld() != null && action != null) {
            this.entityUuid = entityUuid;
            this.entityType = entityType;
            this.origin = origin;
            this.currentLocation = currentLocation.clone();
            this.action = action;
            this.metadata = metadata == null ? null : (byte[])metadata.clone();
            this.time = time;
            this.identityResolutionAttempts = identityResolutionAttempts;
            this.identityPromotion = identityPromotion;
        } else {
            throw new IllegalArgumentException("Invalid entity interaction");
        }
    }

    public UUID getEntityUuid() {
        return this.entityUuid;
    }

    public EntityType getEntityType() {
        return this.entityType;
    }

    public EntityInteractionOrigin getOrigin() {
        return this.origin;
    }

    public Location getCurrentLocation() {
        return this.currentLocation.clone();
    }

    public EntityInteractionAction getAction() {
        return this.action;
    }

    public byte[] getMetadata() {
        return this.metadata == null ? null : (byte[])this.metadata.clone();
    }

    public int getTime() {
        return this.time;
    }

    public boolean hasIdentityPromotion() {
        return this.identityPromotion;
    }

    public EntityInteraction withAction(EntityInteractionAction action) {
        return this.action == action
            ? this
            : new EntityInteraction(
                this.entityUuid,
                this.entityType,
                this.origin,
                this.currentLocation,
                action,
                this.metadata,
                this.time,
                this.identityResolutionAttempts,
                this.identityPromotion
            );
    }

    public EntityInteraction withIdentityPromotion(boolean promotion) {
        return this.identityPromotion == promotion
            ? this
            : new EntityInteraction(
                this.entityUuid,
                this.entityType,
                this.origin,
                this.currentLocation,
                this.action,
                this.metadata,
                this.time,
                this.identityResolutionAttempts,
                promotion
            );
    }

    public EntityInteraction retry() {
        return !this.canRetry()
            ? null
            : new EntityInteraction(
                this.entityUuid,
                this.entityType,
                this.origin,
                this.currentLocation,
                this.action,
                this.metadata,
                this.time,
                this.identityResolutionAttempts + 1,
                this.identityPromotion
            );
    }

    public boolean canRetry() {
        return this.identityResolutionAttempts < 3;
    }
}
