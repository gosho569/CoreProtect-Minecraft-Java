package net.coreprotect.api;

public enum ContainerAction {
    REMOVE(0),
    ADD(1);

    private final int id;

    ContainerAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }
}
