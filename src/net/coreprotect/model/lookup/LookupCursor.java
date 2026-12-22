package net.coreprotect.model.lookup;

public final class LookupCursor {
    private final int page;
    private final int pageSize;
    private final long time;
    private final int source;
    private final long rowId;
    private final boolean orderByTime;
    private final long totalRows;
    private final int lookupBranch;

    public LookupCursor(int nextPage, int pageSize, long time, int source, long rowId, boolean orderByTime) {
        this.page = Math.max(1, nextPage - 1);
        this.pageSize = Math.max(1, pageSize);
        this.time = time;
        this.source = source;
        this.rowId = rowId;
        this.orderByTime = orderByTime;
        this.totalRows = -1L;
        this.lookupBranch = -1;
    }

    public LookupCursor(int page, int pageSize, long time, int source, long rowId, boolean orderByTime, long totalRows, int lookupBranch) {
        this.page = Math.max(1, page);
        this.pageSize = Math.max(1, pageSize);
        this.time = time;
        this.source = source;
        this.rowId = rowId;
        this.orderByTime = orderByTime;
        this.totalRows = Math.max(0L, totalRows);
        this.lookupBranch = lookupBranch;
    }

    public int getPage() {
        return this.page;
    }

    public int getNextPage() {
        return this.page == Integer.MAX_VALUE ? Integer.MAX_VALUE : this.page + 1;
    }

    public int getPageSize() {
        return this.pageSize;
    }

    public int getRowsPerPage() {
        return this.pageSize;
    }

    public long getTime() {
        return this.time;
    }

    public int getSource() {
        return this.source;
    }

    public long getRowId() {
        return this.rowId;
    }

    public boolean isOrderByTime() {
        return this.orderByTime;
    }

    public long getTotalRows() {
        return this.totalRows;
    }

    public int getLookupBranch() {
        return this.lookupBranch;
    }
}
