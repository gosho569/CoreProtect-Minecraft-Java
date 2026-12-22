package net.coreprotect.api;

public enum InventoryAction {
    BLOCK_PLACE(0, 1),
    CONTAINER_REMOVE(1, 0),
    CONTAINER_ADD(1, 1),
    ITEM_DROP(2, 2),
    ITEM_PICKUP(2, 3),
    ITEM_REMOVE_ENDER(2, 4),
    ITEM_ADD_ENDER(2, 5),
    ITEM_THROW(2, 6),
    ITEM_SHOOT(2, 7),
    ITEM_BREAK(2, 8),
    ITEM_DESTROY(2, 9),
    ITEM_CREATE(2, 10),
    ITEM_SELL(2, 11),
    ITEM_BUY(2, 12);

    private final int sourceId;
    private final int id;

    InventoryAction(int sourceId, int id) {
        this.sourceId = sourceId;
        this.id = id;
    }

    public int sourceId() {
        return this.sourceId;
    }

    public int id() {
        return this.id;
    }
}
