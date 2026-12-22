package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseSchemaUpgrade {
    private ClickHouseSchemaUpgrade() {
        throw new IllegalStateException("Schema upgrade class");
    }

    public static void upgrade(Connection connection, String database, String prefix, ClickHouseWriterRegistration writerRegistration) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        String validDatabase = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
        String validPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String storageMetadataRaw = validPrefix + "storage_metadata";
        String storageMetadataTable = ClickHouseIdentifiers.qualified(validDatabase, storageMetadataRaw);

        UUID datasetId;
        int version;
        try (
            PreparedStatement statement = connection.prepareStatement(
                "SELECT dataset_id,schema_version FROM " + storageMetadataTable + " GROUP BY dataset_id,schema_version LIMIT 2"
            );
            ResultSet result = statement.executeQuery();
        ) {
            label197: {
                if (result.next()) {
                    String rawDatasetId = result.getString(1);
                    version = result.getInt(2);
                    if (result.next()) {
                        throw new SQLException("ClickHouse storage metadata has conflicting identities or schema versions");
                    }

                    if (version >= 5 && version <= 6) {
                        try {
                            datasetId = UUID.fromString(rawDatasetId);
                            break label197;
                        } catch (IllegalArgumentException | NullPointerException exception) {
                            throw new SQLException("Invalid ClickHouse storage metadata dataset_id: " + rawDatasetId, exception);
                        }
                    }

                    throw new SQLException("Unsupported ClickHouse schema version " + version + " for v5-to-v6 schema upgrade");
                }

                return;
            }
        }

        if (datasetId.getMostSignificantBits() == 0L && datasetId.getLeastSignificantBits() == 0L) {
            throw new SQLException("ClickHouse storage metadata dataset_id cannot be zero");
        }

        String eventDataRaw = validPrefix + "event_data";
        String eventDataTable = ClickHouseIdentifiers.qualified(validDatabase, eventDataRaw);
        String sortingKey = ClickHouseSchema.normalizeKey(readTableColumn(connection, validDatabase, eventDataRaw, "sorting_key"));
        boolean legacySortingKey = ClickHouseSchema.normalizeKey(
                "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))"
            )
            .equals(sortingKey);
        boolean upgradedSortingKey = ClickHouseSchema.normalizeKey(ClickHouseSchema.UPGRADED_EVENT_SORTING_KEY).equals(sortingKey);
        boolean needsSortingKeyUpgrade = legacySortingKey || upgradedSortingKey && !hasMaterializedLookupKey(connection, validDatabase, eventDataRaw);
        if (!legacySortingKey && !upgradedSortingKey && !ClickHouseSchema.normalizeKey(ClickHouseSchema.EVENT_SORTING_KEY).equals(sortingKey)) {
            throw new SQLException("ClickHouse event table has an incompatible sorting key: " + eventDataRaw);
        }

        if (version != 6 || needsSortingKeyUpgrade) {
            if (writerRegistration != null && writerRegistration.hasExclusiveCatalogLock()) {
                writerRegistration.verifyWriteOwnership(connection);
                UUID producerId = ClickHouseStorageIdentity.producerIdFor(datasetId);
                String retentionHighWaterRaw = validPrefix + "retention_high_water";
                String publicationReceiptRaw = validPrefix + "publication_receipt";
                String retentionHighWaterTable = ClickHouseIdentifiers.qualified(validDatabase, retentionHighWaterRaw);
                String publicationReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, publicationReceiptRaw);
                String tmpReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, validPrefix, "publication_receipt_v6_tmp");
                requireCompletedMutations(connection, validDatabase, storageMetadataRaw, retentionHighWaterRaw, publicationReceiptRaw, eventDataRaw);
                if (needsSortingKeyUpgrade) {
                    if (legacySortingKey) {
                        execute(
                            connection,
                            "ALTER TABLE "
                                + eventDataTable
                                + " ADD COLUMN IF NOT EXISTS lookup_kind_key UInt8 CODEC(ZSTD(3)), MODIFY ORDER BY "
                                + ClickHouseSchema.UPGRADED_EVENT_SORTING_KEY
                        );
                    }

                    repairUnmaterializedLookupKeys(connection, validDatabase, eventDataRaw, eventDataTable, version);
                    execute(connection, "ALTER TABLE " + eventDataTable + " MODIFY COLUMN lookup_kind_key UInt8 MATERIALIZED lookup_kind CODEC(ZSTD(3))");
                    writerRegistration.verifyWriteOwnership(connection);
                }

                if (version != 6) {
                    upgradeStorageMetadata(connection, storageMetadataTable, datasetId, producerId);
                    upgradeRetentionHighWater(connection, retentionHighWaterTable, datasetId, producerId);
                    upgradePublicationReceipt(connection, validDatabase, publicationReceiptRaw, publicationReceiptTable, tmpReceiptTable, datasetId, producerId);
                    upgradeEventData(connection, validDatabase, eventDataRaw, eventDataTable);
                    writerRegistration.verifyWriteOwnership(connection);

                    for (String ddl : ClickHouseSchema.compatibilityViewStatements(validDatabase, validPrefix)) {
                        execute(connection, ddl);
                    }

                    ClickHouseSchema.validatePhysicalSchema(connection, validDatabase, validPrefix);

                    try (PreparedStatement statement = connection.prepareStatement(
                            "ALTER TABLE "
                                + storageMetadataTable
                                + " UPDATE schema_version=6 WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) AND schema_version=5 SETTINGS mutations_sync=2"
                        )) {
                        statement.setString(1, datasetId.toString());
                        statement.setString(2, producerId.toString());
                        statement.execute();
                    }

                    ClickHouseStorageIdentity upgraded = ClickHouseStorageIdentity.load(connection, validDatabase, validPrefix);
                    if (upgraded != null
                        && upgraded.getSchemaVersion() == 6
                        && datasetId.equals(upgraded.getDatasetId())
                        && producerId.equals(upgraded.getProducerId())) {
                        writerRegistration.verifyWriteOwnership(connection);
                    } else {
                        throw new SQLException("ClickHouse v5-to-v6 schema upgrade did not preserve and advance the storage identity");
                    }
                }
            } else {
                throw new SQLException("ClickHouse event schema upgrade requires exclusive catalog ownership");
            }
        }
    }

    private static void repairUnmaterializedLookupKeys(Connection connection, String database, String rawTable, String table, int version) throws SQLException {
        String lookupRows = "family!='_batch_receipt' AND lookup_kind!=0";
        String key = "lookup_kind_key";
        String incorrect = lookupRows + " AND " + key + "!=lookup_kind";
        String check = "SELECT 1 FROM " + table + " WHERE " + incorrect + " LIMIT 1";
        String createQuery = readTableColumn(connection, database, rawTable, "create_table_query");
        int writeVersion = hasWriteVersionConstraint(createQuery, 6) ? 6 : version;
        boolean rekey = hasRow(connection, check);
        if (rekey) {
            String columns = String.join(",", ClickHouseSchema.EVENT_COLUMNS);
            String revision = "dataset_id,producer_id,family,wid,x,z,time,rowid,batch_id,batch_sequence,batch_ordinal,lookup_kind";
            execute(connection, "ALTER TABLE " + table + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            execute(
                connection,
                "INSERT INTO "
                    + table
                    + " ("
                    + columns
                    + ","
                    + key
                    + ") SELECT src.*,src.lookup_kind FROM (SELECT "
                    + columns
                    + " FROM "
                    + table
                    + " FINAL WHERE "
                    + incorrect
                    + ") AS src LEFT ANTI JOIN (SELECT "
                    + revision
                    + " FROM "
                    + table
                    + " WHERE "
                    + lookupRows
                    + " AND "
                    + key
                    + "=lookup_kind) AS copied USING("
                    + revision
                    + ") SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864"
            );
            execute(connection, "ALTER TABLE " + table + " DELETE WHERE " + incorrect + " SETTINGS mutations_sync=2");
            if (hasRow(connection, check)) {
                throw new SQLException("ClickHouse event data still contains rows with an invalid lookup sorting key");
            }
        }

        if (rekey || !hasWriteVersionConstraint(createQuery, writeVersion)) {
            execute(connection, "ALTER TABLE " + table + " ADD CONSTRAINT IF NOT EXISTS coreprotect_write_version CHECK write_version=" + writeVersion);
        }
    }

    private static void upgradeStorageMetadata(Connection connection, String table, UUID datasetId, UUID producerId) throws SQLException {
        execute(connection, "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + ClickHouseSchema.storageMetadataProducerColumnDefinition());
        if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE producer_id=toUUID(?) LIMIT 1", "00000000-0000-0000-0000-000000000000")) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "ALTER TABLE " + table + " UPDATE producer_id=toUUID(?) WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) SETTINGS mutations_sync=2"
                )) {
                statement.setString(1, producerId.toString());
                statement.setString(2, datasetId.toString());
                statement.setString(3, "00000000-0000-0000-0000-000000000000");
                statement.execute();
            }
        }
    }

    private static void upgradeRetentionHighWater(Connection connection, String table, UUID datasetId, UUID producerId) throws SQLException {
        List<String> datasetColumns = ClickHouseSchema.datasetColumnDefinitions();
        execute(
            connection, "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + datasetColumns.get(0) + ", ADD COLUMN IF NOT EXISTS " + datasetColumns.get(1)
        );
        if (hasRow(
            connection,
            "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) OR producer_id=toUUID(?) LIMIT 1",
            "00000000-0000-0000-0000-000000000000",
            "00000000-0000-0000-0000-000000000000"
        )) {
            if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) LIMIT 1", "00000000-0000-0000-0000-000000000000")) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "ALTER TABLE " + table + " UPDATE dataset_id=toUUID(?) WHERE dataset_id=toUUID(?) SETTINGS mutations_sync=2"
                    )) {
                    statement.setString(1, datasetId.toString());
                    statement.setString(2, "00000000-0000-0000-0000-000000000000");
                    statement.execute();
                }
            }

            if (hasRow(
                connection,
                "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) LIMIT 1",
                datasetId.toString(),
                "00000000-0000-0000-0000-000000000000"
            )) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "ALTER TABLE " + table + " UPDATE producer_id=toUUID(?) WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) SETTINGS mutations_sync=2"
                    )) {
                    statement.setString(1, producerId.toString());
                    statement.setString(2, datasetId.toString());
                    statement.setString(3, "00000000-0000-0000-0000-000000000000");
                    statement.execute();
                }
            }
        }
    }

    private static void upgradePublicationReceipt(
        Connection connection, String database, String rawTable, String qualifiedTable, String tmpTable, UUID datasetId, UUID producerId
    ) throws SQLException {
        String sortingKey = readTableColumn(connection, database, rawTable, "sorting_key");
        if (sortingKey == null) {
            throw new SQLException("ClickHouse publication receipt table is missing: " + rawTable);
        }

        boolean sortingKeyMatches = ClickHouseSchema.normalizeKey("(dataset_id,producer_id,batch_sequence,partition_id,batch_id,row_count)")
            .equals(ClickHouseSchema.normalizeKey(sortingKey));
        boolean hasProducerColumn = hasColumn(connection, database, rawTable, "producer_id");
        boolean needsRebuild = !sortingKeyMatches
            || !hasProducerColumn
            || hasRow(
                connection,
                "SELECT 1 FROM " + qualifiedTable + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) LIMIT 1",
                datasetId.toString(),
                "00000000-0000-0000-0000-000000000000"
            );
        if (!needsRebuild) {
            execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
        } else {
            execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
            execute(connection, ClickHouseSchema.createPublicationReceiptTable(tmpTable));
            String producerExpression = hasProducerColumn
                ? "if(producer_id!=toUUID('00000000-0000-0000-0000-000000000000'),producer_id,if(dataset_id=toUUID(?),toUUID(?),toUUID('00000000-0000-0000-0000-000000000000')))"
                : "if(dataset_id=toUUID(?),toUUID(?),toUUID('00000000-0000-0000-0000-000000000000'))";

            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO "
                        + tmpTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,partition_id,row_count) SELECT dataset_id,"
                        + producerExpression
                        + ",batch_sequence,batch_id,partition_id,row_count FROM "
                        + qualifiedTable
                )) {
                statement.setString(1, datasetId.toString());
                statement.setString(2, producerId.toString());
                statement.execute();
            }

            execute(connection, "EXCHANGE TABLES " + qualifiedTable + " AND " + tmpTable);
            execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
        }
    }

    private static void upgradeEventData(Connection connection, String database, String rawTable, String qualifiedTable) throws SQLException {
        List<String> datasetColumns = ClickHouseSchema.datasetColumnDefinitions();
        execute(
            connection,
            "ALTER TABLE " + qualifiedTable + " ADD COLUMN IF NOT EXISTS " + datasetColumns.get(0) + ", ADD COLUMN IF NOT EXISTS " + datasetColumns.get(1)
        );
        String createQuery = readTableColumn(connection, database, rawTable, "create_table_query");
        if (createQuery == null) {
            throw new SQLException("ClickHouse event table is missing: " + rawTable);
        }

        boolean hasLegacyReceiptRows = hasRow(
            connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind IN(1,2,3) LIMIT 1", "_batch_receipt"
        );
        boolean constraintDropped = false;
        if (hasLegacyReceiptRows) {
            if (hasRow(
                connection,
                "SELECT 1 FROM "
                    + qualifiedTable
                    + " WHERE family=? AND ((lookup_kind=1 AND x NOT IN(1,2,3,4,5)) OR (lookup_kind=2 AND x NOT IN(17,18,19,20,21))) LIMIT 1",
                "_batch_receipt"
            )) {
                throw new SQLException("Unsupported ClickHouse v5 _batch_receipt index row during v5-to-v6 schema upgrade");
            }

            execute(connection, "ALTER TABLE " + qualifiedTable + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            constraintDropped = true;
            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=1 LIMIT 1", "_batch_receipt")) {
                boolean hasExistingIndexRows = hasRow(
                    connection,
                    "SELECT 1 FROM "
                        + qualifiedTable
                        + " WHERE family IN('block','container','entity_container','item','entity_interaction') AND lookup_kind=1 LIMIT 1"
                );
                String selectColumns = "dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,transform(x,[1,2,3,4,5],['block','container','entity_container','item','entity_interaction'],'') AS target_family,rowid,time,user_id,ifNull(user_id,toUInt32(0)) AS target_wid,y,wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid,lookup_wid,lookup_x,lookup_z,write_version";
                String insertSql = "INSERT INTO "
                    + qualifiedTable
                    + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,rowid,time,user_id,wid,x,y,z,wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid,lookup_kind,lookup_wid,lookup_x,lookup_z,write_version) ";
                if (hasExistingIndexRows) {
                    insertSql = insertSql
                        + "SELECT src.dataset_id,src.producer_id,src.batch_sequence,src.batch_id,src.batch_ordinal,target_family,rowid,src.time,src.user_id,src.target_wid,0,src.y,0,src.wid_present,src.x_present,src.z_present,src.type,src.data,src.action,src.rolled_back,src.amount,src.entity_spawn_rowid,1,src.lookup_wid,src.lookup_x,src.lookup_z,src.write_version FROM (SELECT "
                        + selectColumns
                        + " FROM "
                        + qualifiedTable
                        + " FINAL WHERE family='_batch_receipt' AND lookup_kind=1 AND x IN(1,2,3,4,5)) AS src LEFT ANTI JOIN (SELECT family AS target_family,rowid FROM "
                        + qualifiedTable
                        + " WHERE family IN('block','container','entity_container','item','entity_interaction') AND lookup_kind=1) AS existing USING(target_family,rowid)";
                } else {
                    insertSql = insertSql
                        + "SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,transform(x,[1,2,3,4,5],['block','container','entity_container','item','entity_interaction'],''),rowid,time,user_id,ifNull(user_id,toUInt32(0)),0,y,0,wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid,1,lookup_wid,lookup_x,lookup_z,write_version FROM "
                        + qualifiedTable
                        + " FINAL WHERE family='_batch_receipt' AND lookup_kind=1 AND x IN(1,2,3,4,5)";
                }

                execute(
                    connection,
                    insertSql + " SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864"
                );
            }

            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=2 LIMIT 1", "_batch_receipt")) {
                execute(
                    connection,
                    "INSERT INTO "
                        + qualifiedTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,rowid,time,wid,x,z,rolled_back,lookup_kind,lookup_wid,lookup_x,lookup_z,write_version) SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,transform(x,[17,18,19,20,21],['block','container','entity_container','item','entity_interaction'],''),rowid,time,0,0,0,rolled_back,2,lookup_wid,lookup_x,lookup_z,write_version FROM "
                        + qualifiedTable
                        + " FINAL WHERE family='_batch_receipt' AND lookup_kind=2 AND x IN(17,18,19,20,21) SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864"
                );
            }

            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=3 LIMIT 1", "_batch_receipt")) {
                execute(
                    connection,
                    "INSERT INTO "
                        + qualifiedTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,wid,x,z,rowid,lookup_kind,status,write_version) SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,'version',reinterpretAsUInt32(reverse(substring(UUIDToNum(batch_id),1,4))),reinterpretAsInt32(reverse(substring(UUIDToNum(batch_id),5,4))),reinterpretAsInt32(reverse(substring(UUIDToNum(batch_id),9,4))),toUInt64(reinterpretAsUInt32(reverse(substring(UUIDToNum(batch_id),13,4)))),3,status,write_version FROM "
                        + qualifiedTable
                        + " FINAL WHERE family='_batch_receipt' AND lookup_kind=3 SETTINGS max_partitions_per_insert_block=0"
                );
            }

            execute(connection, "ALTER TABLE " + qualifiedTable + " DELETE WHERE family='_batch_receipt' AND lookup_kind IN(1,2,3) SETTINGS mutations_sync=2");
            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind IN(1,2,3) LIMIT 1", "_batch_receipt")) {
                throw new SQLException("Failed to remove legacy ClickHouse v5 _batch_receipt index rows during v5-to-v6 schema upgrade");
            }
        }

        if (constraintDropped || !hasWriteVersionConstraint(createQuery, 6)) {
            if (!constraintDropped) {
                execute(connection, "ALTER TABLE " + qualifiedTable + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            }

            execute(connection, "ALTER TABLE " + qualifiedTable + " ADD CONSTRAINT IF NOT EXISTS coreprotect_write_version CHECK write_version=6");
        }
    }

    private static void requireCompletedMutations(
        Connection connection,
        String database,
        String storageMetadataTable,
        String retentionHighWaterTable,
        String publicationReceiptTable,
        String eventDataTable
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM system.mutations WHERE database=? AND table IN(?,?,?,?) AND NOT is_done LIMIT 1"
            )) {
            statement.setString(1, database);
            statement.setString(2, storageMetadataTable);
            statement.setString(3, retentionHighWaterTable);
            statement.setString(4, publicationReceiptTable);
            statement.setString(5, eventDataTable);

            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new SQLException("ClickHouse v5-to-v6 schema upgrade requires unfinished mutations to complete first");
                }
            }
        }
    }

    private static boolean hasWriteVersionConstraint(String createQuery, int version) {
        String normalized = ClickHouseSchema.normalizeSql(createQuery);
        String prefix = "constraintcoreprotect_write_versioncheckwrite_version=" + version;

        for (int index = normalized.indexOf(prefix); index >= 0; index = normalized.indexOf(prefix, index + 1)) {
            int after = index + prefix.length();
            if (after == normalized.length() || !Character.isDigit(normalized.charAt(after))) {
                return true;
            }
        }

        return false;
    }

    private static String readTableColumn(Connection connection, String database, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + column + " FROM system.tables WHERE database=? AND name=? LIMIT 2")) {
            statement.setString(1, database);
            statement.setString(2, table);

            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    String value = result.getString(1);
                    if (result.next()) {
                        throw new SQLException("ClickHouse table metadata is ambiguous: " + table);
                    } else {
                        return value;
                    }
                } else {
                    return null;
                }
            }
        }
    }

    private static boolean hasColumn(Connection connection, String database, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM system.columns WHERE database=? AND table=? AND name=? LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, table);
            statement.setString(3, column);

            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static boolean hasMaterializedLookupKey(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT default_kind,default_expression FROM system.columns WHERE database=? AND table=? AND name='lookup_kind_key'"
            )) {
            statement.setString(1, database);
            statement.setString(2, table);

            try (ResultSet result = statement.executeQuery()) {
                return result.next() && "MATERIALIZED".equals(result.getString(1)) && "lookup_kind".equals(ClickHouseSchema.normalizeSql(result.getString(2)));
            }
        }
    }

    private static boolean hasRow(Connection connection, String sql, String... uuidParameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < uuidParameters.length; index++) {
                statement.setString(index + 1, uuidParameters[index]);
            }

            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
