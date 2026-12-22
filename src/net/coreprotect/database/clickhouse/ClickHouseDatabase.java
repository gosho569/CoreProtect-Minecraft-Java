package net.coreprotect.database.clickhouse;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseMappingCache;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.patch.BuildVersion;
import net.coreprotect.patch.script.__2_25_1;
import net.coreprotect.utility.Throwables;

public final class ClickHouseDatabase implements AutoCloseable {
    public static final String USER_NAME_ORDER = "(uuid!='') DESC,time DESC,rowid DESC";
    private static final int MINIMUM_SERVER_MAJOR = 26;
    private static final int MINIMUM_SERVER_MINOR = 1;
    private static final Pattern SERVER_VERSION = Pattern.compile("^([0-9]+)\\.([0-9]+)(?=$|[.+-])");
    private static final Pattern CORE_VERSION_PATTERN = Pattern.compile(
        "\\d+\\.\\d+\\.\\d+(?:\\.\\d+)*(?:-[A-Za-z0-9][A-Za-z0-9._-]*)?(?:\\+[A-Za-z0-9][A-Za-z0-9._-]*)?"
    );
    private final ClickHouseJdbc jdbc;
    private final String database;
    private final String prefix;
    private final UUID datasetId;
    private final UUID producerId;
    private final ClickHouseIdentityAllocator identityAllocator;
    private final ClickHouseIdentityReservation identifierReservation;
    private final ClickHouseNativeClient nativeClient;
    private final ClickHouseBatchPublisher publisher;
    private final ClickHouseHighWaterPublisher highWaterPublisher;
    private final ClickHouseRetention retention;
    private final ClickHouseTargetResolver targetResolver;
    private final ClickHouseWriterRegistration writerRegistration;
    private final ClickHouseCatalogLock catalogLock;
    private final DatabaseMappingCache blockDataCache = new DatabaseMappingCache();
    private int databaseLockStatus;
    private volatile boolean closed;

    ClickHouseDatabase(ClickHouseJdbc jdbc, String database, String prefix) {
        this.jdbc = jdbc;
        this.nativeClient = null;
        this.database = database;
        this.prefix = prefix;
        this.datasetId = UUID.randomUUID();
        this.producerId = ClickHouseStorageIdentity.producerIdFor(this.datasetId);
        this.identityAllocator = null;
        this.identifierReservation = null;
        this.writerRegistration = null;
        this.catalogLock = null;
        this.publisher = null;
        this.highWaterPublisher = null;
        this.retention = null;
        this.targetResolver = null;
    }

    private ClickHouseDatabase(
        ClickHouseJdbc jdbc,
        ClickHouseNativeClient nativeClient,
        String database,
        String prefix,
        UUID datasetId,
        ClickHouseIdentityAllocator identityAllocator,
        ClickHouseIdentityReservation identifierReservation,
        ClickHouseWriterRegistration writerRegistration,
        ClickHouseCatalogLock catalogLock,
        UUID lookupGateOwner
    ) {
        this(
            jdbc,
            nativeClient,
            database,
            prefix,
            datasetId,
            ClickHouseStorageIdentity.producerIdFor(datasetId),
            identityAllocator,
            identifierReservation,
            writerRegistration,
            catalogLock,
            lookupGateOwner
        );
    }

    private ClickHouseDatabase(
        ClickHouseJdbc jdbc,
        ClickHouseNativeClient nativeClient,
        String database,
        String prefix,
        UUID datasetId,
        UUID producerId,
        ClickHouseIdentityAllocator identityAllocator,
        ClickHouseIdentityReservation identifierReservation,
        ClickHouseWriterRegistration writerRegistration,
        ClickHouseCatalogLock catalogLock,
        UUID lookupGateOwner
    ) {
        this.jdbc = jdbc;
        this.nativeClient = nativeClient;
        this.database = database;
        this.prefix = prefix;
        this.datasetId = datasetId;
        this.producerId = producerId;
        this.identityAllocator = identityAllocator;
        this.identifierReservation = identifierReservation;
        this.writerRegistration = writerRegistration;
        this.catalogLock = catalogLock;
        this.publisher = new ClickHouseBatchPublisher(jdbc, nativeClient, writerRegistration, database, prefix);
        this.highWaterPublisher = new ClickHouseHighWaterPublisher(jdbc, nativeClient, writerRegistration, database, prefix);
        this.retention = new ClickHouseRetention(jdbc, database, prefix, datasetId, producerId, lookupGateOwner, writerRegistration);
        this.targetResolver = new ClickHouseTargetResolver(jdbc, database, prefix, datasetId, producerId);
    }

