package net.coreprotect.model.action;

import java.util.Collection;

public final class LookupActions {
    public static final int BLOCK_BREAK = 0;
    public static final int BLOCK_PLACE = 1;
    public static final int INTERACTION = 2;
    public static final int ENTITY_KILL = 3;
    public static final int CONTAINER = 4;
    public static final int INSPECT_CONTAINER = 5;
    public static final int CHAT = 6;
    public static final int COMMAND = 7;
    public static final int SESSION = 8;
    public static final int USERNAME = 9;
    public static final int SIGN = 10;
    public static final int ITEM = 11;
    public static final int ENTITY_SPAWN = 13;

    private LookupActions() {
        throw new IllegalStateException("Model class");
    }

    public static String getActionString(int action) {
        switch (action) {
            case 0:
                return "break";
            case 1:
                return "place";
            case 2:
                return "click";
            case 3:
                return "kill";
            case 4:
                return "container";
            case 5:
            case 12:
            default:
                return "unknown";
            case 6:
                return "chat";
            case 7:
                return "command";
            case 8:
                return "session";
            case 9:
                return "username";
            case 10:
                return "sign";
            case 11:
                return "item";
            case 13:
                return "spawn";
        }
    }

    public static boolean isInventoryLookup(Collection<Integer> actions) {
        return actions.contains(4) && actions.contains(11);
    }
}
