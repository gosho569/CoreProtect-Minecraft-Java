package net.coreprotect.consumer;

import java.util.Objects;
import java.util.UUID;

public final class ConsumerRecord implements BatchEntry {
    private final UUID storageToken;
    private final int id;
    private final Object[] data;
    private final String[] user;
    private final Object object;

    public ConsumerRecord(int id, Object[] data, String[] user, Object object) {
        this(UUID.randomUUID(), id, data, user, object);
    }

    public ConsumerRecord(UUID storageToken, int id, Object[] data, String[] user, Object object) {
        this.storageToken = Objects.requireNonNull(storageToken, "storageToken");
        this.id = id;
        this.data = data;
        this.user = user;
        this.object = object;
    }

    @Override
    public UUID storageToken() {
        return this.storageToken;
    }

    public int id() {
        return this.id;
    }

    public Object[] data() {
        return this.data;
    }

    public String[] user() {
        return this.user;
    }

    public Object object() {
        return this.object;
    }

    public int action() {
        return this.data != null && this.data.length > 1 && this.data[1] instanceof Integer ? (Integer)this.data[1] : -1;
    }

    public ConsumerRecord withObject(Object nextObject) {
        return Objects.equals(this.object, nextObject) ? this : new ConsumerRecord(this.storageToken, this.id, this.data, this.user, nextObject);
    }
}
