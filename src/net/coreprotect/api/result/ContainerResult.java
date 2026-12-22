package net.coreprotect.api.result;

import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.utility.MaterialUtils;
import org.bukkit.Material;

public class ContainerResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int type;
    private final int data;
    private final int amount;
    private final byte[] metadata;
    private final int action;
    private final int rolledBack;
    private final String containerType;

    public ContainerResult(
        long time, String username, String world, int x, int y, int z, int type, int data, int amount, byte[] metadata, int action, int rolledBack
    ) {
        this(time, username, world, x, y, z, type, data, amount, metadata, action, rolledBack, null);
    }

    public ContainerResult(
        long time,
        String username,
        String world,
        int x,
        int y,
        int z,
        int type,
        int data,
        int amount,
        byte[] metadata,
        int action,
        int rolledBack,
        String containerType
    ) {
        this.time = time;
        this.username = username != null ? username : "";
        this.world = world != null ? world : "";
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.data = data;
        this.amount = amount;
        this.metadata = metadata != null ? (byte[])metadata.clone() : null;
        this.action = action;
        this.rolledBack = rolledBack;
        this.containerType = containerType;
    }

    @Override
    public int getActionId() {
        return this.action;
    }

    @Override
    public String getActionString() {
        return ItemTransactionActions.getActionString(this.action);
    }

    public int getData() {
        return this.data;
    }

    public int getAmount() {
        return this.amount;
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

    public byte[] getMetadata() {
        return this.metadata != null ? (byte[])this.metadata.clone() : null;
    }

    public boolean isRolledBack() {
        return this.rolledBack == 1 || this.rolledBack == 3;
    }

    public String getContainerType() {
        return this.containerType;
    }

    @Override
    public String worldName() {
        return this.world;
    }
}
