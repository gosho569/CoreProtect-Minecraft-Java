package net.coreprotect.model.entity;

import java.util.UUID;

public final class EntitySpawnIdentity {
    private final int rowId;
    private final UUID uuid;
    private final int originalWorldId;
    private final int originalX;
    private final int originalY;
    private final int originalZ;
    private boolean spawnLogged;

    public EntitySpawnIdentity(int rowId, UUID uuid, int originalWorldId, double originalX, double originalY, double originalZ) {
        this(rowId, uuid, originalWorldId, originalX, originalY, originalZ, false);
    }

    public EntitySpawnIdentity(int rowId, UUID uuid, int originalWorldId, double originalX, double originalY, double originalZ, boolean spawnLogged) {
        this.rowId = rowId;
        this.uuid = uuid;
        this.originalWorldId = originalWorldId;
        this.originalX = (int)Math.floor(originalX);
        this.originalY = (int)Math.floor(originalY);
        this.originalZ = (int)Math.floor(originalZ);
        this.spawnLogged = spawnLogged;
    }

    public int getRowId() {
        return this.rowId;
    }

    public UUID getUuid() {
        return this.uuid;
    }

    public int getOriginalWorldId() {
        return this.originalWorldId;
    }

    public int getOriginalX() {
        return this.originalX;
    }

    public int getOriginalY() {
        return this.originalY;
    }

    public int getOriginalZ() {
        return this.originalZ;
    }

    public boolean hasSpawnLog() {
        return this.spawnLogged;
    }

    public void markSpawnLogged() {
        this.spawnLogged = true;
    }
}
