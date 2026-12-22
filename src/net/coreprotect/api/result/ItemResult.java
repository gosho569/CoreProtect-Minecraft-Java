package net.coreprotect.api.result;

import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.utility.MaterialUtils;
import org.bukkit.Material;

public class ItemResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int type;
    private final int amount;
    private final byte[] metadata;
    private final int actionId;
    private final int rolledBack;

    public ItemResult(long time, String username, String world, int x, int y, int z, int type, int amount, byte[] metadata, int actionId, int rolledBack) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.amount = amount;
        this.metadata = metadata != null ? (byte[])metadata.clone() : null;
        this.actionId = actionId;
        this.rolledBack = rolledBack;
    }

    @Override
    public int getActionId() {
        return this.actionId;
    }

    @Override
    public String getActionString() {
        return ItemTransactionActions.getActionString(this.actionId);
    }

    public int getAmount() {
        return this.amount;
    }

    public byte[] getMetadata() {
        return this.metadata != null ? (byte[])this.metadata.clone() : null;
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
        return MaterialUtils.getType(this.type);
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
        return this.rolledBack == 2 || this.rolledBack == 3;
    }

    @Override
    public String worldName() {
        return this.world;
    }
}
