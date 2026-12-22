package net.coreprotect.model.entity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

public final class EntitySpawnRecord {
    private final int rowId;
    private final int killRowId;
    private final UUID uuid;
    private final int originalWorldId;
    private final double originalX;
    private final double originalY;
    private final double originalZ;
    private final int worldId;
    private final double x;
    private final double y;
    private final double z;
    private final float yaw;
    private final float pitch;
    private final boolean removed;
    private final List<Object> state;

    public EntitySpawnRecord(
        int rowId,
        int killRowId,
        UUID uuid,
        int originalWorldId,
        double originalX,
        double originalY,
        double originalZ,
        int worldId,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean removed,
        List<Object> state
    ) {
        this.rowId = rowId;
        this.killRowId = killRowId;
        this.uuid = uuid;
        this.originalWorldId = originalWorldId;
        this.originalX = originalX;
        this.originalY = originalY;
        this.originalZ = originalZ;
        this.worldId = worldId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.removed = removed;
        this.state = state == null ? null : Collections.unmodifiableList(new ArrayList<>(state));
    }

    public int getRowId() {
        return this.rowId;
    }

    public int getKillRowId() {
        return this.killRowId;
    }

    public UUID getUuid() {
        return this.uuid;
    }

    public int getOriginalWorldId() {
        return this.originalWorldId;
    }

    public double getOriginalX() {
        return this.originalX;
    }

    public double getOriginalY() {
        return this.originalY;
    }

    public double getOriginalZ() {
        return this.originalZ;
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

    public boolean isRemoved() {
        return this.removed;
    }

    public List<Object> getState() {
        return this.state;
    }

    public Location getLocation() {
        World world = getWorld(this.worldId);
        return world == null ? null : new Location(world, this.x, this.y, this.z, this.yaw, this.pitch);
    }

    public Location getOriginalLocation() {
        World world = getWorld(this.originalWorldId);
        return world == null ? null : new Location(world, this.originalX, this.originalY, this.originalZ);
    }

    private static World getWorld(int id) {
        String worldName = WorldUtils.getWorldName(id);
        return worldName.isEmpty() ? null : Bukkit.getWorld(worldName);
    }
}
