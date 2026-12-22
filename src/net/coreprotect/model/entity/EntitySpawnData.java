package net.coreprotect.model.entity;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;

public final class EntitySpawnData {
    public static final int MAX_PERSISTENCE_ATTEMPTS = 3;
    private final EntitySpawnData.Operation operation;
    private final UUID uuid;
    private final UUID previousUuid;
    private final EntityType entityType;
    private final Location location;
    private final long blockRowId;
    private final int trackingRowId;
    private final byte[] state;
    private final int rolledBack;
    private final long verificationEpoch;
    private final int killRowId;
    private final long pairedBlockRowId;
    private final int persistenceAttempts;
    private final EntityInteractionOrigin removalOrigin;
    private final int removalTime;

    private EntitySpawnData(
        EntitySpawnData.Operation operation,
        UUID uuid,
        UUID previousUuid,
        EntityType entityType,
        Location location,
        long blockRowId,
        int trackingRowId,
        byte[] state,
        int rolledBack,
        long verificationEpoch,
        int killRowId,
        long pairedBlockRowId
    ) {
        this(
            operation,
            uuid,
            previousUuid,
            entityType,
            location,
            blockRowId,
            trackingRowId,
            state,
            rolledBack,
            verificationEpoch,
            killRowId,
            pairedBlockRowId,
            0
        );
    }

    private EntitySpawnData(
        EntitySpawnData.Operation operation,
        UUID uuid,
        UUID previousUuid,
        EntityType entityType,
        Location location,
        long blockRowId,
        int trackingRowId,
        byte[] state,
        int rolledBack,
        long verificationEpoch,
        int killRowId,
        long pairedBlockRowId,
        int persistenceAttempts
    ) {
        this(
            operation,
            uuid,
            previousUuid,
            entityType,
            location,
            blockRowId,
            trackingRowId,
            state,
            rolledBack,
            verificationEpoch,
            killRowId,
            pairedBlockRowId,
            persistenceAttempts,
            null,
            0
        );
    }

    private EntitySpawnData(
        EntitySpawnData.Operation operation,
        UUID uuid,
        UUID previousUuid,
        EntityType entityType,
        Location location,
        long blockRowId,
        int trackingRowId,
        byte[] state,
        int rolledBack,
        long verificationEpoch,
        int killRowId,
        long pairedBlockRowId,
        int persistenceAttempts,
        EntityInteractionOrigin removalOrigin,
        int removalTime
    ) {
        this.operation = operation;
        this.uuid = uuid;
        this.previousUuid = previousUuid;
        this.entityType = entityType;
        this.location = location == null ? null : location.clone();
        this.blockRowId = blockRowId;
        this.trackingRowId = trackingRowId;
        this.state = state == null ? null : (byte[])state.clone();
        this.rolledBack = rolledBack;
        this.verificationEpoch = verificationEpoch;
        this.killRowId = killRowId;
        this.pairedBlockRowId = pairedBlockRowId;
        this.persistenceAttempts = persistenceAttempts;
        this.removalOrigin = removalOrigin;
        this.removalTime = removalTime;
    }

    public static EntitySpawnData log(UUID uuid, EntityType entityType, Location location) {
        return new EntitySpawnData(null, uuid, null, entityType, location, 0L, 0, null, 0, -1L, 0, 0L);
    }

    public static EntitySpawnData location(UUID uuid, Location location, long verificationEpoch) {
        return new EntitySpawnData(EntitySpawnData.Operation.LOCATION, uuid, null, null, location, 0L, 0, null, 0, verificationEpoch, 0, 0L);
    }

    public static EntitySpawnData verify(UUID uuid, long verificationEpoch) {
        return new EntitySpawnData(EntitySpawnData.Operation.VERIFY, uuid, null, null, null, 0L, 0, null, 0, verificationEpoch, 0, 0L);
    }

    public static EntitySpawnData removed(UUID uuid, Location location) {
        return new EntitySpawnData(EntitySpawnData.Operation.REMOVED, uuid, null, null, location, 0L, 0, null, 0, -1L, 0, 0L);
    }

    public static EntitySpawnData removed(UUID uuid, EntityInteractionOrigin origin, Location location, int time) {
        if (uuid != null && origin != null && location != null && location.getWorld() != null) {
            return new EntitySpawnData(EntitySpawnData.Operation.REMOVED, uuid, null, null, location, 0L, 0, null, 0, -1L, 0, 0L, 0, origin, time);
        } else {
            throw new IllegalArgumentException("Invalid entity removal snapshot");
        }
    }

    public static EntitySpawnData revived(UUID previousUuid, UUID uuid, Location location) {
        return new EntitySpawnData(EntitySpawnData.Operation.REVIVED, uuid, previousUuid, null, location, 0L, 0, null, 0, -1L, 0, 0L);
    }

    public static EntitySpawnData rollback(long blockRowId, int trackingRowId, Location location, byte[] state) {
        return new EntitySpawnData(EntitySpawnData.Operation.ROLLBACK, null, null, null, location, blockRowId, trackingRowId, state, 1, -1L, 0, 0L);
    }

