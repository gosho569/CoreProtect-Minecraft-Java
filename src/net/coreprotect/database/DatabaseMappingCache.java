package net.coreprotect.database;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;

public final class DatabaseMappingCache {
    public static final int BLOCK_DATA_LIMIT = 16384;
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private final DatabaseMappingCache.CommittedMappings committed = new DatabaseMappingCache.CommittedMappings();

    public Integer id(String prefix, String table, String key) {
        return key == null ? null : this.committed.ids.get(new DatabaseMappingCache.MappingKey(prefix, table, key));
    }

    public String name(String prefix, String table, int id) {
        return id <= 0 ? null : this.committed.names.get(new DatabaseMappingCache.IdKey(prefix, table, id));
    }

    public Integer dataId(String prefix, String table, String sha256Hex) {
        return this.committed.dataId(prefix, table, sha256Hex);
    }

    public String dataValue(String prefix, String table, int id) {
        return this.committed.dataValue(prefix, table, id);
    }

    public Integer dataValueId(String prefix, String table, String value) {
        return this.committed.dataValueId(prefix, table, value);
    }

    public void put(String prefix, String table, String key, int id) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(key, "key");
        if (id > 0) {
            this.committed.putMapping(new DatabaseMappingCache.MappingKey(prefix, table, key), id);
        }
    }

    public void putData(String prefix, String table, String sha256Hex, int id) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(sha256Hex, "sha256Hex");
        if (id > 0) {
            this.committed.putData(prefix, table, sha256Hex, id, null);
        }
    }

    public void putData(String prefix, String table, String sha256Hex, int id, String value) {
        Objects.requireNonNull(table, "table");
        if (id > 0 && (sha256Hex != null || value != null)) {
            this.committed.putData(prefix, table, sha256Hex, id, value);
        }
    }

    public void putData(String prefix, String table, int id, String value) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(value, "value");
        if (id > 0) {
            this.committed.putData(prefix, table, sha256Hex(value), id, value);
        }
    }

    public void putDataValue(String prefix, String table, int id, String value) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(value, "value");
        if (id > 0) {
            this.committed.putData(prefix, table, null, id, value);
        }
    }

    public void invalidate(String prefix) {
        this.committed.invalidate(normalizePrefix(prefix));
    }

    public void invalidate(String prefix, String table) {
        Objects.requireNonNull(table, "table");
        this.committed.invalidate(normalizePrefix(prefix), table);
    }

    public void clear() {
        this.committed.clear();
    }

    public DatabaseMappingCache.TransactionStaging beginTransaction() {
        return new DatabaseMappingCache.TransactionStaging(this.committed);
    }

    public static String sha256Hex(String value) {
        Objects.requireNonNull(value, "value");

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[hash.length * 2];

            for (int index = 0; index < hash.length; index++) {
                int unsigned = hash[index] & 255;
                hex[index * 2] = HEX_DIGITS[unsigned >>> 4];
                hex[index * 2 + 1] = HEX_DIGITS[unsigned & 15];
            }

            return new String(hex);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 MessageDigest is unavailable", exception);
        }
    }

    private static String normalizePrefix(String prefix) {
        return prefix == null ? "" : prefix;
    }

    private static final class CommittedMappings {
        private final Map<DatabaseMappingCache.MappingKey, Integer> ids = new ConcurrentHashMap<>();
        private final Map<DatabaseMappingCache.IdKey, String> names = new ConcurrentHashMap<>();
        private final Object dataLock = new Object();
        private final Map<DatabaseMappingCache.IdKey, DatabaseMappingCache.DataKey> dataKeysById = new HashMap<>();
        private final Map<DatabaseMappingCache.ValueKey, Integer> dataValueIds = new HashMap<>();
        private final Map<DatabaseMappingCache.DataKey, Integer> dataIds = new LinkedHashMap<DatabaseMappingCache.DataKey, Integer>(16, 0.75F, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Entry<DatabaseMappingCache.DataKey, Integer> eldest) {
                if (this.size() > 16384) {
                    Integer evictedId = eldest.getValue();
                    if (evictedId != null) {
                        DatabaseMappingCache.DataKey key = eldest.getKey();
                        CommittedMappings.this.dataKeysById.remove(new DatabaseMappingCache.IdKey(key.prefix, key.table, evictedId), key);
                    }

                    return true;
                } else {
                    return false;
                }
            }
        };
        private final Map<DatabaseMappingCache.IdKey, String> dataValues = new LinkedHashMap<DatabaseMappingCache.IdKey, String>(16, 0.75F, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Entry<DatabaseMappingCache.IdKey, String> eldest) {
                if (this.size() > 16384) {
                    String evictedValue = eldest.getValue();
                    if (evictedValue != null) {
                        DatabaseMappingCache.IdKey key = eldest.getKey();
                        CommittedMappings.this.dataValueIds.remove(new DatabaseMappingCache.ValueKey(key.prefix, key.table, evictedValue), key.id);
                    }

                    return true;
                } else {
                    return false;
                }
            }
        };

        private Integer dataId(String prefix, String table, String sha256Hex) {
            if (sha256Hex == null) {
                return null;
            }

            DatabaseMappingCache.DataKey key = new DatabaseMappingCache.DataKey(prefix, table, sha256Hex);
            synchronized (this.dataLock) {
                return this.dataIds.get(key);
            }
        }

        private String dataValue(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }

            DatabaseMappingCache.IdKey key = new DatabaseMappingCache.IdKey(prefix, table, id);
            synchronized (this.dataLock) {
                return this.dataValues.get(key);
            }
        }

        private Integer dataValueId(String prefix, String table, String value) {
            if (value == null) {
                return null;
            }

            DatabaseMappingCache.ValueKey key = new DatabaseMappingCache.ValueKey(prefix, table, value);
            synchronized (this.dataLock) {
                return this.dataValueIds.get(key);
            }
        }

        private void putMapping(DatabaseMappingCache.MappingKey key, int id) {
            if (id > 0) {
                this.names.put(new DatabaseMappingCache.IdKey(key.prefix, key.table, id), key.key);
                this.ids.merge(key, id, Math::min);
            }
        }

        private void putData(String prefix, String table, String sha256Hex, int id, String value) {
            if (id > 0) {
                String normalizedPrefix = DatabaseMappingCache.normalizePrefix(prefix);
                DatabaseMappingCache.IdKey idKey = new DatabaseMappingCache.IdKey(normalizedPrefix, table, id);
                DatabaseMappingCache.DataKey dataKey = sha256Hex != null ? new DatabaseMappingCache.DataKey(normalizedPrefix, table, sha256Hex) : null;
                synchronized (this.dataLock) {
                    if (dataKey != null) {
                        Integer previousId = this.dataIds.put(dataKey, id);
                        if (previousId != null && previousId != id) {
                            DatabaseMappingCache.IdKey prevIdKey = new DatabaseMappingCache.IdKey(normalizedPrefix, table, previousId);
                            this.dataKeysById.remove(prevIdKey, dataKey);
                            String prevIdValue = this.dataValues.get(prevIdKey);
                            if (prevIdValue != null && (value == null || value.equals(prevIdValue))) {
                                this.dataValues.remove(prevIdKey);
                                this.dataValueIds.remove(new DatabaseMappingCache.ValueKey(normalizedPrefix, table, prevIdValue), previousId);
                            }
                        }

                        if (value == null) {
                            DatabaseMappingCache.DataKey currentKeyForId = this.dataKeysById.get(idKey);
                            if (currentKeyForId == null || !currentKeyForId.equals(dataKey)) {
                                String existingAtId = this.dataValues.get(idKey);
                                if (existingAtId != null && !sha256Hex.equals(DatabaseMappingCache.sha256Hex(existingAtId))) {
                                    this.dataValues.remove(idKey);
                                    this.dataValueIds.remove(new DatabaseMappingCache.ValueKey(normalizedPrefix, table, existingAtId), id);
                                }
                            }
                        }
                    }

                    if (value != null) {
                        DatabaseMappingCache.ValueKey valueKey = new DatabaseMappingCache.ValueKey(normalizedPrefix, table, value);
                        Integer prevIdForValue = this.dataValueIds.put(valueKey, id);
                        if (prevIdForValue != null && prevIdForValue != id) {
                            DatabaseMappingCache.IdKey prevValIdKey = new DatabaseMappingCache.IdKey(normalizedPrefix, table, prevIdForValue);
                            if (value.equals(this.dataValues.get(prevValIdKey))) {
                                this.dataValues.remove(prevValIdKey);
                            }

                            DatabaseMappingCache.DataKey staleDataKey = this.dataKeysById.remove(prevValIdKey);
                            if (staleDataKey != null && !staleDataKey.equals(dataKey)) {
                                this.dataIds.remove(staleDataKey, prevIdForValue);
                            }
                        }

                        String previousValue = this.dataValues.put(idKey, value);
                        if (previousValue != null && !previousValue.equals(value)) {
                            this.dataValueIds.remove(new DatabaseMappingCache.ValueKey(normalizedPrefix, table, previousValue), id);
                        }
                    }

                    if (dataKey != null) {
                        DatabaseMappingCache.DataKey prevKeyForId = this.dataKeysById.put(idKey, dataKey);
                        if (prevKeyForId != null && !prevKeyForId.equals(dataKey)) {
                            this.dataIds.remove(prevKeyForId, id);
                        }
                    } else if (value != null) {
                        DatabaseMappingCache.DataKey prevKeyForId = this.dataKeysById.get(idKey);
                        if (prevKeyForId != null && !prevKeyForId.sha256Hex.equals(DatabaseMappingCache.sha256Hex(value))) {
                            this.dataIds.remove(prevKeyForId, id);
                            this.dataKeysById.remove(idKey, prevKeyForId);
                        }
                    }
                }
            }
        }

        private void invalidate(String normalizedPrefix) {
            this.ids.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            this.names.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            synchronized (this.dataLock) {
                this.dataIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                this.dataValues.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                this.dataKeysById.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                this.dataValueIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            }
        }

        private void invalidate(String normalizedPrefix, String table) {
            this.ids.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            this.names.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            synchronized (this.dataLock) {
                this.dataIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                this.dataValues.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                this.dataKeysById.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                this.dataValueIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            }
        }

        private void clear() {
            this.ids.clear();
            this.names.clear();
            synchronized (this.dataLock) {
                this.dataIds.clear();
                this.dataValues.clear();
                this.dataKeysById.clear();
                this.dataValueIds.clear();
            }
        }
    }

    private static final class DataKey {
        private final String prefix;
        private final String table;
        private final String sha256Hex;
        private final int hashCode;

        private DataKey(String prefix, String table, String sha256Hex) {
            this.prefix = DatabaseMappingCache.normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.sha256Hex = Objects.requireNonNull(sha256Hex, "sha256Hex");
            this.hashCode = Objects.hash(this.prefix, this.table, this.sha256Hex);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }

            if (!(other instanceof DatabaseMappingCache.DataKey)) {
                return false;
            }

            DatabaseMappingCache.DataKey that = (DatabaseMappingCache.DataKey)other;
            return this.hashCode == that.hashCode && this.prefix.equals(that.prefix) && this.table.equals(that.table) && this.sha256Hex.equals(that.sha256Hex);
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }

    private static final class IdKey {
        private final String prefix;
        private final String table;
        private final int id;
        private final int hashCode;

        private IdKey(String prefix, String table, int id) {
            this.prefix = DatabaseMappingCache.normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.id = id;
            this.hashCode = Objects.hash(this.prefix, this.table, this.id);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }

            if (!(other instanceof DatabaseMappingCache.IdKey)) {
                return false;
            }

            DatabaseMappingCache.IdKey that = (DatabaseMappingCache.IdKey)other;
            return this.hashCode == that.hashCode && this.id == that.id && this.prefix.equals(that.prefix) && this.table.equals(that.table);
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }

    private static final class MappingKey {
        private final String prefix;
        private final String table;
        private final String key;
        private final int hashCode;

        private MappingKey(String prefix, String table, String key) {
            this.prefix = DatabaseMappingCache.normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.key = Objects.requireNonNull(key, "key");
            this.hashCode = Objects.hash(this.prefix, this.table, this.key);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }

            if (!(other instanceof DatabaseMappingCache.MappingKey)) {
                return false;
            }

            DatabaseMappingCache.MappingKey that = (DatabaseMappingCache.MappingKey)other;
            return this.hashCode == that.hashCode && this.prefix.equals(that.prefix) && this.table.equals(that.table) && this.key.equals(that.key);
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }

    private static final class StagedEntry {
        private final DatabaseMappingCache.StagedKind kind;
        private final String prefix;
        private final String table;
        private final String keyOrHash;
        private final int id;
        private final String value;

        private StagedEntry(DatabaseMappingCache.StagedKind kind, String prefix, String table, String keyOrHash, int id, String value) {
            this.kind = kind;
            this.prefix = prefix;
            this.table = table;
            this.keyOrHash = keyOrHash;
            this.id = id;
            this.value = value;
        }

        private static DatabaseMappingCache.StagedEntry mapping(String prefix, String table, String key, int id) {
            return new DatabaseMappingCache.StagedEntry(DatabaseMappingCache.StagedKind.MAPPING, prefix, table, key, id, null);
        }

        private static DatabaseMappingCache.StagedEntry data(String prefix, String table, String sha256Hex, int id, String value) {
            return new DatabaseMappingCache.StagedEntry(DatabaseMappingCache.StagedKind.DATA, prefix, table, sha256Hex, id, value);
        }
    }

    private enum StagedKind {
        MAPPING,
        DATA;
    }

    public static final class TransactionStaging {
        private final DatabaseMappingCache.CommittedMappings committed;
        private final Map<DatabaseMappingCache.MappingKey, Integer> pendingIds = new HashMap<>();
        private final Map<DatabaseMappingCache.IdKey, String> pendingNames = new HashMap<>();
        private final Map<DatabaseMappingCache.DataKey, Integer> pendingDataIds = new HashMap<>();
        private final Map<DatabaseMappingCache.IdKey, String> pendingDataValues = new HashMap<>();
        private final List<DatabaseMappingCache.StagedEntry> stagedLog = new ArrayList<>();

        private TransactionStaging(DatabaseMappingCache.CommittedMappings committed) {
            this.committed = committed;
        }

        public synchronized Integer id(String prefix, String table, String key) {
            if (key == null) {
                return null;
            }

            DatabaseMappingCache.MappingKey mappingKey = new DatabaseMappingCache.MappingKey(prefix, table, key);
            Integer pending = this.pendingIds.get(mappingKey);
            Integer existing = this.committed.ids.get(mappingKey);
            return pending == null ? existing : existing == null ? pending : Math.min(pending, existing);
        }

        public synchronized String name(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }

            DatabaseMappingCache.IdKey idKey = new DatabaseMappingCache.IdKey(prefix, table, id);
            String pending = this.pendingNames.get(idKey);
            return pending != null ? pending : this.committed.names.get(idKey);
        }

        public synchronized Integer dataId(String prefix, String table, String sha256Hex) {
            if (sha256Hex == null) {
                return null;
            }

            DatabaseMappingCache.DataKey dataKey = new DatabaseMappingCache.DataKey(prefix, table, sha256Hex);
            Integer pending = this.pendingDataIds.get(dataKey);
            return pending != null ? pending : this.committed.dataId(prefix, table, sha256Hex);
        }

        public synchronized String dataValue(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }

            DatabaseMappingCache.IdKey idKey = new DatabaseMappingCache.IdKey(prefix, table, id);
            String pending = this.pendingDataValues.get(idKey);
            return pending != null ? pending : this.committed.dataValue(prefix, table, id);
        }

        public synchronized void put(String prefix, String table, String key, int id) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(key, "key");
            if (id > 0) {
                DatabaseMappingCache.StagedEntry entry = DatabaseMappingCache.StagedEntry.mapping(DatabaseMappingCache.normalizePrefix(prefix), table, key, id);
                this.stagedLog.add(entry);
                this.applyPending(entry);
            }
        }

        public synchronized void putData(String prefix, String table, String sha256Hex, int id) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(sha256Hex, "sha256Hex");
            if (id > 0) {
                DatabaseMappingCache.StagedEntry entry = DatabaseMappingCache.StagedEntry.data(
                    DatabaseMappingCache.normalizePrefix(prefix), table, sha256Hex, id, null
                );
                this.stagedLog.add(entry);
                this.applyPending(entry);
            }
        }

        public synchronized void putData(String prefix, String table, String sha256Hex, int id, String value) {
            Objects.requireNonNull(table, "table");
            if (id > 0 && (sha256Hex != null || value != null)) {
                DatabaseMappingCache.StagedEntry entry = DatabaseMappingCache.StagedEntry.data(
                    DatabaseMappingCache.normalizePrefix(prefix), table, sha256Hex, id, value
                );
                this.stagedLog.add(entry);
                this.applyPending(entry);
            }
        }

        public synchronized void putData(String prefix, String table, int id, String value) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(value, "value");
            if (id > 0) {
                DatabaseMappingCache.StagedEntry entry = DatabaseMappingCache.StagedEntry.data(
                    DatabaseMappingCache.normalizePrefix(prefix), table, DatabaseMappingCache.sha256Hex(value), id, value
                );
                this.stagedLog.add(entry);
                this.applyPending(entry);
            }
        }

        public synchronized void putDataValue(String prefix, String table, int id, String value) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(value, "value");
            if (id > 0) {
                DatabaseMappingCache.StagedEntry entry = DatabaseMappingCache.StagedEntry.data(
                    DatabaseMappingCache.normalizePrefix(prefix), table, null, id, value
                );
                this.stagedLog.add(entry);
                this.applyPending(entry);
            }
        }

        public synchronized int mark() {
            return this.stagedLog.size();
        }

        public synchronized void rollbackTo(int mark) {
            if (mark < 0 || mark > this.stagedLog.size()) {
                throw new IllegalArgumentException("Invalid savepoint mark: " + mark);
            }

            if (mark != this.stagedLog.size()) {
                this.stagedLog.subList(mark, this.stagedLog.size()).clear();
                this.clearPendingMaps();

                for (int index = 0; index < this.stagedLog.size(); index++) {
                    this.applyPending(this.stagedLog.get(index));
                }
            }
        }

        public synchronized void commit() {
            for (int index = 0; index < this.stagedLog.size(); index++) {
                DatabaseMappingCache.StagedEntry entry = this.stagedLog.get(index);
                if (entry.kind == DatabaseMappingCache.StagedKind.MAPPING) {
                    this.committed.putMapping(new DatabaseMappingCache.MappingKey(entry.prefix, entry.table, entry.keyOrHash), entry.id);
                } else {
                    this.committed.putData(entry.prefix, entry.table, entry.keyOrHash, entry.id, entry.value);
                }
            }

            this.stagedLog.clear();
            this.clearPendingMaps();
        }

        public synchronized void rollback() {
            this.stagedLog.clear();
            this.clearPendingMaps();
        }

        public synchronized boolean isEmpty() {
            return this.stagedLog.isEmpty();
        }

        public synchronized int size() {
            return this.stagedLog.size();
        }

        private void applyPending(DatabaseMappingCache.StagedEntry entry) {
            if (entry.kind == DatabaseMappingCache.StagedKind.MAPPING) {
                DatabaseMappingCache.MappingKey mappingKey = new DatabaseMappingCache.MappingKey(entry.prefix, entry.table, entry.keyOrHash);
                this.pendingIds.merge(mappingKey, entry.id, Math::min);
                this.pendingNames.put(new DatabaseMappingCache.IdKey(entry.prefix, entry.table, entry.id), entry.keyOrHash);
            } else {
                if (entry.keyOrHash != null) {
                    this.pendingDataIds.put(new DatabaseMappingCache.DataKey(entry.prefix, entry.table, entry.keyOrHash), entry.id);
                }

                if (entry.value != null) {
                    this.pendingDataValues.put(new DatabaseMappingCache.IdKey(entry.prefix, entry.table, entry.id), entry.value);
                }
            }
        }

        private void clearPendingMaps() {
            this.pendingIds.clear();
            this.pendingNames.clear();
            this.pendingDataIds.clear();
            this.pendingDataValues.clear();
        }
    }

    private static final class ValueKey {
        private final String prefix;
        private final String table;
        private final String value;
        private final int hashCode;

        private ValueKey(String prefix, String table, String value) {
            this.prefix = DatabaseMappingCache.normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.value = Objects.requireNonNull(value, "value");
            this.hashCode = Objects.hash(this.prefix, this.table, this.value);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }

            if (!(other instanceof DatabaseMappingCache.ValueKey)) {
                return false;
            }

            DatabaseMappingCache.ValueKey that = (DatabaseMappingCache.ValueKey)other;
            return this.hashCode == that.hashCode && this.prefix.equals(that.prefix) && this.table.equals(that.table) && this.value.equals(that.value);
        }

        @Override
        public int hashCode() {
            return this.hashCode;
        }
    }
}
