package net.coreprotect.config;

import java.io.BufferedReader;
import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.command.CommandHandler;
import net.coreprotect.command.CommandThrottle;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseFilesystemWarning;
import net.coreprotect.database.DatabaseMappingCache;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBNativeSupport;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.database.RelationalConsumerWriteBatch;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.Database.LockClaimOutcome;
import net.coreprotect.database.DatabaseMappingCache.TransactionStaging;
import net.coreprotect.database.RelationalDatabaseLock.DatabaseLockClaimException;
import net.coreprotect.database.RelationalDatabaseLock.DatabaseLockMissingRowException;
import net.coreprotect.database.RelationalDatabaseLock.DatabaseMigrationIncompleteException;
import net.coreprotect.database.clickhouse.ClickHouseConsumerWriteBatch;
import net.coreprotect.database.clickhouse.ClickHouseDatabase;
import net.coreprotect.database.clickhouse.ClickHouseJdbcConfig;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.hikari.HikariConfig;
import net.coreprotect.hikari.HikariDataSource;
import net.coreprotect.language.LanguageService;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.ListenerHandler;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.model.lookup.InspectSessionStore.InspectSession;
import net.coreprotect.model.lookup.LookupSessionStore.Session;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.patch.Patch;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.DonationKeyService;
import net.coreprotect.services.UpdateCheckService;
import net.coreprotect.spigot.SpigotAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.SystemUtils;
import net.coreprotect.utility.Throwables;
import net.coreprotect.utility.VersionUtils;
import net.coreprotect.utility.SystemUtils.ProcessorInfo;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

public class ConfigHandler {
    public static int SERVER_VERSION = 0;
    public static final int EDITION_VERSION = 2;
    public static final String EDITION_BRANCH = VersionUtils.getBranch();
    public static final String EDITION_NAME = VersionUtils.getPluginName();
    public static final String COMMUNITY_EDITION = "Community Edition";
    public static final String JAVA_VERSION = "11.0";
    public static final String MINECRAFT_VERSION = "1.16.5";
    public static final String PATCH_VERSION = "25.0";
    public static final String LATEST_VERSION = "26.4";
    private static final String DEFAULT_SQLITE_DATABASE = "database.db";
    private static final String DEFAULT_DUCKDB_DATABASE = "database.duckdb";
    private static final Pattern TABLE_PREFIX_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    public static String path = "plugins/CoreProtect/";
    public static String sqlite = "database.db";
    public static String duckdb = "database.duckdb";
    public static String duckdbMemoryLimit = "512MB";
    public static String duckdbMaxTempDirectorySize = "10GB";
    public static int duckdbThreads = 3;
    public static String host = "127.0.0.1";
    public static int port = 3306;
    public static String database = "database";
    public static String username = "root";
    public static String password = "";
    public static String prefix = "co_";
    public static String prefixConfig = "co_";
    public static int maximumPoolSize = 10;
    public static volatile int sqliteCheckpointIntervalSeconds = 30;
    public static DatabaseType databaseType = DatabaseType.SQLITE;
    public static final String BLACKLIST_COMMENT_SEPARATOR = ";";
    public static final String BLACKLIST_FILTER_SEPARATOR = "@";
    public static final String BLACKLIST_FILENAME = "blacklist.txt";
    public static HikariDataSource hikariDataSource = null;
    public static final ProcessorInfo processorInfo = SystemUtils.getProcessorInfo();
    public static final boolean isSpigot = VersionUtils.isSpigot();
    public static final boolean isPaper = VersionUtils.isPaper();
    public static final boolean isFolia = VersionUtils.isFolia();
    public static volatile boolean serverRunning = false;
    public static volatile boolean shutdownDrainRunning = false;
    public static volatile boolean converterRunning = false;
    public static volatile boolean purgeRunning = false;
    public static volatile boolean migrationRunning = false;
    public static volatile boolean pauseConsumer = false;
    public static volatile boolean worldeditEnabled = false;
    public static volatile boolean databaseReachable = true;
    public static volatile int worldId = 0;
    public static volatile int materialId = 0;
    public static volatile int blockdataId = 0;
    public static volatile int entityId = 0;
    public static volatile int artId = 0;
    public static final AtomicLong autoPurgeRowsPurged = new AtomicLong(0L);
    private static boolean duckDBFallbackAllowed = false;
    public static final int MAX_USER_CACHE_ENTRIES = 16384;
    private static final DatabaseMappingCache MAPPING_CACHE = Database.mappingCache();
    private static final ThreadLocal<Deque<ConfigHandler.ActiveMappingTransaction>> ACTIVE_MAPPING_TRANSACTIONS = new ThreadLocal<>();
    private static final Set<ConfigHandler.ActiveMappingTransaction> OPEN_MAPPING_TRANSACTIONS = Collections.newSetFromMap(new IdentityHashMap<>());
    public static volatile Map<String, Integer> worlds = syncMap();
    public static volatile Map<Integer, String> worldsReversed = syncMap();
    public static volatile Map<String, Integer> materials = syncMap();
    public static volatile Map<Integer, String> materialsReversed = syncMap();
    public static volatile Map<String, Integer> blockdata = syncTrackedLruMap(16384);
    public static volatile Map<Integer, String> blockdataReversed = syncTrackedLruMap(16384);
    public static volatile Map<String, Integer> entities = syncMap();
    public static volatile Map<Integer, String> entitiesReversed = syncMap();
    public static volatile Map<String, Integer> art = syncMap();
    public static volatile Map<Integer, String> artReversed = syncMap();
    private static final Map<ReferenceKind, ConfigHandler.IdentifierStore> IDENTIFIER_STORES = identifierStores();
    public static Map<String, int[]> rollbackHash = syncMap();
    public static Map<String, Boolean> inspecting = syncMap();
    private static final Object BLACKLIST_LOCK = new Object();
    public static volatile Map<String, Boolean> blacklist = new ConcurrentHashMap<>();
    public static volatile Map<String, Boolean> objectBlacklist = new ConcurrentHashMap<>();
    public static volatile Map<String, HashSet<String>> FilteredBlacklist = new ConcurrentHashMap<>();
    public static Map<String, Integer> loggingChest = syncMap();
    public static Map<String, Integer> loggingItem = syncMap();
    public static ConcurrentHashMap<String, List<ItemStack[]>> oldContainer = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Set<String>> oldContainerViewers = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsPickup = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsDrop = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsThrown = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsShot = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsBreak = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsDestroy = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsCreate = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsSell = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsBuy = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> hopperAbort = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> hopperSuccess = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> dispenserNoChange = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> dispenserPending = new ConcurrentHashMap<>();
    public static Map<String, List<ItemStack[]>> forceContainer = syncMap();
    public static Map<String, Integer> lookupType = syncMap();
    public static Map<String, Object[]> lookupThrottle = syncMap();
    public static Map<String, Object[]> teleportThrottle = syncMap();
    public static Map<String, Integer> lookupPage = syncMap();
    public static Map<String, String> lookupCommand = syncMap();
    public static Map<String, LookupSession> lookupSessions = syncMap();
    public static Map<String, Integer> lookupEntityContainer = syncMap();
    public static Map<String, Integer> lookupEntityInteraction = syncMap();
    private static LookupSessionStore lookupSessionStore = new LookupSessionStore();
    private static InspectSessionStore inspectSessionStore = new InspectSessionStore();
    public static Map<String, String> uuidCache = syncLruMap(16384);
    public static Map<String, String> uuidCacheReversed = syncLruMap(16384);
    public static Map<String, Integer> playerIdCache = syncLruMap(16384);
    public static Map<Integer, String> playerIdCacheReversed = syncLruMap(16384);
    public static Map<String, List<Object>> lastRollback = syncMap();
    private static SavedRollbackStore savedRollbackStore = new SavedRollbackStore();
    public static Map<String, Boolean> activeRollbacks = syncMap();
    public static Map<String, Object[]> entityBlockMapper = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<UUID, ConcurrentHashMap<Long, Long>> populatedChunks = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, String> language = new ConcurrentHashMap<>();
    public static List<String> databaseTables = new ArrayList<>();

    public static String getDescendingEventOrder() {
        return databaseType != null && databaseType.isClickHouse() ? "time DESC,rowid DESC" : "rowid DESC";
    }

    public static String getAscendingEventOrder() {
        return databaseType != null && databaseType.isClickHouse() ? "time ASC,rowid ASC" : "rowid ASC";
    }

    private static <K, V> Map<K, V> syncMap() {
        return Collections.synchronizedMap(new HashMap<>());
    }

    private static <K, V> Map<K, V> syncMap(Map<K, V> values) {
        return Collections.synchronizedMap(new HashMap<>(values));
    }

