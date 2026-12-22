package net.coreprotect.model.lookup;

import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;

public final class InspectSessionStore {
    private final ConcurrentHashMap<String, InspectSessionStore.InspectSession> sessions = new ConcurrentHashMap<>();
    private long generation;

    public synchronized long generation() {
        return this.generation;
    }

    public synchronized void clear() {
        this.generation++;
        this.sessions.clear();
    }

    public InspectSessionStore.InspectSession get(String identity) {
        return identity != null && !identity.isEmpty() ? this.sessions.get(identity) : null;
    }

    public synchronized boolean putIfCurrent(long expectedGeneration, String identity, InspectSessionStore.InspectSession session) {
        if (this.generation == expectedGeneration && identity != null && !identity.isEmpty() && session != null) {
            this.sessions.put(identity, session);
            return true;
        } else {
            return false;
        }
    }

    public synchronized boolean replaceIfCurrent(
        long expectedGeneration, String identity, InspectSessionStore.InspectSession expected, InspectSessionStore.InspectSession updated
    ) {
        if (this.generation != expectedGeneration || identity == null || identity.isEmpty() || updated == null) {
            return false;
        } else if (expected == null) {
            this.sessions.put(identity, updated);
            return true;
        } else {
            InspectSessionStore.InspectSession current = this.sessions.get(identity);
            if (current == expected) {
                this.sessions.put(identity, updated);
                return true;
            } else {
                return false;
            }
        }
    }

    public synchronized boolean isCurrentGeneration(long expectedGeneration) {
        return this.generation == expectedGeneration;
    }

    public synchronized boolean removeIfCurrent(long expectedGeneration, String identity) {
        if (this.generation == expectedGeneration && identity != null && !identity.isEmpty()) {
            this.sessions.remove(identity);
            return true;
        } else {
            return false;
        }
    }

    public void remove(String identity) {
        if (identity != null && !identity.isEmpty()) {
            this.sessions.remove(identity);
        }
    }

    public static final class InspectSession {
        private final int type;
        private final int x;
        private final int y;
        private final int z;
        private final int worldId;
        private final int x2;
        private final int y2;
        private final int z2;
        private final int page;
        private final int rowsPerPage;
        private final Integer entitySpawnRowId;
        private final String history;
        private final long updatedAt;
        private final long totalRows;

        public InspectSession(
            int type,
            int x,
            int y,
            int z,
            int worldId,
            int x2,
            int y2,
            int z2,
            int page,
            int rowsPerPage,
            Integer entitySpawnRowId,
            String history,
            long updatedAt
        ) {
            this(type, x, y, z, worldId, x2, y2, z2, page, rowsPerPage, entitySpawnRowId, history, updatedAt, -1L);
        }

        public InspectSession(
            int type,
            int x,
            int y,
            int z,
            int worldId,
            int x2,
            int y2,
            int z2,
            int page,
            int rowsPerPage,
            Integer entitySpawnRowId,
            String history,
            long updatedAt,
            long totalRows
        ) {
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.worldId = worldId;
            this.x2 = x2;
            this.y2 = y2;
            this.z2 = z2;
            this.page = page;
            this.rowsPerPage = rowsPerPage;
            this.entitySpawnRowId = entitySpawnRowId;
            this.history = history;
            this.updatedAt = updatedAt;
            this.totalRows = totalRows;
        }

        public int type() {
            return this.type;
        }

        public int x() {
            return this.x;
        }

        public int y() {
            return this.y;
        }

        public int z() {
            return this.z;
        }

        public int worldId() {
            return this.worldId;
        }

        public int x2() {
            return this.x2;
        }

        public int y2() {
            return this.y2;
        }

        public int z2() {
            return this.z2;
        }

        public int page() {
            return this.page;
        }

        public int rowsPerPage() {
            return this.rowsPerPage;
        }

        public Integer entitySpawnRowId() {
            return this.entitySpawnRowId;
        }

        public String history() {
            return this.history;
        }

        public long updatedAt() {
            return this.updatedAt;
        }

        public long totalRows() {
            return this.totalRows;
        }

        public InspectSessionStore.InspectSession withPageAndRows(int page, int rowsPerPage, String history, long updatedAt) {
            return new InspectSessionStore.InspectSession(
                this.type,
                this.x,
                this.y,
                this.z,
                this.worldId,
                this.x2,
                this.y2,
                this.z2,
                page,
                rowsPerPage,
                this.entitySpawnRowId,
                history,
                updatedAt,
                this.totalRows
            );
        }

        public StandardLookupRequest.Scope containerScope() {
            double centerX = ((long)this.x + this.x2) / 2.0;
            double centerY = ((long)this.y + this.y2) / 2.0;
            double centerZ = ((long)this.z + this.z2) / 2.0;
            Location location = new Location(null, centerX, centerY, centerZ);
            return new StandardLookupRequest.Scope(location, this.x, this.y, this.z, this.worldId, 0, null, 0L, 0L, null);
        }
    }
}