    public static EntitySpawnData restore(long blockRowId, int trackingRowId, UUID uuid, Location location) {
        return new EntitySpawnData(EntitySpawnData.Operation.RESTORE, uuid, null, null, location, blockRowId, trackingRowId, null, 0, -1L, 0, 0L);
    }

    public static EntitySpawnData killRollback(long killBlockRowId, int trackingRowId, int killRowId, UUID uuid, Location location) {
        return new EntitySpawnData(
            EntitySpawnData.Operation.KILL_ROLLBACK, uuid, null, null, location, killBlockRowId, trackingRowId, null, 1, -1L, killRowId, 0L
        );
    }

    public static EntitySpawnData killRestore(long killBlockRowId, int trackingRowId, int killRowId, Location location) {
        return new EntitySpawnData(
            EntitySpawnData.Operation.KILL_RESTORE, null, null, null, location, killBlockRowId, trackingRowId, null, 0, -1L, killRowId, 0L
        );
    }

    public static EntitySpawnData compositeRestore(long spawnBlockRowId, long killBlockRowId, int trackingRowId, int killRowId) {
        return new EntitySpawnData(
            EntitySpawnData.Operation.COMPOSITE_RESTORE, null, null, null, null, spawnBlockRowId, trackingRowId, null, 0, -1L, killRowId, killBlockRowId
        );
    }

    public static EntitySpawnData compositeRollback(
        long spawnBlockRowId, long killBlockRowId, int trackingRowId, int killRowId, Location location, byte[] state
    ) {
        return new EntitySpawnData(
            EntitySpawnData.Operation.COMPOSITE_ROLLBACK, null, null, null, location, spawnBlockRowId, trackingRowId, state, 1, -1L, killRowId, killBlockRowId
        );
    }

    public static EntitySpawnData releaseClaim(int trackingRowId) {
        return new EntitySpawnData(EntitySpawnData.Operation.CLAIM_RELEASE, null, null, null, null, 0L, trackingRowId, null, 0, -1L, 0, 0L);
    }

    public EntitySpawnData.Operation getOperation() {
        return this.operation;
    }

    public UUID getUuid() {
        return this.uuid;
    }

    public UUID getPreviousUuid() {
        return this.previousUuid;
    }

    public EntityType getEntityType() {
        return this.entityType;
    }

    public Location getLocation() {
        return this.location == null ? null : this.location.clone();
    }

    public long getBlockRowId() {
        return this.blockRowId;
    }

    public int getTrackingRowId() {
        return this.trackingRowId;
    }

    public byte[] getState() {
        return this.state == null ? null : (byte[])this.state.clone();
    }

    public int getRolledBack() {
        return this.rolledBack;
    }

    public long getVerificationEpoch() {
        return this.verificationEpoch;
    }

    public int getKillRowId() {
        return this.killRowId;
    }

    public long getPairedBlockRowId() {
        return this.pairedBlockRowId;
    }

    public EntityInteractionOrigin getRemovalOrigin() {
        return this.removalOrigin;
    }

    public int getRemovalTime() {
        return this.removalTime;
    }

    public int getPersistenceAttempts() {
        return this.persistenceAttempts;
    }

    public EntitySpawnData retryLog() {
        return this.operation == null && this.persistenceAttempts < 3
            ? new EntitySpawnData(null, this.uuid, null, this.entityType, this.location, 0L, 0, null, 0, -1L, 0, 0L, this.persistenceAttempts + 1)
            : null;
    }

    public EntitySpawnData retryVerification(long epoch) {
        return this.retryVerification(this.uuid, epoch);
    }

    public EntitySpawnData retryVerification(UUID targetUuid, long epoch) {
        if (this.operation == EntitySpawnData.Operation.VERIFY && this.persistenceAttempts < 3) {
            UUID resolvedUuid = targetUuid != null ? targetUuid : this.uuid;
            return new EntitySpawnData(
                this.operation,
                resolvedUuid,
                this.previousUuid,
                this.entityType,
                this.location,
                this.blockRowId,
                this.trackingRowId,
                this.state,
                this.rolledBack,
                epoch,
                this.killRowId,
                this.pairedBlockRowId,
                this.persistenceAttempts + 1,
                this.removalOrigin,
                this.removalTime
            );
        } else {
            return null;
        }
    }

    public EntitySpawnData relocateVerification(UUID targetUuid) {
        return this.operation == EntitySpawnData.Operation.VERIFY && targetUuid != null && !targetUuid.equals(this.uuid)
            ? new EntitySpawnData(
                this.operation,
                targetUuid,
                this.previousUuid,
                this.entityType,
                this.location,
                this.blockRowId,
                this.trackingRowId,
                this.state,
                this.rolledBack,
                this.verificationEpoch,
                this.killRowId,
                this.pairedBlockRowId,
                this.persistenceAttempts,
                this.removalOrigin,
                this.removalTime
            )
            : this;
    }

    public enum Operation {
        VERIFY,
        LOCATION,
        REMOVED,
        REVIVED,
        ROLLBACK,
        RESTORE,
        KILL_ROLLBACK,
        KILL_RESTORE,
        COMPOSITE_ROLLBACK,
        COMPOSITE_RESTORE,
        CLAIM_RELEASE;
    }
}
