package net.coreprotect.model.lookup;

import java.util.concurrent.atomic.AtomicLong;

public final class LookupSession {
    public static final int STANDARD_LOOKUP = 5;
    private static final AtomicLong LAST_TIMESTAMP = new AtomicLong();
    public final StandardLookupRequest request;
    private final Long[] rowCounts;
    public final LookupCursor cursor;
    public final long updatedAt;
    public final Integer entityContainerId;
    public final long oldestResultTime;

    public static long nextTimestamp() {
        return LAST_TIMESTAMP.updateAndGet(previous -> Math.max(System.currentTimeMillis(), previous + 1L));
    }

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor) {
        this(request, rowCounts, cursor, nextTimestamp(), null, 0L);
    }

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor, long updatedAt, Integer entityContainerId) {
        this(request, rowCounts, cursor, updatedAt, entityContainerId, 0L);
    }

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor, long updatedAt, Integer entityContainerId, long oldestResultTime) {
        this.request = request;
        this.rowCounts = rowCounts != null ? (Long[])rowCounts.clone() : new Long[]{0L, 0L, 0L, 0L, 0L};
        this.cursor = cursor;
        this.updatedAt = updatedAt;
        this.entityContainerId = entityContainerId;
        this.oldestResultTime = Math.max(0L, oldestResultTime);
    }

    public Long[] rowCounts() {
        return (Long[])this.rowCounts.clone();
    }

    public long updatedAt() {
        return this.updatedAt;
    }

    public Integer entityContainerId() {
        return this.entityContainerId;
    }

    public long oldestResultTime() {
        return this.oldestResultTime;
    }

    public boolean targetsContainer() {
        return this.request != null && this.request.filters != null && this.request.filters.users.contains("#container");
    }
}
