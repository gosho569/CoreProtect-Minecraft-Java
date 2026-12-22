package net.coreprotect.api;

public enum EntityAction {
    KILL(3),
    SPAWN(13);

    private final int id;

    EntityAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }
}
