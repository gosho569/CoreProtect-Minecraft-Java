package net.coreprotect.api;

public enum ItemAction {
    DROP(2),
    PICKUP(3),
    REMOVE_ENDER(4),
    ADD_ENDER(5),
    THROW(6),
    SHOOT(7),
    BREAK(8),
    DESTROY(9),
    CREATE(10),
    SELL(11),
    BUY(12);

    private final int id;

    ItemAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }
}
