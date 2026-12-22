package net.coreprotect.command;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import net.coreprotect.config.ConfigHandler;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class CommandThrottle {
    public static final long LOOKUP_MILLIS = 100L;
    public static final long LOOKUP_COMMAND_MILLIS = 50L;
    public static final long TELEPORT_MILLIS = 500L;
    public static final int PRUNE_THRESHOLD = 64;
    public static final long DEFAULT_MAX_IDLE_NANOS = TimeUnit.SECONDS.toNanos(60L);
    private static final Map<Object, CommandThrottle.Entry> LOOKUP = new ConcurrentHashMap<>();
    private static final Map<Object, CommandThrottle.Entry> TELEPORT = new ConcurrentHashMap<>();
    private static volatile LongSupplier nanoTimeSupplier = System::nanoTime;

    private CommandThrottle() {
    }

    public static CommandThrottle.Claim tryAcquire(CommandSender sender, long cooldownMillis) {
        return tryAcquireInternal(LOOKUP, key(sender), cooldownMillis);
    }

    public static CommandThrottle.Claim tryAcquire(String identity, long cooldownMillis) {
        return tryAcquireInternal(LOOKUP, identity, cooldownMillis);
    }

    public static CommandThrottle.Claim tryAcquireTeleport(CommandSender sender) {
        return tryAcquireTeleport(sender, 500L);
    }

    public static CommandThrottle.Claim tryAcquireTeleport(CommandSender sender, long cooldownMillis) {
        return tryAcquireInternal(TELEPORT, key(sender), cooldownMillis);
    }

    public static CommandThrottle.Claim tryAcquire(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        Objects.requireNonNull(throttleMap, "throttleMap");
        Objects.requireNonNull(identity, "identity");
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (throttleMap) {
            long nowMillis = System.currentTimeMillis();
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (throttleMap.size() >= 64) {
                pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }

            Object[] state = throttleMap.get(identity);
            if (isEntryThrottled(state, clampedCooldownMillis, cooldownNanos, nowMillis, nowNanos)) {
                return null;
            }

            Object[] active = new Object[]{Boolean.TRUE, nowMillis, nowNanos, cooldownNanos};
            throttleMap.put(identity, active);
            return new CommandThrottle.Claim(throttleMap, identity, active, cooldownNanos);
        }
    }

    public static boolean isThrottled(CommandSender sender, long cooldownMillis) {
        return isThrottledInternal(LOOKUP, key(sender), cooldownMillis);
    }

    public static boolean isThrottled(String identity, long cooldownMillis) {
        return isThrottledInternal(LOOKUP, identity, cooldownMillis);
    }

    public static boolean isTeleportThrottled(CommandSender sender, long cooldownMillis) {
        return isThrottledInternal(TELEPORT, key(sender), cooldownMillis);
    }

    public static boolean isTeleportThrottled(String identity, long cooldownMillis) {
        return isThrottledInternal(TELEPORT, identity, cooldownMillis);
    }

    public static boolean isThrottled(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        if (throttleMap != null && identity != null) {
            long clampedCooldownMillis = Math.max(0L, cooldownMillis);
            long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
            synchronized (throttleMap) {
                Object[] state = throttleMap.get(identity);
                return isEntryThrottled(state, clampedCooldownMillis, cooldownNanos, System.currentTimeMillis(), nanoTimeSupplier.getAsLong());
            }
        } else {
            return false;
        }
    }

    public static void recordTeleport(String identity) {
        recordCompletionInternal(TELEPORT, identity, TimeUnit.MILLISECONDS.toNanos(500L));
    }

    public static void recordCompletion(Map<String, Object[]> throttleMap, String identity, long cooldownNanos) {
        if (throttleMap != null && identity != null) {
            synchronized (throttleMap) {
                long nowMillis = System.currentTimeMillis();
                long nowNanos = nanoTimeSupplier.getAsLong();
                if (throttleMap.size() >= 64) {
                    pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
                }

                throttleMap.put(identity, new Object[]{Boolean.FALSE, nowMillis, nowNanos, Math.max(0L, cooldownNanos)});
            }
        }
    }

    public static void clearConnection(Player player) {
        if (player != null) {
            CommandThrottle.ConnectionKey key = new CommandThrottle.ConnectionKey(player);
            synchronized (LOOKUP) {
                LOOKUP.remove(key);
            }

            synchronized (TELEPORT) {
                TELEPORT.remove(key);
            }
        }
    }

    public static void forgetSender(CommandSender sender) {
        Object key = key(sender);
        if (key != null) {
            synchronized (LOOKUP) {
                LOOKUP.remove(key);
            }

            synchronized (TELEPORT) {
                TELEPORT.remove(key);
            }
        }
    }

    public static void forgetPlayer(String identity) {
        if (identity != null) {
            synchronized (LOOKUP) {
                LOOKUP.remove(identity);
            }

            synchronized (TELEPORT) {
                TELEPORT.remove(identity);
            }

            Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
            if (lookupMap != null) {
                synchronized (lookupMap) {
                    lookupMap.remove(identity);
                }
            }

            Map<String, Object[]> teleportMap = ConfigHandler.teleportThrottle;
            if (teleportMap != null) {
                synchronized (teleportMap) {
                    teleportMap.remove(identity);
                }
            }
        }
    }

    public static void pruneExpired(long idleThresholdNanos) {
        long clampedThreshold = Math.max(0L, idleThresholdNanos);
        long nowNanos = nanoTimeSupplier.getAsLong();
        synchronized (LOOKUP) {
            pruneExpiredLocked(LOOKUP, nowNanos, clampedThreshold);
        }

        synchronized (TELEPORT) {
            pruneExpiredLocked(TELEPORT, nowNanos, clampedThreshold);
        }

        pruneExpired(ConfigHandler.lookupThrottle, clampedThreshold);
        pruneExpired(ConfigHandler.teleportThrottle, clampedThreshold);
    }

    public static void pruneExpired(Map<String, Object[]> throttleMap, long idleThresholdNanos) {
        if (throttleMap != null) {
            synchronized (throttleMap) {
                pruneExpiredLocked(throttleMap, System.currentTimeMillis(), nanoTimeSupplier.getAsLong(), Math.max(0L, idleThresholdNanos));
            }
        }
    }

    public static void clearLookup() {
        synchronized (LOOKUP) {
            LOOKUP.clear();
        }

        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.clear();
            }
        }
    }

    public static void clear() {
        synchronized (LOOKUP) {
            LOOKUP.clear();
        }

        synchronized (TELEPORT) {
            TELEPORT.clear();
        }

        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.clear();
            }
        }

        Map<String, Object[]> teleportMap = ConfigHandler.teleportThrottle;
        if (teleportMap != null) {
            synchronized (teleportMap) {
                teleportMap.clear();
            }
        }
    }

    public static void setNanoTimeSupplierForTesting(LongSupplier supplier) {
        nanoTimeSupplier = supplier != null ? supplier : System::nanoTime;
    }

    public static void resetNanoTimeSupplierForTesting() {
        nanoTimeSupplier = System::nanoTime;
    }

    public static int lookupSizeForTesting() {
        synchronized (LOOKUP) {
            return LOOKUP.size();
        }
    }

    public static int teleportSizeForTesting() {
        synchronized (TELEPORT) {
            return TELEPORT.size();
        }
    }

    public static boolean isLookupActiveForTesting(CommandSender sender) {
        return isActiveInternal(LOOKUP, key(sender));
    }

    public static boolean isLookupActiveForTesting(String identity) {
        return isActiveInternal(LOOKUP, identity);
    }

    public static boolean hasLookupEntryForTesting(CommandSender sender) {
        return hasEntryInternal(LOOKUP, key(sender));
    }

    public static boolean hasLookupEntryForTesting(String identity) {
        return hasEntryInternal(LOOKUP, identity);
    }

    public static boolean hasTeleportEntryForTesting(CommandSender sender) {
        return hasEntryInternal(TELEPORT, key(sender));
    }

    public static boolean hasTeleportEntryForTesting(String identity) {
        return hasEntryInternal(TELEPORT, identity);
    }

    private static boolean isActiveInternal(Map<Object, CommandThrottle.Entry> entries, Object key) {
        if (key == null) {
            return false;
        }

        synchronized (entries) {
            CommandThrottle.Entry entry = entries.get(key);
            return entry != null && entry.active;
        }
    }

    private static boolean hasEntryInternal(Map<Object, CommandThrottle.Entry> entries, Object key) {
        if (key == null) {
            return false;
        }

        synchronized (entries) {
            return entries.containsKey(key);
        }
    }

    private static CommandThrottle.Claim tryAcquireInternal(Map<Object, CommandThrottle.Entry> entries, Object key, long cooldownMillis) {
        if (key == null) {
            return null;
        }

        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (entries) {
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (entries.size() >= 64) {
                pruneExpiredLocked(entries, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }

            CommandThrottle.Entry existing = entries.get(key);
            if (isEntryThrottledLocked(existing, clampedCooldownMillis, cooldownNanos, nowNanos)) {
                return null;
            }

            CommandThrottle.Entry created = new CommandThrottle.Entry(true, nowNanos, cooldownNanos);
            entries.put(key, created);
            return new CommandThrottle.Claim(entries, key, created, cooldownNanos);
        }
    }

    private static boolean isThrottledInternal(Map<Object, CommandThrottle.Entry> entries, Object key, long cooldownMillis) {
        if (key == null) {
            return false;
        }

        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (entries) {
            CommandThrottle.Entry existing = entries.get(key);
            return isEntryThrottledLocked(existing, clampedCooldownMillis, cooldownNanos, nanoTimeSupplier.getAsLong());
        }
    }

    private static void recordCompletionInternal(Map<Object, CommandThrottle.Entry> entries, Object key, long cooldownNanos) {
        if (key != null) {
            synchronized (entries) {
                long nowNanos = nanoTimeSupplier.getAsLong();
                if (entries.size() >= 64) {
                    pruneExpiredLocked(entries, nowNanos, DEFAULT_MAX_IDLE_NANOS);
                }

                entries.put(key, new CommandThrottle.Entry(false, nowNanos, Math.max(0L, cooldownNanos)));
            }
        }
    }

    private static boolean isEntryThrottledLocked(CommandThrottle.Entry entry, long cooldownMillis, long cooldownNanos, long nowNanos) {
        if (entry == null) {
            return false;
        } else if (entry.active) {
            return true;
        } else {
            return cooldownMillis <= 0L ? false : nowNanos - entry.updatedAtNanos < cooldownNanos;
        }
    }

    private static void pruneExpiredLocked(Map<Object, CommandThrottle.Entry> entries, long nowNanos, long idleThresholdNanos) {
        entries.entrySet().removeIf(mapEntry -> {
            CommandThrottle.Entry entry = mapEntry.getValue();
            if (entry == null) {
                return true;
            }

            if (entry.active) {
                return false;
            }

            long retentionNanos = Math.max(entry.cooldownNanos, idleThresholdNanos);
            return nowNanos - entry.updatedAtNanos >= retentionNanos;
        });
    }

    private static Object key(CommandSender sender) {
        if (sender == null) {
            return null;
        }

        if (sender instanceof Player) {
            return new CommandThrottle.ConnectionKey((Player)sender);
        }

        if (sender instanceof BlockCommandSender) {
            Block block = ((BlockCommandSender)sender).getBlock();
            if (block != null) {
                World world = block.getWorld();
                Object worldKey = world != null ? (world.getUID() != null ? world.getUID() : world.getName()) : null;
                return new CommandThrottle.BlockSenderKey(worldKey, block.getX(), block.getY(), block.getZ());
            }
        }

        String name = sender.getName();
        return name == null ? "" : name;
    }

    private static boolean isEntryThrottled(Object[] state, long cooldownMillis, long cooldownNanos, long nowMillis, long nowNanos) {
        if (state == null || state.length == 0) {
            return false;
        } else if (Boolean.TRUE.equals(state[0])) {
            return true;
        } else if (cooldownMillis <= 0L) {
            return false;
        } else if (state.length >= 3 && state[2] instanceof Long) {
            return nowNanos - (Long)state[2] < cooldownNanos;
        } else {
            return state.length >= 2 && state[1] instanceof Long ? nowMillis - (Long)state[1] < cooldownMillis : false;
        }
    }

    private static void pruneExpiredLocked(Map<String, Object[]> throttleMap, long nowMillis, long nowNanos, long idleThresholdNanos) {
        long idleThresholdMillis = TimeUnit.NANOSECONDS.toMillis(idleThresholdNanos);
        throttleMap.entrySet().removeIf(entry -> {
            Object[] state = entry.getValue();
            if (state == null || state.length < 2) {
                return true;
            } else if (Boolean.TRUE.equals(state[0])) {
                return false;
            } else if (state.length >= 3 && state[2] instanceof Long) {
                long entryCooldownNanos = state.length >= 4 && state[3] instanceof Long ? (Long)state[3] : 0L;
                long retentionNanos = Math.max(entryCooldownNanos, idleThresholdNanos);
                return nowNanos - (Long)state[2] >= retentionNanos;
            } else {
                return !(state[1] instanceof Long) ? true : nowMillis - (Long)state[1] > idleThresholdMillis;
            }
        });
    }

    private static final class BlockSenderKey {
        private final Object worldKey;
        private final int x;
        private final int y;
        private final int z;

        private BlockSenderKey(Object worldKey, int x, int y, int z) {
            this.worldKey = worldKey;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof CommandThrottle.BlockSenderKey)) {
                return false;
            }

            CommandThrottle.BlockSenderKey other = (CommandThrottle.BlockSenderKey)obj;
            return this.x == other.x && this.y == other.y && this.z == other.z && Objects.equals(this.worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.worldKey, this.x, this.y, this.z);
        }
    }

    public static final class Claim implements AutoCloseable {
        private final Map<Object, CommandThrottle.Entry> entries;
        private final Object key;
        private final CommandThrottle.Entry entry;
        private final Map<String, Object[]> throttleMap;
        private final String identity;
        private final Object[] legacyEntry;
        private final long cooldownNanos;

        private Claim(Map<Object, CommandThrottle.Entry> entries, Object key, CommandThrottle.Entry entry, long cooldownNanos) {
            this.entries = entries;
            this.key = key;
            this.entry = entry;
            this.throttleMap = null;
            this.identity = null;
            this.legacyEntry = null;
            this.cooldownNanos = cooldownNanos;
        }

        private Claim(Map<String, Object[]> throttleMap, String identity, Object[] legacyEntry, long cooldownNanos) {
            this.entries = null;
            this.key = null;
            this.entry = null;
            this.throttleMap = throttleMap;
            this.identity = identity;
            this.legacyEntry = legacyEntry;
            this.cooldownNanos = cooldownNanos;
        }

        public boolean isCurrent() {
            if (this.entries != null) {
                synchronized (this.entries) {
                    return this.entries.get(this.key) == this.entry;
                }
            } else {
                synchronized (this.throttleMap) {
                    return this.throttleMap.get(this.identity) == this.legacyEntry;
                }
            }
        }

        public void cancel() {
            if (this.entries != null) {
                synchronized (this.entries) {
                    if (this.entries.get(this.key) == this.entry && this.entry.active) {
                        this.entries.remove(this.key);
                    }
                }
            } else {
                synchronized (this.throttleMap) {
                    if (this.throttleMap.get(this.identity) == this.legacyEntry && Boolean.TRUE.equals(this.legacyEntry[0])) {
                        this.throttleMap.remove(this.identity);
                    }
                }
            }
        }

        @Override
        public void close() {
            if (this.entries != null) {
                synchronized (this.entries) {
                    if (this.entries.get(this.key) == this.entry && this.entry.active) {
                        long nowNanos = CommandThrottle.nanoTimeSupplier.getAsLong();
                        this.entry.active = false;
                        this.entry.updatedAtNanos = nowNanos;
                        this.entry.cooldownNanos = this.cooldownNanos;
                        if (this.entries.size() >= 64) {
                            CommandThrottle.pruneExpiredLocked(this.entries, nowNanos, CommandThrottle.DEFAULT_MAX_IDLE_NANOS);
                        }
                    }
                }
            } else {
                synchronized (this.throttleMap) {
                    if (this.throttleMap.get(this.identity) == this.legacyEntry && Boolean.TRUE.equals(this.legacyEntry[0])) {
                        long nowMillis = System.currentTimeMillis();
                        long nowNanos = CommandThrottle.nanoTimeSupplier.getAsLong();
                        this.throttleMap.put(this.identity, new Object[]{Boolean.FALSE, nowMillis, nowNanos, this.cooldownNanos});
                        if (this.throttleMap.size() >= 64) {
                            CommandThrottle.pruneExpiredLocked(this.throttleMap, nowMillis, nowNanos, CommandThrottle.DEFAULT_MAX_IDLE_NANOS);
                        }
                    }
                }
            }
        }
    }

    private static final class ConnectionKey {
        private final Player player;

        private ConnectionKey(Player player) {
            this.player = player;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            } else {
                return !(obj instanceof CommandThrottle.ConnectionKey) ? false : this.player == ((CommandThrottle.ConnectionKey)obj).player;
            }
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this.player);
        }
    }

    private static final class Entry {
        private boolean active;
        private long updatedAtNanos;
        private long cooldownNanos;

        private Entry(boolean active, long updatedAtNanos, long cooldownNanos) {
            this.active = active;
            this.updatedAtNanos = updatedAtNanos;
            this.cooldownNanos = cooldownNanos;
        }
    }
}
