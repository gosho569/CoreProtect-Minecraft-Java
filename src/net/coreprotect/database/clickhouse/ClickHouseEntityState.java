package net.coreprotect.database.clickhouse;

import java.util.Objects;
import java.util.UUID;

public final class ClickHouseEntityState {
    private final ClickHouseEventPointer pointer;
    private final Long blockRowId;
    private final Integer killRowId;
    private final UUID uuid;
    private final int worldId;
    private final double x;
    private final double y;
    private final double z;
    private final float yaw;
    private final float pitch;
    private final byte[] data;
    private final boolean removed;

    public ClickHouseEntityState(
        ClickHouseEventPointer pointer,
        Long blockRowId,
        Integer killRowId,
        UUID uuid,
        int worldId,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        byte[] data,
        boolean removed
    ) {
        this.pointer = Objects.requireNonNull(pointer, "pointer");
        if (pointer.getFamily() != ClickHouseFamily.ENTITY_SPAWN) {
            throw new IllegalArgumentException("ClickHouse entity state must target an entity_spawn event");
        }

        this.blockRowId = blockRowId;
        this.killRowId = killRowId;
        this.uuid = Objects.requireNonNull(uuid, "uuid");
        this.worldId = worldId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.data = data == null ? null : (byte[])data.clone();
        this.removed = removed;
    }

    public ClickHouseEventPointer getPointer() {
        return this.pointer;
    }

    public Long getBlockRowId() {
        return this.blockRowId;
    }

    public Integer getKillRowId() {
        return this.killRowId;
    }

    public UUID getUuid() {
        return this.uuid;
    }

    public int getWorldId() {
        return this.worldId;
    }

    public double getX() {
        return this.x;
    }

    public double getY() {
        return this.y;
    }

    public double getZ() {
        return this.z;
    }

    public float getYaw() {
        return this.yaw;
    }

    public float getPitch() {
        return this.pitch;
    }

    public byte[] getData() {
        return this.data == null ? null : (byte[])this.data.clone();
    }

    public boolean isRemoved() {
        return this.removed;
    }

    ClickHouseEntityState withBlockRowId(Long value) {
        return this.copy(value, this.killRowId, this.uuid, this.worldId, this.x, this.y, this.z, this.yaw, this.pitch, this.data, this.removed);
    }

    ClickHouseEntityState withKillRowId(Integer value) {
        return this.copy(this.blockRowId, value, this.uuid, this.worldId, this.x, this.y, this.z, this.yaw, this.pitch, this.data, this.removed);
    }

    ClickHouseEntityState withUuid(UUID value) {
        return this.copy(this.blockRowId, this.killRowId, value, this.worldId, this.x, this.y, this.z, this.yaw, this.pitch, this.data, this.removed);
    }

    ClickHouseEntityState withLocation(int nextWorldId, double nextX, double nextY, double nextZ, float nextYaw, float nextPitch) {
        return this.copy(this.blockRowId, this.killRowId, this.uuid, nextWorldId, nextX, nextY, nextZ, nextYaw, nextPitch, this.data, this.removed);
    }

    ClickHouseEntityState withData(byte[] value) {
        return this.copy(this.blockRowId, this.killRowId, this.uuid, this.worldId, this.x, this.y, this.z, this.yaw, this.pitch, value, this.removed);
    }

    ClickHouseEntityState withRemoved(boolean value) {
        return this.copy(this.blockRowId, this.killRowId, this.uuid, this.worldId, this.x, this.y, this.z, this.yaw, this.pitch, this.data, value);
    }

    private ClickHouseEntityState copy(
        Long nextBlockRowId,
        Integer nextKillRowId,
        UUID nextUuid,
        int nextWorldId,
        double nextX,
        double nextY,
        double nextZ,
        float nextYaw,
        float nextPitch,
        byte[] nextData,
        boolean nextRemoved
    ) {
        return new ClickHouseEntityState(
            this.pointer, nextBlockRowId, nextKillRowId, nextUuid, nextWorldId, nextX, nextY, nextZ, nextYaw, nextPitch, nextData, nextRemoved
        );
    }
}
