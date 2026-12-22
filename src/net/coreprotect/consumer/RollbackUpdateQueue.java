package net.coreprotect.consumer;

import java.util.List;

public interface RollbackUpdateQueue extends BatchQueue<RollbackUpdateEntry> {
    void enqueue(RollbackUpdateEntry var1);

    void complete(List<RollbackUpdateEntry> var1);

    void reject(RollbackUpdateEntry var1, Throwable var2);

    void reportPendingPersistence(Throwable var1);

    void failPendingPublications(Throwable var1);

    final class PersistencePendingException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public PersistencePendingException(Throwable reason) {
            super("Rollback markers are queued and have not been confirmed", reason);
        }
    }
}
