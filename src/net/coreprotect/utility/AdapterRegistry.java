package net.coreprotect.utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class AdapterRegistry<T> {
    private final List<AdapterRegistry.Entry<T>> entries;
    private final Supplier<? extends T> fallback;

    private AdapterRegistry(List<AdapterRegistry.Entry<T>> entries, Supplier<? extends T> fallback) {
        this.entries = entries;
        this.fallback = fallback;
    }

    public static <T> AdapterRegistry.Builder<T> builder(Supplier<? extends T> fallback) {
        return new AdapterRegistry.Builder<>(Objects.requireNonNull(fallback, "fallback"));
    }

    public T resolve(int adapterVersion) {
        return this.resolve(MinecraftVersion.fromAdapterVersion(adapterVersion));
    }

    public T resolve(MinecraftVersion version) {
        MinecraftVersion resolved = version == null ? MinecraftVersion.UNKNOWN : version;

        for (AdapterRegistry.Entry<T> entry : this.entries) {
            if (resolved.compareTo(entry.minimumVersion) >= 0) {
                return (T)entry.factory.get();
            }
        }

        return (T)this.fallback.get();
    }

    public static final class Builder<T> {
        private final Supplier<? extends T> fallback;
        private final List<AdapterRegistry.Entry<T>> entries = new ArrayList<>();
        private final Set<MinecraftVersion> registeredVersions = new HashSet<>();

        private Builder(Supplier<? extends T> fallback) {
            this.fallback = fallback;
        }

        public AdapterRegistry.Builder<T> register(MinecraftVersion minimumVersion, Supplier<? extends T> factory) {
            Objects.requireNonNull(minimumVersion, "minimumVersion");
            Objects.requireNonNull(factory, "factory");
            if (minimumVersion.isUnknown()) {
                throw new IllegalArgumentException("minimumVersion must not be UNKNOWN");
            }

            if (!this.registeredVersions.add(minimumVersion)) {
                throw new IllegalArgumentException("Duplicate minimumVersion: " + minimumVersion);
            }

            this.entries.add(new AdapterRegistry.Entry<>(minimumVersion, factory));
            return this;
        }

        public AdapterRegistry<T> build() {
            List<AdapterRegistry.Entry<T>> sorted = new ArrayList<>(this.entries);
            sorted.sort((left, right) -> right.minimumVersion.compareTo(left.minimumVersion));
            return new AdapterRegistry<>(Collections.unmodifiableList(sorted), this.fallback);
        }
    }

    private static final class Entry<T> {
        private final MinecraftVersion minimumVersion;
        private final Supplier<? extends T> factory;

        private Entry(MinecraftVersion minimumVersion, Supplier<? extends T> factory) {
            this.minimumVersion = minimumVersion;
            this.factory = factory;
        }
    }
}
