package net.coreprotect.database.clickhouse;

import java.util.Objects;
import java.util.UUID;

public final class ClickHouseEventPointer {
    private final ClickHouseFamily family;
    private final UUID datasetId;
    private final UUID producerId;
    private final long batchSequence;
    private final int batchOrdinal;
    private final long rowId;
    private final int time;
    private final int worldId;
    private final int x;
    private final int z;

    public ClickHouseEventPointer(
        UUID datasetId, ClickHouseFamily family, UUID producerId, long batchSequence, int batchOrdinal, long rowId, int time, int worldId, int x, int z
    ) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.family = Objects.requireNonNull(family, "family");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        if (batchSequence >= 1L && batchOrdinal >= 0 && rowId >= 1L) {
            this.batchSequence = batchSequence;
            this.batchOrdinal = batchOrdinal;
            this.rowId = rowId;
            this.time = time;
            this.worldId = worldId;
            this.x = x;
            this.z = z;
        } else {
            throw new IllegalArgumentException("ClickHouse event pointers require positive sequence/row IDs and a non-negative ordinal");
        }
    }

    public ClickHouseEventPointer(
        UUID datasetId, ClickHouseFamily family, long batchSequence, int batchOrdinal, long rowId, int time, int worldId, int x, int z
    ) {
        this(
            datasetId,
            family,
            ClickHouseStorageIdentity.producerIdFor(Objects.requireNonNull(datasetId, "datasetId")),
            batchSequence,
            batchOrdinal,
            rowId,
            time,
            worldId,
            x,
            z
        );
    }

    public ClickHouseFamily getFamily() {
        return this.family;
    }

    public UUID getDatasetId() {
        return this.datasetId;
    }

    public UUID getProducerId() {
        return this.producerId;
    }

    public long getBatchSequence() {
        return this.batchSequence;
    }

    public int getBatchOrdinal() {
        return this.batchOrdinal;
    }

    public long getRowId() {
        return this.rowId;
    }

    public int getTime() {
        return this.time;
    }

    public int getWorldId() {
        return this.worldId;
    }

    public int getX() {
        return this.x;
    }

    public int getZ() {
        return this.z;
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) {
            return true;
        }

        if (!(object instanceof ClickHouseEventPointer)) {
            return false;
        }

        ClickHouseEventPointer pointer = (ClickHouseEventPointer)object;
        return this.batchSequence == pointer.batchSequence
            && this.batchOrdinal == pointer.batchOrdinal
            && this.rowId == pointer.rowId
            && this.time == pointer.time
            && this.worldId == pointer.worldId
            && this.x == pointer.x
            && this.z == pointer.z
            && this.family == pointer.family
            && this.datasetId.equals(pointer.datasetId)
            && this.producerId.equals(pointer.producerId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
            this.datasetId, this.family, this.producerId, this.batchSequence, this.batchOrdinal, this.rowId, this.time, this.worldId, this.x, this.z
        );
    }
}
