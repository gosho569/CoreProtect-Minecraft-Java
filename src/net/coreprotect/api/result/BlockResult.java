package net.coreprotect.api.result;

import net.coreprotect.model.action.LookupActions;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;

public class BlockResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int type;
    private final int data;
    private final String blockData;
    private final int actionId;
    private final int rolledBack;

    public BlockResult(long time, String username, String world, int x, int y, int z, int type, int data, String blockData, int actionId, int rolledBack) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.data = data;
        this.blockData = blockData;
        this.actionId = actionId;
        this.rolledBack = rolledBack;
    }

    @Override
    public int getActionId() {
        return this.actionId;
    }

    @Override
    public String getActionString() {
        return LookupActions.getActionString(this.actionId);
    }

    @Deprecated
    public int getData() {
        return this.data;
    }

    @Override
    public String getPlayer() {
        return this.username;
    }

    @Override
    public long getTimestamp() {
        return this.time * 1000L;
    }

    public Material getType() {
        return this.isEntityAction() ? null : BlockResultValues.material(this.type, this.data);
    }

    public EntityType getEntityType() {
        return !this.isEntityAction() ? null : BlockResultValues.entityType(this.type, this.actionId);
    }

    public BlockData getBlockData() {
        return this.isEntityAction() ? null : BlockResultValues.blockData(this.type, this.blockData, this::getType);
    }

    @Override
    public int getX() {
        return this.x;
    }

    @Override
    public int getY() {
        return this.y;
    }

    @Override
    public int getZ() {
        return this.z;
    }

    public boolean isRolledBack() {
        return BlockResultValues.isRolledBack(this.rolledBack);
    }

    private boolean isEntityAction() {
        return this.actionId == 3 || this.actionId == 13;
    }

    @Override
    public String worldName() {
        return this.world;
    }
}
