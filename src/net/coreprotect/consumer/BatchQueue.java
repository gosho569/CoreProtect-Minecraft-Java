package net.coreprotect.consumer;

import java.util.List;

public interface BatchQueue<T> {
    void enqueue(T var1);

    void prepend(List<T> var1);

    int size();

    int drainUpTo(List<T> var1, int var2);
}
