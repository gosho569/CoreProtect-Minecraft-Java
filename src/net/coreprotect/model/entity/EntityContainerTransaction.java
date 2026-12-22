package net.coreprotect.model.entity;

import java.util.UUID;
import net.coreprotect.utility.ItemUtils;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;

public final class EntityContainerTransaction {
    private static final int MAX_IDENTITY_RESOLUTION_ATTEMPTS = 3;
    private final UUID entityUuid;
    private final EntityType entityType;
    private final Location currentLocation;
    private final ItemStack[] oldContents;
    private final ItemStack[] newContents;
    private final int identityResolutionAttempts;

    public EntityContainerTransaction(UUID entityUuid, Location currentLocation, ItemStack[] oldContents, ItemStack[] newContents) {
        this(entityUuid, null, currentLocation, oldContents, newContents);
    }

    public EntityContainerTransaction(UUID entityUuid, EntityType entityType, Location currentLocation, ItemStack[] oldContents, ItemStack[] newContents) {
        this(entityUuid, entityType, currentLocation, oldContents, newContents, 0);
    }

    private EntityContainerTransaction(
        UUID entityUuid, EntityType entityType, Location currentLocation, ItemStack[] oldContents, ItemStack[] newContents, int identityResolutionAttempts
    ) {
        if (entityUuid != null && currentLocation != null && currentLocation.getWorld() != null && oldContents != null && newContents != null) {
            this.entityUuid = entityUuid;
            this.entityType = entityType;
            this.currentLocation = currentLocation.clone();
            this.oldContents = ItemUtils.getContainerState(oldContents);
            this.newContents = ItemUtils.getContainerState(newContents);
            this.identityResolutionAttempts = identityResolutionAttempts;
        } else {
            throw new IllegalArgumentException("Invalid entity container transaction");
        }
    }

    public UUID getEntityUuid() {
        return this.entityUuid;
    }

    public EntityType getEntityType() {
        return this.entityType;
    }

    public Location getCurrentLocation() {
        return this.currentLocation.clone();
    }

    public ItemStack[] getOldContents() {
        return ItemUtils.getContainerState(this.oldContents);
    }

    public ItemStack[] getNewContents() {
        return ItemUtils.getContainerState(this.newContents);
    }

    public EntityContainerTransaction retry() {
        return !this.canRetry()
            ? null
            : new EntityContainerTransaction(
                this.entityUuid, this.entityType, this.currentLocation, this.oldContents, this.newContents, this.identityResolutionAttempts + 1
            );
    }

    public boolean canRetry() {
        return this.identityResolutionAttempts < 3;
    }
}
