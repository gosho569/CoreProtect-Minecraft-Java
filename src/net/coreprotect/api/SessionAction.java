package net.coreprotect.api;

public enum SessionAction {
    LOGOUT(0),
    LOGIN(1);

    private final int id;

    SessionAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }
}
