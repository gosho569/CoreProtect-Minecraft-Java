package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import net.coreprotect.database.PurgePolicy;

final class ClickHouseRetention {
    private static final String MUTATION_SETTINGS = " SETTINGS mutations_sync=2,allow_nondeterministic_mutations=1";
    private final ClickHouseJdbc jdbc;
    private final UUID datasetId;
    private final UUID producerId;
    private final UUID owner;
    private final ClickHouseWriterRegistration writerRegistration;
    private final String eventTable;
    private final String highWaterTable;
    private final String prefix;
    private final String databaseName;
    private final String eventTableName;
    private volatile ClickHouseRetention.PurgeAttempt activePurge;

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID owner) {
        this(jdbc, database, prefix, Objects.requireNonNull(owner, "owner"), ClickHouseStorageIdentity.producerIdFor(owner), owner, null, false);
    }

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID owner, ClickHouseWriterRegistration writerRegistration) {
        this(
            jdbc,
            database,
            prefix,
            Objects.requireNonNull(owner, "owner"),
            ClickHouseStorageIdentity.producerIdFor(owner),
            owner,
            Objects.requireNonNull(writerRegistration, "writerRegistration"),
            true
        );
    }

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID datasetId, UUID producerId, UUID owner) {
        this(jdbc, database, prefix, datasetId, producerId, owner, null, false);
    }

    ClickHouseRetention(
        ClickHouseJdbc jdbc, String database, String prefix, UUID datasetId, UUID producerId, UUID owner, ClickHouseWriterRegistration writerRegistration
    ) {
        this(jdbc, database, prefix, datasetId, producerId, owner, Objects.requireNonNull(writerRegistration, "writerRegistration"), true);
    }

    private ClickHouseRetention(
        ClickHouseJdbc jdbc,
        String database,
        String prefix,
        UUID datasetId,
        UUID producerId,
        UUID owner,
        ClickHouseWriterRegistration writerRegistration,
        boolean unused
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        this.owner = Objects.requireNonNull(owner, "owner");
        this.writerRegistration = writerRegistration;
        this.databaseName = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
        this.prefix = ClickHouseIdentifiers.requirePrefix(prefix);
        this.eventTableName = this.prefix + "event_data";
        this.eventTable = this.table("event_data");
        this.highWaterTable = this.table("retention_high_water");
    }

    void cancelPurge() {
        ClickHouseRetention.PurgeAttempt attempt = this.activePurge;
        if (attempt != null) {
            attempt.cancelled = true;
            Thread worker = attempt.worker;
            if (worker != null && worker != Thread.currentThread()) {
                worker.interrupt();
            }

            Connection connection = attempt.connection;
            if (connection != null) {
                try {
                    connection.abort(Runnable::run);
                } catch (Exception ignored) {
                    try {
                        connection.close();
                    } catch (Exception var6) {
                    }
                }
            }
        }
    }

    synchronized long purge(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize, boolean exclusive) throws SQLException {
        if (startTime < 0L || endTime <= startTime || endTime > 4294967295L) {
            throw new IllegalArgumentException("Invalid ClickHouse purge time range");
        }

        if (worldId < 0) {
            throw new IllegalArgumentException("ClickHouse purge world ID cannot be negative");
        }

        List<Integer> restrictedBlockTypes = blockTypes == null ? Collections.emptyList() : new ArrayList<>(blockTypes);
        boolean directTimePurge = worldId == 0 && restrictedBlockTypes.isEmpty();
        String targetSuffix = "purge_targets_" + UUID.randomUUID().toString().replace("-", "");
        String targetTableName = this.prefix + targetSuffix;
        String targetTable = this.table(targetSuffix);
        ClickHouseRetention.PurgeAttempt attempt = new ClickHouseRetention.PurgeAttempt(Thread.currentThread());
        this.activePurge = attempt;
        boolean recoverLookupGate = false;
        Throwable failure = null;

        try {
            this.requirePurgeNotCancelled();

            try (Connection connection = this.jdbc.openMaintenanceConnection()) {
                attempt.connection = connection;
                this.requirePurgeNotCancelled();
                this.verifyWriteOwnership(connection);
                this.cleanupAbandonedTargets(connection);
                if (this.hasPendingMutation(connection, "")) {
                    throw new SQLException("ClickHouse purge requires earlier mutations to finish first");
                }

                if (exclusive) {
                    if (this.writerRegistration != null) {
                        ClickHouseLookupIndex.recoverStale(connection, this.databaseName, this.prefix, this.datasetId, this.producerId, this.writerRegistration);
                    } else {
                        ClickHouseLookupIndex.recoverStale(connection, this.databaseName, this.prefix, this.datasetId, this.producerId);
                    }
                }

                this.snapshotHighWaterMarks(connection);
                this.requirePurgeNotCancelled();
                this.verifyWriteOwnership(connection);
                recoverLookupGate = true;
                ClickHouseLookupIndex.setReady(connection, this.eventTable, this.datasetId, this.producerId, this.owner, false);
                boolean completed = false;
                Throwable targetFailure = null;

                try {
                    this.createTargets(connection, targetTable);
                    long removed;
                    if (directTimePurge) {
                        ClickHouseRetention.ProtectedPartitions protectedPartitions = this.findProtectedPartitions(connection, startTime, endTime);
                        if (!protectedPartitions.hasProtectedRows()) {
                            removed = this.countPrimaryRows(connection, startTime, endTime);
                            this.dropCoveredPartitions(connection, startTime, endTime);
                            this.deletePrimaryRows(connection, startTime, endTime);
                        } else {
                            removed = this.dropUnprotectedCoveredPartitions(connection, startTime, endTime, protectedPartitions);
                            this.selectPrimaryTargets(connection, targetTable, startTime, endTime, worldId, restrictedBlockTypes);
                            removed += this.countTargets(connection, targetTable);
                            this.deleteTargets(connection, targetTable);
                        }
                    } else {
                        this.selectPrimaryTargets(connection, targetTable, startTime, endTime, worldId, restrictedBlockTypes);
                        removed = this.countTargets(connection, targetTable);
                        this.deleteTargets(connection, targetTable);
                    }

                    removed += this.cleanupEntityData(connection, targetTable, startTime, endTime, worldId);
                    if (optimize) {
                        this.execute(connection, "OPTIMIZE TABLE " + this.eventTable + " FINAL");
                    }

                    this.requirePurgeNotCancelled();
                    this.verifyWriteOwnership(connection);
                    ClickHouseLookupIndex.setReady(connection, this.eventTable, this.datasetId, this.producerId, this.owner, true);
                    recoverLookupGate = false;
                    completed = true;
                    return removed;
                } catch (SQLException | RuntimeException | Error exception) {
                    targetFailure = exception;
                    throw exception;
                } finally {
                    try {
                        if (!this.hasLostOwnership() && (completed || !this.hasPendingMutation(connection, targetTableName))) {
                            this.dropTargets(connection, targetTable);
                        }
                    } catch (SQLException cleanupFailure) {
                        if (targetFailure == null) {
                            throw cleanupFailure;
                        }

                        if (targetFailure != cleanupFailure) {
                            targetFailure.addSuppressed(cleanupFailure);
                        }
                    }
                }
            }
        } catch (SQLException | RuntimeException | Error exception) {
            failure = exception;
            throw exception;
        } finally {
            this.activePurge = null;
            if (recoverLookupGate && !this.hasLostOwnership()) {
                try (Connection connection = this.jdbc.openAuxiliaryConnection()) {
                    this.verifyWriteOwnership(connection);
                    ClickHouseLookupIndex.recover(connection, this.databaseName, this.prefix, this.datasetId, this.producerId, this.owner);
                } catch (SQLException | RuntimeException recoveryFailure) {
                    if (failure == null) {
                        throw recoveryFailure;
                    }

                    if (failure != recoveryFailure) {
                        failure.addSuppressed(recoveryFailure);
                    }
                }
            }
        }
    }

    private void verifyWriteOwnership(Connection connection) throws SQLException {
        if (this.writerRegistration != null) {
            this.writerRegistration.verifyWriteOwnership(connection);
        }
    }

    private boolean hasLostOwnership() {
        return this.writerRegistration != null && (this.writerRegistration.catalogOwnershipLost() || this.writerRegistration.ownershipLost());
    }

    private void requirePurgeNotCancelled() throws SQLException {
        ClickHouseRetention.PurgeAttempt attempt = this.activePurge;
        if (attempt != null && attempt.cancelled || Thread.currentThread().isInterrupted()) {
            throw new SQLException("ClickHouse purge cancelled during shutdown");
        }
    }

    private void cleanupAbandonedTargets(Connection connection) throws SQLException {
        String targetPrefix = this.prefix + "purge_targets_";
        String sql = "SELECT name FROM system.tables WHERE database=? AND startsWith(name,?)";
        List<String> candidates = new ArrayList<>();

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, this.databaseName);
            statement.setString(2, targetPrefix);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String tableName = resultSet.getString(1);
                    String suffix = tableName.substring(targetPrefix.length());
                    if (suffix.matches("[0-9a-f]{32}")) {
                        candidates.add(tableName);
                    }
                }
            }
        }

        for (String candidate : candidates) {
            if (!this.hasPendingMutation(connection, candidate)) {
                this.dropTargets(connection, ClickHouseIdentifiers.qualified(this.databaseName, candidate));
            }
        }
    }

    private boolean hasPendingMutation(Connection connection, String targetTableName) throws SQLException {
        String sql = "SELECT 1 FROM system.mutations WHERE database=? AND table=? AND is_done=0 AND position(command,?)>0 LIMIT 1";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, this.databaseName);
            statement.setString(2, this.eventTableName);
            statement.setString(3, targetTableName);

            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private void snapshotHighWaterMarks(Connection connection) throws SQLException {
        String sql = "INSERT INTO "
            + this.highWaterTable
            + " (dataset_id,producer_id,batch_sequence,family,rowid,recorded_at) SELECT toUUID('"
            + this.datasetId
            + "'),toUUID('"
            + this.producerId
            + "'),max(batch_sequence),family,max(rowid),now64(3, 'UTC') FROM "
            + this.eventTable
            + " WHERE family!='_batch_receipt' AND lookup_kind<3 AND "
            + this.ownedEventDataPredicate()
            + " GROUP BY family";
        this.verifyWriteOwnership(connection);

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private void createTargets(Connection connection, String targetTable) throws SQLException {
        this.execute(
            connection,
            "CREATE TABLE "
                + targetTable
                + " (family LowCardinality(String),rowid UInt64) ENGINE = MergeTree ORDER BY (family,rowid) SETTINGS fsync_after_insert=1,fsync_part_directory=1"
        );
    }

    private void dropTargets(Connection connection, String targetTable) throws SQLException {
        this.execute(connection, "DROP TABLE IF EXISTS " + targetTable);
    }

    private void clearTargets(Connection connection, String targetTable) throws SQLException {
        this.execute(connection, "TRUNCATE TABLE " + targetTable);
    }

    void selectPrimaryTargets(Connection connection, String targetTable, long startTime, long endTime, int worldId, List<Integer> blockTypes) throws SQLException {
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            this.requirePurgeNotCancelled();
            if (family.isPurgeable()
                && (blockTypes.isEmpty() || PurgePolicy.supportsBlockRestriction(family.getTableName()))
                && (worldId <= 0 || family.isWorldScoped())) {
                StringBuilder sql = new StringBuilder("INSERT INTO ")
                    .append(targetTable)
                    .append(" SELECT '")
                    .append(family.getTableName())
                    .append("',rowid FROM ")
                    .append(this.table(family.getTableName()))
                    .append(" WHERE time>=? AND time<?");
                List<Integer> integerParameters = new ArrayList<>();
                if (PurgePolicy.supportsBlockRestriction(family.getTableName()) && !blockTypes.isEmpty()) {
                    sql.append(" AND action NOT IN(").append(3).append(',').append(13).append(") AND type IN(");
                    StringJoiner placeholders = new StringJoiner(",");

                    for (Integer blockType : blockTypes) {
                        placeholders.add("?");
                        integerParameters.add(Objects.requireNonNull(blockType, "block type"));
                    }

                    sql.append(placeholders).append(')');
                }

                if (family == ClickHouseFamily.BLOCK) {
                    sql.append(" AND rowid NOT IN(SELECT assumeNotNull(block_rowid) FROM ")
                        .append(this.table("entity_spawn"))
                        .append(" WHERE removed=0 AND block_rowid IS NOT NULL)")
                        .append(" AND NOT (action=")
                        .append(3)
                        .append(" AND ifNull(type,0)>0 AND ifNull(data,0)>0 AND ifNull(data,0) IN(SELECT assumeNotNull(kill_rowid) FROM ")
                        .append(this.table("entity_spawn"))
                        .append(" WHERE removed=0 AND kill_rowid IS NOT NULL))");
                } else if (family == ClickHouseFamily.ENTITY) {
                    sql.append(" AND rowid NOT IN(SELECT assumeNotNull(kill_rowid) FROM ")
                        .append(this.table("entity_spawn"))
                        .append(" WHERE removed=0 AND kill_rowid IS NOT NULL)");
                }

                if (worldId > 0) {
                    sql.append(" AND wid IS NOT NULL AND _key_wid=?");
                    integerParameters.add(worldId);
                }

                this.verifyWriteOwnership(connection);

                try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                    statement.setLong(1, startTime);
                    statement.setLong(2, endTime);

                    for (int index = 0; index < integerParameters.size(); index++) {
                        statement.setInt(index + 3, integerParameters.get(index));
                    }

                    statement.execute();
                }
            }
        }

        if (blockTypes.isEmpty()) {
            String blockTargets = "SELECT rowid FROM " + targetTable + " WHERE family='block'";
            String killReferences = "SELECT assumeNotNull(data) FROM " + this.table("block") + " WHERE action=3 AND type>0 AND data>0 AND rowid";
            this.execute(
                connection,
                "INSERT INTO "
                    + targetTable
                    + " SELECT 'entity',rowid FROM "
                    + this.table("entity")
                    + " WHERE rowid IN("
                    + killReferences
                    + " IN("
                    + blockTargets
                    + ")) AND rowid NOT IN("
                    + killReferences
                    + " NOT IN("
                    + blockTargets
                    + ")) AND rowid NOT IN(SELECT rowid FROM "
                    + targetTable
                    + " WHERE family='entity') AND rowid NOT IN(SELECT assumeNotNull(kill_rowid) FROM "
                    + this.table("entity_spawn")
                    + " WHERE removed=0 AND kill_rowid IS NOT NULL)"
            );
        }
    }

    private ClickHouseRetention.ProtectedPartitions findProtectedPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        String entitySpawnTable = this.table("entity_spawn");
        ClickHouseRetention.ProtectedPartitions protectedPartitions = new ClickHouseRetention.ProtectedPartitions();
        String blockSql = "SELECT DISTINCT toString(toYYYYMM(toDateTime(time,'UTC'))) FROM "
            + this.table("block")
            + " WHERE time>=? AND time<? AND (rowid IN(SELECT assumeNotNull(block_rowid) FROM "
            + entitySpawnTable
            + " WHERE removed=0 AND block_rowid IS NOT NULL) OR (action=3 AND ifNull(type,0)>0 AND ifNull(data,0)>0 AND ifNull(data,0) IN(SELECT assumeNotNull(kill_rowid) FROM "
            + entitySpawnTable
            + " WHERE removed=0 AND kill_rowid IS NOT NULL)))";
        this.collectProtectedPartitions(connection, blockSql, startTime, endTime, protectedPartitions);
        if (!protectedPartitions.unknownPartition) {
            String entitySql = "SELECT DISTINCT toString(toYYYYMM(toDateTime(time,'UTC'))) FROM "
                + this.table("entity")
                + " WHERE time>=? AND time<? AND rowid IN(SELECT assumeNotNull(kill_rowid) FROM "
                + entitySpawnTable
                + " WHERE removed=0 AND kill_rowid IS NOT NULL)";
            this.collectProtectedPartitions(connection, entitySql, startTime, endTime, protectedPartitions);
        }

        return protectedPartitions;
    }

    private void collectProtectedPartitions(
        Connection connection, String sql, long startTime, long endTime, ClickHouseRetention.ProtectedPartitions protectedPartitions
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, startTime);
            statement.setLong(2, endTime);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    protectedPartitions.add(resultSet.getString(1));
                }
            }
        }
    }

    private long countPrimaryRows(Connection connection, long startTime, long endTime) throws SQLException {
        return this.countPrimaryRows(connection, startTime, endTime, "");
    }

    private long countPrimaryRowsInPartitions(Connection connection, long startTime, long endTime, List<String> partitions) throws SQLException {
        StringJoiner partitionList = new StringJoiner(",");

        for (String partition : partitions) {
            partitionList.add(partition);
        }

        return this.countPrimaryRows(connection, startTime, endTime, " AND toYYYYMM(toDateTime(time,'UTC')) IN(" + partitionList + ")");
    }

    private long countPrimaryRows(Connection connection, long startTime, long endTime, String extraPredicate) throws SQLException {
        long count = 0L;

        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            this.requirePurgeNotCancelled();
            if (family.isPurgeable()) {
                String sql = "SELECT count() FROM " + this.table(family.getTableName()) + " WHERE time>=? AND time<?" + extraPredicate;

                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setLong(1, startTime);
                    statement.setLong(2, endTime);

                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (!resultSet.next()) {
                            throw new SQLException("ClickHouse did not return a purge row count");
                        }

                        count += resultSet.getLong(1);
                    }
                }
            }
        }

        return count;
    }

    private void deletePrimaryRows(Connection connection, long startTime, long endTime) throws SQLException {
        String sql = "ALTER TABLE "
            + this.eventTable
            + " DELETE WHERE "
            + this.ownedEventDataPredicate()
            + " AND family IN("
            + ClickHouseSchema.PURGEABLE_FAMILIES
            + ") AND time>="
            + startTime
            + " AND time<"
            + endTime
            + " SETTINGS mutations_sync=2,allow_nondeterministic_mutations=1";
        this.execute(connection, sql);
    }

    private long cleanupEntityData(Connection connection, String targetTable, long startTime, long endTime, int worldId) throws SQLException {
        this.clearMissingReference(connection, "block_rowid", "block_rowid_present", "block");
        this.clearMissingReference(connection, "kill_rowid", "kill_rowid_present", "entity");
        this.clearTargets(connection, targetTable);
        String orphanSpawns = "INSERT INTO "
            + targetTable
            + " SELECT 'entity_spawn',rowid FROM "
            + this.table("entity_spawn")
            + " WHERE time>="
            + startTime
            + " AND time<"
            + endTime
            + (worldId > 0 ? " AND wid=" + worldId : "")
            + " AND removed=1 AND block_rowid IS NULL AND kill_rowid IS NULL AND rowid NOT IN(SELECT assumeNotNull(entity_spawn_rowid) FROM "
            + this.table("entity_container")
            + " WHERE entity_spawn_rowid IS NOT NULL) AND rowid NOT IN(SELECT assumeNotNull(entity_spawn_rowid) FROM "
            + this.table("entity_interaction")
            + " WHERE entity_spawn_rowid IS NOT NULL)";
        this.execute(connection, orphanSpawns);
        long removed = this.countTargets(connection, targetTable);
        this.deleteTargets(connection, targetTable);
        return removed;
    }

    private void clearMissingReference(Connection connection, String valueColumn, String presenceColumn, String referencedFamily) throws SQLException {
        String sql = "ALTER TABLE "
            + this.eventTable
            + " UPDATE "
            + valueColumn
            + "=NULL,"
            + presenceColumn
            + "=0 WHERE family='entity_spawn' AND "
            + presenceColumn
            + "=1 AND "
            + this.ownedEventDataPredicate()
            + " AND "
            + valueColumn
            + " IS NOT NULL AND "
            + valueColumn
            + " NOT IN(SELECT rowid FROM "
            + this.table(referencedFamily)
            + ") SETTINGS mutations_sync=2,allow_nondeterministic_mutations=1";
        this.execute(connection, sql);
    }

    private long countTargets(Connection connection, String targetTable) throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("SELECT count() FROM " + targetTable);
        ) {
            if (!resultSet.next()) {
                throw new SQLException("ClickHouse did not return a purge target count");
            } else {
                return resultSet.getLong(1);
            }
        }
    }

    private void deleteTargets(Connection connection, String targetTable) throws SQLException {
        if (this.countTargets(connection, targetTable) != 0L) {
            String sql = "ALTER TABLE "
                + this.eventTable
                + " DELETE WHERE "
                + this.ownedEventDataPredicate()
                + " AND (family,rowid) IN(SELECT family,rowid FROM "
                + targetTable
                + ") SETTINGS mutations_sync=2,allow_nondeterministic_mutations=1";
            this.execute(connection, sql);
        }
    }

    private List<String> findCoveredPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        String sql = "SELECT DISTINCT _partition_id FROM "
            + this.eventTable
            + " WHERE family IN("
            + ClickHouseSchema.PURGEABLE_FAMILIES
            + ") AND time>=? AND time<? AND "
            + this.ownedEventDataPredicate();
        List<String> partitions = new ArrayList<>();

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, startTime);
            statement.setLong(2, endTime);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String partition = resultSet.getString(1);
                    if (coversPartitionMonth(partition, startTime, endTime)) {
                        partitions.add(partition);
                    }
                }
            }
        }

        return partitions;
    }

    private void dropCoveredPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        for (String partition : this.findCoveredPartitions(connection, startTime, endTime)) {
            if (!this.hasForeignPartitionRows(connection, partition)) {
                this.execute(connection, "ALTER TABLE " + this.eventTable + " DROP PARTITION ID '" + partition + "'");
            }
        }
    }

    private long dropUnprotectedCoveredPartitions(
        Connection connection, long startTime, long endTime, ClickHouseRetention.ProtectedPartitions protectedPartitions
    ) throws SQLException {
        if (protectedPartitions.unknownPartition) {
            return 0L;
        }

        List<String> droppable = new ArrayList<>();

        for (String partition : this.findCoveredPartitions(connection, startTime, endTime)) {
            if (!protectedPartitions.blocks(partition) && !this.hasForeignPartitionRows(connection, partition)) {
                droppable.add(partition);
            }
        }

        if (droppable.isEmpty()) {
            return 0L;
        }

        long droppedRows = this.countPrimaryRowsInPartitions(connection, startTime, endTime, droppable);

        for (String partition : droppable) {
            this.execute(connection, "ALTER TABLE " + this.eventTable + " DROP PARTITION ID '" + partition + "'");
        }

        return droppedRows;
    }

    private boolean hasForeignPartitionRows(Connection connection, String partitionId) throws SQLException {
        String sql = "SELECT 1 FROM " + this.eventTable + " WHERE _partition_id=? AND NOT " + this.ownedEventDataPredicate() + " LIMIT 1";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, partitionId);

            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private String ownedEventDataPredicate() {
        return "((dataset_id=toUUID('"
            + this.datasetId
            + "') AND producer_id=toUUID('"
            + this.producerId
            + "')) OR (dataset_id=toUUID('00000000-0000-0000-0000-000000000000') AND write_version<6))";
    }

    static boolean coversPartitionMonth(String partitionId, long startTime, long endTime) {
        if (partitionId != null && partitionId.matches("[0-9]{6}")) {
            int year = Integer.parseInt(partitionId.substring(0, 4));
            int month = Integer.parseInt(partitionId.substring(4));
            if (year >= 1970 && month >= 1 && month <= 12) {
                YearMonth partitionMonth = YearMonth.of(year, month);
                long monthStart = partitionMonth.atDay(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC);
                long nextMonthStart = partitionMonth.plusMonths(1L).atDay(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC);
                return monthStart >= startTime && nextMonthStart <= endTime;
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        this.requirePurgeNotCancelled();
        this.verifyWriteOwnership(connection);

        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private String table(String suffix) {
        return ClickHouseIdentifiers.qualified(this.databaseName, this.prefix, suffix);
    }

    private static final class ProtectedPartitions {
        private final Set<String> partitionIds = new HashSet<>();
        private boolean anyProtected;
        private boolean unknownPartition;

        private void add(String partitionId) {
            this.anyProtected = true;
            if (partitionId != null && partitionId.matches("[0-9]{6}")) {
                this.partitionIds.add(partitionId);
            } else {
                this.unknownPartition = true;
            }
        }

        private boolean hasProtectedRows() {
            return this.anyProtected;
        }

        private boolean blocks(String partitionId) {
            return this.unknownPartition || this.partitionIds.contains(partitionId);
        }
    }

    private static final class PurgeAttempt {
        private final Thread worker;
        private volatile boolean cancelled;
        private volatile Connection connection;

        private PurgeAttempt(Thread worker) {
            this.worker = worker;
        }
    }
}
