package net.coreprotect.consumer;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

public class InMemoryBatchQueue<T> implements BatchQueue<T> {
    private final ConcurrentLinkedDeque<T> queue = new ConcurrentLinkedDeque<>();
    private final AtomicInteger size = new AtomicInteger(0);

    @Override
    public void enqueue(T entry) {
        T value = Objects.requireNonNull(entry, "entry");
        this.size.incrementAndGet();
        this.queue.addLast(value);
    }

    @Override
    public void prepend(List<T> entries) {
        Objects.requireNonNull(entries, "entries");

        for (int index = entries.size() - 1; index >= 0; index--) {
            Objects.requireNonNull(entries.get(index), "entry");
        }

        for (int index = entries.size() - 1; index >= 0; index--) {
            T value = entries.get(index);
            this.size.incrementAndGet();
            this.queue.addFirst(value);
        }
    }

    @Override
    public int size() {
        return this.size.get();
    }

    @Override
    public int drainUpTo(List<T> target, int maxEntries) {
        Objects.requireNonNull(target, "target");
        if (maxEntries <= 0) {
            return 0;
        }

        int drained;
        for (drained = 0; drained < maxEntries; drained++) {
            T entry = this.queue.pollFirst();
            if (entry == null) {
                break;
            }

            target.add(entry);
        }

        if (drained > 0) {
            this.size.addAndGet(-drained);
        }

        return drained;
    }

    public void clear() {
        int removed = 0;

        while (this.queue.pollFirst() != null) {
            removed++;
        }

        if (removed > 0) {
            this.size.addAndGet(-removed);
        }
    }
}
