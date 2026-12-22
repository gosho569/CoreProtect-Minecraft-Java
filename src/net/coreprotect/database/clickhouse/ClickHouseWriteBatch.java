package net.coreprotect.database.clickhouse;

import java.io.InputStream;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ClickHouseWriteBatch implements AutoCloseable {
    private final ClickHouseBatchIdentity identity;
    private final ClickHouseEventBatch events;
    private final ClickHouseStateBatch state;
    private final Set<Integer> attemptedPartitions = new HashSet<>();
    private final Set<Integer> confirmedPartitions = new HashSet<>();
    private final Set<Integer> publishedPartitions = new HashSet<>();
    private ClickHouseBatchReceipt receipt;
    private boolean closed;
    private boolean published;
    private boolean publicationAttempted;
    private boolean publicationDefinitelyRejected;

    ClickHouseWriteBatch(ClickHouseBatchIdentity identity, ClickHouseRowIdAllocator rowIdAllocator) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.events = new ClickHouseEventBatch(identity, rowIdAllocator);
        this.state = new ClickHouseStateBatch(identity);
    }

    public ClickHouseEventBatch events() {
        this.ensureOpen();
        return this.events;
    }

    public void addRollback(ClickHouseEventPointer pointer, int rolledBack) throws SQLException {
        this.ensureOpen();
        this.state.addRollback(pointer, rolledBack);
    }

    void addRollback(ClickHouseFamily family, long rowId, int time, int worldId, int x, int z, int rolledBack) throws SQLException {
        this.ensureOpen();
        this.state.addRollback(family, rowId, time, worldId, x, z, rolledBack);
    }

    public void addEntityState(ClickHouseEntityState entityState) throws SQLException {
        this.ensureOpen();
        this.state.addEntityState(entityState);
    }

    ClickHouseBatchReceipt seal() throws SQLException {
        this.ensureOpen();
        if (this.receipt != null) {
            return this.receipt;
        }

        int eventCount = this.events.physicalSize();
        int rollbackCount = this.state.getRollbackCount();
        int entityStateCount = this.state.getEntityStateCount();
        int logicalRowCount = Math.subtractExact(
            Math.addExact(this.events.logicalSize(), Math.addExact(rollbackCount, entityStateCount)), this.state.getLocalOverlapCount(eventCount)
        );
        Map<Integer, Integer> partitionRowCounts = this.events.seal(this.state);
        int rowCount = partitionRowCounts.values().stream().reduce(0, Math::addExact);
        this.receipt = new ClickHouseBatchReceipt(this.identity.getBatchSequence(), this.identity.getBatchId(), rowCount, logicalRowCount, partitionRowCounts);
        return this.receipt;
    }

    boolean isPublished() {
        this.ensureOpen();
        return this.published;
    }

    void markPublished() {
        this.ensureOpen();
        if (this.receipt != null && this.publishedPartitions.containsAll(this.receipt.getPartitionRowCounts().keySet())) {
            this.published = true;
        } else {
            throw new IllegalStateException("ClickHouse batch has unpublished partitions");
        }
    }

    boolean isPartitionAttempted(int partitionId) {
        return this.attemptedPartitions.contains(partitionId);
    }

    public boolean hasAttemptedPublication() {
        return this.publicationAttempted || !this.attemptedPartitions.isEmpty();
    }

    void markPartitionAttempted(int partitionId) {
        this.attemptedPartitions.add(partitionId);
        this.publicationDefinitelyRejected = false;
    }

    boolean isPartitionConfirmed(int partitionId) {
        return this.confirmedPartitions.contains(partitionId);
    }

    void markPartitionConfirmed(int partitionId) {
        this.confirmedPartitions.add(partitionId);
    }

    boolean isPartitionPublished(int partitionId) {
        this.ensureOpen();
        return this.publishedPartitions.contains(partitionId);
    }

    void markPartitionPublished(int partitionId) {
        this.ensureOpen();
        if (this.receipt != null && this.receipt.getPartitionRowCounts().containsKey(partitionId)) {
            this.publishedPartitions.add(partitionId);
        } else {
            throw new IllegalArgumentException("ClickHouse batch does not contain partition " + partitionId);
        }
    }

    ClickHouseBatchIdentity getIdentity() {
        return this.identity;
    }

    int size() {
        this.ensureOpen();
        return this.events.storageRowCount() + 2 * this.state.getRollbackCount() + this.state.getEntityStateCount();
    }

    void markPublicationAttempted() {
        this.publicationAttempted = true;
        this.publicationDefinitelyRejected = false;
    }

    boolean wasPublicationAttempted() {
        return this.publicationAttempted || !this.attemptedPartitions.isEmpty();
    }

    void markPublicationDefinitelyRejected() {
        this.publicationDefinitelyRejected = this.confirmedPartitions.isEmpty() && this.publishedPartitions.isEmpty();
    }

    public boolean wasPublicationDefinitelyRejected() {
        return this.publicationDefinitelyRejected;
    }

    InputStream openRows() {
        if (this.receipt == null) {
            throw new IllegalStateException("ClickHouse write batch is not sealed");
        } else {
            return this.events.openRows();
        }
    }

    InputStream openRows(int partitionId) {
        if (this.receipt == null) {
            throw new IllegalStateException("ClickHouse write batch is not sealed");
        } else {
            return this.events.openRows(partitionId);
        }
    }

    ClickHouseWriteBatch.Checkpoint checkpoint() {
        this.ensureOpen();
        if (this.receipt != null) {
            throw new IllegalStateException("ClickHouse write batch is already sealed");
        } else {
            return new ClickHouseWriteBatch.Checkpoint(this.events.checkpoint(), this.state.checkpoint());
        }
    }

    void restore(ClickHouseWriteBatch.Checkpoint checkpoint) {
        this.ensureOpen();
        Objects.requireNonNull(checkpoint, "checkpoint");
        if (this.receipt != null) {
            throw new IllegalStateException("ClickHouse write batch is already sealed");
        }

        this.events.restore(checkpoint.events);
        this.state.restore(checkpoint.state);
    }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.events.close();
            this.state.close();
            this.publishedPartitions.clear();
            this.attemptedPartitions.clear();
            this.confirmedPartitions.clear();
        }
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse write batch is closed");
        }
    }

    static final class Checkpoint {
        private final ClickHouseEventBatch.Checkpoint events;
        private final ClickHouseStateBatch.Checkpoint state;

        private Checkpoint(ClickHouseEventBatch.Checkpoint events, ClickHouseStateBatch.Checkpoint state) {
            this.events = events;
            this.state = state;
        }
    }
}
