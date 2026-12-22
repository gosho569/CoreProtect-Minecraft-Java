package net.coreprotect.model.rollback;

public final class RollbackUpdateTargets {
    public static final int BLOCK = 0;
    public static final int CONTAINER = 1;
    public static final int INVENTORY_ITEM = 2;
    public static final int INVENTORY_CONTAINER = 3;
    public static final int BLOCK_INVENTORY = 4;
    public static final int ENTITY_CONTAINER = 5;
    public static final int SIGN = 6;

    private RollbackUpdateTargets() {
        throw new IllegalStateException("Model class");
    }

    public static boolean usesInventoryRollbackState(int target) {
        return target == 2 || target == 3 || target == 4;
    }

    public static boolean updatesContainerTable(int target) {
        return target == 1 || target == 3;
    }

    public static boolean updatesItemTable(int target) {
        return target == 2;
    }
}
