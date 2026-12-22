package net.coreprotect.model.lookup;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class EntityLookupContext {
    private static final int MAXIMUM_REUSABLE_ROWS = 4096;
    private final Set<UUID> loadedEntityUuids;
    private final Set<UUID> loadedEntityCandidates;
    private final List<EntityLookupContext.Row> rows;
    private final Set<Integer> entitySpawnRowIds;
    private final Set<Long> blockRowIds;
    private final boolean reusable;

    private EntityLookupContext(Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Collection<EntityLookupContext.Row> rows, boolean reusable) {
        this.loadedEntityUuids = immutableSet(loadedEntityUuids);
        this.loadedEntityCandidates = immutableSet(loadedEntityCandidates);
        this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        Set<Integer> entityIds = new LinkedHashSet<>();
        Set<Long> blockIds = new LinkedHashSet<>();

        for (EntityLookupContext.Row row : rows) {
            entityIds.add(row.rowId);
            if (row.blockRowId != null && row.blockRowId > 0L) {
                blockIds.add(row.blockRowId);
            }
        }

        this.entitySpawnRowIds = Collections.unmodifiableSet(entityIds);
        this.blockRowIds = Collections.unmodifiableSet(blockIds);
        this.reusable = reusable && rows.size() <= 4096;
    }

    public static EntityLookupContext legacy(Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates) {
        return new EntityLookupContext(loadedEntityUuids, loadedEntityCandidates, Collections.emptyList(), false);
    }

    public static EntityLookupContext reusable(Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Collection<EntityLookupContext.Row> rows) {
        return new EntityLookupContext(loadedEntityUuids, loadedEntityCandidates, rows, true);
    }

    public Set<UUID> getLoadedEntityUuids() {
        return this.loadedEntityUuids;
    }

    public Set<UUID> getLoadedEntityCandidates() {
        return this.loadedEntityCandidates;
    }

    public List<EntityLookupContext.Row> getRows() {
        return this.rows;
    }

    public Set<Integer> getEntitySpawnRowIds() {
        return this.entitySpawnRowIds;
    }

    public Set<Long> getBlockRowIds() {
        return this.blockRowIds;
    }

    public boolean isReusable() {
        return this.reusable;
    }

    private static <T> Set<T> immutableSet(Set<T> values) {
        return values != null && !values.isEmpty() ? Collections.unmodifiableSet(new LinkedHashSet<>(values)) : Collections.emptySet();
    }

    public static final class Row {
        private final int rowId;
        private final Long blockRowId;
        private final Long time;
        private final UUID uuid;
        private final Integer currentWorldId;
        private final Double x;
        private final Double y;
        private final Double z;

        public Row(int rowId, Long blockRowId, long time, UUID uuid, int currentWorldId, double x, double y, double z) {
            this(rowId, blockRowId, Long.valueOf(time), uuid, Integer.valueOf(currentWorldId), Double.valueOf(x), Double.valueOf(y), Double.valueOf(z));
        }

        public Row(int rowId, Long blockRowId, Long time, UUID uuid, Integer currentWorldId, Double x, Double y, Double z) {
            this.rowId = rowId;
            this.blockRowId = blockRowId;
            this.time = time;
            this.uuid = uuid;
            this.currentWorldId = currentWorldId;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public int getRowId() {
            return this.rowId;
        }

        public Long getBlockRowId() {
            return this.blockRowId;
        }

        public Long getTime() {
            return this.time;
        }

        public UUID getUuid() {
            return this.uuid;
        }

        public Integer getCurrentWorldId() {
            return this.currentWorldId;
        }

        public Double getX() {
            return this.x;
        }

        public Double getY() {
            return this.y;
        }

        public Double getZ() {
            return this.z;
        }
    }
}
