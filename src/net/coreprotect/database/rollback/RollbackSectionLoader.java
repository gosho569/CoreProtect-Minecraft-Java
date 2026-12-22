package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

public final class RollbackSectionLoader implements AutoCloseable {
    private static final ConcurrentHashMap<RollbackSectionLoader.ChunkPinKey, AtomicInteger> GLOBAL_PINS = new ConcurrentHashMap<>();
    private final Plugin plugin;
    private final boolean folia;
    private final Set<RollbackSectionLoader.Pin> ownedPins = ConcurrentHashMap.newKeySet();
    private final Map<RollbackSectionLoader.ChunkPinKey, RollbackSectionLoader.Pin> prefetchPins = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    public RollbackSectionLoader(Plugin plugin) {
        this(plugin, ConfigHandler.isFolia);
    }

    RollbackSectionLoader(Plugin plugin, boolean folia) {
        this.plugin = plugin;
        this.folia = folia;
    }

    public RollbackSectionLoader.Pin pin(World world, int chunkX, int chunkZ) {
        if (world != null && !this.closed.get()) {
            RollbackSectionLoader.ChunkPinKey key = new RollbackSectionLoader.ChunkPinKey(world, chunkX, chunkZ);
            GLOBAL_PINS.compute(key, (ignored, count) -> {
                if (count == null) {
                    this.acquireTicket(world, chunkX, chunkZ);
                    return new AtomicInteger(1);
                } else {
                    count.incrementAndGet();
                    return (AtomicInteger)count;
                }
            });
            RollbackSectionLoader.Pin pin = new RollbackSectionLoader.Pin(this, key, world, chunkX, chunkZ);
            this.ownedPins.add(pin);
            if (this.closed.get()) {
                pin.close();
                return RollbackSectionLoader.Pin.NOOP;
            } else {
                return pin;
            }
        } else {
            return RollbackSectionLoader.Pin.NOOP;
        }
    }

    public RollbackSectionLoader.Pin prefetchAndPin(World world, int chunkX, int chunkZ) {
        if (world != null && !this.closed.get()) {
            RollbackSectionLoader.ChunkPinKey key = new RollbackSectionLoader.ChunkPinKey(world, chunkX, chunkZ);
            RollbackSectionLoader.Pin pin = this.prefetchPins.computeIfAbsent(key, ignored -> this.pin(world, chunkX, chunkZ));
            if (this.closed.get()) {
                this.prefetchPins.remove(key, pin);
                pin.close();
                return RollbackSectionLoader.Pin.NOOP;
            }

            if (PaperAdapter.ADAPTER != null) {
                try {
                    PaperAdapter.ADAPTER.prefetchChunk(world, chunkX, chunkZ);
                } catch (RuntimeException | LinkageError var7) {
                }
            }

            return pin;
        } else {
            return RollbackSectionLoader.Pin.NOOP;
        }
    }

    public void releasePrefetch(World world, int chunkX, int chunkZ) {
        if (world != null) {
            RollbackSectionLoader.ChunkPinKey key = new RollbackSectionLoader.ChunkPinKey(world, chunkX, chunkZ);
            RollbackSectionLoader.Pin pin = this.prefetchPins.remove(key);
            if (pin != null) {
                pin.close();
            }
        }
    }

    @Override
    public void close() {
        this.closed.set(true);
        this.prefetchPins.clear();

        for (RollbackSectionLoader.Pin pin : new ArrayList<>(this.ownedPins)) {
            pin.close();
        }
    }

    static int activePinCount(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return 0;
        }

