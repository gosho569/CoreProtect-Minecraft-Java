package net.coreprotect.model.lookup;

import java.util.concurrent.ConcurrentHashMap;

public final class LookupSessionStore {
    private final ConcurrentHashMap<String, LookupSessionStore.Session> sessions = new ConcurrentHashMap<>();
    private long generation;

    public synchronized long generation() {
        return this.generation;
    }

    public synchronized void clear() {
        this.generation++;
        this.sessions.clear();
    }

    public LookupSessionStore.Session get(String identity) {
        return identity != null && !identity.isEmpty() ? this.sessions.get(identity) : null;
    }

    public synchronized boolean putIfCurrent(long expectedGeneration, String identity, LookupSession session, Integer entityContainerId, long updatedAt) {
        if (this.generation == expectedGeneration && identity != null && !identity.isEmpty() && session != null) {
            this.sessions.put(identity, new LookupSessionStore.Session(session, updatedAt, entityContainerId));
            return true;
        } else {
            return false;
        }
    }

    public synchronized boolean replaceIfCurrent(
        long expectedGeneration, String identity, LookupSessionStore.Session expected, LookupSession updated, Integer entityContainerId, long updatedAt
    ) {
        if (this.generation != expectedGeneration || identity == null || identity.isEmpty() || updated == null) {
            return false;
        }

        if (expected == null) {
            this.sessions.put(identity, new LookupSessionStore.Session(updated, updatedAt, entityContainerId));
            return true;
        }

        LookupSessionStore.Session current = this.sessions.get(identity);
        if (current != expected && (current == null || current.session() != expected.session())) {
            return false;
        }

        this.sessions.put(identity, new LookupSessionStore.Session(updated, updatedAt, entityContainerId));
        return true;
    }

    public void remove(String identity) {
        if (identity != null && !identity.isEmpty()) {
            this.sessions.remove(identity);
        }
    }

    public static final class Session {
        private final LookupSession session;
        private final long updatedAt;
        private final Integer entityContainerId;

        public Session(LookupSession session, long updatedAt, Integer entityContainerId) {
            this.session = session;
            this.updatedAt = updatedAt;
            this.entityContainerId = entityContainerId;
        }

        public LookupSession session() {
            return this.session;
        }

        public StandardLookupRequest request() {
            return this.session.request;
        }

        public Long[] rowCounts() {
            return this.session.rowCounts();
        }

        public LookupCursor cursor() {
            return this.session.cursor;
        }

        public StandardLookupRequest.Origin origin() {
            return this.session.request.origin;
        }

        public long updatedAt() {
            return this.updatedAt;
        }

        public Integer entityContainerId() {
            return this.entityContainerId != null ? this.entityContainerId : this.session.entityContainerId();
        }

        public boolean targetsContainer() {
            return this.session.targetsContainer();
        }
    }
}
