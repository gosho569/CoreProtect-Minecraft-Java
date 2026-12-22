package net.coreprotect.api.result;

import net.coreprotect.model.item.InventorySources;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import org.bukkit.Material;

public class InventoryResult implements CoreProtectResult {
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
    private final int actionId;
    private final int transactionActionId;
    private final int rolledBack;
    private final int sourceId;

    public InventoryResult(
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
        int transactionActionId,
        int rolledBack,
        int sourceId
    ) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.data = data;
        this.amount = amount;
        this.metadata = metadata != null ? (byte[])metadata.clone() : null;
        this.transactionActionId = transactionActionId;
        this.rolledBack = rolledBack;
        this.sourceId = sourceId;
        this.actionId = ItemTransactionActions.getInventoryActionId(transactionActionId);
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

    @Deprecated
    public int getData() {
        return this.data;
    }

    public byte[] getMetadata() {
        return this.metadata != null ? (byte[])this.metadata.clone() : null;
    }

    @Override
    public String getPlayer() {
        return this.username;
    }

    public int getSourceId() {
        return this.sourceId;
    }

    public String getSource() {
        return InventorySources.getSourceString(this.sourceId);
    }

    @Override
    public long getTimestamp() {
        return this.time * 1000L;
    }

    public int getTransactionActionId() {
        return this.transactionActionId;
    }

    public String getTransactionActionString() {
        return ItemTransactionActions.getActionString(this.transactionActionId);
    }

    public Material getType() {
        Material material = MaterialUtils.getType(this.type);
        return this.sourceId == 0 ? ItemUtils.itemFilter(material, true) : material;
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
