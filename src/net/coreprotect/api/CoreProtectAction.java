package net.coreprotect.api;

import net.coreprotect.model.action.LookupActions;

public enum CoreProtectAction {
    BLOCK_BREAK(0),
    BLOCK_PLACE(1),
    INTERACTION(2),
    ENTITY_KILL(3),
    CONTAINER(4),
    CHAT(6),
    COMMAND(7),
    SESSION(8),
    USERNAME(9),
    SIGN(10),
    ITEM(11),
    UNKNOWN(-1),
    ENTITY_SPAWN(13);

    private final int id;

    CoreProtectAction(int id) {
        this.id = id;
    }

    public int id() {
        return this.id;
    }

    public String actionString() {
        return LookupActions.getActionString(this.id);
    }

    public static CoreProtectAction fromId(int id) {
        for (CoreProtectAction action : values()) {
            if (action.id == id) {
                return action;
            }
        }

        return UNKNOWN;
    }
}
