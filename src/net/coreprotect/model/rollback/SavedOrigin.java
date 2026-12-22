package net.coreprotect.model.rollback;

import java.lang.ref.WeakReference;
import java.util.Objects;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.hikari.HikariDataSource;
import net.coreprotect.services.CoreProtectRuntime;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class SavedOrigin {
    private final Object senderKey;
    private final String senderName;
    private final WeakReference<Player> playerRef;
    private final boolean wasOnlineAtCapture;
    private final long storeGeneration;
    private final boolean serverRunningAtCapture;
    private final CoreProtectRuntime capturedRuntime;
    private final boolean runtimeActiveAtCapture;
    private final long runtimeFenceGeneration;
    private final Object runtimeDatabaseHandle;
    private final Config configSnapshot;
    private final DatabaseType databaseType;
    private final String tablePrefix;
    private final HikariDataSource pool;
    private final String sqliteFile;
    private final String duckdbFile;

    private SavedOrigin(
        Object senderKey,
        String senderName,
        WeakReference<Player> playerRef,
        boolean wasOnlineAtCapture,
        long storeGeneration,
        boolean serverRunningAtCapture,
        CoreProtectRuntime capturedRuntime,
        boolean runtimeActiveAtCapture,
        long runtimeFenceGeneration,
        Object runtimeDatabaseHandle,
        Config configSnapshot,
        DatabaseType databaseType,
        String tablePrefix,
        HikariDataSource pool,
        String sqliteFile,
        String duckdbFile
    ) {
        this.senderKey = senderKey;
        this.senderName = senderName;
        this.playerRef = playerRef;
        this.wasOnlineAtCapture = wasOnlineAtCapture;
        this.storeGeneration = storeGeneration;
        this.serverRunningAtCapture = serverRunningAtCapture;
        this.capturedRuntime = capturedRuntime;
        this.runtimeActiveAtCapture = runtimeActiveAtCapture;
        this.runtimeFenceGeneration = runtimeFenceGeneration;
        this.runtimeDatabaseHandle = runtimeDatabaseHandle;
        this.configSnapshot = configSnapshot;
        this.databaseType = databaseType;
        this.tablePrefix = tablePrefix;
        this.pool = pool;
        this.sqliteFile = sqliteFile;
        this.duckdbFile = duckdbFile;
    }

    public static SavedOrigin capture(CommandSender sender, long storeGeneration) {
        Object key = senderKey(sender);
        String name = sender != null ? sender.getName() : null;
        WeakReference<Player> playerRef = sender instanceof Player ? new WeakReference<>((Player)sender) : null;
        boolean online = sender instanceof Player && ((Player)sender).isOnline();
        CoreProtectRuntime runtime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        boolean runtimeActive = runtime != null && !runtime.isShuttingDown() && !runtime.isAdmissionClosed();
        long fenceGeneration = runtime != null ? runtime.databaseFenceGeneration() : 0L;
        Object dbHandle = runtime != null ? runtime.databaseHandle() : null;
        return new SavedOrigin(
            key,
            name,
            playerRef,
            online,
            storeGeneration,
            ConfigHandler.serverRunning,
            runtime,
            runtimeActive,
            fenceGeneration,
            dbHandle,
            Config.getGlobal(),
            ConfigHandler.databaseType,
            ConfigHandler.prefix,
            ConfigHandler.hikariDataSource,
            ConfigHandler.sqlite,
            ConfigHandler.duckdb
        );
    }

    public Object senderKey() {
        return this.senderKey;
    }

    public String senderName() {
        return this.senderName;
    }

    public boolean isCurrent(CommandSender sender, SavedRollbackStore store) {
        if (sender == null || store == null || store.generation() != this.storeGeneration) {
            return false;
        }

        if (isRuntimeFenceBroken()) {
            return false;
        }

        if (this.serverRunningAtCapture && !ConfigHandler.serverRunning) {
            return false;
        }

        CoreProtectRuntime currentRuntime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        if (this.capturedRuntime != null) {
            if (currentRuntime != this.capturedRuntime) {
                return false;
            }

            if (this.runtimeActiveAtCapture && (this.capturedRuntime.isShuttingDown() || this.capturedRuntime.isAdmissionClosed())) {
                return false;
            }

            if (this.capturedRuntime.databaseFenceGeneration() != this.runtimeFenceGeneration
                || this.capturedRuntime.databaseHandle() != this.runtimeDatabaseHandle) {
                return false;
            }
        } else if (currentRuntime != null && (currentRuntime.isShuttingDown() || currentRuntime.isAdmissionClosed())) {
            return false;
        }

        return Config.getGlobal() == this.configSnapshot
                && ConfigHandler.databaseType == this.databaseType
                && Objects.equals(ConfigHandler.prefix, this.tablePrefix)
                && ConfigHandler.hikariDataSource == this.pool
                && Objects.equals(ConfigHandler.sqlite, this.sqliteFile)
                && Objects.equals(ConfigHandler.duckdb, this.duckdbFile)
            ? this.matchesSender(sender)
            : false;
    }

    public static boolean isRuntimeFenceBroken() {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning || ConfigHandler.purgeRunning || Consumer.isDatabaseReloadRunning()) {
            return true;
        }

        if (!CoreProtectRuntime.hasBoundActiveRuntime()) {
            return false;
        }

        CoreProtectRuntime runtime = CoreProtectRuntime.active();
        return runtime.isShuttingDown() || runtime.isAdmissionClosed();
    }

    private boolean matchesSender(CommandSender sender) {
        if (this.senderKey instanceof SavedOrigin.PlayerConnectionKey) {
            if (!(sender instanceof Player)) {
                return false;
            }

            Player player = (Player)sender;
            return this.playerRef != null && this.playerRef.get() == player ? !this.wasOnlineAtCapture || player.isOnline() : false;
        } else if (this.senderKey instanceof SavedOrigin.BlockSenderKey) {
            return !(sender instanceof BlockCommandSender) ? false : Objects.equals(this.senderKey, senderKey(sender));
        } else {
            return !(sender instanceof Player) && !(sender instanceof BlockCommandSender) ? Objects.equals(this.senderKey, senderName(sender)) : false;
        }
    }

    public static Object senderKey(CommandSender sender) {
        if (sender == null) {
            return null;
        }

        if (sender instanceof Player) {
            return new SavedOrigin.PlayerConnectionKey((Player)sender);
        }

        if (sender instanceof BlockCommandSender) {
            Block block = ((BlockCommandSender)sender).getBlock();
            if (block != null) {
                World world = block.getWorld();
                Object worldKey = world != null
                    ? (world.getUID() != null ? world.getUID() : (world.getName() != null ? world.getName() : new SavedOrigin.IdentityKey(world)))
                    : null;
                return new SavedOrigin.BlockSenderKey(worldKey, block.getX(), block.getY(), block.getZ());
            }
        }

        return senderName(sender);
    }

    private static String senderName(CommandSender sender) {
        String name = sender.getName();
        return name == null ? "" : name;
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

            if (!(obj instanceof SavedOrigin.BlockSenderKey)) {
                return false;
            }

            SavedOrigin.BlockSenderKey other = (SavedOrigin.BlockSenderKey)obj;
            return this.x == other.x && this.y == other.y && this.z == other.z && Objects.equals(this.worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.worldKey, this.x, this.y, this.z);
        }
    }

    private static final class IdentityKey {
        private final Object target;
        private final int hash;

        private IdentityKey(Object target) {
            this.target = target;
            this.hash = System.identityHashCode(target);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof SavedOrigin.IdentityKey && this.target == ((SavedOrigin.IdentityKey)obj).target;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    public static final class PlayerConnectionKey {
        private final WeakReference<Player> playerRef;
        private final int identityHash;

        public PlayerConnectionKey(Player player) {
            this.playerRef = new WeakReference<>(player);
            this.identityHash = System.identityHashCode(player);
        }

        public boolean isCleared() {
            return this.playerRef.get() == null;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof SavedOrigin.PlayerConnectionKey)) {
                return false;
            }

            Player self = this.playerRef.get();
            Player other = ((SavedOrigin.PlayerConnectionKey)obj).playerRef.get();
            return self != null && self == other;
        }

        @Override
        public int hashCode() {
            return this.identityHash;
        }
    }
}
