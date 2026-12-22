package net.coreprotect.model.lookup;

public final class LookupSummaryRow {
    private final int userId;
    private final int materialId;
    private final long removedAmount;
    private final long placedAmount;
    private final long netAmount;

    public LookupSummaryRow(int userId, int materialId, long removedAmount, long placedAmount, long netAmount) {
        this.userId = userId;
        this.materialId = materialId;
        this.removedAmount = removedAmount;
        this.placedAmount = placedAmount;
        this.netAmount = netAmount;
    }

    public int getUserId() {
        return this.userId;
    }

    public int getMaterialId() {
        return this.materialId;
    }

    public long getRemovedAmount() {
        return this.removedAmount;
    }

    public long getPlacedAmount() {
        return this.placedAmount;
    }

    public long getAmount() {
        return this.netAmount;
    }
}
