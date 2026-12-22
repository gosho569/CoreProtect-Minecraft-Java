package net.coreprotect.database.clickhouse;

import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseIdentityAllocator implements ClickHouseRowIdAllocator {
    private final UUID datasetId;
    private final UUID producerId;
    private final ClickHouseIdentityReservation reservation;

    ClickHouseIdentityAllocator(UUID datasetId, UUID producerId, ClickHouseIdentityReservation reservation, ClickHouseHighWaterMarks highWaterMarks) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        this.reservation = Objects.requireNonNull(reservation, "reservation");
        Objects.requireNonNull(highWaterMarks, "highWaterMarks");
        if (highWaterMarks.getBatchSequence() > 0L) {
            reservation.observe("batch_sequence", highWaterMarks.getBatchSequence());
        }

        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            long rowId = highWaterMarks.getCompatibilityRowId(family);
            if (rowId > 0L) {
                reservation.observe(family.getTableName(), rowId);
            }
        }
    }

    ClickHouseIdentityAllocator(UUID datasetId, ClickHouseIdentityReservation reservation, ClickHouseHighWaterMarks highWaterMarks) {
        this(datasetId, ClickHouseStorageIdentity.producerIdFor(Objects.requireNonNull(datasetId, "datasetId")), reservation, highWaterMarks);
    }

    UUID getProducerId() {
        return this.producerId;
    }

    public ClickHouseBatchIdentity nextBatchIdentity() throws SQLException {
        long sequence = this.reservation.next("batch_sequence");
        return ClickHouseBatchIdentity.create(this.datasetId, this.producerId, sequence);
    }

    @Override
    public long nextRowId(ClickHouseFamily family) throws SQLException {
        Objects.requireNonNull(family, "family");
        long rowId = this.reservation.next(family.getTableName());
        validateRowId(family, rowId);
        return rowId;
    }

    @Override
    public void observeRowId(ClickHouseFamily family, long rowId) {
        Objects.requireNonNull(family, "family");
        validateRowId(family, rowId);
        this.reservation.observe(family.getTableName(), rowId);
    }

    private static void validateRowId(ClickHouseFamily family, long rowId) {
        if (rowId < 1L) {
            throw new IllegalArgumentException("ClickHouse compatibility row IDs must be positive");
        }

        if (!family.hasLongIds() && rowId > 2147483647L) {
            throw new IllegalStateException("ClickHouse " + family.getTableName() + " row IDs exceed CoreProtect's signed 32-bit compatibility range");
        }
    }
}
