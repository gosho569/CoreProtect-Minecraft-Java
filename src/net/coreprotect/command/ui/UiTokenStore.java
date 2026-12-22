package net.coreprotect.command.ui;

import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.entity.Player;

public final class UiTokenStore {
    public static final long TOKEN_TTL_MILLIS = 60000L;
    private static final int MAX_TOKENS = 4096;
    private static final ConcurrentHashMap<String, UiTokenStore.TokenEntry> TOKENS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, AtomicLong> LATEST_REQUEST_SEQ = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, UUID> NAME_TO_UUID = new ConcurrentHashMap<>();

    private UiTokenStore() {
    }

    public static String issueToken(Player player) {
        return issueToken(player, "");
    }

    public static String issueToken(Player player, String scope) {
        if (player == null) {
            return null;
        }

        UUID uuid = player.getUniqueId();
        if (uuid == null) {
            return null;
        }

        SenderConnection connection = Util.captureSenderConnection(player);
        if (!connection.isConnected()) {
            return null;
        }

        long now = System.currentTimeMillis();
        pruneExpired(now);
        enforceCapacity();
        String name = player.getName();
        if (name != null && !name.isEmpty()) {
            NAME_TO_UUID.put(name.toLowerCase(Locale.ROOT), uuid);
        }

        String token = UUID.randomUUID().toString();
        long generation = ConfigHandler.savedRollbackStore().generation();
        String safeScope = scope == null ? "" : scope;
        TOKENS.put(token, new UiTokenStore.TokenEntry(uuid, connection, generation, safeScope, now + 60000L));
        return token;
    }

    public static boolean consumeToken(Player player, String token) {
        return consumeToken(player, token, null);
    }

    public static boolean consumeToken(Player player, String token, String expectedScope) {
        if (player != null && token != null && !token.isEmpty()) {
            UUID uuid = player.getUniqueId();
            if (uuid == null) {
                return false;
            } else {
                UiTokenStore.TokenEntry entry = TOKENS.get(token);
                if (entry == null) {
                    return false;
                } else {
                    long now = System.currentTimeMillis();
                    if (entry.isExpired(now)) {
                        TOKENS.remove(token, entry);
                        return false;
                    } else if (!entry.playerUuid.equals(uuid)) {
                        return false;
                    } else if (expectedScope != null && !expectedScope.equals(entry.scope)) {
                        return false;
                    } else if (!TOKENS.remove(token, entry)) {
                        return false;
                    } else {
                        return !entry.connection.isConnected() ? false : entry.rollbackGeneration == ConfigHandler.savedRollbackStore().generation();
                    }
                }
            }
        } else {
            return false;
        }
    }

    public static long nextRequestSeq(Player player) {
        if (player != null && player.getUniqueId() != null) {
            UUID uuid = player.getUniqueId();
            String name = player.getName();
            if (name != null && !name.isEmpty()) {
                NAME_TO_UUID.put(name.toLowerCase(Locale.ROOT), uuid);
            }

            AtomicLong counter = LATEST_REQUEST_SEQ.computeIfAbsent(uuid, ignored -> new AtomicLong(0L));
            return counter.incrementAndGet();
        } else {
            return 0L;
        }
    }

    public static long currentRequestSeq(Player player) {
        if (player != null && player.getUniqueId() != null) {
            AtomicLong counter = LATEST_REQUEST_SEQ.get(player.getUniqueId());
            return counter == null ? 0L : counter.get();
        } else {
            return 0L;
        }
    }

    public static boolean isLatestRequest(Player player, long requestSeq) {
        if (player != null && player.getUniqueId() != null && requestSeq > 0L) {
            AtomicLong counter = LATEST_REQUEST_SEQ.get(player.getUniqueId());
            return counter != null && counter.get() == requestSeq;
        } else {
            return false;
        }
    }

    public static void clearPlayer(Player player) {
        if (player != null) {
            String name = player.getName();
            if (name != null && !name.isEmpty()) {
                NAME_TO_UUID.remove(name.toLowerCase(Locale.ROOT));
            }

            clearUuid(player.getUniqueId());
        }
    }

    public static void clearPlayer(String playerName) {
        if (playerName != null && !playerName.isEmpty()) {
            UUID uuid = NAME_TO_UUID.remove(playerName.toLowerCase(Locale.ROOT));
            clearUuid(uuid);
        }
    }

    public static void clearAll() {
        TOKENS.clear();
        LATEST_REQUEST_SEQ.clear();
        NAME_TO_UUID.clear();
    }

    private static void clearUuid(UUID uuid) {
        if (uuid != null) {
            LATEST_REQUEST_SEQ.remove(uuid);
            Iterator<Entry<String, UiTokenStore.TokenEntry>> it = TOKENS.entrySet().iterator();

            while (it.hasNext()) {
                Entry<String, UiTokenStore.TokenEntry> entry = it.next();
                if (uuid.equals(entry.getValue().playerUuid)) {
                    it.remove();
                }
            }
        }
    }

    private static void pruneExpired(long now) {
        Iterator<Entry<String, UiTokenStore.TokenEntry>> it = TOKENS.entrySet().iterator();

        while (it.hasNext()) {
            if (it.next().getValue().isExpired(now)) {
                it.remove();
            }
        }
    }

    private static void enforceCapacity() {
        int excess = TOKENS.size() - 4096 + 1;
        if (excess > 0) {
            for (Iterator<String> keys = TOKENS.keySet().iterator(); excess > 0 && keys.hasNext(); excess--) {
                keys.next();
                keys.remove();
            }
        }
    }

    private static final class TokenEntry {
        private final UUID playerUuid;
        private final SenderConnection connection;
        private final long rollbackGeneration;
        private final String scope;
        private final long expiresAtMillis;

        private TokenEntry(UUID playerUuid, SenderConnection connection, long rollbackGeneration, String scope, long expiresAtMillis) {
            this.playerUuid = playerUuid;
            this.connection = connection;
            this.rollbackGeneration = rollbackGeneration;
            this.scope = scope;
            this.expiresAtMillis = expiresAtMillis;
        }

        private boolean isExpired(long now) {
            return now >= this.expiresAtMillis;
        }
    }
}