    private static <K, V> Map<K, V> syncLruMap(final int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<K, V>(16, 0.75F, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Entry<K, V> eldest) {
                return this.size() > maxEntries;
            }
        });
    }

    private static <K, V> Map<K, V> syncTrackedLruMap(int maxEntries) {
        return new ConfigHandler.ReverseIndexedLruMap<>(maxEntries);
    }

    private static ConfigHandler.IdentifierCache loadIdentifierCache(Statement statement, String table, String valueColumn, boolean boundedLru) throws SQLException {
        Map<String, Integer> values = boundedLru ? syncTrackedLruMap(16384) : new HashMap<>();
        Map<Integer, String> reversed = boundedLru ? syncTrackedLruMap(16384) : new HashMap<>();
        int maximumId = 0;

        try (ResultSet resultSet = statement.executeQuery("SELECT id," + valueColumn + " FROM " + prefix + table)) {
            while (resultSet.next()) {
                int id = resultSet.getInt("id");
                String value = resultSet.getString(valueColumn);
                if (value != null) {
                    values.put(value, id);
                    reversed.put(id, value);
                }

                maximumId = Math.max(maximumId, id);
            }
        }

        return new ConfigHandler.IdentifierCache(values, reversed, maximumId);
    }

    public static void checkPlayers(Connection connection) {
        checkPlayers(connection, supplyOnPrimaryThread(ConfigHandler::captureOnlinePlayers));
    }

    private static void checkPlayers(Connection connection, List<ConfigHandler.PlayerSnapshot> onlinePlayers) {
        playerIdCache.clear();
        playerIdCacheReversed.clear();
        if (databaseType != null && databaseType.isClickHouse()) {
            if (!onlinePlayers.isEmpty()) {
                try (ConsumerWriteBatch batch = Database.openConsumerWriteBatch(connection)) {
                    batch.begin();
                    int time = (int)(System.currentTimeMillis() / 1000L);

                    for (ConfigHandler.PlayerSnapshot player : onlinePlayers) {
                        batch.recordUsername(player.name, player.uuid, 0, time);
                    }

                    if (!batch.commit()) {
                        throw new IllegalStateException("Unable to initialize ClickHouse player records");
                    }
                } catch (Exception exception) {
                    throw new IllegalStateException("Unable to initialize ClickHouse player records", exception);
                }
            }
        } else {
            for (ConfigHandler.PlayerSnapshot player : onlinePlayers) {
                if (playerIdCache.get(player.name.toLowerCase(Locale.ROOT)) == null) {
                    UserStatement.loadId(connection, player.name, player.uuid);
                }
            }
        }
    }

    private static List<ConfigHandler.PlayerSnapshot> captureOnlinePlayers() {
        List<ConfigHandler.PlayerSnapshot> players = new ArrayList<>();

        for (Player player : Bukkit.getServer().getOnlinePlayers()) {
            players.add(new ConfigHandler.PlayerSnapshot(player.getName(), player.getUniqueId().toString()));
        }

        return players;
    }

    private static List<String> captureWorldNames() {
        List<String> worldNames = new ArrayList<>();

        for (World world : Bukkit.getServer().getWorlds()) {
            worldNames.add(world.getName());
        }

        return worldNames;
    }

    private static ConfigHandler.ServerStateSnapshot captureServerStateSnapshot() {
        return new ConfigHandler.ServerStateSnapshot(captureOnlinePlayers(), captureWorldNames());
    }

    private static <T> T supplyOnPrimaryThread(Supplier<T> supplier) {
        if (Bukkit.isPrimaryThread()) {
            return supplier.get();
        } else {
            CompletableFuture<T> complete = new CompletableFuture<>();
            CompletableFuture<Void> shutdown = net.coreprotect.consumer.Consumer.databaseReloadShutdownSignal();
            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                if (!shutdown.isDone()) {
                    try {
                        complete.complete(supplier.get());
                    } catch (Throwable throwable) {
                        if (throwable instanceof ThreadDeath) {
                            throw (ThreadDeath)throwable;
                        }

                        complete.completeExceptionally(throwable);
                    }
                }
            });
            CompletableFuture.anyOf(complete, shutdown).join();
            if (!complete.isDone()) {
                complete.cancel(false);
                throw new CancellationException("Configuration reload cancelled for shutdown");
            } else {
                return complete.join();
            }
        }
    }

    private static void runOnPrimaryThread(Runnable task) {
        supplyOnPrimaryThread(() -> {
            task.run();
            return null;
        });
    }

    public static void addOldContainerViewer(String locationSuffix, String loggingId) {
        oldContainerViewers.compute(locationSuffix, (key, viewers) -> {
            if (viewers == null) {
                viewers = ConcurrentHashMap.newKeySet();
            }

            viewers.add(loggingId);
            return viewers;
        });
    }

    public static void removeOldContainerViewer(String locationSuffix, String loggingId) {
        oldContainerViewers.computeIfPresent(locationSuffix, (key, viewers) -> {
            viewers.remove(loggingId);
            return viewers.isEmpty() ? null : viewers;
        });
    }

    private static String stripWhitespaceAndBom(String value) {
        if (value != null && !value.isEmpty()) {
            StringBuilder sb = new StringBuilder(value.length());

            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c != '\ufeff' && !Character.isWhitespace(c)) {
                    sb.append(c);
                }
            }

            return sb.toString();
        } else {
            return "";
        }
    }

    private static String normalizeBlacklistKey(String value) {
        return value != null && !value.isEmpty() ? stripWhitespaceAndBom(value).toLowerCase(Locale.ROOT) : "";
    }

    private static String extractCommandToken(String message) {
        if (message != null && !message.isEmpty()) {
            int length = message.length();
            int start = 0;

            while (start < length && (message.charAt(start) == '\ufeff' || Character.isWhitespace(message.charAt(start)))) {
                start++;
            }

            if (start == length) {
                return "";
            }

            StringBuilder sb = new StringBuilder(length - start);

            for (int i = start; i < length; i++) {
                char c = message.charAt(i);
                if (Character.isWhitespace(c)) {
                    break;
                }

                if (c != '\ufeff') {
                    sb.append(c);
                }
            }

            return sb.toString().toLowerCase(Locale.ROOT);
        } else {
            return "";
        }
    }

    public static boolean isBlacklisted(String user) {
        return isBlacklisted(blacklist, user);
    }

    private static boolean isBlacklisted(Map<String, Boolean> entries, String user) {
        String normalizedUser = normalizeBlacklistKey(user);
        return !normalizedUser.isEmpty() && entries.containsKey(normalizedUser);
    }

    public static boolean isBlacklisted(String user, String object) {
        Map<String, Boolean> direct;
        Map<String, Boolean> objects;
        Map<String, HashSet<String>> filtered;
        synchronized (BLACKLIST_LOCK) {
            direct = blacklist;
            objects = objectBlacklist;
            filtered = FilteredBlacklist;
        }

        String normalizedUser = normalizeBlacklistKey(user);
        if (!normalizedUser.isEmpty() && direct.containsKey(normalizedUser)) {
            return true;
        }

        String normalizedObject = normalizeBlacklistKey(object);
        return normalizedObject.isEmpty()
            ? false
            : isObjectBlacklisted(direct, objects, normalizedObject) || isNormalizedFilterBlacklisted(filtered, normalizedUser, normalizedObject);
    }

    private static boolean isObjectBlacklisted(Map<String, Boolean> direct, Map<String, Boolean> objects, String normalizedObject) {
        if (normalizedObject != null && !normalizedObject.isEmpty() && !normalizedObject.startsWith("/")) {
            int colon = normalizedObject.indexOf(58);
            if (colon >= 0) {
                return colon != 0 && colon + 1 < normalizedObject.length()
                    ? objects.containsKey(normalizedObject) || direct.containsKey(normalizedObject)
                    : false;
            }

            String qualified = objectAlias(normalizedObject);
            return qualified != null && (objects.containsKey(qualified) || direct.containsKey(qualified));
        } else {
            return false;
        }
    }

    public static boolean isFilterBlacklisted(String user, String object) {
        Map<String, HashSet<String>> filtered;
        synchronized (BLACKLIST_LOCK) {
            filtered = FilteredBlacklist;
        }

        return isFilterBlacklisted(filtered, user, object);
    }

    private static boolean isFilterBlacklisted(Map<String, HashSet<String>> entries, String user, String object) {
        String normalizedUser = normalizeBlacklistKey(user);
        String normalizedObject = normalizeBlacklistKey(object);
        return isNormalizedFilterBlacklisted(entries, normalizedUser, normalizedObject);
    }

    private static boolean isNormalizedFilterBlacklisted(Map<String, HashSet<String>> entries, String normalizedUser, String normalizedObject) {
        if (!normalizedUser.isEmpty() && !normalizedObject.isEmpty()) {
            int colon = normalizedObject.indexOf(58);
            if (colon >= 0) {
                if (colon == 0 || colon + 1 >= normalizedObject.length()) {
                    return false;
                }

                if (containsFilteredUser(entries, normalizedObject, normalizedUser)) {
                    return true;
                }

                String stripped = stripMinecraftPrefix(normalizedObject);
                return stripped != null && containsFilteredUser(entries, stripped, normalizedUser);
            } else {
                if (containsFilteredUser(entries, normalizedObject, normalizedUser)) {
                    return true;
                }

                String alias = objectAlias(normalizedObject);
                return alias != null && containsFilteredUser(entries, alias, normalizedUser);
            }
        } else {
            return false;
        }
    }

    private static boolean containsFilteredUser(Map<String, HashSet<String>> entries, String objectKey, String normalizedUser) {
        HashSet<String> blUserSet = entries.get(objectKey);
        return blUserSet != null && blUserSet.contains(normalizedUser);
    }

    private static String stripMinecraftPrefix(String normalizedObject) {
        if (normalizedObject.startsWith("minecraft:")) {
            String stripped = normalizedObject.substring("minecraft:".length());
            return stripped.isEmpty() ? null : stripped;
        } else {
            return null;
        }
    }

    private static String objectAlias(String normalizedObject) {
        return !normalizedObject.startsWith("/") && !normalizedObject.contains(":") ? "minecraft:" + normalizedObject : null;
    }

    public static boolean isCommandBlacklisted(String message) {
        return isCommandBlacklisted(null, message);
    }

    public static boolean isCommandBlacklisted(String user, String message) {
        Map<String, Boolean> direct;
        Map<String, HashSet<String>> filtered;
        synchronized (BLACKLIST_LOCK) {
            direct = blacklist;
            filtered = FilteredBlacklist;
        }

        String normalizedUser = normalizeBlacklistKey(user);
        if (!normalizedUser.isEmpty() && direct.containsKey(normalizedUser)) {
            return true;
        }

        String token = extractCommandToken(message);
        if (token.isEmpty()) {
            return false;
        }

        if (isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, token)) {
            return true;
        }

        int slashEnd = 0;

        while (slashEnd < token.length() && token.charAt(slashEnd) == '/') {
            slashEnd++;
        }

        if (slashEnd == token.length()) {
            return false;
        }

        String bareWithNamespace = token.substring(slashEnd);
        if (slashEnd != 1 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareWithNamespace)) {
            return true;
        }

        if (slashEnd > 0 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, bareWithNamespace)) {
            return true;
        }

        if (slashEnd == 0 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareWithNamespace)) {
            return true;
        }

        int colon = bareWithNamespace.indexOf(58);
        if (colon >= 0 && colon + 1 < bareWithNamespace.length()) {
            String bareCommand = bareWithNamespace.substring(colon + 1);
            if (isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareCommand)
                || isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, bareCommand)
                || slashEnd >= 2
                    && (
                        isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "//" + bareCommand)
                            || slashEnd > 2 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, token.substring(0, slashEnd) + bareCommand)
                    )) {
                return true;
            }
        }

        return false;
    }

    private static boolean isExactOrFilteredBlacklisted(Map<String, Boolean> direct, Map<String, HashSet<String>> filtered, String normalizedUser, String key) {
        if (direct.containsKey(key)) {
            return true;
        } else {
            return normalizedUser.isEmpty() ? false : containsFilteredUser(filtered, key, normalizedUser);
        }
    }

    private static void loadBlacklist() {
        Map<String, Boolean> loadedBlacklist = new ConcurrentHashMap<>();
        Map<String, Boolean> loadedObjectBlacklist = new ConcurrentHashMap<>();
        Map<String, HashSet<String>> loadedFiltered = new ConcurrentHashMap<>();

        try {
            File file = new File(path, "blacklist.txt");
            if (file.exists() && file.length() > 0L) {
                String blLine;
                try (BufferedReader blfile = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                    while ((blLine = blfile.readLine()) != null) {
                        int commentIndex = blLine.indexOf(";");
                        if (commentIndex >= 0) {
                            blLine = blLine.substring(0, commentIndex);
                        }

                        blLine = normalizeBlacklistKey(blLine);
                        if (!blLine.isEmpty()) {
                            String[] blSplit = blLine.split("@", 2);
                            if (blSplit.length == 1) {
                                if (blLine.startsWith("/")) {
                                    loadedBlacklist.put(blLine, true);
                                } else {
                                    int colon = blLine.indexOf(58);
                                    if (colon >= 0) {
                                        if (colon > 0 && colon + 1 < blLine.length()) {
                                            loadedObjectBlacklist.put(blLine, true);
                                        }
                                    } else {
                                        loadedBlacklist.put(blLine, true);
                                    }
                                }
                            } else if (blSplit.length == 2 && !blSplit[0].isEmpty() && !blSplit[1].isEmpty()) {
                                loadedFiltered.computeIfAbsent(blSplit[0], k -> new HashSet<>()).add(blSplit[1]);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
            return;
        }

        synchronized (BLACKLIST_LOCK) {
            blacklist = loadedBlacklist;
            objectBlacklist = loadedObjectBlacklist;
            FilteredBlacklist = loadedFiltered;
        }
    }

    private static void loadConfig() throws Exception {
        prepareConfigForInitialization();
        applyLoadedConfig();
    }

    private static void prepareConfigForInitialization() throws Exception {
        File configFolder = new File(path);
        File configFile = new File(configFolder, "config.yml");
        File[] existingFiles = configFolder.listFiles();
        duckDBFallbackAllowed = !configFile.exists() && (!configFolder.exists() || existingFiles != null && existingFiles.length == 0);
        Config.init();
    }

    private static void applyLoadedConfig() {
        Path languageDataDir = path != null && !path.isBlank()
            ? Paths.get(path)
            : (
                CoreProtect.getInstance() != null && CoreProtect.getInstance().getDataFolder() != null
                    ? CoreProtect.getInstance().getDataFolder().toPath()
                    : Paths.get(".")
            );
        LanguageService.loadLocal(languageDataDir, Config.getGlobal().LANGUAGE, null);
        Config global = Config.getGlobal();
        if (global.hasOption("database-type")) {
            String rawDatabaseType = global.getRawOption("database-type");
            String databaseTypeValue = rawDatabaseType != null && rawDatabaseType.isBlank() ? rawDatabaseType : global.DATABASE_TYPE;
            databaseType = DatabaseType.parse(databaseTypeValue, global.MYSQL);
            if (global.hasOption("use-mysql") && global.MYSQL != databaseType.isMySQL()) {
                Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_TYPE_OVERRIDE));
            }
        } else {
            databaseType = global.MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE;
        }

        global.MYSQL = databaseType.isMySQL();
        prefixConfig = global.PREFIX;
        if (databaseType.isEmbedded()) {
            global.PREFIX = "co_";
        } else {
            String rawPrefix = global.getRawOption("table-prefix");
            if (rawPrefix != null && rawPrefix.isBlank()) {
                throw new IllegalArgumentException("Invalid table-prefix \"" + rawPrefix + "\"; must match [A-Za-z_][A-Za-z0-9_]*");
            }

            if (global.PREFIX == null || !TABLE_PREFIX_PATTERN.matcher(global.PREFIX).matches()) {
                throw new IllegalArgumentException("Invalid table-prefix \"" + global.PREFIX + "\"; must match [A-Za-z_][A-Za-z0-9_]*");
            }
        }

        host = global.MYSQL_HOST;
        port = global.MYSQL_PORT;
        database = global.MYSQL_DATABASE;
        username = global.MYSQL_USERNAME;
        password = global.MYSQL_PASSWORD;
        maximumPoolSize = global.MAXIMUM_POOL_SIZE;
        duckdbMemoryLimit = global.DUCKDB_MEMORY_LIMIT;
        duckdbThreads = Math.max(1, global.DUCKDB_THREADS);
        duckdbMaxTempDirectorySize = global.DUCKDB_MAX_TEMP_DIRECTORY_SIZE;
        String previousPrefix = prefix;
        prefix = global.PREFIX;
        if (!Objects.equals(previousPrefix, prefix)) {
            invalidateMappingCache(previousPrefix);
        }

        String rawSqliteFile = global.getRawOption("sqlite-file");
        if (rawSqliteFile != null && rawSqliteFile.indexOf(0) >= 0) {
            validateSqliteDatabaseFilename(rawSqliteFile, "sqlite-file");
        }

        boolean hasSqliteFile = rawSqliteFile != null && !rawSqliteFile.isBlank();
        if (!hasSqliteFile) {
            String rawSqliteDatabase = global.getRawOption("sqlite-database");
            if (rawSqliteDatabase != null && rawSqliteDatabase.indexOf(0) >= 0) {
                validateSqliteDatabaseFilename(rawSqliteDatabase, "sqlite-database");
            }
        }

        String sqliteKey = hasSqliteFile ? "sqlite-file" : "sqlite-database";
        if (global.SQLITE_FILE != null && global.SQLITE_FILE.indexOf(0) >= 0) {
            validateSqliteDatabaseFilename(global.SQLITE_FILE, sqliteKey);
        }

        String configuredSqlite = global.SQLITE_FILE;
        if (configuredSqlite == null || configuredSqlite.isBlank()) {
            if (global.SQLITE_DATABASE != null && global.SQLITE_DATABASE.indexOf(0) >= 0) {
                validateSqliteDatabaseFilename(global.SQLITE_DATABASE, "sqlite-database");
            }

            configuredSqlite = global.SQLITE_DATABASE;
        }

        String sqliteDatabase = configuredSqlite == null ? "" : configuredSqlite.strip();
        sqlite = sqliteDatabase.isEmpty() ? "database.db" : validateSqliteDatabaseFilename(sqliteDatabase, sqliteKey);
        String rawDuckdbFile = global.getRawOption("duckdb-file");
        if (rawDuckdbFile != null && rawDuckdbFile.indexOf(0) >= 0) {
            validateDuckDbPath(rawDuckdbFile);
        }

        if (global.DUCKDB_FILE != null && global.DUCKDB_FILE.indexOf(0) >= 0) {
            validateDuckDbPath(global.DUCKDB_FILE);
        }

        String duckdbFile = global.DUCKDB_FILE == null ? "" : global.DUCKDB_FILE.strip();
        duckdb = duckdbFile.isEmpty() ? "database.duckdb" : validateDuckDbPath(duckdbFile);
        sqliteCheckpointIntervalSeconds = effectiveSqliteCheckpointIntervalSeconds(global);
        loadBlacklist();
    }

    private static void applyReloadSnapshot(ConfigHandler.ReloadSnapshot snapshot) {
        if (snapshot != null) {
            String previousPrefix = prefix;
            databaseType = snapshot.databaseType();
            sqlite = snapshot.sqliteFile();
            duckdb = snapshot.duckdbFile();
            duckdbMemoryLimit = snapshot.duckdbMemoryLimit();
            duckdbThreads = Math.max(1, snapshot.duckdbThreads());
            duckdbMaxTempDirectorySize = snapshot.duckdbMaxTempDirectorySize();
            host = snapshot.mysqlHost();
            port = snapshot.mysqlPort();
            database = snapshot.mysqlDatabase();
            username = snapshot.mysqlUsername();
            password = snapshot.mysqlPassword();
            maximumPoolSize = snapshot.maximumPoolSize();
            prefix = snapshot.tablePrefix();
            sqliteCheckpointIntervalSeconds = snapshot.sqliteCheckpointIntervalSeconds();
            if (!Objects.equals(previousPrefix, prefix)) {
                invalidateMappingCache(previousPrefix);
            }

            Config global = Config.getGlobal();
            if (global != null) {
                if (snapshot.databaseType() != null) {
                    global.DATABASE_TYPE = snapshot.databaseType().name().toLowerCase(Locale.ROOT);
                    global.MYSQL = snapshot.databaseType().isMySQL();
                }

                global.SQLITE_FILE = snapshot.sqliteFile();
                global.DUCKDB_FILE = snapshot.duckdbFile();
                global.DUCKDB_MEMORY_LIMIT = snapshot.duckdbMemoryLimit();
                global.DUCKDB_THREADS = Math.max(1, snapshot.duckdbThreads());
                global.DUCKDB_MAX_TEMP_DIRECTORY_SIZE = snapshot.duckdbMaxTempDirectorySize();
                global.DUCKDB_CONSUMER_DELAY = snapshot.duckdbConsumerDelayMillis();
                global.CLICKHOUSE_HOST = snapshot.clickhouseHost();
                global.CLICKHOUSE_PORT = snapshot.clickhousePort();
                global.CLICKHOUSE_DATABASE = snapshot.clickhouseDatabase();
                global.CLICKHOUSE_USERNAME = snapshot.clickhouseUsername();
                global.CLICKHOUSE_PASSWORD = snapshot.clickhousePassword();
                global.CLICKHOUSE_TLS = snapshot.clickhouseTls();
                global.CLICKHOUSE_CONSUMER_DELAY = snapshot.clickhouseConsumerDelayMillis();
                global.MYSQL_HOST = snapshot.mysqlHost();
                global.MYSQL_PORT = snapshot.mysqlPort();
                global.MYSQL_DATABASE = snapshot.mysqlDatabase();
                global.MYSQL_USERNAME = snapshot.mysqlUsername();
                global.MYSQL_PASSWORD = snapshot.mysqlPassword();
                global.ENABLE_SSL = snapshot.mysqlUseSsl();
                global.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL = snapshot.mysqlAllowPublicKeyRetrieval();
                global.MAXIMUM_POOL_SIZE = snapshot.maximumPoolSize();
                global.PREFIX = snapshot.tablePrefix();
                global.DISABLE_WAL = snapshot.disableWal();
                global.DATABASE_LOCK = snapshot.databaseLockEnabled();
                global.SQLITE_CHECKPOINT_INTERVAL_SECONDS = snapshot.sqliteCheckpointIntervalSeconds();
            }
        }
    }

    public static int effectiveSqliteCheckpointIntervalSeconds(Config global) {
        return global != null && databaseType != null && databaseType.isSQLite() && !global.DISABLE_WAL
            ? Math.max(0, global.SQLITE_CHECKPOINT_INTERVAL_SECONDS)
            : 0;
    }

    private static String validateSqliteDatabaseFilename(String sqliteDatabase) {
        return validateSqliteDatabaseFilename(sqliteDatabase, "sqlite-database");
    }

    private static String validateSqliteDatabaseFilename(String sqliteDatabase, String optionKey) {
        if (sqliteDatabase.indexOf(47) < 0
            && sqliteDatabase.indexOf(92) < 0
            && sqliteDatabase.indexOf(0) < 0
            && !sqliteDatabase.chars().anyMatch(Character::isISOControl)
            && !".".equals(sqliteDatabase)
            && !"..".equals(sqliteDatabase)) {
            try {
                Path baseDir = Paths.get(path).toAbsolutePath().normalize();
                Path candidate = Paths.get(sqliteDatabase);
                if (!candidate.isAbsolute() && candidate.getRoot() == null && candidate.getNameCount() == 1) {
                    Path resolved = baseDir.resolve(candidate).normalize();
                    if (!baseDir.equals(resolved.getParent())) {
                        throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
                    } else {
                        return sqliteDatabase;
                    }
                } else {
                    throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
                }
            } catch (InvalidPathException exception) {
                throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"", exception);
            }
        } else {
            throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
        }
    }

    private static String validateDuckDbPath(String duckdbFile) {
        if (duckdbFile.indexOf(0) < 0 && !duckdbFile.chars().anyMatch(Character::isISOControl) && !duckdbFile.endsWith("/") && !duckdbFile.endsWith("\\")) {
            try {
                Path candidate = Paths.get(duckdbFile);
                Path candidateFileName = candidate.getFileName();
                if (candidateFileName == null) {
                    throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
                }

                String candidateName = candidateFileName.toString();
                if (!candidateName.isEmpty() && !".".equals(candidateName) && !"..".equals(candidateName)) {
                    Path normalized = candidate.normalize();
                    Path fileName = normalized.getFileName();
                    if (fileName == null) {
                        throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
                    } else {
                        String name = fileName.toString();
                        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                            throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
                        } else if (resolveDatabasePath(duckdbFile).getFileName() == null) {
                            throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
                        } else {
                            return duckdbFile;
                        }
                    }
                } else {
                    throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
                }
            } catch (InvalidPathException exception) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"", exception);
            }
        } else {
            throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
        }
    }

    public static Path resolveDatabasePath(String file) {
        if (file != null && !file.isBlank()) {
            Path candidate = Paths.get(file);
            if (candidate.isAbsolute()) {
                return candidate.toAbsolutePath().normalize();
            } else {
                return path != null && !path.isBlank()
                    ? Paths.get(path).resolve(candidate).toAbsolutePath().normalize()
                    : candidate.toAbsolutePath().normalize();
            }
        } else {
            throw new IllegalArgumentException("Database path cannot be null or empty");
        }
    }

    public static void loadDatabase() {
        loadDatabase(null, false, true);
    }

    public static void loadMigrationDatabase(ClickHouseDatabase preparedClickHouse) {
        if (preparedClickHouse == null) {
            throw new IllegalArgumentException("Prepared ClickHouse database cannot be null");
        }

        loadDatabase(preparedClickHouse, false, true);
    }

    private static boolean loadDatabase(ClickHouseDatabase preparedClickHouse, boolean startup, boolean createIndexes) {
        if (preparedClickHouse != null && !databaseType.isClickHouse()) {
            throw new IllegalArgumentException("A prepared ClickHouse database can only activate a ClickHouse target");
        }

        databaseReachable = false;
        Database.closeConnection();

        try {
            if (preparedClickHouse != null) {
                Database.installClickHouseDatabase(preparedClickHouse);
            } else if (!initializeDatabase(startup, createIndexes)) {
                databaseReachable = false;
                return false;
            }

            if (preparedClickHouse == null && Database.hasIncompleteMigrationMarker()) {
                throw new IllegalStateException("Database contains an incomplete CoreProtect migration and cannot be activated");
            }

            databaseReachable = true;
            return true;
        } catch (Exception exception) {
            Database.closeConnection();
            databaseReachable = false;
            if (isIncompleteMigrationException(exception)) {
                throw new IllegalStateException("Database contains an incomplete CoreProtect migration and cannot be activated", exception);
            } else if (exception instanceof RuntimeException) {
                throw (RuntimeException)exception;
            } else {
                throw new IllegalStateException("Failed to initialize database", exception);
            }
        }
    }

    public static String mysqlJdbcUrl() {
        return mysqlJdbcUrl(host, port, database);
    }

    public static String mysqlJdbcUrl(String host, int port, String database) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("MySQL port must be between 1 and 65535");
        } else if (database != null && !database.isBlank() && database.indexOf(0) < 0) {
            String formattedHost = formatMysqlHost(host);
            String encodedDatabase = URLEncoder.encode(database, StandardCharsets.UTF_8).replace("+", "%20");
            return "jdbc:mysql://" + formattedHost + ":" + port + "/" + encodedDatabase;
        } else {
            throw new IllegalArgumentException("MySQL database must be nonempty and cannot contain NUL characters");
        }
    }

    private static String formatMysqlHost(String host) {
        if (host != null && !host.isBlank()) {
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                    throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                }
            }

            if (host.indexOf(58) < 0 && host.indexOf(91) < 0 && host.indexOf(93) < 0) {
                for (int i = 0; i < host.length(); i++) {
                    char c = host.charAt(i);
                    if (c == '?'
                        || c == '#'
                        || c == '/'
                        || c == '\\'
                        || c == '@'
                        || c == ':'
                        || c == ','
                        || c == '('
                        || c == ')'
                        || c == '['
                        || c == ']'
                        || c == '%') {
                        throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                    }
                }

                return host;
            } else {
                String ipv6Literal;
                if (host.startsWith("[") && host.endsWith("]")) {
                    ipv6Literal = host.substring(1, host.length() - 1);
                } else {
                    if (host.indexOf(91) >= 0 || host.indexOf(93) >= 0) {
                        throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                    }

                    ipv6Literal = host;
                }

                if (!ipv6Literal.isEmpty() && ipv6Literal.indexOf(58) >= 0) {
                    for (int i = 0; i < ipv6Literal.length(); i++) {
                        char c = ipv6Literal.charAt(i);
                        if (c == '[' || c == ']' || c == '?' || c == '#' || c == '/' || c == '\\' || c == '@' || c == ',' || c == '(' || c == ')') {
                            throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                        }
                    }

                    try {
                        String bracketed = "[" + ipv6Literal + "]";
                        URI endpoint = new URI("mysql", null, bracketed, 3306, null, null, null);
                        if (!bracketed.equals(endpoint.getHost())) {
                            throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                        } else {
                            return bracketed;
                        }
                    } catch (URISyntaxException exception) {
                        throw new IllegalArgumentException("MySQL host must be a hostname or IP address", exception);
                    }
                } else {
                    throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
                }
            }
        } else {
            throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
        }
    }

    public static Properties mysqlConnectionProperties() {
        Config global = Config.getGlobal();
        Properties properties = new Properties();
        properties.setProperty("characterEncoding", "UTF-8");
        properties.setProperty("connectionCollation", "utf8mb4_unicode_ci");
        properties.setProperty("connectTimeout", "10000");
        properties.setProperty("allowPublicKeyRetrieval", Boolean.toString(global != null && global.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL));
        if (global != null && global.ENABLE_SSL) {
            properties.setProperty("useSSL", "true");
        } else {
            properties.setProperty("sslMode", "PREFERRED");
        }

        return properties;
    }

    public static int mysqlHikariMaximumPoolSize() {
        int configured = Math.max(1, maximumPoolSize);
        Config global = Config.getGlobal();
        boolean lockEnabled = global == null || global.DATABASE_LOCK;
        return lockEnabled && configured >= 2 ? configured - 1 : configured;
    }

    public static HikariConfig createMysqlHikariConfig() {
        HikariConfig config = new HikariConfig();

        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        } catch (Exception e) {
            config.setDriverClassName("com.mysql.jdbc.Driver");
        }

        config.setPoolName("CoreProtect-MySQL");
        config.setJdbcUrl(mysqlJdbcUrl());
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(mysqlHikariMaximumPoolSize());
        config.setConnectionTimeout(10000L);
        config.setMaxLifetime(60000L);
        config.setKeepaliveTime(0L);
        config.setConnectionTestQuery("SELECT 1");
        config.setDataSourceProperties(mysqlConnectionProperties());
        config.addDataSourceProperty("cachePrepStmts", "true");
        config.addDataSourceProperty("prepStmtCacheSize", "250");
        config.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
        config.addDataSourceProperty("useServerPrepStmts", "true");
        config.addDataSourceProperty("useLocalSessionState", "true");
        config.addDataSourceProperty("rewriteBatchedStatements", "true");
        config.addDataSourceProperty("cacheServerConfiguration", "true");
        config.addDataSourceProperty("maintainTimeStats", "false");
        return config;
    }

    private static boolean initializeDatabase(boolean startup) throws SQLException {
        return initializeDatabase(startup, true);
    }

    private static boolean initializeDatabase(boolean startup, boolean createIndexes) throws SQLException {
        if (databaseType.isClickHouse()) {
            try {
                Config global = Config.getGlobal();
                ClickHouseJdbcConfig config = new ClickHouseJdbcConfig(
                    global.CLICKHOUSE_HOST,
                    global.CLICKHOUSE_PORT,
                    global.CLICKHOUSE_DATABASE,
                    global.CLICKHOUSE_USERNAME,
                    global.CLICKHOUSE_PASSWORD,
                    global.CLICKHOUSE_TLS
                );
                Database.initializeClickHouse(config, prefix);
                return true;
            } catch (Exception exception) {
                throw new IllegalStateException("Failed to initialize ClickHouse", exception);
            }
        } else {
            if (!databaseType.isEmbedded()) {
                hikariDataSource = new HikariDataSource(createMysqlHikariConfig());
            } else {
                try {
                    if (databaseType.isDuckDB() && duckDBFallbackAllowed) {
                        try {
                            DuckDBNativeSupport.verifyAvailable();
                        } catch (Throwable failure) {
                            if (!DuckDBNativeSupport.isNativeUnavailable(failure)) {
                                throw new IllegalStateException(
                                    "Unable to verify DuckDB on this system. For native-library extraction or loading errors, check free space and permissions in the JVM temporary directory. To select another directory, add -Djava.io.tmpdir=/absolute/path/to/cache before -jar and fully restart the server. The directory must already exist, have sufficient space, and permit writing and native-library loading.",
                                    failure
                                );
                            }

                            DatabaseConfigWriter.persistDatabaseType(DatabaseType.SQLITE);
                            databaseType = DatabaseType.SQLITE;
                            Config global = Config.getGlobal();
                            global.DATABASE_TYPE = DatabaseType.SQLITE.name().toLowerCase(Locale.ROOT);
                            global.MYSQL = false;
                            Chat.sendConsoleMessage(
                                Color.YELLOW
                                    + "[CoreProtect] "
                                    + Phrase.build(Phrase.DATABASE_FALLBACK, DatabaseType.DUCKDB.getDisplayName(), DatabaseType.SQLITE.getDisplayName())
                            );
                        } finally {
                            duckDBFallbackAllowed = false;
                        }
                    }

                    String configuredFile = databaseType.isDuckDB() ? duckdb : sqlite;
                    if (configuredFile != null && !configuredFile.isBlank()) {
                        try {
                            DatabaseFilesystemWarning.warnIfUnsupported(databaseType, resolveDatabasePath(configuredFile));
                        } catch (InvalidPathException var11) {
                        }
                    }

                    Class.forName(databaseType.isDuckDB() ? "org.duckdb.DuckDBDriver" : "org.sqlite.JDBC");
                } catch (Exception e) {
                    throw new IllegalStateException("Failed to initialize " + databaseType.getDisplayName(), e);
                }
            }

            return initializeSchema(startup, createIndexes);
        }
    }

    private static boolean initializeSchema(boolean startup) throws SQLException {
        return initializeSchema(startup, true);
    }

    private static boolean initializeSchema(boolean startup, boolean createIndexes) throws SQLException {
        boolean lockManagedByRelationalLease = !databaseType.isClickHouse() && !Database.isMigrationLeaseActive();
        Long retainedTime = lockManagedByRelationalLease ? resolveRetainedLockTime() : null;
        boolean needsPostSchemaClaim = false;
        boolean lockEnabled = Config.getGlobal().DATABASE_LOCK;
        boolean fallbackToLegacyCheck = false;
        if (lockManagedByRelationalLease) {
            try {
                LockClaimOutcome outcome = Database.claimRelationalDatabaseLock(lockEnabled, retainedTime, startup);
                if (outcome == null) {
                    fallbackToLegacyCheck = true;
                }
            } catch (DatabaseMigrationIncompleteException incompleteException) {
                throw incompleteException;
            } catch (DatabaseLockClaimException claimException) {
                if (startup) {
                    return false;
                }

                throw claimException;
            } catch (DatabaseLockMissingRowException missingRowException) {
                needsPostSchemaClaim = lockEnabled;
            } catch (SQLException exception) {
                if (!isMissingDatabaseLockTable(exception)) {
                    if (startup && databaseType.isMySQL()) {
                        ErrorReporter.report(exception);
                        return false;
                    }

                    throw exception;
                }

                needsPostSchemaClaim = lockEnabled;
            }
        }

        if (fallbackToLegacyCheck && startup && databaseType.isMySQL() && lockEnabled) {
            try (Connection connection = Database.getConnection(true, 0)) {
                if (connection == null) {
                    return false;
                }

                try (Statement statement = connection.createStatement()) {
                    if (!checkDatabaseLock(statement, true)) {
                        return false;
                    }
                }
            }
        }

        if (createIndexes) {
            Database.createDatabaseTables(prefix, false, null, databaseType, false);
        } else {
            Database.createDatabaseTables(prefix, false, null, databaseType, false, false);
        }

        if (needsPostSchemaClaim && !Database.isMigrationLeaseActive()) {
            try {
                Database.claimRelationalDatabaseLock(true, retainedTime, startup);
            } catch (DatabaseLockClaimException claimException) {
                if (startup) {
                    return false;
                }

                throw claimException;
            }
        }

        if (lockManagedByRelationalLease) {
            Database.revalidateRelationalDatabaseLock();
        }

        return true;
    }

    public static void acquireRelationalLockAfterMigration(Long retainedTime) throws SQLException {
        if (databaseType != null && !databaseType.isClickHouse() && Config.getGlobal().DATABASE_LOCK) {
            Database.claimRelationalDatabaseLock(true, retainedTime, false);
        }
    }

    private static Long resolveRetainedLockTime() {
        CoreProtectRuntime.RetainedDatabaseLockTarget retainedTarget = CoreProtectRuntime.active().retainedDatabaseLockTarget();
        if (retainedTarget != null && retainedTarget.lockTime() != null && databaseType.isDuckDB() && duckdb != null && !duckdb.isBlank()) {
            return !retainedTarget.matches(databaseType, resolveDatabasePath(duckdb), prefix) ? null : retainedTarget.lockTime();
        } else {
            return null;
        }
    }

    private static boolean isIncompleteMigrationException(Throwable failure) {
        return Throwables.anyMatch(failure, DatabaseMigrationIncompleteException.class);
    }

    private static boolean isMissingDatabaseLockTable(Throwable exception) {
        return Throwables.anyMatch(exception, current -> {
            if (!(current instanceof SQLException)) {
                return false;
            }

            SQLException sqlException = (SQLException)current;
            if (sqlException.getErrorCode() == 1146 && "42S02".equals(sqlException.getSQLState())) {
                return true;
            }

            String message = sqlException.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("no such table") || lower.contains("does not exist") || lower.contains("catalog error")) {
                    return true;
                }
            }

            return false;
        });
    }

    public static boolean loadMaterials(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.MATERIAL);
    }

    public static boolean loadBlockdata(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.BLOCK_DATA);
    }

    public static boolean loadArt(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.ART);
    }

    public static boolean loadEntities(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.ENTITY);
    }

    public static boolean loadTypes(Statement statement) {
        boolean loaded = loadMaterials(statement);
        loaded &= loadBlockdata(statement);
        loaded &= loadArt(statement);
        loaded &= loadEntities(statement);
        if (loaded && databaseType.isClickHouse() && !Config.getGlobal().DATABASE_LOCK) {
            for (EntityType type : EntityType.values()) {
                if (EntitySpawnTracking.isPlacedEntityType(type)) {
                    resolveIdentifierId(ConfigHandler.CacheType.ENTITIES, type.name().toLowerCase(Locale.ROOT), true);
                }
            }
        }

        return loaded;
    }

    public static synchronized int reloadAndGetId(ConfigHandler.CacheType type, String name) {
        if (type == null || name == null || databaseType == null) {
            return -1;
        }

        if (!Config.getGlobal().DATABASE_LOCK && canAccessReadDatabase() && reloadIdentifierCache(type.kind)) {
            ConfigHandler.IdentifierStore store = identifierStore(type.kind);
            Integer id = store.values.get().get(name);
            if (id == null) {
                id = lookupMappingCacheId(store, name);
            }

            if (id != null) {
                return id;
            }

            if (type == ConfigHandler.CacheType.BLOCKDATA) {
                if (databaseType.isClickHouse()) {
                    return findAndCacheClickHouseIdentifierId(store, name);
                }

                if (Database.hasConnection()) {
                    return findAndCacheRelationalBlockDataId(store, name);
                }
            }

            return -1;
        } else {
            return -1;
        }
    }

    public static DatabaseMappingCache mappingCache() {
        return MAPPING_CACHE;
    }

    public static TransactionStaging beginMappingTransaction() {
        return MAPPING_CACHE.beginTransaction();
    }

    public static void clearMappingCache() {
        MAPPING_CACHE.clear();
        BlockUtils.invalidateBlockDataCache();
    }

    public static void invalidateMappingCache(String targetPrefix) {
        MAPPING_CACHE.invalidate(targetPrefix);
        if (targetPrefix == null || Objects.equals(targetPrefix, prefix)) {
            BlockUtils.invalidateBlockDataCache();
        }
    }

    public static boolean isMappingTransactionActive() {
        Deque<ConfigHandler.ActiveMappingTransaction> stack = ACTIVE_MAPPING_TRANSACTIONS.get();
        return stack != null && !stack.isEmpty();
    }

    public static synchronized ConfigHandler.ActiveMappingTransaction pushMappingTransaction(
        RelationalConsumerWriteBatch batch,
        TransactionStaging staging,
        Connection connection,
        DatabaseType txDatabaseType,
        List<ConfigHandler.StagedMappingEntry> stagedEntries,
        EnumMap<ReferenceKind, Integer> stagedMaxima
    ) {
        ConfigHandler.ActiveMappingTransaction tx = new ConfigHandler.ActiveMappingTransaction(
            batch, staging, connection, txDatabaseType, stagedEntries, stagedMaxima
        );
        Deque<ConfigHandler.ActiveMappingTransaction> stack = ACTIVE_MAPPING_TRANSACTIONS.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            ACTIVE_MAPPING_TRANSACTIONS.set(stack);
        }

        stack.push(tx);
        OPEN_MAPPING_TRANSACTIONS.add(tx);
        return tx;
    }

    public static synchronized void popMappingTransaction(ConfigHandler.ActiveMappingTransaction expected) {
        popMappingTransaction(expected, false);
    }

    public static synchronized void popMappingTransaction(ConfigHandler.ActiveMappingTransaction expected, boolean committed) {
        Deque<ConfigHandler.ActiveMappingTransaction> stack = ACTIVE_MAPPING_TRANSACTIONS.get();
        if (stack != null && !stack.isEmpty()) {
            if (expected != null && stack.peek() != expected) {
                stack.remove(expected);
            } else {
                stack.pop();
            }

            if (stack.isEmpty()) {
                ACTIVE_MAPPING_TRANSACTIONS.remove();
            }
        }

        if (expected != null) {
            OPEN_MAPPING_TRANSACTIONS.remove(expected);
            if (!committed) {
                for (Entry<ReferenceKind, Integer> entry : expected.stagedMaxima.entrySet()) {
                    Integer allocated = entry.getValue();
                    if (allocated != null && allocated > 0) {
                        int floor = maxOpenStagedMaximum(entry.getKey());
                        identifierStore(entry.getKey()).releaseTailReservation(allocated, floor);
                    }
                }
            }
        }
    }

    public static synchronized void rollbackMappingSavepoint(
        ConfigHandler.ActiveMappingTransaction tx, EnumMap<ReferenceKind, Integer> previousStagedMaxima, EnumMap<ReferenceKind, Integer> currentStagedMaxima
    ) {
        if (tx != null && currentStagedMaxima != null) {
            EnumMap<ReferenceKind, Integer> rolledBack = new EnumMap<>(currentStagedMaxima);
            currentStagedMaxima.clear();
            if (previousStagedMaxima != null) {
                currentStagedMaxima.putAll(previousStagedMaxima);
            }

            for (Entry<ReferenceKind, Integer> entry : rolledBack.entrySet()) {
                ReferenceKind kind = entry.getKey();
                Integer allocated = entry.getValue();
                if (allocated != null && allocated >= 1) {
                    int previous = previousStagedMaxima == null ? 0 : previousStagedMaxima.getOrDefault(kind, 0);
                    if (allocated > previous) {
                        int floor = maxOpenStagedMaximum(kind);
                        identifierStore(kind).releaseTailReservation(allocated, floor);
                    }
                }
            }
        }
    }

    private static int maxOpenStagedMaximum(ReferenceKind kind) {
        int max = 0;

        for (ConfigHandler.ActiveMappingTransaction tx : OPEN_MAPPING_TRANSACTIONS) {
            Integer staged = tx.stagedMaxima.get(kind);
            if (staged != null && staged > max) {
                max = staged;
            }
        }

        return max;
    }

    private static ConfigHandler.ActiveMappingTransaction currentMappingTransaction() {
        Deque<ConfigHandler.ActiveMappingTransaction> stack = ACTIVE_MAPPING_TRANSACTIONS.get();
        return stack != null && !stack.isEmpty() ? stack.peek() : null;
    }

    public static synchronized void publishStagedReferences(List<ConfigHandler.StagedMappingEntry> stagedEntries, EnumMap<ReferenceKind, Integer> stagedMaxima) {
        if (stagedEntries != null) {
            for (ConfigHandler.StagedMappingEntry entry : stagedEntries) {
                if (entry.id >= 1 && entry.value != null) {
                    ConfigHandler.IdentifierStore store = identifierStore(entry.kind);
                    if (entry.kind == ReferenceKind.BLOCK_DATA) {
                        reconcileStagedBlockData(store, entry.id, entry.value, entry.reconciled);
                    } else {
                        Integer existingId = store.values.get().get(entry.value);
                        String existingValue = store.reversed.get().get(entry.id);
                        if ((existingId == null || existingId == entry.id) && (existingValue == null || entry.value.equals(existingValue))) {
                            store.store(entry.id, entry.value);
                        }
                    }
                }
            }
        }

        if (stagedMaxima != null) {
            for (Entry<ReferenceKind, Integer> entry : stagedMaxima.entrySet()) {
                ConfigHandler.IdentifierStore store = identifierStore(entry.getKey());
                Integer maxId = entry.getValue();
                if (maxId != null) {
                    store.advanceCommittedMaximum(maxId);
                }
            }
        }
    }

    private static void reconcileStagedBlockData(ConfigHandler.IdentifierStore store, int id, String value, boolean reconciled) {
        Map<String, Integer> names = store.values.get();
        Map<Integer, String> identifiers = store.reversed.get();
        boolean ownsCache = store.ownsCache();
        String cachePrefix = prefix;
        Integer cachedPrevId = null;
        Integer cachedValuePrevId = null;
        String cachedExistingValue = null;
        if (ownsCache) {
            String dataHash = DatabaseMappingCache.sha256Hex(value);
            cachedPrevId = MAPPING_CACHE.dataId(cachePrefix, store.table, dataHash);
            cachedValuePrevId = MAPPING_CACHE.dataValueId(cachePrefix, store.table, value);
            cachedExistingValue = MAPPING_CACHE.dataValue(cachePrefix, store.table, id);
        }

        boolean invalidateEncodedCache = reconciled;
        Integer existingId = names.get(value);
        if (existingId != null && existingId != id || cachedPrevId != null && cachedPrevId != id || cachedValuePrevId != null && cachedValuePrevId != id) {
            invalidateEncodedCache = true;
        }

        synchronized (identifiers) {
            invalidateEncodedCache |= removeStaleReverseBlockData(identifiers, existingId, id, value);
            invalidateEncodedCache |= removeStaleReverseBlockData(identifiers, cachedPrevId, id, value);
            invalidateEncodedCache |= removeStaleReverseBlockData(identifiers, cachedValuePrevId, id, value);
            if (identifiers instanceof ConfigHandler.ReverseIndexedLruMap) {
                ConfigHandler.ReverseIndexedLruMap<Integer, String> trackedIdentifiers = (ConfigHandler.ReverseIndexedLruMap<Integer, String>)identifiers;

                for (Integer staleId : trackedIdentifiers.keysForValue(value)) {
                    invalidateEncodedCache |= removeStaleReverseBlockData(identifiers, staleId, id, value);
                }
            }

            String existingValue = identifiers.get(id);
            if (existingValue != null && !value.equals(existingValue)) {
                invalidateEncodedCache = true;
                if (Integer.valueOf(id).equals(names.get(existingValue))) {
                    names.remove(existingValue);
                }
            }

            if (cachedExistingValue != null && !value.equals(cachedExistingValue)) {
                invalidateEncodedCache = true;
                if (!cachedExistingValue.equals(existingValue) && Integer.valueOf(id).equals(names.get(cachedExistingValue))) {
                    names.remove(cachedExistingValue);
                }
            }

            if (names instanceof ConfigHandler.ReverseIndexedLruMap) {
                ConfigHandler.ReverseIndexedLruMap<String, Integer> trackedNames = (ConfigHandler.ReverseIndexedLruMap<String, Integer>)names;
                Integer boxedId = id;

                for (String staleValue : trackedNames.keysForValue(boxedId)) {
                    if (!value.equals(staleValue)) {
                        invalidateEncodedCache = true;
                        if (boxedId.equals(names.get(staleValue))) {
                            names.remove(staleValue);
                        }
                    }
                }
            }

            names.put(value, id);
            identifiers.put(id, value);
            store.advanceCommittedMaximum(id);
            if (ownsCache) {
                cacheInMappingCache(ReferenceKind.BLOCK_DATA, store.table, id, value);
            }
        }

        if (invalidateEncodedCache) {
            BlockUtils.invalidateBlockDataCache();
        }
    }

    private static boolean removeStaleReverseBlockData(Map<Integer, String> identifiers, Integer candidateId, int currentId, String value) {
        if (candidateId != null && candidateId != currentId && value.equals(identifiers.get(candidateId))) {
            identifiers.remove(candidateId);
            return true;
        } else {
            return false;
        }
    }

    private static void cacheInMappingCache(ReferenceKind kind, String table, int id, String value) {
        if (id > 0 && value != null) {
            if (kind == ReferenceKind.BLOCK_DATA) {
                MAPPING_CACHE.putData(prefix, table, id, value);
            } else {
                MAPPING_CACHE.put(prefix, table, value, id);
            }
        }
    }

    private static Integer lookupMappingCacheId(ConfigHandler.IdentifierStore store, String value) {
        if (value == null || !store.ownsCache()) {
            return null;
        }

        if (store.kind != ReferenceKind.BLOCK_DATA) {
            return MAPPING_CACHE.id(prefix, store.table, value);
        }

        String hash = DatabaseMappingCache.sha256Hex(value);
        Integer id = MAPPING_CACHE.dataId(prefix, store.table, hash);
        if (id != null) {
            String cachedValue = MAPPING_CACHE.dataValue(prefix, store.table, id);
            if (cachedValue == null || value.equals(cachedValue)) {
                return id;
            }
        }

        return null;
    }

    private static String lookupMappingCacheValue(ConfigHandler.IdentifierStore store, int id) {
        if (id < 1 || !store.ownsCache()) {
            return null;
        } else {
            return store.kind == ReferenceKind.BLOCK_DATA ? MAPPING_CACHE.dataValue(prefix, store.table, id) : MAPPING_CACHE.name(prefix, store.table, id);
        }
    }

    public static int resolveIdentifierId(ConfigHandler.CacheType type, String value, boolean create) {
        ConfigHandler.IdentifierStore store = identifierStore(type.kind);
        ConfigHandler.ActiveMappingTransaction activeTx = currentMappingTransaction();
        if (activeTx != null) {
            Integer staged = activeTx.stagedId(store, value);
            if (staged != null) {
                return staged;
            }
        }

        Integer cached = store.values.get().get(value);
        if (cached == null) {
            cached = lookupMappingCacheId(store, value);
        }

        if (cached != null) {
            return cached;
        }

        if (databaseType == null) {
            return -1;
        }

        boolean clickHouse = databaseType.isClickHouse();
        boolean scopedWrite = activeTx != null
            || Process.isConsumerWriteFailurePropagationActive()
            || net.coreprotect.consumer.Consumer.isConsumerThread()
            || net.coreprotect.consumer.Consumer.isWriteLockedByCurrentThread();
        if (clickHouse) {
            if (create && !scopedWrite && CoreProtectRuntime.hasBoundActiveRuntime() && !CoreProtectRuntime.active().canAcquireUnscopedRead()) {
                return -1;
            }

            if (!net.coreprotect.consumer.Consumer.tryLockDatabaseAccess()) {
                return -1;
            }

            try {
                return resolveMissingIdentifierId(store, value, create);
            } finally {
                net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
            }
        } else {
            if (create && !scopedWrite) {
                if (CoreProtectRuntime.hasBoundActiveRuntime() && !CoreProtectRuntime.active().canAllocateInMemoryIdentifier()) {
                    return -1;
                }

                if ((
                        net.coreprotect.consumer.Consumer.isDatabaseReloadBlocked()
                            || net.coreprotect.consumer.Consumer.isDatabaseReloadRunning()
                            || net.coreprotect.consumer.Consumer.isDatabaseReloadPaused()
                    )
                    && !DuckDBRecovery.isPending()) {
                    return -1;
                }
            }

            return resolveMissingIdentifierId(store, value, create);
        }
    }

    private static boolean isScopedIdentifierWriteContext() {
        return currentMappingTransaction() != null
            || Process.isConsumerWriteFailurePropagationActive()
            || net.coreprotect.consumer.Consumer.isConsumerThread()
            || net.coreprotect.consumer.Consumer.isWriteLockedByCurrentThread();
    }

    private static boolean canAccessReadDatabase() {
        return isScopedIdentifierWriteContext()
            || !net.coreprotect.consumer.Consumer.isDatabaseReloadBlocked() && CoreProtectRuntime.canAcquireActiveUnscopedRead();
    }

    private static ConfigHandler.IdentifierReadSession openIdentifierReadConnection(boolean checkLock, int maxRetries) throws SQLException {
        boolean scopedWrite = isScopedIdentifierWriteContext();
        if (scopedWrite || !net.coreprotect.consumer.Consumer.isDatabaseReloadBlocked() && CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
            boolean locked = false;
            if (!scopedWrite) {
                if (!net.coreprotect.consumer.Consumer.tryLockDatabaseAccess()) {
                    return null;
                }

                locked = true;
            }

            boolean transferLock = false;

            try {
                Connection raw = maxRetries < 0 ? Database.getConnection(checkLock) : Database.getConnection(checkLock, maxRetries);
                if (raw == null) {
                    return null;
                }

                Connection connection = scopedWrite ? raw : CoreProtectRuntime.acquirePostOpenReadConnection(raw);
                if (connection == null) {
                    return null;
                }

                transferLock = true;
                return new ConfigHandler.IdentifierReadSession(connection, locked);
            } finally {
                if (locked && !transferLock) {
                    net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
                }
            }
        } else {
            return null;
        }
    }

    private static int findAndCacheRelationalBlockDataId(ConfigHandler.IdentifierStore store, String value) {
        try (ConfigHandler.IdentifierReadSession read = openIdentifierReadConnection(true, 0)) {
            if (read != null && read.connection != null) {
                Integer existingId = Database.findBlockDataId(read.connection, prefix, DatabaseMappingCache.sha256Hex(value), value);
                if (existingId != null && existingId > 0) {
                    store.store(existingId, value);
                    return existingId;
                }
            }
        } catch (Exception exception) {
            if (!isMissingDatabaseLockTable(exception)) {
                ErrorReporter.report(exception);
            }
        }

        return -1;
    }

    private static int findAndCacheClickHouseIdentifierId(ConfigHandler.IdentifierStore store, String value) {
        boolean scopedWrite = isScopedIdentifierWriteContext();
        if (scopedWrite || !net.coreprotect.consumer.Consumer.isDatabaseReloadBlocked() && CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
            boolean locked = false;
            if (!scopedWrite) {
                if (!net.coreprotect.consumer.Consumer.tryLockDatabaseAccess()) {
                    return -1;
                }

                locked = true;
            }

            try {
                int foundId = Database.findClickHouseIdentifierId(store.kind, value);
                if (foundId > 0) {
                    store.store(foundId, value);
                    return foundId;
                } else {
                    return -1;
                }
            } catch (Exception exception) {
                throw new IllegalStateException(
                    "Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception
                );
            } finally {
                if (locked) {
                    net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
                }
            }
        } else {
            return -1;
        }
    }

    private static int resolveMissingIdentifierId(ConfigHandler.IdentifierStore store, String value, boolean create) {
        int id;
        boolean clickHouse;
        synchronized (ConfigHandler.class) {
            ConfigHandler.ActiveMappingTransaction activeTx = currentMappingTransaction();
            if (activeTx != null) {
                Integer staged = activeTx.stagedId(store, value);
                if (staged != null) {
                    return staged;
                }
            }

            Integer cached = store.values.get().get(value);
            if (cached == null) {
                cached = lookupMappingCacheId(store, value);
            }

            if (cached != null) {
                return cached;
            }

            if (databaseType == null) {
                return -1;
            }

            clickHouse = databaseType.isClickHouse();
            if (!clickHouse && activeTx != null) {
                if (store.kind != ReferenceKind.BLOCK_DATA) {
                    if (!create) {
                        return -1;
                    }

                    int stagedId = activeTx.nextId(store);
                    if (stagedId >= 1 && store.canStore(stagedId, value)) {
                        try {
                            activeTx.batch.addReference(store.kind, 0, stagedId, value);
                        } catch (Exception exception) {
                            throw new IllegalStateException(
                                "Unable to stage " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception
                            );
                        }

                        return stagedId;
                    }

                    return -1;
                }

                int var10000;
                try {
                    activeTx.batch.flushDuckDBBlockAppenderIfNeeded();
                    int resolvedId = Database.resolveOrInsertBlockDataId(
                        activeTx.connection, activeTx.databaseType, prefix, value, create, () -> activeTx.nextId(store)
                    );
                    if (resolvedId < 1) {
                        return -1;
                    }

                    store.observeReservedId(resolvedId);
                    activeTx.observeId(ReferenceKind.BLOCK_DATA, resolvedId);
                    activeTx.stageData(store.table, DatabaseMappingCache.sha256Hex(value), resolvedId, value);
                    var10000 = resolvedId;
                } catch (Exception exception) {
                    throw new IllegalStateException("Unable to resolve staged blockdata identifier for " + value, exception);
                }

                return var10000;
            }

            if (clickHouse) {
                int foundId;
                try {
                    foundId = Database.findClickHouseIdentifierId(store.kind, value);
                } catch (Exception exception) {
                    throw new IllegalStateException(
                        "Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception
                    );
                }

                if (foundId > 0) {
                    store.store(foundId, value);
                    return foundId;
                }
            } else if (store.kind == ReferenceKind.BLOCK_DATA && Database.hasConnection()) {
                int existingId = findAndCacheRelationalBlockDataId(store, value);
                if (existingId > 0) {
                    return existingId;
                }
            } else if (create && !Config.getGlobal().DATABASE_LOCK && reloadIdentifierCache(store.kind)) {
                cached = store.values.get().get(value);
                if (cached == null) {
                    cached = lookupMappingCacheId(store, value);
                }

                if (cached != null) {
                    return cached;
                }
            }

            if (!create) {
                return -1;
            }

            id = allocateIdentifierId(store, value, store.currentAllocationBase());
            if (id == -1 || !store.canStore(id, value)) {
                if (clickHouse) {
                    throw new IllegalStateException("Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value);
                }

                return -1;
            }

            if (clickHouse) {
                publishClickHouseIdentifiers(store.kind, Map.of(id, value));
            }

            store.store(id, value);
        }

        if (!clickHouse) {
            queueIdentifier(store.kind, id, value);
        }

        return id;
    }

    private static void publishClickHouseIdentifiers(ReferenceKind kind, Map<Integer, String> identifiers) {
        if (!identifiers.isEmpty()) {
            if (net.coreprotect.consumer.Consumer.isPersistenceHalted()) {
                throw new IllegalStateException("Database persistence halted before the ClickHouse identifiers could be published");
            }

            try {
                Database.publishClickHouseIdentifiers(kind, identifiers);
            } catch (SQLException exception) {
                throw new IllegalStateException("Unable to publish ClickHouse " + kind.name().toLowerCase(Locale.ROOT) + " identifiers", exception);
            }
        }
    }

    private static boolean queueIdentifier(ReferenceKind kind, int id, String value) {
        switch (kind) {
            case ART:
                return Queue.tryQueueIdentifierInsert(22, id, value);
            case BLOCK_DATA:
                return Queue.tryQueueIdentifierInsert(25, id, value);
            case ENTITY:
                return Queue.tryQueueIdentifierInsert(23, id, value);
            case MATERIAL:
                return Queue.tryQueueIdentifierInsert(21, id, value);
            case WORLD:
                return Queue.tryQueueIdentifierInsert(9, id, value);
            default:
                throw new IllegalArgumentException("Unsupported identifier cache: " + kind);
        }
    }

    public static synchronized void cachePublishedIdentifier(ReferenceKind kind, int id, String value) {
        ConfigHandler.IdentifierStore store = identifierStore(kind);
        if (store.canStore(id, value)) {
            store.store(id, value);
        }
    }

    public static void insertQueuedIdentifier(ConsumerWriteBatch batch, Statement statement, ReferenceKind kind, int index, Object candidate, int id) throws Exception {
        if (candidate instanceof String) {
            String value = (String)candidate;
            ConfigHandler.IdentifierStore store = identifierStore(kind);
            boolean clickHouse = databaseType != null && databaseType.isClickHouse();
            if (!clickHouse) {
                boolean exists;
                try (ResultSet rows = statement.executeQuery("SELECT id FROM " + prefix + store.table + " WHERE id=" + id + " LIMIT 1")) {
                    exists = rows.next();
                }

                if (exists) {
                    Chat.console(Phrase.build(Phrase.CACHE_ERROR, kind == ReferenceKind.BLOCK_DATA ? "blockdata" : store.valueColumn));
                    Chat.console(Phrase.build(Phrase.CACHE_RELOAD, kind == ReferenceKind.WORLD ? "\u0000{2}" : "\u0000{1}"));
                    loadIdentifierCache(statement, kind, true);
                    return;
                }
            }

            synchronized (ConfigHandler.class) {
                if (!store.canStore(id, value)) {
                    throw new SQLException("Identifier mapping changed for " + store.table + " row " + id);
                }

                batch.addReference(kind, index, id, value);
                if (!(batch instanceof RelationalConsumerWriteBatch) && !(batch instanceof ClickHouseConsumerWriteBatch)) {
                    store.store(id, value);
                }
            }
        }
    }

    public static String getIdentifierValue(ConfigHandler.CacheType type, int id) {
        ConfigHandler.IdentifierStore store = identifierStore(type.kind);
        ConfigHandler.ActiveMappingTransaction activeTx = currentMappingTransaction();
        if (activeTx != null) {
            String staged = activeTx.stagedValue(store, id);
            if (staged != null) {
                return staged;
            }
        }

        String value = store.reversed.get().get(id);
        if (value == null && store.ownsCache()) {
            value = lookupMappingCacheValue(store, id);
        }

        if (value != null || id < 1 || databaseType == null) {
            return value;
        }

        if (!databaseType.isClickHouse()) {
            if (type != ConfigHandler.CacheType.BLOCKDATA) {
                return null;
            }

            if (activeTx != null && activeTx.connection != null) {
                return loadMissingBlockDataValue(store, activeTx.connection, id, activeTx);
            }

            if (Database.hasConnection() && net.coreprotect.consumer.Consumer.tryLockDatabaseAccess()) {
                try {
                    return loadMissingBlockDataValue(store, null, id, null);
                } finally {
                    net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
                }
            } else {
                return null;
            }
        } else {
            if (!net.coreprotect.consumer.Consumer.tryLockDatabaseAccess()) {
                return null;
            }

            try {
                return databaseType != null && databaseType.isClickHouse() ? loadMissingIdentifierValue(store, id) : store.reversed.get().get(id);
            } finally {
                net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
            }
        }
    }

    private static synchronized String loadMissingBlockDataValue(
        ConfigHandler.IdentifierStore store, Connection txConnection, int id, ConfigHandler.ActiveMappingTransaction activeTx
    ) {
        String value = store.reversed.get().get(id);
        if (value == null && store.ownsCache()) {
            value = lookupMappingCacheValue(store, id);
        }

        if (value != null) {
            return value;
        }

        if (databaseType == null || databaseType.isClickHouse()) {
            return null;
        }

        if (txConnection == null) {
            try (Connection connection = Database.getConnection(true, 0)) {
                if (connection == null) {
                    return null;
                }

                value = queryBlockDataValue(connection, id);
                if (value != null) {
                    store.store(id, value);
                }

                return value;
            } catch (Exception e) {
                if (!isMissingDatabaseLockTable(e)) {
                    ErrorReporter.report(e);
                }

                return null;
            }
        } else {
            if (activeTx != null && activeTx.batch != null) {
                try {
                    activeTx.batch.flushDuckDBBlockAppenderIfNeeded();
                } catch (Exception e) {
                    if (!isMissingDatabaseLockTable(e)) {
                        ErrorReporter.report(e);
                    }

                    return null;
                }
            }

            value = queryBlockDataValue(txConnection, id);
            if (value != null && activeTx != null) {
                activeTx.stageData(store.table, DatabaseMappingCache.sha256Hex(value), id, value);
            }

            return value;
        }
    }

    private static String queryBlockDataValue(Connection connection, int id) {
        String sql = "SELECT data FROM " + prefix + "blockdata_map WHERE id = ? LIMIT 1";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, id);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet != null && resultSet.next()) {
                    return resultSet.getString(1);
                }
            }
        } catch (SQLException e) {
            if (!isMissingDatabaseLockTable(e)) {
                ErrorReporter.report(e);
            }
        }

        return null;
    }

    private static synchronized String loadMissingIdentifierValue(ConfigHandler.IdentifierStore store, int id) {
        String value = store.reversed.get().get(id);
        if (value != null) {
            return value;
        }

        try {
            value = Database.findClickHouseIdentifierValue(store.kind, id);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier " + id, exception);
        }

        if (value != null) {
            store.store(id, value);
        }

        return value;
    }

    private static int allocateIdentifierId(ConfigHandler.IdentifierStore store, String value, int currentMaximum) {
        if (databaseType != null && databaseType.isClickHouse()) {
            try {
                return Database.nextClickHouseIdentifierId(store.kind, value, currentMaximum);
            } catch (Exception exception) {
                throw new IllegalStateException(
                    "Unable to allocate ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception
                );
            }
        } else {
            return currentMaximum + 1;
        }
    }

    private static ConfigHandler.IdentifierStore identifierStore(ReferenceKind kind) {
        ConfigHandler.IdentifierStore store = IDENTIFIER_STORES.get(kind);
        if (store == null) {
            throw new IllegalArgumentException("Unsupported identifier cache: " + kind);
        } else {
            return store;
        }
    }

    private static Map<ReferenceKind, ConfigHandler.IdentifierStore> identifierStores() {
        Map<ReferenceKind, ConfigHandler.IdentifierStore> stores = new EnumMap<>(ReferenceKind.class);
        stores.put(
            ReferenceKind.MATERIAL,
            new ConfigHandler.IdentifierStore(
                ReferenceKind.MATERIAL,
                "material_map",
                "material",
                () -> materials,
                map -> materials = map,
                () -> materialsReversed,
                map -> materialsReversed = map,
                () -> materialId,
                id -> materialId = id
            )
        );
        stores.put(
            ReferenceKind.BLOCK_DATA,
            new ConfigHandler.IdentifierStore(
                ReferenceKind.BLOCK_DATA,
                "blockdata_map",
                "data",
                () -> blockdata,
                map -> blockdata = map,
                () -> blockdataReversed,
                map -> blockdataReversed = map,
                () -> blockdataId,
                id -> blockdataId = id
            )
        );
        stores.put(
            ReferenceKind.ART,
            new ConfigHandler.IdentifierStore(
                ReferenceKind.ART, "art_map", "art", () -> art, map -> art = map, () -> artReversed, map -> artReversed = map, () -> artId, id -> artId = id
            )
        );
        stores.put(
            ReferenceKind.ENTITY,
            new ConfigHandler.IdentifierStore(
                ReferenceKind.ENTITY,
                "entity_map",
                "entity",
                () -> entities,
                map -> entities = map,
                () -> entitiesReversed,
                map -> entitiesReversed = map,
                () -> entityId,
                id -> entityId = id
            )
        );
        stores.put(
            ReferenceKind.WORLD,
            new ConfigHandler.IdentifierStore(
                ReferenceKind.WORLD,
                "world",
                "world",
                () -> worlds,
                map -> worlds = map,
                () -> worldsReversed,
                map -> worldsReversed = map,
                () -> worldId,
                id -> worldId = id
            )
        );
        return stores;
    }

    private static boolean loadIdentifierCache(Statement statement, ReferenceKind kind) {
        return loadIdentifierCache(statement, kind, false);
    }

    private static synchronized boolean loadIdentifierCache(Statement statement, ReferenceKind kind, boolean preserveQueued) {
        ConfigHandler.IdentifierStore store = identifierStore(kind);
        store.syncExternalResetIfNeeded();
        boolean boundedLru = kind == ReferenceKind.BLOCK_DATA;

        try {
            ConfigHandler.IdentifierCache cache = loadIdentifierCache(statement, store.table, store.valueColumn, boundedLru);
            if (preserveQueued) {
                Map<Integer, String> existing = store.reversed.get();
                synchronized (existing) {
                    existing.forEach((id, value) -> {
                        if (value != null && !cache.reversed.containsKey(id) && !cache.values.containsKey(value)) {
                            cache.reversed.put(id, value);
                            cache.values.put(value, id);
                        }
                    });
                }

                cache.maximumId = Math.max(cache.maximumId, store.maximum.getAsInt());
            }

            MAPPING_CACHE.invalidate(prefix, store.table);
            if (boundedLru) {
                synchronized (cache.reversed) {
                    cache.reversed.forEach((id, value) -> {
                        if (id != null && id > 0 && value != null) {
                            MAPPING_CACHE.putData(prefix, store.table, id, value);
                        }
                    });
                }

                store.installMaps(cache.values, cache.reversed, cache.maximumId, preserveQueued);
            } else {
                cache.values.forEach((value, id) -> {
                    if (id != null && id > 0 && value != null) {
                        MAPPING_CACHE.put(prefix, store.table, value, id);
                    }
                });
                store.installMaps(syncMap(cache.values), syncMap(cache.reversed), cache.maximumId, preserveQueued);
            }

            return true;
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean reloadIdentifierCache(ReferenceKind kind) {
        try (ConfigHandler.IdentifierReadSession read = openIdentifierReadConnection(true, -1)) {
            if (read != null && read.connection != null) {
                try (Statement statement = read.connection.createStatement()) {
                    return loadIdentifierCache(statement, kind, true);
                }
            } else {
                return false;
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean loadWorldsFromDatabase(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.WORLD);
    }

    public static boolean loadWorlds(Statement statement) {
        return Bukkit.isPrimaryThread() ? loadWorlds(statement, captureWorldNames()) : loadWorldsFromDatabase(statement);
    }

    private static synchronized boolean loadWorlds(Statement statement, List<String> worldNames) {
        try {
            ConfigHandler.IdentifierCache cache = loadIdentifierCache(statement, "world", "world", false);
            Map<Integer, String> queuedWorlds = new HashMap<>();

            for (String worldname : worldNames) {
                if (!cache.values.containsKey(worldname)) {
                    int id = allocateIdentifierId(identifierStore(ReferenceKind.WORLD), worldname, cache.maximumId);
                    if (id == -1) {
                        return false;
                    }

                    cache.maximumId = Math.max(cache.maximumId, id);
                    cache.values.put(worldname, id);
                    cache.reversed.put(id, worldname);
                    queuedWorlds.put(id, worldname);
                }
            }

            boolean clickHouse = databaseType != null && databaseType.isClickHouse();
            if (clickHouse) {
                publishClickHouseIdentifiers(ReferenceKind.WORLD, queuedWorlds);
            }

            MAPPING_CACHE.invalidate(prefix, "world");
            cache.values.forEach((value, idx) -> {
                if (idx != null && idx > 0 && value != null) {
                    MAPPING_CACHE.put(prefix, "world", value, idx);
                }
            });
            identifierStore(ReferenceKind.WORLD).installMaps(syncMap(cache.values), syncMap(cache.reversed), cache.maximumId, false);
            if (!clickHouse) {
                queueIdentifiers(ReferenceKind.WORLD, queuedWorlds);
            }

            return true;
        } catch (Exception e) {
            if (databaseType != null && databaseType.isClickHouse() && e instanceof IllegalStateException) {
                throw (IllegalStateException)e;
            }

            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean queueIdentifiers(ReferenceKind kind, Map<Integer, String> identifiers) {
        for (Entry<Integer, String> identifier : identifiers.entrySet()) {
            if (!queueIdentifier(kind, identifier.getKey(), identifier.getValue())) {
                return false;
            }
        }

        return true;
    }

    private static boolean checkDatabaseLock(Statement statement) {
        return checkDatabaseLock(statement, false);
    }

    private static boolean checkDatabaseLock(Statement statement, boolean allowMissingMySQLTable) {
        try {
            if (Config.getGlobal().DATABASE_LOCK) {
                boolean locked = true;
                boolean lockMessage = false;
                int unixtimestamp = (int)(System.currentTimeMillis() / 1000L);
                int waitTime = unixtimestamp + 15;

                while (locked) {
                    locked = false;
                    unixtimestamp = (int)(System.currentTimeMillis() / 1000L);
                    int checkTime = unixtimestamp - 15;
                    CoreProtectRuntime.RetainedDatabaseLockTarget retainedTarget = CoreProtectRuntime.active().retainedDatabaseLockTarget();
                    String retainedClause = "";
                    if (retainedTarget != null
                        && retainedTarget.lockTime() != null
                        && databaseType.isDuckDB()
                        && duckdb != null
                        && !duckdb.isBlank()
                        && retainedTarget.matches(databaseType, resolveDatabasePath(duckdb), prefix)) {
                        retainedClause = " AND time != '" + retainedTarget.lockTime() + "'";
                    }

                    String query = "SELECT * FROM "
                        + prefix
                        + "database_lock WHERE rowid='1' AND (status='2' OR (status='1' AND time >= '"
                        + checkTime
                        + "'"
                        + retainedClause
                        + ")) LIMIT 1";

                    try (ResultSet rs = statement.executeQuery(query)) {
                        while (rs.next()) {
                            if (unixtimestamp >= waitTime) {
                                Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_2));
                                Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_3));
                                Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_4));
                                return false;
                            }

                            if (!lockMessage) {
                                Chat.sendConsoleMessage("[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_1));
                                lockMessage = true;
                            }

                            Thread.sleep(1000L);
                            locked = true;
                        }
                    } catch (SQLException e) {
                        if (allowMissingMySQLTable && e.getErrorCode() == 1146 && "42S02".equals(e.getSQLState())) {
                            return true;
                        }

                        throw e;
                    }
                }
            }

            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static void cleanupFailedInitialization(boolean startup) {
        if (startup) {
            serverRunning = false;
            ListenerHandler.unregisterNetworking();
        }

        Database.closeConnection();
    }

    private static ConfigHandler.ServerStateSnapshot captureServerStateSnapshotIfAvailable() {
        return Bukkit.getServer() == null
            ? new ConfigHandler.ServerStateSnapshot(Collections.emptyList(), Collections.emptyList())
            : supplyOnPrimaryThread(ConfigHandler::captureServerStateSnapshot);
    }

    public static boolean performInitialization(boolean startup) {
        boolean databaseCutoverStarted = false;

        ConfigHandler.ServerStateSnapshot snapshot;
        try {
            boolean automaticRecovery = !startup && CoreProtectRuntime.isAutomaticRecoveryInitializationActive();
            if (automaticRecovery) {
                duckDBFallbackAllowed = false;
                applyReloadSnapshot(CoreProtectRuntime.automaticRecoverySnapshot());
            } else {
                BukkitAdapter.loadAdapter();
                SpigotAdapter.loadAdapter();
                PaperAdapter.loadAdapter();
                BlockGroup.initialize();
                prepareConfigForInitialization();
            }

            snapshot = captureServerStateSnapshotIfAvailable();
            if (!automaticRecovery) {
                applyLoadedConfig();
            }

            databaseCutoverStarted = true;
            if (!startup) {
                CoreProtectRuntime.active().markReloadDatabaseCutover();
            }

            if (!loadDatabase(null, startup, false)) {
                cleanupFailedInitialization(startup);
                return false;
            }

            if (startup) {
                ListenerHandler.registerNetworking();
            }
        } catch (CancellationException e) {
            if (startup || databaseCutoverStarted) {
                cleanupFailedInitialization(startup);
            }

            throw e;
        } catch (Exception e) {
            ErrorReporter.report(e);
            if (startup || databaseCutoverStarted) {
                cleanupFailedInitialization(startup);
            }

            return false;
        }

        boolean initialized = false;

        try {
            if (!prepareDatabaseInitialization(startup, snapshot)) {
                return false;
            }

            if (startup) {
                serverRunning = true;
            }

            if (!Patch.versionCheck(startup)) {
                return false;
            }

            Database.createDatabaseIndexes(prefix, null, databaseType, false);
            initialized = true;
            return true;
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        } finally {
            if (!initialized) {
                cleanupFailedInitialization(startup);
            }
        }
    }

    private static boolean prepareDatabaseInitialization(boolean startup) throws SQLException {
        return prepareDatabaseInitialization(startup, captureServerStateSnapshotIfAvailable());
    }

    private static boolean prepareDatabaseInitialization(boolean startup, ConfigHandler.ServerStateSnapshot snapshot) throws SQLException {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                return false;
            }

            try (Statement statement = connection.createStatement()) {
                checkPlayers(connection, snapshot.onlinePlayers);
                boolean worldsLoaded = loadWorlds(statement, snapshot.worldNames);
                boolean typesLoaded = loadTypes(statement);
                if (databaseType.isColumnar() && (!worldsLoaded || !typesLoaded)) {
                    throw new IllegalStateException("Unable to initialize columnar database identifier caches");
                }

                if (Bukkit.getServer() != null
                    && (
                        startup
                            || !CoreProtectRuntime.isAutomaticRecoveryInitializationActive()
                                && !net.coreprotect.consumer.Consumer.databaseReloadShutdownSignal().isDone()
                                && !CoreProtectRuntime.active().isShuttingDown()
                    )) {
                    try {
                        runOnPrimaryThread(() -> {
                            if (VersionUtils.checkWorldEdit()) {
                                PluginManager pluginManager = Bukkit.getServer().getPluginManager();
                                Plugin worldEditPlugin = pluginManager.getPlugin("WorldEdit");
                                if (worldEditPlugin != null && worldEditPlugin.isEnabled()) {
                                    VersionUtils.loadWorldEdit();
                                }
                            } else if (worldeditEnabled) {
                                VersionUtils.unloadWorldEdit();
                            }
                        });
                    } catch (CancellationException e) {
                        if (startup) {
                            throw e;
                        }
                    }
                }

                return !startup || Database.hasActiveRelationalLock() || Database.hasActiveClickHouseLock() || checkDatabaseLock(statement);
            }
        }
    }

    public static LookupSessionStore lookupSessionStore() {
        LookupSessionStore store = lookupSessionStore;
        if (store == null) {
            store = new LookupSessionStore();
            lookupSessionStore = store;
        }

        return store;
    }

    public static InspectSessionStore inspectSessionStore() {
        InspectSessionStore store = inspectSessionStore;
        if (store == null) {
            store = new InspectSessionStore();
            inspectSessionStore = store;
        }

        return store;
    }

    public static SavedRollbackStore savedRollbackStore() {
        SavedRollbackStore store = savedRollbackStore;
        if (store == null) {
            store = new SavedRollbackStore();
            savedRollbackStore = store;
        }

        return store;
    }

    public static void clearRollbackSessions() {
        savedRollbackStore().clearAll(lastRollback);
    }

    public static void clearRollbackConnection(Player player) {
        savedRollbackStore().clearConnection(player, lastRollback);
    }

    public static String sessionIdentity(CommandSender sender) {
        return sender == null ? null : sender.getName();
    }

    public static long nextSessionTimestamp() {
        return LookupSession.nextTimestamp();
    }

    public static Session resolveLookupSession(String name) {
        if (name != null && !name.isEmpty()) {
            synchronized (lookupThrottle) {
                Session storeSession = lookupSessionStore().get(name);
                LookupSession legacySession = lookupSessions != null ? lookupSessions.get(name) : null;
                if (storeSession == null || legacySession != null && storeSession.updatedAt() < legacySession.updatedAt()) {
                    if (legacySession != null) {
                        Integer containerId = legacySession.entityContainerId() != null
                            ? legacySession.entityContainerId()
                            : (lookupEntityContainer != null ? lookupEntityContainer.get(name) : null);
                        return new Session(legacySession, legacySession.updatedAt(), containerId);
                    } else {
                        return null;
                    }
                } else {
                    return storeSession;
                }
            }
        } else {
            return null;
        }
    }

    public static InspectSession resolveInspectSession(String name) {
        if (name != null && !name.isEmpty()) {
            synchronized (lookupThrottle) {
                InspectSession storeSession = inspectSessionStore().get(name);
                if (storeSession != null) {
                    return storeSession;
                }

                Integer legacyType = lookupType != null ? lookupType.get(name) : null;
                if (legacyType != null && legacyType != 5) {
                    String history = lookupCommand != null ? lookupCommand.get(name) : null;
                    int page = lookupPage != null ? lookupPage.getOrDefault(name, 1) : 1;
                    Integer entityId = null;
                    if (legacyType == 1 && lookupEntityContainer != null) {
                        entityId = lookupEntityContainer.get(name);
                    } else if (legacyType == 9 && lookupEntityInteraction != null) {
                        entityId = lookupEntityInteraction.get(name);
                    }

                    int x = 0;
                    int y = 0;
                    int z = 0;
                    int worldId = 0;
                    int x2 = 0;
                    int y2 = 0;
                    int z2 = 0;
                    int rowsPerPage = 0;
                    if (history != null) {
                        String[] parts = history.split("\\.", -1);
                        if (parts.length >= 4) {
                            x = parseLegacyInt(parts[0], 0);
                            y = parseLegacyInt(parts[1], 0);
                            z = parseLegacyInt(parts[2], 0);
                            worldId = parseLegacyInt(parts[3], 0);
                            if (legacyType == 1 && parts.length >= 8) {
                                x2 = parseLegacyInt(parts[4], x);
                                y2 = parseLegacyInt(parts[5], y);
                                z2 = parseLegacyInt(parts[6], z);
                                rowsPerPage = parseLegacyInt(parts[7], 0);
                            } else if (parts.length >= 6) {
                                x2 = x;
                                y2 = y;
                                z2 = z;
                                rowsPerPage = parseLegacyInt(parts[5], 0);
                                if (legacyType == 2 && entityId == null && parts.length > 6) {
                                    int parsedEntity = parseLegacyInt(parts[6], -1);
                                    if (parsedEntity >= 0) {
                                        entityId = parsedEntity;
                                    }
                                }
                            }
                        }
                    }

                    LookupSession legacyLookup = lookupSessions != null ? lookupSessions.get(name) : null;
                    long fallbackUpdatedAt = legacyLookup != null ? legacyLookup.updatedAt() : 1L;
                    return new InspectSession(legacyType, x, y, z, worldId, x2, y2, z2, page, rowsPerPage, entityId, history, fallbackUpdatedAt);
                } else {
                    return null;
                }
            }
        } else {
            return null;
        }
    }

    private static int parseLegacyInt(String value, int fallback) {
        if (value != null && !value.isEmpty()) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                return fallback;
            }
        } else {
            return fallback;
        }
    }

    public static void clearPlayerState(String playerName) {
        if (playerName != null && !playerName.isEmpty()) {
            synchronized (lookupThrottle) {
                lookupSessionStore().remove(playerName);
                inspectSessionStore().remove(playerName);
                inspecting.remove(playerName);
                lookupThrottle.remove(playerName);
                teleportThrottle.remove(playerName);
                lookupType.remove(playerName);
                lookupPage.remove(playerName);
                lookupCommand.remove(playerName);
                lookupSessions.remove(playerName);
                lookupEntityContainer.remove(playerName);
                lookupEntityInteraction.remove(playerName);
            }

            CommandThrottle.forgetPlayer(playerName);
            UiTokenStore.clearPlayer(playerName);
            entityBlockMapper.remove(playerName);
        }
    }

    public static void clearLookupSessions() {
        synchronized (lookupThrottle) {
            lookupSessionStore().clear();
            inspectSessionStore().clear();
            lookupType.clear();
            lookupPage.clear();
            lookupCommand.clear();
            lookupSessions.clear();
            lookupEntityContainer.clear();
            lookupEntityInteraction.clear();
        }
    }

    public static void clearLookupHistory() {
        clearLookupSessions();
        synchronized (lookupThrottle) {
            lookupThrottle.clear();
        }

        CommandThrottle.clearLookup();
    }

    public static void clearTransientPlayerState() {
        synchronized (lookupThrottle) {
            inspecting.clear();
            teleportThrottle.clear();
            clearLookupHistory();
        }

        clearRollbackSessions();
        CommandThrottle.clear();
        UiTokenStore.clearAll();
        entityBlockMapper.clear();
        hopperAbort.clear();
        hopperSuccess.clear();
        dispenserNoChange.clear();
        dispenserPending.clear();
        populatedChunks.clear();
        CommandHandler.clearVersionAlerts();
    }

    public static ConfigHandler.ReloadSnapshot captureReloadSnapshot() {
        Config global = Config.getGlobal();
        return new ConfigHandler.ReloadSnapshot(
            databaseType,
            sqlite,
            duckdb,
            duckdbMemoryLimit,
            duckdbThreads,
            duckdbMaxTempDirectorySize,
            global != null ? Math.min(5000, Math.max(500, global.DUCKDB_CONSUMER_DELAY)) : 2500,
            global != null ? global.CLICKHOUSE_HOST : null,
            global != null ? global.CLICKHOUSE_PORT : 0,
            global != null ? global.CLICKHOUSE_DATABASE : null,
            global != null ? global.CLICKHOUSE_USERNAME : null,
            global != null ? global.CLICKHOUSE_PASSWORD : null,
            global != null && global.CLICKHOUSE_TLS,
            global != null ? Math.min(5000, Math.max(250, global.CLICKHOUSE_CONSUMER_DELAY)) : 2500,
            host,
            port,
            database,
            username,
            password,
            global != null && global.ENABLE_SSL,
            global != null && global.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL,
            maximumPoolSize,
            prefix,
            global != null && global.DISABLE_WAL,
            global == null || global.DATABASE_LOCK,
            effectiveSqliteCheckpointIntervalSeconds(global)
        );
    }

    public static List<String> configNotes(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous != null && next != null) {
            List<String> notes = new ArrayList<>();
            if (previous.databaseType != null && next.databaseType != null && previous.databaseType != next.databaseType) {
                notes.add("Database type changed (" + previous.databaseType.getDisplayName() + " → " + next.databaseType.getDisplayName() + ").");
            }

            if ((previous.databaseType != null && previous.databaseType.isSQLite() || next.databaseType != null && next.databaseType.isSQLite())
                && !Objects.equals(previous.sqliteFile, next.sqliteFile)) {
                notes.add("SQLite file changed (" + previous.sqliteFile + " → " + next.sqliteFile + ").");
            }

            if ((previous.databaseType != null && previous.databaseType.isDuckDB() || next.databaseType != null && next.databaseType.isDuckDB())
                && !Objects.equals(previous.duckdbFile, next.duckdbFile)) {
                notes.add("DuckDB file changed (" + previous.duckdbFile + " → " + next.duckdbFile + ").");
            }

            if (previous.databaseType != null
                && next.databaseType != null
                && previous.databaseType.isDuckDB()
                && next.databaseType.isDuckDB()
                && (
                    !Objects.equals(previous.duckdbMemoryLimit, next.duckdbMemoryLimit)
                        || previous.duckdbThreads != next.duckdbThreads
                        || !Objects.equals(previous.duckdbMaxTempDirectorySize, next.duckdbMaxTempDirectorySize)
                )) {
                notes.add("DuckDB resource settings changed.");
            }

            if (previous.databaseType != null
                && next.databaseType != null
                && previous.databaseType.isClickHouse()
                && next.databaseType.isClickHouse()
                && (
                    !Objects.equals(previous.clickhouseHost, next.clickhouseHost)
                        || previous.clickhousePort != next.clickhousePort
                        || !Objects.equals(previous.clickhouseDatabase, next.clickhouseDatabase)
                        || previous.clickhouseTls != next.clickhouseTls
                )) {
                notes.add("ClickHouse endpoint settings changed.");
            }

            if (!Objects.equals(previous.tablePrefix, next.tablePrefix)) {
                notes.add("Table prefix changed (" + previous.tablePrefix + " → " + next.tablePrefix + ").");
            }

            if ((previous.databaseType != null && previous.databaseType.isSQLite() || next.databaseType != null && next.databaseType.isSQLite())
                && previous.disableWal != next.disableWal) {
                notes.add("SQLite WAL mode changed (" + (!previous.disableWal ? "WAL" : "DELETE") + " → " + (!next.disableWal ? "WAL" : "DELETE") + ").");
            }

            return notes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(notes);
        } else {
            return Collections.emptyList();
        }
    }

    public static void performDisable() {
        try {
            clearTransientPlayerState();
            EntitySpawnTracking.clearSession();
            UpdateCheckService.reset();
            DonationKeyService.reset();
            Database.closeConnection();
            ListenerHandler.unregisterNetworking();
        } catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    public static final class ActiveMappingTransaction {
        private final RelationalConsumerWriteBatch batch;
        private final TransactionStaging staging;
        private final Connection connection;
        private final DatabaseType databaseType;
        private final List<ConfigHandler.StagedMappingEntry> stagedEntries;
        private final EnumMap<ReferenceKind, Integer> stagedMaxima;

        private ActiveMappingTransaction(
            RelationalConsumerWriteBatch batch,
            TransactionStaging staging,
            Connection connection,
            DatabaseType databaseType,
            List<ConfigHandler.StagedMappingEntry> stagedEntries,
            EnumMap<ReferenceKind, Integer> stagedMaxima
        ) {
            this.batch = batch;
            this.staging = staging;
            this.connection = connection;
            this.databaseType = databaseType;
            this.stagedEntries = stagedEntries;
            this.stagedMaxima = stagedMaxima;
        }

        private int nextId(ConfigHandler.IdentifierStore store) {
            int stagedMax = this.stagedMaxima.getOrDefault(store.kind, 0);
            int next = store.reserveNextId(stagedMax);
            this.stagedMaxima.put(store.kind, next);
            return next;
        }

        private void observeId(ReferenceKind kind, int id) {
            if (id > 0) {
                this.stagedMaxima.merge(kind, id, Math::max);
            }
        }

        private Integer stagedId(ConfigHandler.IdentifierStore store, String value) {
            if (value == null) {
                return null;
            }

            if (!store.ownsCache()) {
                for (int index = this.stagedEntries.size() - 1; index >= 0; index--) {
                    ConfigHandler.StagedMappingEntry entry = this.stagedEntries.get(index);
                    if (entry.kind == store.kind && value.equals(entry.value)) {
                        return entry.id;
                    }
                }

                return null;
            } else {
                if (store.kind != ReferenceKind.BLOCK_DATA) {
                    return this.staging.id(ConfigHandler.prefix, store.table, value);
                }

                String hash = DatabaseMappingCache.sha256Hex(value);
                Integer id = this.staging.dataId(ConfigHandler.prefix, store.table, hash);
                if (id != null) {
                    String stagedValue = this.staging.dataValue(ConfigHandler.prefix, store.table, id);
                    if (stagedValue == null || value.equals(stagedValue)) {
                        return id;
                    }
                }

                return null;
            }
        }

        private String stagedValue(ConfigHandler.IdentifierStore store, int id) {
            if (id < 1) {
                return null;
            }

            if (!store.ownsCache()) {
                for (int index = this.stagedEntries.size() - 1; index >= 0; index--) {
                    ConfigHandler.StagedMappingEntry entry = this.stagedEntries.get(index);
                    if (entry.kind == store.kind && entry.id == id) {
                        return entry.value;
                    }
                }

                return null;
            } else {
                return store.kind == ReferenceKind.BLOCK_DATA
                    ? this.staging.dataValue(ConfigHandler.prefix, store.table, id)
                    : this.staging.name(ConfigHandler.prefix, store.table, id);
            }
        }

        private void stageData(String table, String dataHash, int id, String value) {
            this.staging.putData(ConfigHandler.prefix, table, dataHash, id, value);
            this.stagedEntries.add(new ConfigHandler.StagedMappingEntry(ReferenceKind.BLOCK_DATA, id, value));
        }
    }

    public enum CacheType {
        MATERIALS(ReferenceKind.MATERIAL),
        BLOCKDATA(ReferenceKind.BLOCK_DATA),
        ART(ReferenceKind.ART),
        ENTITIES(ReferenceKind.ENTITY),
        WORLDS(ReferenceKind.WORLD);

        private final ReferenceKind kind;

        CacheType(ReferenceKind kind) {
            this.kind = kind;
        }
    }

    private static final class IdentifierCache {
        private final Map<String, Integer> values;
        private final Map<Integer, String> reversed;
        private int maximumId;

        private IdentifierCache(Map<String, Integer> values, Map<Integer, String> reversed, int maximumId) {
            this.values = values;
            this.reversed = reversed;
            this.maximumId = maximumId;
        }
    }

    private static final class IdentifierReadSession implements AutoCloseable {
        private final Connection connection;
        private final boolean unlockConsumerAccess;

        private IdentifierReadSession(Connection connection, boolean unlockConsumerAccess) {
            this.connection = connection;
            this.unlockConsumerAccess = unlockConsumerAccess;
        }

        @Override
        public void close() throws SQLException {
            try {
                if (this.connection != null) {
                    this.connection.close();
                }
            } finally {
                if (this.unlockConsumerAccess) {
                    net.coreprotect.consumer.Consumer.unlockDatabaseAccess();
                }
            }
        }
    }

    private static final class IdentifierStore {
        private final ReferenceKind kind;
        private final String table;
        private final String valueColumn;
        private final Supplier<Map<String, Integer>> values;
        private final Consumer<Map<String, Integer>> valuesSetter;
        private final Supplier<Map<Integer, String>> reversed;
        private final Consumer<Map<Integer, String>> reversedSetter;
        private final IntSupplier maximum;
        private final IntConsumer maximumSetter;
        private volatile Map<String, Integer> ownedValues;
        private volatile Map<Integer, String> ownedReversed;
        private int committedMaximumSnapshot;
        private int reservedMaximum;
        private Map<String, Integer> observedValues;
        private Map<Integer, String> observedReversed;

        private IdentifierStore(
            ReferenceKind kind,
            String table,
            String valueColumn,
            Supplier<Map<String, Integer>> values,
            Consumer<Map<String, Integer>> valuesSetter,
            Supplier<Map<Integer, String>> reversed,
            Consumer<Map<Integer, String>> reversedSetter,
            IntSupplier maximum,
            IntConsumer maximumSetter
        ) {
            this.kind = kind;
            this.table = table;
            this.valueColumn = valueColumn;
            this.values = values;
            this.valuesSetter = valuesSetter;
            this.reversed = reversed;
            this.reversedSetter = reversedSetter;
            this.maximum = maximum;
            this.maximumSetter = maximumSetter;
            this.ownedValues = values.get();
            this.ownedReversed = reversed.get();
            this.committedMaximumSnapshot = maximum.getAsInt();
            this.reservedMaximum = this.committedMaximumSnapshot;
            this.observedValues = this.ownedValues;
            this.observedReversed = this.ownedReversed;
        }

        private boolean ownsValuesMap() {
            return this.values.get() == this.ownedValues;
        }

        private boolean ownsReversedMap() {
            return this.reversed.get() == this.ownedReversed;
        }

        private boolean ownsCache() {
            return this.ownsValuesMap() && this.ownsReversedMap();
        }

        private void syncExternalResetIfNeeded() {
            int currentMax = this.maximum.getAsInt();
            Map<String, Integer> currentValues = this.values.get();
            Map<Integer, String> currentReversed = this.reversed.get();
            if (currentMax != this.committedMaximumSnapshot || currentValues != this.observedValues || currentReversed != this.observedReversed) {
                this.committedMaximumSnapshot = currentMax;
                this.reservedMaximum = Math.max(currentMax, ConfigHandler.maxOpenStagedMaximum(this.kind));
                this.observedValues = currentValues;
                this.observedReversed = currentReversed;
            }
        }

        private int reserveNextId(int minimumFloor) {
            this.syncExternalResetIfNeeded();
            int next = Math.max(Math.max(this.reservedMaximum, this.maximum.getAsInt()), minimumFloor) + 1;
            this.reservedMaximum = next;
            return next;
        }

        private int currentAllocationBase() {
            this.syncExternalResetIfNeeded();
            return Math.max(this.reservedMaximum, this.maximum.getAsInt());
        }

        private void observeReservedId(int id) {
            this.syncExternalResetIfNeeded();
            if (id > this.reservedMaximum) {
                this.reservedMaximum = id;
            }
        }

        private void advanceCommittedMaximum(int candidateMax) {
            this.syncExternalResetIfNeeded();
            int updated = Math.max(this.maximum.getAsInt(), candidateMax);
            this.maximumSetter.accept(updated);
            this.committedMaximumSnapshot = updated;
            if (updated > this.reservedMaximum) {
                this.reservedMaximum = updated;
            }
        }

        private void releaseTailReservation(int allocatedId, int fallbackFloor) {
            this.syncExternalResetIfNeeded();
            int committedMax = this.maximum.getAsInt();
            if (this.reservedMaximum == allocatedId && committedMax < allocatedId) {
                this.reservedMaximum = Math.max(committedMax, fallbackFloor);
            }
        }

        private void installMaps(Map<String, Integer> newValues, Map<Integer, String> newReversed, int maximumId, boolean preserveReserved) {
            this.valuesSetter.accept(newValues);
            this.reversedSetter.accept(newReversed);
            this.ownedValues = newValues;
            this.ownedReversed = newReversed;
            this.observedValues = newValues;
            this.observedReversed = newReversed;
            this.maximumSetter.accept(maximumId);
            this.committedMaximumSnapshot = maximumId;
            int openFloor = ConfigHandler.maxOpenStagedMaximum(this.kind);
            this.reservedMaximum = preserveReserved ? Math.max(Math.max(this.reservedMaximum, maximumId), openFloor) : Math.max(maximumId, openFloor);
        }

        private boolean store(int id, String value) {
            if (!this.canStore(id, value)) {
                return false;
            }

            Map<String, Integer> names = this.values.get();
            Map<Integer, String> identifiers = this.reversed.get();
            names.put(value, id);
            identifiers.put(id, value);
            this.advanceCommittedMaximum(id);
            if (names == this.ownedValues && identifiers == this.ownedReversed) {
                ConfigHandler.cacheInMappingCache(this.kind, this.table, id, value);
            }

            return true;
        }

        private boolean canStore(int id, String value) {
            if (id < 1) {
                return false;
            } else {
                Map<String, Integer> names = this.values.get();
                Map<Integer, String> identifiers = this.reversed.get();
                Integer storedId = names.get(value);
                String storedValue = identifiers.get(id);
                if ((storedId == null || storedId == id) && (storedValue == null || storedValue.equals(value))) {
                    return true;
                } else {
                    throw new IllegalStateException(
                        "CoreProtect "
                            + this.kind.name().toLowerCase(Locale.ROOT)
                            + " identifier "
                            + id
                            + "='"
                            + value
                            + "' conflicts with cached "
                            + storedId
                            + "='"
                            + storedValue
                            + "'"
                    );
                }
            }
        }
    }

    private static final class PlayerSnapshot {
        private final String name;
        private final String uuid;

        private PlayerSnapshot(String name, String uuid) {
            this.name = name;
            this.uuid = uuid;
        }
    }

    public static final class ReloadSnapshot {
        private final DatabaseType databaseType;
        private final String sqliteFile;
        private final String duckdbFile;
        private final String duckdbMemoryLimit;
        private final int duckdbThreads;
        private final String duckdbMaxTempDirectorySize;
        private final int duckdbConsumerDelayMillis;
        private final String clickhouseHost;
        private final int clickhousePort;
        private final String clickhouseDatabase;
        private final String clickhouseUsername;
        private final String clickhousePassword;
        private final boolean clickhouseTls;
        private final int clickhouseConsumerDelayMillis;
        private final String mysqlHost;
        private final int mysqlPort;
        private final String mysqlDatabase;
        private final String mysqlUsername;
        private final String mysqlPassword;
        private final boolean mysqlUseSsl;
        private final boolean mysqlAllowPublicKeyRetrieval;
        private final int maximumPoolSize;
        private final String tablePrefix;
        private final boolean disableWal;
        private final boolean databaseLockEnabled;
        private final int sqliteCheckpointIntervalSeconds;

        public ReloadSnapshot(
            DatabaseType databaseType,
            String sqliteFile,
            String duckdbFile,
            String duckdbMemoryLimit,
            int duckdbThreads,
            String duckdbMaxTempDirectorySize,
            String clickhouseHost,
            int clickhousePort,
            String clickhouseDatabase,
            boolean clickhouseTls,
            String tablePrefix,
            boolean disableWal
        ) {
            this(
                databaseType,
                sqliteFile,
                duckdbFile,
                duckdbMemoryLimit,
                duckdbThreads,
                duckdbMaxTempDirectorySize,
                2500,
                clickhouseHost,
                clickhousePort,
                clickhouseDatabase,
                "",
                "",
                clickhouseTls,
                500,
                "127.0.0.1",
                3306,
                "database",
                "root",
                "",
                false,
                false,
                10,
                tablePrefix,
                disableWal,
                true,
                0
            );
        }

        public ReloadSnapshot(
            DatabaseType databaseType,
            String sqliteFile,
            String duckdbFile,
            String duckdbMemoryLimit,
            int duckdbThreads,
            String duckdbMaxTempDirectorySize,
            int duckdbConsumerDelayMillis,
            String clickhouseHost,
            int clickhousePort,
            String clickhouseDatabase,
            String clickhouseUsername,
            String clickhousePassword,
            boolean clickhouseTls,
            int clickhouseConsumerDelayMillis,
            String mysqlHost,
            int mysqlPort,
            String mysqlDatabase,
            String mysqlUsername,
            String mysqlPassword,
            boolean mysqlUseSsl,
            int maximumPoolSize,
            String tablePrefix,
            boolean disableWal,
            boolean databaseLockEnabled,
            int sqliteCheckpointIntervalSeconds
        ) {
            this(
                databaseType,
                sqliteFile,
                duckdbFile,
                duckdbMemoryLimit,
                duckdbThreads,
                duckdbMaxTempDirectorySize,
                duckdbConsumerDelayMillis,
                clickhouseHost,
                clickhousePort,
                clickhouseDatabase,
                clickhouseUsername,
                clickhousePassword,
                clickhouseTls,
                clickhouseConsumerDelayMillis,
                mysqlHost,
                mysqlPort,
                mysqlDatabase,
                mysqlUsername,
                mysqlPassword,
                mysqlUseSsl,
                false,
                maximumPoolSize,
                tablePrefix,
                disableWal,
                databaseLockEnabled,
                sqliteCheckpointIntervalSeconds
            );
        }

        public ReloadSnapshot(
            DatabaseType databaseType,
            String sqliteFile,
            String duckdbFile,
            String duckdbMemoryLimit,
            int duckdbThreads,
            String duckdbMaxTempDirectorySize,
            int duckdbConsumerDelayMillis,
            String clickhouseHost,
            int clickhousePort,
            String clickhouseDatabase,
            String clickhouseUsername,
            String clickhousePassword,
            boolean clickhouseTls,
            int clickhouseConsumerDelayMillis,
            String mysqlHost,
            int mysqlPort,
            String mysqlDatabase,
            String mysqlUsername,
            String mysqlPassword,
            boolean mysqlUseSsl,
            boolean mysqlAllowPublicKeyRetrieval,
            int maximumPoolSize,
            String tablePrefix,
            boolean disableWal,
            boolean databaseLockEnabled,
            int sqliteCheckpointIntervalSeconds
        ) {
            this.databaseType = databaseType;
            this.sqliteFile = sqliteFile;
            this.duckdbFile = duckdbFile;
            this.duckdbMemoryLimit = duckdbMemoryLimit;
            this.duckdbThreads = duckdbThreads;
            this.duckdbMaxTempDirectorySize = duckdbMaxTempDirectorySize;
            this.duckdbConsumerDelayMillis = duckdbConsumerDelayMillis;
            this.clickhouseHost = clickhouseHost;
            this.clickhousePort = clickhousePort;
            this.clickhouseDatabase = clickhouseDatabase;
            this.clickhouseUsername = clickhouseUsername;
            this.clickhousePassword = clickhousePassword;
            this.clickhouseTls = clickhouseTls;
            this.clickhouseConsumerDelayMillis = clickhouseConsumerDelayMillis;
            this.mysqlHost = mysqlHost;
            this.mysqlPort = mysqlPort;
            this.mysqlDatabase = mysqlDatabase;
            this.mysqlUsername = mysqlUsername;
            this.mysqlPassword = mysqlPassword;
            this.mysqlUseSsl = mysqlUseSsl;
            this.mysqlAllowPublicKeyRetrieval = mysqlAllowPublicKeyRetrieval;
            this.maximumPoolSize = maximumPoolSize;
            this.tablePrefix = tablePrefix;
            this.disableWal = disableWal;
            this.databaseLockEnabled = databaseLockEnabled;
            this.sqliteCheckpointIntervalSeconds = sqliteCheckpointIntervalSeconds;
        }

        public DatabaseType databaseType() {
            return this.databaseType;
        }

        public String sqliteFile() {
            return this.sqliteFile;
        }

        public String duckdbFile() {
            return this.duckdbFile;
        }

        public String duckdbMemoryLimit() {
            return this.duckdbMemoryLimit;
        }

        public int duckdbThreads() {
            return this.duckdbThreads;
        }

        public String duckdbMaxTempDirectorySize() {
            return this.duckdbMaxTempDirectorySize;
        }

        public int duckdbConsumerDelayMillis() {
            return this.duckdbConsumerDelayMillis;
        }

        public String clickhouseHost() {
            return this.clickhouseHost;
        }

        public int clickhousePort() {
            return this.clickhousePort;
        }

        public String clickhouseDatabase() {
            return this.clickhouseDatabase;
        }

        public String clickhouseUsername() {
            return this.clickhouseUsername;
        }

        public String clickhousePassword() {
            return this.clickhousePassword;
        }

        public boolean clickhouseTls() {
            return this.clickhouseTls;
        }

        public int clickhouseConsumerDelayMillis() {
            return this.clickhouseConsumerDelayMillis;
        }

        public String mysqlHost() {
            return this.mysqlHost;
        }

        public int mysqlPort() {
            return this.mysqlPort;
        }

        public String mysqlDatabase() {
            return this.mysqlDatabase;
        }

        public String mysqlUsername() {
            return this.mysqlUsername;
        }

        public String mysqlPassword() {
            return this.mysqlPassword;
        }

        public boolean mysqlUseSsl() {
            return this.mysqlUseSsl;
        }

        public boolean mysqlAllowPublicKeyRetrieval() {
            return this.mysqlAllowPublicKeyRetrieval;
        }

        public int maximumPoolSize() {
            return this.maximumPoolSize;
        }

        public String tablePrefix() {
            return this.tablePrefix;
        }

        public boolean disableWal() {
            return this.disableWal;
        }

        public boolean databaseLockEnabled() {
            return this.databaseLockEnabled;
        }

        public int sqliteCheckpointIntervalSeconds() {
            return this.sqliteCheckpointIntervalSeconds;
        }
    }

    private static final class ReverseIndexedLruMap<K, V> implements Map<K, V> {
        private final LinkedHashMap<K, V> map;
        private final Map<V, Set<K>> reverseIndex = new HashMap<>();
        private transient Set<K> keySet;
        private transient Collection<V> values;
        private transient Set<Entry<K, V>> entrySet;

        private ReverseIndexedLruMap(final int maxEntries) {
            this.map = new LinkedHashMap<K, V>(16, 0.75F, true) {
                private static final long serialVersionUID = 1L;

                @Override
                protected boolean removeEldestEntry(Entry<K, V> eldest) {
                    if (this.size() > maxEntries) {
                        ReverseIndexedLruMap.this.removeReverse(eldest.getValue(), eldest.getKey());
                        return true;
                    } else {
                        return false;
                    }
                }
            };
        }

        private void addReverse(V value, K key) {
            if (value != null) {
                this.reverseIndex.computeIfAbsent(value, ignored -> new HashSet<>()).add(key);
            }
        }

        private void removeReverse(Object value, Object key) {
            if (value != null) {
                Set<K> keys = this.reverseIndex.get(value);
                if (keys != null) {
                    keys.remove(key);
                    if (keys.isEmpty()) {
                        this.reverseIndex.remove(value);
                    }
                }
            }
        }

        private synchronized List<K> keysForValue(V value) {
            if (value == null) {
                return Collections.emptyList();
            }

            Set<K> keys = this.reverseIndex.get(value);
            return keys != null && !keys.isEmpty() ? new ArrayList<>(keys) : Collections.emptyList();
        }

        @Override
        public synchronized int size() {
            return this.map.size();
        }

        @Override
        public synchronized boolean isEmpty() {
            return this.map.isEmpty();
        }

        @Override
        public synchronized boolean containsKey(Object key) {
            return this.map.containsKey(key);
        }

        @Override
        public synchronized boolean containsValue(Object value) {
            return this.map.containsValue(value);
        }

        @Override
        public synchronized V get(Object key) {
            return this.map.get(key);
        }

        @Override
        public synchronized V getOrDefault(Object key, V defaultValue) {
            return this.map.getOrDefault(key, defaultValue);
        }

        @Override
        public synchronized V put(K key, V value) {
            V previous = this.map.put(key, value);
            if (!Objects.equals(previous, value)) {
                this.removeReverse(previous, key);
                this.addReverse(value, key);
            }

            return previous;
        }

        @Override
        public synchronized V remove(Object key) {
            V removed = this.map.remove(key);
            if (removed != null) {
                this.removeReverse(removed, key);
            }

            return removed;
        }

        @Override
        public synchronized boolean remove(Object key, Object value) {
            if (this.map.remove(key, value)) {
                this.removeReverse(value, key);
                return true;
            } else {
                return false;
            }
        }

        @Override
        public synchronized void putAll(Map<? extends K, ? extends V> other) {
            for (Entry<? extends K, ? extends V> entry : other.entrySet()) {
                this.put((K)entry.getKey(), (V)entry.getValue());
            }
        }

        @Override
        public synchronized void clear() {
            this.map.clear();
            this.reverseIndex.clear();
        }

        @Override
        public synchronized V putIfAbsent(K key, V value) {
            V current = this.map.get(key);
            return current == null && !this.map.containsKey(key) ? this.put(key, value) : current;
        }

        @Override
        public synchronized boolean replace(K key, V oldValue, V newValue) {
            if (this.map.replace(key, oldValue, newValue)) {
                if (!Objects.equals(oldValue, newValue)) {
                    this.removeReverse(oldValue, key);
                    this.addReverse(newValue, key);
                }

                return true;
            } else {
                return false;
            }
        }

        @Override
        public synchronized V replace(K key, V value) {
            return this.map.containsKey(key) ? this.put(key, value) : null;
        }

        @Override
        public synchronized V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
            Objects.requireNonNull(mappingFunction);
            V current = this.map.get(key);
            if (current == null) {
                V newValue = (V)mappingFunction.apply(key);
                if (newValue != null) {
                    this.put(key, newValue);
                    return newValue;
                }
            }

            return current;
        }

        @Override
        public synchronized V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
            Objects.requireNonNull(remappingFunction);
            V oldValue = this.map.get(key);
            if (oldValue != null) {
                V newValue = (V)remappingFunction.apply(key, oldValue);
                if (newValue != null) {
                    this.put(key, newValue);
                    return newValue;
                } else {
                    this.remove(key);
                    return null;
                }
            } else {
                return null;
            }
        }

        @Override
        public synchronized V compute(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
            Objects.requireNonNull(remappingFunction);
            V oldValue = this.map.get(key);
            V newValue = (V)remappingFunction.apply(key, oldValue);
            if (newValue != null) {
                this.put(key, newValue);
                return newValue;
            }

            if (oldValue != null || this.map.containsKey(key)) {
                this.remove(key);
            }

            return null;
        }

        @Override
        public synchronized V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> remappingFunction) {
            Objects.requireNonNull(remappingFunction);
            Objects.requireNonNull(value);
            V oldValue = this.map.get(key);
            V newValue = oldValue == null ? value : remappingFunction.apply(oldValue, value);
            if (newValue == null) {
                this.remove(key);
            } else {
                this.put(key, newValue);
            }

            return newValue;
        }

        @Override
        public synchronized void forEach(BiConsumer<? super K, ? super V> action) {
            this.map.forEach(action);
        }

        @Override
        public synchronized void replaceAll(BiFunction<? super K, ? super V, ? extends V> function) {
            Objects.requireNonNull(function);

            for (Entry<K, V> entry : this.map.entrySet()) {
                V oldValue = entry.getValue();
                V newValue = (V)function.apply(entry.getKey(), oldValue);
                entry.setValue(newValue);
                if (!Objects.equals(oldValue, newValue)) {
                    this.removeReverse(oldValue, entry.getKey());
                    this.addReverse(newValue, entry.getKey());
                }
            }
        }

        @Override
        public synchronized Set<K> keySet() {
            if (this.keySet == null) {
                this.keySet = new ConfigHandler.ReverseIndexedLruMap.KeySet();
            }

            return this.keySet;
        }

        @Override
        public synchronized Collection<V> values() {
            if (this.values == null) {
                this.values = new ConfigHandler.ReverseIndexedLruMap.Values();
            }

            return this.values;
        }

        @Override
        public synchronized Set<Entry<K, V>> entrySet() {
            if (this.entrySet == null) {
                this.entrySet = new ConfigHandler.ReverseIndexedLruMap.EntrySet();
            }

            return this.entrySet;
        }

        @Override
        public synchronized boolean equals(Object other) {
            return other == this || this.map.equals(other);
        }

        @Override
        public synchronized int hashCode() {
            return this.map.hashCode();
        }

        @Override
        public synchronized String toString() {
            return this.map.toString();
        }

        private final class EntrySet extends AbstractSet<Entry<K, V>> {
            @Override
            public int size() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.size();
                }
            }

            @Override
            public boolean isEmpty() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.isEmpty();
                }
            }

            @Override
            public boolean contains(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.entrySet().contains(o);
                }
            }

            @Override
            public Iterator<Entry<K, V>> iterator() {
                final Iterator<Entry<K, V>> delegate = ReverseIndexedLruMap.this.map.entrySet().iterator();
                return new Iterator<Entry<K, V>>() {
                    private Entry<K, V> last;

                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    public Entry<K, V> next() {
                        Entry<K, V> entry = delegate.next();
                        this.last = entry;
                        return ReverseIndexedLruMap.this.new TrackedEntry(entry);
                    }

                    @Override
                    public void remove() {
                        if (this.last == null) {
                            throw new IllegalStateException();
                        }

                        synchronized (ReverseIndexedLruMap.this) {
                            delegate.remove();
                            ReverseIndexedLruMap.this.removeReverse(this.last.getValue(), this.last.getKey());
                            this.last = null;
                        }
                    }
                };
            }

            @Override
            public boolean remove(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    if (!(o instanceof Entry)) {
                        return false;
                    } else {
                        Entry<?, ?> entry = (Entry<?, ?>)o;
                        Object key = entry.getKey();
                        Object value = entry.getValue();
                        if (ReverseIndexedLruMap.this.map.remove(key, value)) {
                            ReverseIndexedLruMap.this.removeReverse(value, key);
                            return true;
                        } else {
                            return false;
                        }
                    }
                }
            }

            @Override
            public void clear() {
                ReverseIndexedLruMap.this.clear();
            }

            @Override
            public boolean removeIf(Predicate<? super Entry<K, V>> filter) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeIf(filter);
                }
            }

            @Override
            public boolean removeAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeAll(c);
                }
            }

            @Override
            public boolean retainAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.retainAll(c);
                }
            }

            @Override
            public boolean equals(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.equals(o);
                }
            }

            @Override
            public int hashCode() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.entrySet().hashCode();
                }
            }
        }

        private final class KeySet extends AbstractSet<K> {
            @Override
            public int size() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.size();
                }
            }

            @Override
            public boolean isEmpty() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.isEmpty();
                }
            }

            @Override
            public boolean contains(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.containsKey(o);
                }
            }

            @Override
            public Iterator<K> iterator() {
                final Iterator<Entry<K, V>> delegate = ReverseIndexedLruMap.this.map.entrySet().iterator();
                return new Iterator<K>() {
                    private Entry<K, V> last;

                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public K next() {
                        this.last = delegate.next();
                        return this.last.getKey();
                    }

                    @Override
                    public void remove() {
                        if (this.last == null) {
                            throw new IllegalStateException();
                        }

                        synchronized (ReverseIndexedLruMap.this) {
                            delegate.remove();
                            ReverseIndexedLruMap.this.removeReverse(this.last.getValue(), this.last.getKey());
                            this.last = null;
                        }
                    }
                };
            }

            @Override
            public boolean remove(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    if (ReverseIndexedLruMap.this.map.containsKey(o)) {
                        ReverseIndexedLruMap.this.remove(o);
                        return true;
                    } else {
                        return false;
                    }
                }
            }

            @Override
            public void clear() {
                ReverseIndexedLruMap.this.clear();
            }

            @Override
            public Object[] toArray() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.keySet().toArray();
                }
            }

            @Override
            public <T> T[] toArray(T[] a) {
                synchronized (ReverseIndexedLruMap.this) {
                    return (T[])ReverseIndexedLruMap.this.map.keySet().toArray(a);
                }
            }

            @Override
            public boolean removeIf(Predicate<? super K> filter) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeIf(filter);
                }
            }

            @Override
            public boolean removeAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeAll(c);
                }
            }

            @Override
            public boolean retainAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.retainAll(c);
                }
            }

            @Override
            public boolean equals(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.equals(o);
                }
            }

            @Override
            public int hashCode() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.keySet().hashCode();
                }
            }
        }

        private final class TrackedEntry implements Entry<K, V> {
            private final Entry<K, V> delegate;

            private TrackedEntry(Entry<K, V> delegate) {
                this.delegate = delegate;
            }

            @Override
            public K getKey() {
                return this.delegate.getKey();
            }

            @Override
            public V getValue() {
                synchronized (ReverseIndexedLruMap.this) {
                    return this.delegate.getValue();
                }
            }

            @Override
            public V setValue(V newValue) {
                synchronized (ReverseIndexedLruMap.this) {
                    V oldValue = this.delegate.setValue(newValue);
                    if (!Objects.equals(oldValue, newValue)) {
                        ReverseIndexedLruMap.this.removeReverse(oldValue, this.delegate.getKey());
                        ReverseIndexedLruMap.this.addReverse(newValue, this.delegate.getKey());
                    }

                    return oldValue;
                }
            }

            @Override
            public boolean equals(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return this.delegate.equals(o);
                }
            }

            @Override
            public int hashCode() {
                synchronized (ReverseIndexedLruMap.this) {
                    return this.delegate.hashCode();
                }
            }
        }

        private final class Values extends AbstractCollection<V> {
            @Override
            public int size() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.size();
                }
            }

            @Override
            public boolean isEmpty() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.isEmpty();
                }
            }

            @Override
            public boolean contains(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.containsValue(o);
                }
            }

            @Override
            public Iterator<V> iterator() {
                final Iterator<Entry<K, V>> delegate = ReverseIndexedLruMap.this.map.entrySet().iterator();
                return new Iterator<V>() {
                    private Entry<K, V> last;

                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public V next() {
                        this.last = delegate.next();
                        return this.last.getValue();
                    }

                    @Override
                    public void remove() {
                        if (this.last == null) {
                            throw new IllegalStateException();
                        }

                        synchronized (ReverseIndexedLruMap.this) {
                            delegate.remove();
                            ReverseIndexedLruMap.this.removeReverse(this.last.getValue(), this.last.getKey());
                            this.last = null;
                        }
                    }
                };
            }

            @Override
            public void clear() {
                ReverseIndexedLruMap.this.clear();
            }

            @Override
            public Object[] toArray() {
                synchronized (ReverseIndexedLruMap.this) {
                    return ReverseIndexedLruMap.this.map.values().toArray();
                }
            }

            @Override
            public <T> T[] toArray(T[] a) {
                synchronized (ReverseIndexedLruMap.this) {
                    return (T[])ReverseIndexedLruMap.this.map.values().toArray(a);
                }
            }

            @Override
            public boolean remove(Object o) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.remove(o);
                }
            }

            @Override
            public boolean removeIf(Predicate<? super V> filter) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeIf(filter);
                }
            }

            @Override
            public boolean removeAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.removeAll(c);
                }
            }

            @Override
            public boolean retainAll(Collection<?> c) {
                synchronized (ReverseIndexedLruMap.this) {
                    return super.retainAll(c);
                }
            }
        }
    }

    private static final class ServerStateSnapshot {
        private final List<ConfigHandler.PlayerSnapshot> onlinePlayers;
        private final List<String> worldNames;

        private ServerStateSnapshot(List<ConfigHandler.PlayerSnapshot> onlinePlayers, List<String> worldNames) {
            this.onlinePlayers = onlinePlayers;
            this.worldNames = worldNames;
        }
    }

    public static final class StagedMappingEntry {
        private final ReferenceKind kind;
        private final int id;
        private final String value;
        private final boolean reconciled;

        public StagedMappingEntry(ReferenceKind kind, int id, String value) {
            this(kind, id, value, false);
        }

        public StagedMappingEntry(ReferenceKind kind, int id, String value, boolean reconciled) {
            this.kind = kind;
            this.id = id;
            this.value = value;
            this.reconciled = reconciled;
        }
    }
}
