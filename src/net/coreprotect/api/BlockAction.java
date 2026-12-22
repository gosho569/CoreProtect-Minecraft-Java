package net.coreprotect.api;

public enum BlockAction {
    BREAK(0),
    PLACE(1),
    INTERACTION(2);

    private final int id;

    BlockAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }
}