        AtomicInteger count = GLOBAL_PINS.get(new RollbackSectionLoader.ChunkPinKey(world, chunkX, chunkZ));
        return count == null ? 0 : count.get();
    }

    static void clearPinsForTesting() {
        GLOBAL_PINS.clear();
    }

    private void release(RollbackSectionLoader.Pin pin) {
        this.ownedPins.remove(pin);
        GLOBAL_PINS.computeIfPresent(pin.key, (ignored, count) -> {
            if (count.decrementAndGet() <= 0) {
                this.releaseTicket(pin.world, pin.chunkX, pin.chunkZ);
                return null;
            } else {
                return (AtomicInteger)count;
            }
        });
    }

    private boolean isPluginEnabled() {
        if (this.plugin == null) {
            return false;
        }

        try {
            return this.plugin.isEnabled();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private void acquireTicket(World world, int chunkX, int chunkZ) {
        if (this.isPluginEnabled()) {
            if (this.folia && PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
                this.scheduleRegionTicketTask(world, chunkX, chunkZ, () -> this.safeAddTicket(world, chunkX, chunkZ));
            } else {
                this.safeAddTicket(world, chunkX, chunkZ);
            }
        }
    }

    private void releaseTicket(World world, int chunkX, int chunkZ) {
        if (this.isPluginEnabled()) {
            if (this.folia && PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
                this.scheduleRegionTicketTask(world, chunkX, chunkZ, () -> this.safeRemoveTicket(world, chunkX, chunkZ));
            } else {
                this.safeRemoveTicket(world, chunkX, chunkZ);
            }
        }
    }

    private void scheduleRegionTicketTask(World world, int chunkX, int chunkZ, Runnable task) {
        if (this.isPluginEnabled()) {
            try {
                Location chunkLocation = new Location(world, chunkX << 4, 0.0, chunkZ << 4);
                if (this.plugin instanceof CoreProtect) {
                    Scheduler.scheduleSyncDelayedTask((CoreProtect)this.plugin, task, chunkLocation, 0);
                } else if (PaperAdapter.ADAPTER != null) {
                    PaperAdapter.ADAPTER.scheduleSyncDelayedTask(this.plugin, task, null, chunkLocation, 0L);
                }
            } catch (RuntimeException | LinkageError var6) {
            }
        }
    }

    private void safeAddTicket(World world, int chunkX, int chunkZ) {
        if (this.isPluginEnabled()) {
            try {
                world.addPluginChunkTicket(chunkX, chunkZ, this.plugin);
            } catch (RuntimeException | LinkageError var5) {
            }
        }
    }

    private void safeRemoveTicket(World world, int chunkX, int chunkZ) {
        AtomicInteger activeCount = GLOBAL_PINS.get(new RollbackSectionLoader.ChunkPinKey(world, chunkX, chunkZ));
        if (this.isPluginEnabled() && (activeCount == null || activeCount.get() <= 0)) {
            try {
                world.removePluginChunkTicket(chunkX, chunkZ, this.plugin);
            } catch (RuntimeException | LinkageError var6) {
            }
        }
    }

    private static final class ChunkPinKey {
        private final Object worldKey;
        private final int chunkX;
        private final int chunkZ;

        private ChunkPinKey(World world, int chunkX, int chunkZ) {
            UUID uid = safeUid(world);
            this.worldKey = uid != null ? uid : new RollbackSectionLoader.IdentityWorldKey(world);
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
        }

        private static UUID safeUid(World world) {
            try {
                return world.getUID();
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof RollbackSectionLoader.ChunkPinKey)) {
                return false;
            }

            RollbackSectionLoader.ChunkPinKey other = (RollbackSectionLoader.ChunkPinKey)obj;
            return this.chunkX == other.chunkX && this.chunkZ == other.chunkZ && Objects.equals(this.worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.worldKey, this.chunkX, this.chunkZ);
        }
    }

    private static final class IdentityWorldKey {
        private final World world;
        private final int hash;

        private IdentityWorldKey(World world) {
            this.world = world;
            this.hash = System.identityHashCode(world);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof RollbackSectionLoader.IdentityWorldKey && this.world == ((RollbackSectionLoader.IdentityWorldKey)obj).world;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    public static final class Pin implements AutoCloseable {
        private static final RollbackSectionLoader.Pin NOOP = new RollbackSectionLoader.Pin();
        private final RollbackSectionLoader loader;
        private final RollbackSectionLoader.ChunkPinKey key;
        private final World world;
        private final int chunkX;
        private final int chunkZ;
        private final AtomicBoolean released;

        private Pin() {
            this.loader = null;
            this.key = null;
            this.world = null;
            this.chunkX = 0;
            this.chunkZ = 0;
            this.released = new AtomicBoolean(true);
        }

        private Pin(RollbackSectionLoader loader, RollbackSectionLoader.ChunkPinKey key, World world, int chunkX, int chunkZ) {
            this.loader = loader;
            this.key = key;
            this.world = world;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.released = new AtomicBoolean(false);
        }

        @Override
        public void close() {
            if (this.loader != null && this.released.compareAndSet(false, true)) {
                this.loader.release(this);
            }
        }
    }
}
