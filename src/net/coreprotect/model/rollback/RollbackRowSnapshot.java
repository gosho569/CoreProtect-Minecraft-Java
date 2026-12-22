package net.coreprotect.model.rollback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class RollbackRowSnapshot {
    public static final int DEFAULT_BATCH_SIZE = 500;
    public static final RollbackRowSnapshot EMPTY = new RollbackRowSnapshot(new long[0], new long[0], new long[0], new long[0], new long[0], 0L, 0L, false);
    private final long[] blockRowIds;
    private final long[] containerRowIds;
    private final long[] itemRowIds;
    private final long[] entityContainerRowIds;
    private final long[] signRowIds;
    private final long minTime;
    private final long maxTime;
    private final boolean hasTimeBounds;

    private RollbackRowSnapshot(
        long[] blockRowIds,
        long[] containerRowIds,
        long[] itemRowIds,
        long[] entityContainerRowIds,
        long[] signRowIds,
        long minTime,
        long maxTime,
        boolean hasTimeBounds
    ) {
        this.blockRowIds = blockRowIds;
        this.containerRowIds = containerRowIds;
        this.itemRowIds = itemRowIds;
        this.entityContainerRowIds = entityContainerRowIds;
        this.signRowIds = signRowIds;
        this.minTime = minTime;
        this.maxTime = maxTime;
        this.hasTimeBounds = hasTimeBounds;
    }

    public boolean isEmpty() {
        return this.blockRowIds.length == 0
            && this.containerRowIds.length == 0
            && this.itemRowIds.length == 0
            && this.entityContainerRowIds.length == 0
            && this.signRowIds.length == 0;
    }

    public int totalRowCount() {
        return this.blockRowIds.length + this.containerRowIds.length + this.itemRowIds.length + this.entityContainerRowIds.length + this.signRowIds.length;
    }

    public long[] blockRowIds() {
        return (long[])this.blockRowIds.clone();
    }

    public long[] containerRowIds() {
        return (long[])this.containerRowIds.clone();
    }

    public long[] itemRowIds() {
        return (long[])this.itemRowIds.clone();
    }

    public long[] entityContainerRowIds() {
        return (long[])this.entityContainerRowIds.clone();
    }

    public long[] signRowIds() {
        return (long[])this.signRowIds.clone();
    }

    public boolean hasTimeBounds() {
        return this.hasTimeBounds;
    }

    public long minTime() {
        return this.minTime;
    }

    public long maxTime() {
        return this.maxTime;
    }

    public List<String> batchedBlockIds() {
        return batchIdLists(this.blockRowIds, 500);
    }

    public List<String> batchedContainerIds() {
        return batchIdLists(this.containerRowIds, 500);
    }

    public List<String> batchedItemIds() {
        return batchIdLists(this.itemRowIds, 500);
    }

    public List<String> batchedEntityContainerIds() {
        return batchIdLists(this.entityContainerRowIds, 500);
    }

    public List<String> batchedSignIds() {
        return batchIdLists(this.signRowIds, 500);
    }

    public static List<String> batchIdLists(long[] ids, int batchSize) {
        if (ids != null && ids.length != 0) {
            int effectiveBatchSize = Math.max(1, batchSize);
            List<String> batches = new ArrayList<>((ids.length + effectiveBatchSize - 1) / effectiveBatchSize);

            for (int start = 0; start < ids.length; start += effectiveBatchSize) {
                int end = Math.min(start + effectiveBatchSize, ids.length);
                StringJoiner joiner = new StringJoiner(",");

                for (int index = start; index < end; index++) {
                    joiner.add(Long.toString(ids[index]));
                }

                batches.add(joiner.toString());
            }

            return batches;
        } else {
            return Collections.emptyList();
        }
    }

    public static RollbackRowSnapshot.Builder builder() {
        return new RollbackRowSnapshot.Builder();
    }

    public static final class Builder {
        private final Set<Long> blockRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> containerRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> itemRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> entityContainerRowIds = ConcurrentHashMap.newKeySet();
        private final Set<Long> signRowIds = ConcurrentHashMap.newKeySet();
        private final AtomicLong minTime = new AtomicLong(Long.MAX_VALUE);
        private final AtomicLong maxTime = new AtomicLong(Long.MIN_VALUE);

        public void record(int target, long rowId, long time) {
            if (rowId > 0L) {
                switch (target) {
                    case 0:
                    case 4:
                        this.blockRowIds.add(rowId);
                        break;
                    case 1:
                    case 3:
                        this.containerRowIds.add(rowId);
                        break;
                    case 2:
                        this.itemRowIds.add(rowId);
                        break;
                    case 5:
                        this.entityContainerRowIds.add(rowId);
                        break;
                    case 6:
                        this.signRowIds.add(rowId);
                        break;
                    default:
                        return;
                }

                if (time >= 0L) {
                    this.minTime.accumulateAndGet(time, Math::min);
                    this.maxTime.accumulateAndGet(time, Math::max);
                }
            }
        }

        public void recordRow(int target, Object[] row) {
            if (row != null && row.length != 0 && row[0] instanceof Number) {
                long rowId = ((Number)row[0]).longValue();
                long time = row.length > 1 && row[1] instanceof Number ? ((Number)row[1]).longValue() : -1L;
                this.record(target, rowId, time);
            }
        }

        public void recordRows(int target, Collection<Object[]> rows) {
            if (rows != null && !rows.isEmpty()) {
                for (Object[] row : rows) {
                    this.recordRow(target, row);
                }
            }
        }

        public RollbackRowSnapshot build() {
            long[] blocks = toSortedArray(this.blockRowIds);
            long[] containers = toSortedArray(this.containerRowIds);
            long[] items = toSortedArray(this.itemRowIds);
            long[] entityContainers = toSortedArray(this.entityContainerRowIds);
            long[] signs = toSortedArray(this.signRowIds);
            if (blocks.length == 0 && containers.length == 0 && items.length == 0 && entityContainers.length == 0 && signs.length == 0) {
                return RollbackRowSnapshot.EMPTY;
            }

            long min = this.minTime.get();
            long max = this.maxTime.get();
            boolean hasBounds = min != Long.MAX_VALUE && max != Long.MIN_VALUE && min <= max;
            return new RollbackRowSnapshot(blocks, containers, items, entityContainers, signs, hasBounds ? min : 0L, hasBounds ? max : 0L, hasBounds);
        }

        private static long[] toSortedArray(Set<Long> ids) {
            if (ids.isEmpty()) {
                return new long[0];
            }

            long[] result = new long[ids.size()];
            int index = 0;

            for (Long id : ids) {
                if (id != null && index < result.length) {
                    result[index++] = id;
                }
            }

            if (index < result.length) {
                result = Arrays.copyOf(result, index);
            }

            Arrays.sort(result);
            return result;
        }
    }
}
