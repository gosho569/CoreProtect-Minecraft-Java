package net.coreprotect.database.rollback;

public final class RollbackCounters {
    private int items;
    private int blocks;
    private int entities;

    public void addItems(int amount) {
        this.items += amount;
    }

    public void addBlocks(int amount) {
        this.blocks += amount;
    }

    public void addEntities(int amount) {
        this.entities += amount;
    }

    public int getItems() {
        return this.items;
    }

    public int getBlocks() {
        return this.blocks;
    }

    public int getEntities() {
        return this.entities;
    }
}
