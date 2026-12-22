package net.coreprotect.database.clickhouse;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Map.Entry;

public final class ClickHouseHighWaterMarks {
    private final long batchSequence;
    private final Map<ClickHouseFamily, Long> compatibilityRowIds;

    public ClickHouseHighWaterMarks(long batchSequence, Map<ClickHouseFamily, Long> compatibilityRowIds) {
        if (batchSequence < 0L) {
            throw new IllegalArgumentException("Batch sequence cannot be negative");
        }

        Objects.requireNonNull(compatibilityRowIds, "compatibilityRowIds");
        EnumMap<ClickHouseFamily, Long> validatedRowIds = new EnumMap<>(ClickHouseFamily.class);

        for (Entry<ClickHouseFamily, Long> entry : compatibilityRowIds.entrySet()) {
            ClickHouseFamily family = Objects.requireNonNull(entry.getKey(), "event family");
            Long rowId = Objects.requireNonNull(entry.getValue(), "compatibility row ID");
            if (rowId < 0L) {
                throw new IllegalArgumentException("Compatibility row ID cannot be negative");
            }

            validatedRowIds.put(family, rowId);
        }

        this.batchSequence = batchSequence;
        this.compatibilityRowIds = Collections.unmodifiableMap(validatedRowIds);
    }

    public long getBatchSequence() {
        return this.batchSequence;
    }

    public long getCompatibilityRowId(ClickHouseFamily family) {
        return this.compatibilityRowIds.getOrDefault(Objects.requireNonNull(family, "family"), 0L);
    }
}