    public static ClickHouseDatabase initialize(ClickHouseJdbcConfig config, String prefix) throws SQLException {
        return initialize(config, prefix, Paths.get(ConfigHandler.path));
    }

    public static ClickHouseDatabase initialize(ClickHouseJdbcConfig config, String prefix, Path controlDirectory) throws SQLException {
        return initialize(config, prefix, controlDirectory, false);
    }

    public static ClickHouseDatabase initialize(ClickHouseJdbcConfig config, String prefix, Path controlDirectory, boolean sharedAccess) throws SQLException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(controlDirectory, "controlDirectory");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        ClickHouseJdbc jdbc = new ClickHouseJdbc(config);
        ClickHouseNativeClient nativeClient = null;
        ClickHouseWriterRegistration writerRegistration = null;
        ClickHouseCatalogLock catalogLock = null;

        try {
            writerRegistration = new ClickHouseWriterRegistration(controlDirectory);
            writerRegistration.acquire();
            UUID lookupGateOwner = writerRegistration.lookupGateOwner();
            UUID schemaOwner = writerRegistration.schemaOwner();
            UUID writerId = UUID.randomUUID();
            nativeClient = new ClickHouseNativeClient(config);
            List<String> statements = ClickHouseSchema.createStatements(config.getDatabase(), validatedPrefix);

            ClickHouseStorageIdentity storageIdentity;
            ClickHouseHighWaterMarks remoteMarks;
            try (Connection connection = jdbc.openConnection()) {
                requireServerVersion(connection);
                requirePersistentDatabaseIdentity(connection, config.getDatabase());
                if (!sharedAccess) {
                    catalogLock = ClickHouseCatalogLock.acquire(connection, config.getDatabase(), validatedPrefix, schemaOwner);
                }

                writerRegistration.bindCatalog(jdbc, config.getDatabase(), validatedPrefix, catalogLock);
                writerRegistration.verifyWriteOwnership(connection);
                boolean recovered = catalogLock != null && catalogLock.recovered();
                requireDatabaseAccess(connection, config.getDatabase(), validatedPrefix, recovered);

                for (int index = 0; index < 5; index++) {
                    jdbc.executeDdl(connection, statements.get(index));
                }

                try (Connection patch = ClickHouseJdbc.openPatchConnection(config)) {
                    writerRegistration.verifyWriteOwnership(patch);
                    __2_25_1.upgradeClickHouseSchema(patch, config.getDatabase(), validatedPrefix, sharedAccess ? null : schemaOwner, writerRegistration);
                    ClickHouseSchemaUpgrade.upgrade(patch, config.getDatabase(), validatedPrefix, writerRegistration);
                }

                ClickHouseSchema.validatePhysicalSchema(connection, config.getDatabase(), validatedPrefix);
                storageIdentity = loadStorageIdentity(connection, config.getDatabase(), validatedPrefix);
                ClickHouseLookupIndex.recoverStartup(
                    connection,
                    config.getDatabase(),
                    validatedPrefix,
                    storageIdentity.getDatasetId(),
                    storageIdentity.getProducerId(),
                    lookupGateOwner,
                    schemaOwner,
                    writerRegistration
                );

                for (int index = 5; index < statements.size(); index++) {
                    jdbc.executeDdl(connection, statements.get(index));
                }

                if (sharedAccess) {
                    writerRegistration.verifyWriteOwnership(connection);
                    requireDatabaseAccess(connection, config.getDatabase(), validatedPrefix, false);
                }

                remoteMarks = ClickHouseStartupReconciler.readRemote(
                    connection, config.getDatabase(), validatedPrefix, storageIdentity.getDatasetId(), storageIdentity.getProducerId()
                );
            }

            ClickHouseIdentityReservation reservation = new ClickHouseIdentityReservation(
                jdbc, config.getDatabase(), validatedPrefix, writerId, writerRegistration
            );
            ClickHouseIdentityAllocator identityAllocator = new ClickHouseIdentityAllocator(
                storageIdentity.getDatasetId(), storageIdentity.getProducerId(), reservation, remoteMarks
            );
            return new ClickHouseDatabase(
                jdbc,
                nativeClient,
                config.getDatabase(),
                validatedPrefix,
                storageIdentity.getDatasetId(),
                storageIdentity.getProducerId(),
                identityAllocator,
                reservation,
                writerRegistration,
                catalogLock,
                lookupGateOwner
            );
        } catch (SQLException | RuntimeException var86) {
            Exception exception = var86;

            try {
                if (catalogLock != null && !writerRegistration.catalogOwnershipLost()) {
                    try (Connection connection = jdbc.openAuxiliaryConnection()) {
                        catalogLock.release(connection);
                    } catch (SQLException closeException) {
                        exception.addSuppressed(closeException);
                    }
                }

                if (writerRegistration != null) {
                    writerRegistration.close();
                }
            } catch (SQLException closeException) {
                exception.addSuppressed(closeException);
            } finally {
                try {
                    if (nativeClient != null) {
                        nativeClient.close();
                    }
                } finally {
                    jdbc.close();
                }
            }

            throw var86;
        }
    }

    // The decompiler could not restore this method; these lines are from PlayPro's public source.
    static void requireDatabaseAccess(Connection connection, String database, String prefix, boolean recovered) throws SQLException {
        String lockTable = prefix + "database_lock";
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM system.tables WHERE database=? AND name=? LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, lockTable);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return;
                }
            }
        }
        String table = ClickHouseIdentifiers.qualified(database, lockTable);
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM " + table
                + (recovered ? " WHERE status=2 LIMIT 1" : " WHERE status=2 OR (status=1 AND time>=?) LIMIT 1"))) {
            if (!recovered) {
                statement.setLong(1, System.currentTimeMillis() / 1000L - 15L);
            }
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    throw new SQLException("ClickHouse database access requires stopping the existing writer and completing any migration first.");
                }
            }
        }
    }

    public boolean ownsDatabaseLock() {
        return this.catalogLock != null && !this.closed && !this.hasLostWriteOwnership();
    }

    public boolean hasLostWriteOwnership() {
        return this.writerRegistration != null && this.writerRegistration.ownershipLost();
    }

    synchronized void recordDatabaseLockStatus(int status) {
        this.databaseLockStatus = status;
    }

    public synchronized void updateDatabaseLockStatus(int status) throws SQLException {
        if (!this.ownsDatabaseLock()) {
            throw new SQLException("The ClickHouse CoreProtect database lock is unavailable.");
        }

        try (ClickHouseWriteBatch writeBatch = this.newWriteBatch()) {
            writeBatch.events().addDatabaseLockVersion(1L, (int)(System.currentTimeMillis() / 1000L), status);
            this.publish(writeBatch);
            this.databaseLockStatus = status;
        }
    }

    public synchronized void releaseDatabaseLock() throws SQLException {
        if (this.databaseLockStatus == 1) {
            this.updateDatabaseLockStatus(0);
        }
    }

    public static boolean isOwnershipFailure(Throwable failure) {
        return Throwables.anyMatch(
            failure,
            current -> current instanceof ClickHouseCatalogLock.OwnershipException || current instanceof ClickHouseWriterRegistration.OwnershipException
        );
    }

    static ClickHouseStorageIdentity loadStorageIdentity(Connection connection, String database, String prefix) throws SQLException {
        ClickHouseStorageIdentity storageIdentity = ClickHouseStorageIdentity.load(connection, database, prefix);
        if (storageIdentity != null) {
            return storageIdentity;
        }

        try {
            ClickHouseSchema.requireUnownedTablesEmpty(connection, database, prefix);
        } catch (SQLException unownedTables) {
            storageIdentity = ClickHouseStorageIdentity.load(connection, database, prefix);
            if (storageIdentity == null) {
                throw unownedTables;
            }

            return storageIdentity;
        }

        return ClickHouseStorageIdentity.loadOrCreate(connection, database, prefix);
    }

    public Connection openConnection() throws SQLException {
        this.ensureOpen();
        return this.jdbc.openConnection();
    }

    Connection openAuxiliaryConnection() throws SQLException {
        this.ensureOpen();
        return this.jdbc.openAuxiliaryConnection();
    }

    public ClickHouseWriteBatch newWriteBatch() throws SQLException {
        this.ensureOpen();
        if (this.writerRegistration != null) {
            this.writerRegistration.ensureOwned();
        }

        return new ClickHouseWriteBatch(this.identityAllocator.nextBatchIdentity(), this.identityAllocator);
    }

    public ClickHouseBatchReceipt publish(ClickHouseWriteBatch batch) throws SQLException {
        this.ensureOpen();
        return this.publisher.publish(batch);
    }

    public void publishIdentifiers(ReferenceKind kind, Map<Integer, String> identifiers) throws SQLException {
        try (ClickHouseWriteBatch batch = this.newWriteBatch()) {
            for (Entry<Integer, String> entry : identifiers.entrySet()) {
                batch.events().addReference(kind, entry.getKey(), entry.getValue());
            }

            this.publish(batch);
        }

        if (kind == ReferenceKind.BLOCK_DATA) {
            this.cachePublishedBlockData(identifiers);
        }
    }

    void cachePublishedBlockData(Map<Integer, String> identifiers) {
        if (identifiers != null && !identifiers.isEmpty()) {
            String tableName = ClickHouseFamily.BLOCKDATA_MAP.getTableName();

            for (Entry<Integer, String> entry : identifiers.entrySet()) {
                Integer id = entry.getKey();
                String value = entry.getValue();
                if (id != null && id > 0 && value != null) {
                    this.blockDataCache.putData(this.prefix, tableName, id, value);
                }
            }
        }
    }

    public int nextIdentifierId(ReferenceKind kind, String value, int currentMaximum) throws SQLException {
        this.ensureOpen();
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(value, "value");
        if (currentMaximum < 0) {
            throw new IllegalArgumentException("ClickHouse identifier maximums cannot be negative");
        }

        String family = ClickHouseConsumerWriteBatch.referenceFamily(kind).getTableName();
        String identity = "canonical:" + family + ":" + value;
        long id = this.identifierReservation.canonicalId(identity, () -> this.identifierReservation.next(family, currentMaximum));
        return toIdentifier(id, family);
    }

    public String findIdentifierValue(ReferenceKind kind, int id) throws SQLException {
        this.ensureOpen();
        Objects.requireNonNull(kind, "kind");
        if (id < 0) {
            throw new IllegalArgumentException("ClickHouse identifiers cannot be negative");
        }

        ClickHouseFamily family = ClickHouseConsumerWriteBatch.referenceFamily(kind);
        if (kind == ReferenceKind.BLOCK_DATA && id > 0) {
            String cached = this.blockDataCache.dataValue(this.prefix, family.getTableName(), id);
            if (cached != null) {
                return cached;
            }
        }

        String column = ClickHouseConsumerWriteBatch.referenceValueColumn(kind);
        String table = ClickHouseIdentifiers.qualified(this.database, this.prefix, family.getTableName());
        String sql = "SELECT id,`" + column + "` FROM " + table + " WHERE id=? GROUP BY id,`" + column + "` LIMIT 2";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            statement.setInt(1, id);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }

                String value = resultSet.getString(2);
                if (value == null) {
                    throw new SQLDataException("ClickHouse " + family.getTableName() + " identifier " + id + " has no value");
                }

                if (resultSet.next()) {
                    throw new SQLIntegrityConstraintViolationException(
                        "ClickHouse " + family.getTableName() + " identifier " + id + " resolves to multiple values"
                    );
                }

                if (kind == ReferenceKind.BLOCK_DATA && id > 0) {
                    this.blockDataCache.putData(this.prefix, family.getTableName(), id, value);
                }

                return value;
            }
        }
    }

    public int findIdentifierId(ReferenceKind kind, String value) throws SQLException {
        this.ensureOpen();
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(value, "value");
        ClickHouseFamily family = ClickHouseConsumerWriteBatch.referenceFamily(kind);
        String dataHash = kind == ReferenceKind.BLOCK_DATA ? DatabaseMappingCache.sha256Hex(value) : null;
        if (dataHash != null) {
            Integer cachedId = this.blockDataCache.dataId(this.prefix, family.getTableName(), dataHash);
            if (cachedId != null) {
                String cachedValue = this.blockDataCache.dataValue(this.prefix, family.getTableName(), cachedId);
                if (cachedValue == null || value.equals(cachedValue)) {
                    return cachedId;
                }
            }
        }

        String column = ClickHouseConsumerWriteBatch.referenceValueColumn(kind);
        String table = ClickHouseIdentifiers.qualified(this.database, this.prefix, family.getTableName());
        String sql = "SELECT id FROM " + table + " WHERE `" + column + "`=? AND id IS NOT NULL GROUP BY id LIMIT 2";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            statement.setString(1, value);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return -1;
                }

                int id = toIdentifier(resultSet.getLong(1), family.getTableName());
                if (resultSet.next()) {
                    throw new SQLIntegrityConstraintViolationException(
                        "ClickHouse " + family.getTableName() + " value resolves to multiple identifiers: " + value
                    );
                }

                if (dataHash != null) {
                    this.blockDataCache.putData(this.prefix, family.getTableName(), dataHash, id, value);
                }

                return id;
            }
        }
    }

    int canonicalUserId(String user, String uuid, Integer existingId) throws SQLException {
        this.ensureOpen();
        String normalizedUser = Objects.requireNonNull(user, "user").toLowerCase(Locale.ROOT);
        String normalizedUuid = Objects.requireNonNull(uuid, "uuid");
        if (Config.getGlobal().DATABASE_LOCK) {
            Integer candidate = existingId;
            if (existingId != null && !normalizedUuid.isEmpty()) {
                ClickHouseDatabase.UserIdentity existing = this.readUserIdentity(existingId.intValue());
                if (existing != null && !existing.uuid.isEmpty() && !normalizedUuid.equals(existing.uuid)) {
                    candidate = null;
                }
            }

            long id = candidate != null ? candidate.intValue() : this.identityAllocator.nextRowId(ClickHouseFamily.USER);
            return toIdentifier(id, ClickHouseFamily.USER.getTableName());
        } else {
            String nameIdentity = "canonical:user:name:" + normalizedUser;
            if (normalizedUuid.isEmpty()) {
                return existingId != null
                    ? existingId
                    : toIdentifier(this.canonicalNameUserId(normalizedUser, normalizedUuid, null), ClickHouseFamily.USER.getTableName());
            }

            UUID ownerUuid = ClickHouseIdentityReservation.userOwner(normalizedUuid);
            String uuidIdentity = "canonical:user:uuid:" + normalizedUuid;
            long uuidId = this.identifierReservation
                .canonicalId(
                    uuidIdentity,
                    () -> {
                        if (existingId != null) {
                            ClickHouseDatabase.UserIdentity existing = this.readUserIdentity(existingId.intValue());
                            if ((existing == null || existing.uuid.isEmpty() || normalizedUuid.equals(existing.uuid))
                                && this.identifierReservation.claimUserOwner(existingId.intValue(), ownerUuid)) {
                                return existingId.intValue();
                            }
                        }

                        return this.canonicalNameUserId(normalizedUser, normalizedUuid, ownerUuid);
                    }
                );
            if (!this.identifierReservation.claimUserOwner(uuidId, ownerUuid)) {
                throw new SQLIntegrityConstraintViolationException("ClickHouse user identity " + uuidId + " belongs to another UUID");
            }

            this.identifierReservation.canonicalId(nameIdentity, uuidId);
            return toIdentifier(uuidId, ClickHouseFamily.USER.getTableName());
        }
    }

    private long canonicalNameUserId(String user, String uuid, UUID ownerUuid) throws SQLException {
        if (ownerUuid == null) {
            String table = ClickHouseIdentifiers.qualified(this.database, this.prefix, ClickHouseFamily.USER.getTableName());

            try (
                Connection connection = this.jdbc.openAuxiliaryConnection();
                PreparedStatement statement = connection.prepareStatement(
                    "SELECT rowid FROM " + table + " WHERE lowerUTF8(`user`)=lowerUTF8(?) ORDER BY (uuid!='') DESC,time DESC,rowid DESC LIMIT 1"
                );
            ) {
                statement.setString(1, user);

                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        return resultSet.getLong(1);
                    }
                }
            }
        }

        String nameIdentity = "canonical:user:name:" + user;
        String identity = nameIdentity;

        while (true) {
            long id = this.identifierReservation.canonicalId(identity, () -> this.identityAllocator.nextRowId(ClickHouseFamily.USER));
            ClickHouseDatabase.UserIdentity existing = this.readUserIdentity(id);
            if (existing == null || user.equals(existing.name.toLowerCase(Locale.ROOT))) {
                if (ownerUuid == null) {
                    return id;
                }

                if ((existing == null || existing.uuid.isEmpty() || uuid.equals(existing.uuid)) && this.identifierReservation.claimUserOwner(id, ownerUuid)) {
                    return id;
                }
            }

            identity = nameIdentity + ":after:" + id;
        }
    }

    private ClickHouseDatabase.UserIdentity readUserIdentity(long rowId) throws SQLException {
        String table = ClickHouseIdentifiers.qualified(this.database, this.prefix, ClickHouseFamily.USER.getTableName());

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement("SELECT `user`,uuid FROM " + table + " WHERE rowid=? LIMIT 1");
        ) {
            statement.setLong(1, rowId);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }

                String uuid = resultSet.getString(2);
                return new ClickHouseDatabase.UserIdentity(resultSet.getString(1), uuid == null ? "" : uuid);
            }
        }
    }

    private static int toIdentifier(long id, String family) throws SQLException {
        if (id >= 1L && id <= 2147483647L) {
            return (int)id;
        } else {
            throw new SQLDataException("ClickHouse " + family + " identifier is outside CoreProtect's positive signed 32-bit range: " + id);
        }
    }

    public void preserveCompatibilityHighWaterMarks(Map<ClickHouseFamily, Long> highWaterMarks) throws SQLException {
        this.ensureOpen();
        Objects.requireNonNull(highWaterMarks, "highWaterMarks");
        EnumMap<ClickHouseFamily, Long> marks = new EnumMap<>(ClickHouseFamily.class);

        for (Entry<ClickHouseFamily, Long> entry : highWaterMarks.entrySet()) {
            ClickHouseFamily family = Objects.requireNonNull(entry.getKey(), "event family");
            long rowId = Objects.requireNonNull(entry.getValue(), "compatibility row ID");
            this.identityAllocator.observeRowId(family, rowId);
            marks.merge(family, rowId, Math::max);
        }

        if (!marks.isEmpty()) {
            this.highWaterPublisher.publish(this.identityAllocator.nextBatchIdentity(), marks);
        }
    }

    public Map<Long, ClickHouseEventPointer> resolveEventPointers(ClickHouseFamily family, List<Long> rowIds) throws SQLException {
        this.ensureOpen();
        return this.targetResolver.resolve(family, rowIds);
    }

    Map<Long, ClickHouseEventPointer> resolveAvailableEventPointers(ClickHouseFamily family, List<Long> rowIds) throws SQLException {
        this.ensureOpen();
        return this.targetResolver.resolveAvailable(family, rowIds);
    }

    Map<Long, ClickHouseEventPointer> resolveAvailableBlockTargets(List<Long> rowIds, Map<Long, Integer> actions) throws SQLException {
        this.ensureOpen();
        return this.targetResolver.resolveAvailableBlocks(rowIds, actions);
    }

    public long purge(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize) throws SQLException {
        return this.purge(startTime, endTime, worldId, blockTypes, optimize, false);
    }

    public long purgeExclusive(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize) throws SQLException {
        return this.purge(startTime, endTime, worldId, blockTypes, optimize, true);
    }

    private long purge(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize, boolean exclusive) throws SQLException {
        this.ensureOpen();
        this.writerRegistration.verifyWriteOwnership();
        return this.retention.purge(startTime, endTime, worldId, blockTypes, optimize, exclusive);
    }

    public void cancelPurge() {
        this.retention.cancelPurge();
    }

    UUID getDatasetId() {
        return this.datasetId;
    }

    UUID getProducerId() {
        return this.producerId;
    }

    public void ensureCoreData(String currentVersion) throws SQLException {
        this.synchronizeCoreData(currentVersion, false);
    }

    public void updateCoreVersion(String currentVersion) throws SQLException {
        this.synchronizeCoreData(currentVersion, true);
    }

    private void synchronizeCoreData(String currentVersion, boolean updateVersion) throws SQLException {
        this.ensureOpen();
        String requiredVersion = requireCoreVersion(currentVersion);
        String versionTable = ClickHouseIdentifiers.qualified(this.database, this.prefix, ClickHouseFamily.VERSION.getTableName());
        String databaseLockTable = ClickHouseIdentifiers.qualified(this.database, this.prefix, ClickHouseFamily.DATABASE_LOCK.getTableName());
        ClickHouseDatabase.CoreData coreData = this.readCoreData(versionTable, databaseLockTable);
        Long versionRowId = coreData.versionRowId;
        String storedVersion = coreData.version;
        boolean databaseLockExists = coreData.databaseLockExists;
        boolean versionSynchronized = versionRowId != null && (!updateVersion || requiredVersion.equals(storedVersion));
        if (!versionSynchronized || !databaseLockExists) {
            int time = (int)(System.currentTimeMillis() / 1000L);

            try (ClickHouseWriteBatch batch = this.newWriteBatch()) {
                if (versionRowId == null) {
                    batch.events().addVersion(time, requiredVersion);
                } else if (updateVersion && !requiredVersion.equals(storedVersion)) {
                    batch.events().addVersionRevision(versionRowId, time, requiredVersion);
                }

                if (!databaseLockExists) {
                    batch.events().addDatabaseLockVersion(1L, time, 0);
                }

                this.publish(batch);
            }
        }
    }

    private ClickHouseDatabase.CoreData readCoreData(String versionTable, String databaseLockTable) throws SQLException {
        Long versionRowId = null;
        String storedVersion = null;
        boolean databaseLockExists = false;

        try (
            Connection connection = this.jdbc.openConnection();
            PreparedStatement versionStatement = connection.prepareStatement("SELECT rowid,version FROM " + versionTable + " ORDER BY rowid LIMIT 2");
        ) {
            try (ResultSet resultSet = versionStatement.executeQuery()) {
                if (resultSet.next()) {
                    versionRowId = resultSet.getLong(1);
                    storedVersion = resultSet.getString(2);
                    if (versionRowId != 1L || resultSet.next()) {
                        throw new SQLException("ClickHouse version data must contain only row ID 1");
                    }
                }
            }

            try (
                PreparedStatement lockStatement = connection.prepareStatement("SELECT rowid FROM " + databaseLockTable + " GROUP BY rowid");
                ResultSet resultSet = lockStatement.executeQuery();
            ) {
                while (resultSet.next()) {
                    long rowId = resultSet.getLong(1);
                    if (rowId != 1L) {
                        throw new SQLException("ClickHouse database lock data contains an unsupported row ID: " + rowId);
                    }

                    databaseLockExists = true;
                }
            }
        }

        return new ClickHouseDatabase.CoreData(versionRowId, storedVersion, databaseLockExists);
    }

    @Override
    public synchronized void close() throws SQLException {
        if (!this.closed) {
            try (
                this.jdbc;
                this.nativeClient;
                this.writerRegistration;
            ) {
                SQLException releaseFailure = null;

                try {
                    if (this.ownsDatabaseLock()) {
                        this.releaseDatabaseLock();
                    }
                } catch (SQLException exception) {
                    releaseFailure = exception;
                } finally {
                    this.closed = true;
                    this.blockDataCache.clear();
                    if (this.catalogLock != null && !this.writerRegistration.catalogOwnershipLost()) {
                        try (Connection connection = this.jdbc.openAuxiliaryConnection()) {
                            this.catalogLock.release(connection);
                        } catch (SQLException exception) {
                            if (releaseFailure != null) {
                                releaseFailure.addSuppressed(exception);
                            }
                        }
                    }
                }

                if (releaseFailure != null) {
                    throw releaseFailure;
                }
            }
        }
    }

    private synchronized void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse database is closed");
        }
    }

    static String requireCoreVersion(String version) {
        if (version != null && CORE_VERSION_PATTERN.matcher(version).matches()) {
            try {
                BuildVersion.parse(version);
                return version;
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("ClickHouse requires a valid CoreProtect internal database version", exception);
            }
        } else {
            throw new IllegalArgumentException("ClickHouse requires a CoreProtect internal database version with at least three numeric segments");
        }
    }

    static void requireServerVersion(Connection connection) throws SQLException {
        try (
            PreparedStatement statement = connection.prepareStatement("SELECT version()");
            ResultSet resultSet = statement.executeQuery();
        ) {
            if (!resultSet.next()) {
                throw new SQLException("ClickHouse did not return its server version");
            }

            String version = resultSet.getString(1);
            Matcher parts = SERVER_VERSION.matcher(version == null ? "" : version);
            if (!parts.find()) {
                throw new SQLException("Unsupported ClickHouse server version: " + version);
            }

            int major;
            int minor;
            try {
                major = Integer.parseInt(parts.group(1));
                minor = Integer.parseInt(parts.group(2));
            } catch (NumberFormatException exception) {
                throw new SQLException("Unsupported ClickHouse server version: " + version, exception);
            }

            if (major < 26 || major == 26 && minor < 1) {
                throw new SQLException("ClickHouse 26.1 or newer is required; found " + version);
            }
        }
    }

    private static void requirePersistentDatabaseIdentity(Connection connection, String database) throws SQLException {
        String sql = "SELECT engine,toString(uuid) FROM system.databases WHERE name=? LIMIT 2";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, database);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("ClickHouse database " + database + " does not exist");
                }

                String engine = resultSet.getString(1);

                UUID databaseUuid;
                try {
                    databaseUuid = UUID.fromString(resultSet.getString(2));
                } catch (IllegalArgumentException | NullPointerException exception) {
                    throw new SQLException("ClickHouse database " + database + " did not return a valid persistent UUID", exception);
                }

                if (resultSet.next()) {
                    throw new SQLException("ClickHouse database " + database + " is ambiguous");
                }

                if (databaseUuid.getMostSignificantBits() == 0L && databaseUuid.getLeastSignificantBits() == 0L) {
                    throw new SQLException(
                        "ClickHouse database "
                            + database
                            + " uses engine "
                            + engine
                            + ", but CoreProtect requires a database engine with persistent UUID-backed table identities (for example, Atomic)"
                    );
                }
            }
        }
    }

    private static final class CoreData {
        private final Long versionRowId;
        private final String version;
        private final boolean databaseLockExists;

        private CoreData(Long versionRowId, String version, boolean databaseLockExists) {
            this.versionRowId = versionRowId;
            this.version = version;
            this.databaseLockExists = databaseLockExists;
        }
    }

    private static final class UserIdentity {
        private final String name;
        private final String uuid;

        private UserIdentity(String name, String uuid) {
            this.name = name;
            this.uuid = uuid;
        }
    }
}
