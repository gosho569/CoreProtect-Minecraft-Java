package net.coreprotect.model.item;

import java.util.Locale;

public final class ItemTransactionActions {
    public static final int REMOVE = 0;
    public static final int ADD = 1;
    public static final int DROP = 2;
    public static final int PICKUP = 3;
    public static final int REMOVE_ENDER = 4;
    public static final int ADD_ENDER = 5;
    public static final int THROW = 6;
    public static final int SHOOT = 7;
    public static final int BREAK = 8;
    public static final int DESTROY = 9;
    public static final int CREATE = 10;
    public static final int SELL = 11;
    public static final int BUY = 12;

    private ItemTransactionActions() {
        throw new IllegalStateException("Internal class");
    }

    public static String getActionString(int action) {
        switch (action) {
            case 0:
                return "remove";
            case 1:
                return "add";
            case 2:
                return "drop";
            case 3:
                return "pickup";
            case 4:
                return "withdraw";
            case 5:
                return "deposit";
            case 6:
                return "throw";
            case 7:
                return "shoot";
            case 8:
                return "break";
            case 9:
                return "destroy";
            case 10:
                return "create";
            case 11:
                return "sell";
            case 12:
                return "buy";
            default:
                return "unknown";
        }
    }

    public static int parseAction(String action) {
        if (action == null) {
            return 2;
        }

        switch (action.trim().toLowerCase(Locale.ROOT)) {
            case "remove":
            case "item_remove":
                return 0;
            case "add":
            case "item_add":
                return 1;
            case "pickup":
            case "item_pickup":
                return 3;
            case "withdraw":
            case "item_withdraw":
            case "ender_withdraw":
            case "remove_ender":
                return 4;
            case "deposit":
            case "item_deposit":
            case "ender_deposit":
            case "add_ender":
                return 5;
            case "throw":
            case "item_throw":
                return 6;
            case "shoot":
            case "item_shoot":
                return 7;
            case "break":
            case "item_break":
                return 8;
            case "destroy":
            case "item_destroy":
                return 9;
            case "create":
            case "item_create":
            case "craft":
            case "crafted":
                return 10;
            case "sell":
            case "item_sell":
                return 11;
            case "buy":
            case "item_buy":
                return 12;
            case "drop":
            case "item_drop":
            default:
                return 2;
        }
    }

    public static int getInventoryActionId(int action) {
        switch (action) {
            case 0:
            case 3:
            case 4:
            case 10:
            case 12:
                return 1;
            case 1:
            case 2:
            case 5:
            case 6:
            case 7:
            case 8:
            case 9:
            case 11:
            default:
                return 0;
        }
    }
}
