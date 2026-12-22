package net.coreprotect.consumer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryRollbackUpdateQueue extends InMemoryBatchQueue<RollbackUpdateEntry> implements RollbackUpdateQueue {
    private final Object lock = new Object();
    private final Set<RollbackUpdateEntry> outstanding = ConcurrentHashMap.newKeySet();

    @Override
    public void enqueue(RollbackUpdateEntry entry) {
        this.enqueueIfAbsent(entry);
    }

    boolean enqueueIfAbsent(RollbackUpdateEntry entry) {
        RollbackUpdateEntry valid = Objects.requireNonNull(entry, "entry");
        synchronized (this.lock) {
            if (!valid.isTerminal() && this.outstanding.add(valid)) {
                super.enqueue(valid);
                return true;
            } else {
                return false;
            }
        }
    }

    boolean isOutstanding(RollbackUpdateEntry entry) {
        if (entry == null) {
            return false;
        }

        synchronized (this.lock) {
            return this.outstanding.contains(entry);
        }
    }

    @Override
    public void prepend(List<RollbackUpdateEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<RollbackUpdateEntry> valid = new ArrayList<>(entries.size());
        synchronized (this.lock) {
            for (RollbackUpdateEntry entry : entries) {
                RollbackUpdateEntry nonNull = Objects.requireNonNull(entry, "entry");
                if (!nonNull.isTerminal()) {
                    this.outstanding.add(nonNull);
                    valid.add(nonNull);
                }
            }

            if (!valid.isEmpty()) {
                super.prepend(valid);
            }
        }
    }

    @Override
    public int size() {
        synchronized (this.lock) {
            return super.size();
        }
    }

    @Override
    public int drainUpTo(List<RollbackUpdateEntry> target, int maxEntries) {
        synchronized (this.lock) {
            return super.drainUpTo(target, maxEntries);
        }
    }

    public boolean hasOutstandingUpdates() {
        synchronized (this.lock) {
            return !this.outstanding.isEmpty();
        }
    }

    @Override
    public void complete(List<RollbackUpdateEntry> entries) {
        for (RollbackUpdateEntry entry : this.markCompleted(entries)) {
            entry.complete();
        }
    }

    List<RollbackUpdateEntry> markCompleted(List<RollbackUpdateEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<RollbackUpdateEntry> toComplete = new ArrayList<>(entries.size());
        synchronized (this.lock) {
            for (RollbackUpdateEntry entry : entries) {
                if (entry != null) {
                    this.outstanding.remove(entry);
                    if (!entry.isTerminal()) {
                        entry.markTerminal();
                        toComplete.add(entry);
                    }
                }
            }

            return toComplete;
        }
    }

    @Override
    public void reject(RollbackUpdateEntry entry, Throwable reason) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(reason, "reason");
        if (this.markRejected(entry)) {
            entry.completeExceptionally(reason);
        }
    }

    boolean markRejected(RollbackUpdateEntry entry) {
        Objects.requireNonNull(entry, "entry");
        boolean shouldFail = false;
        synchronized (this.lock) {
            this.outstanding.remove(entry);
            if (!entry.isTerminal()) {
                entry.markTerminal();
                shouldFail = true;
            }

            return shouldFail;
        }
    }

    @Override
    public void reportPendingPersistence(Throwable reason) {
        Throwable failure = reason instanceof RollbackUpdateQueue.PersistencePendingException
            ? reason
            : new RollbackUpdateQueue.PersistencePendingException(reason);
        this.failAndDrain(failure);
    }

    @Override
    public void failPendingPublications(Throwable reason) {
        this.failAndDrain(failureOrDefault(reason));
    }

    static Throwable failureOrDefault(Throwable reason) {
        return reason != null
            ? reason
            : new RollbackUpdateQueue.PersistencePendingException(new IllegalStateException("CoreProtect persistence is unavailable"));
    }

    private void failAndDrain(Throwable failure) {
        for (RollbackUpdateEntry entry : this.drainPendingForFailure()) {
            entry.completeExceptionally(failure);
        }
    }

    List<RollbackUpdateEntry> drainPendingForFailure() {
        List<RollbackUpdateEntry> drained = new ArrayList<>();
        List<RollbackUpdateEntry> toFail = new ArrayList<>();
        synchronized (this.lock) {
            super.drainUpTo(drained, Integer.MAX_VALUE);

            for (RollbackUpdateEntry entry : drained) {
                this.outstanding.remove(entry);
                if (!entry.isTerminal()) {
                    entry.markTerminal();
                    toFail.add(entry);
                }
            }

            for (RollbackUpdateEntry entry : this.outstanding) {
                if (!entry.isTerminal()) {
                    entry.markTerminal();
                    toFail.add(entry);
                }
            }

            this.outstanding.clear();
            return toFail;
        }
    }

    @Override
    public void clear() {
        synchronized (this.lock) {
            super.clear();
            this.outstanding.clear();
        }
    }
}
