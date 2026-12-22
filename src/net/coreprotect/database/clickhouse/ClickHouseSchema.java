package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

public final class ClickHouseSchema {
    public static final int V5 = 5;
    public static final int VERSION = 6;
    static final String ZERO_UUID = "00000000-0000-0000-0000-000000000000";
    public static final String BATCH_RECEIPT_FAMILY = "_batch_receipt";
    private static final String INTEGER_CODEC = " CODEC(Delta, ZSTD(3))";
    private static final String VALUE_CODEC = " CODEC(ZSTD(3))";
    public static final String LOOKUP_KIND_COLUMN_DEFINITION = "lookup_kind UInt8 CODEC(ZSTD(3))";
    private static final String SPARSE_SERIALIZATION_SETTING = "ratio_of_defaults_for_sparse_serialization=0.9";
    static final String PURGEABLE_FAMILIES = purgeableFamilies();
    private static final String EVENT_PARTITION_KEY = "if(family='_batch_receipt',wid,if(family IN ("
        + PURGEABLE_FAMILIES
        + "),toYYYYMM(toDateTime(time,'UTC')),0))";
    static final String EVENT_PRIMARY_KEY = "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))";
    public static final String EVENT_SORTING_KEY = "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))"
            .substring(
                0,
                "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))".length() - 1
            )
        + ",lookup_kind)";
    static final String LOOKUP_KIND_KEY_COLUMN = "lookup_kind_key";
    static final String LOOKUP_KIND_KEY_DEFINITION = "UInt8 MATERIALIZED lookup_kind";
    static final String UPGRADED_EVENT_SORTING_KEY = "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))"
            .substring(
                0,
                "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))".length() - 1
            )
        + ",lookup_kind_key)";
    private static final String[] ENTITY_SPAWN_INDEX = new String[]{"entity_spawn_rowid_idx", "entity_spawn_rowid", "bloom_filter(0.01)", "1"};
    private static final String[][] EVENT_DATA_SKIPPING_INDEX_DEFINITIONS = new String[][]{
        {"batch_sequence_idx", "batch_sequence", "minmax", "1"},
        {"rowid_idx", "rowid", "bloom_filter(0.01)", "1"},
        {"entity_uuid_idx", "uuid", "bloom_filter(0.01)", "1"},
        {"entity_kill_rowid_idx", "kill_rowid", "bloom_filter(0.01)", "1"},
        ENTITY_SPAWN_INDEX
    };
    static final String V5_PUBLICATION_RECEIPT_SORTING_KEY = "(dataset_id,batch_sequence,partition_id,batch_id,row_count)";
    static final String PUBLICATION_RECEIPT_SORTING_KEY = "(dataset_id,producer_id,batch_sequence,partition_id,batch_id,row_count)";
    private static final String[][] V5_STORAGE_METADATA_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"}, {"schema_version", "UInt32 CODEC(Delta, ZSTD(3))"}, {"created_at", "DateTime64(3, 'UTC') CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] STORAGE_METADATA_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"},
        {"producer_id", "UUID CODEC(ZSTD(3))"},
        {"schema_version", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"created_at", "DateTime64(3, 'UTC') CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] V5_PUBLICATION_RECEIPT_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"},
        {"batch_sequence", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"batch_id", "UUID CODEC(ZSTD(3))"},
        {"partition_id", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"row_count", "UInt32 CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] PUBLICATION_RECEIPT_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"},
        {"producer_id", "UUID CODEC(ZSTD(3))"},
        {"batch_sequence", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"batch_id", "UUID CODEC(ZSTD(3))"},
        {"partition_id", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"row_count", "UInt32 CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] IDENTITY_RESERVATION_COLUMN_DEFINITIONS = new String[][]{
        {"sequence", "String CODEC(ZSTD(3))"}, {"block_start", "UInt64 CODEC(Delta, ZSTD(3))"}, {"writer_id", "UUID CODEC(ZSTD(3))"}
    };
    private static final String[][] V5_RETENTION_HIGH_WATER_COLUMN_DEFINITIONS = new String[][]{
        {"batch_sequence", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"family", "LowCardinality(String) CODEC(ZSTD(3))"},
        {"rowid", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"recorded_at", "DateTime64(3, 'UTC') CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] RETENTION_HIGH_WATER_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"},
        {"producer_id", "UUID CODEC(ZSTD(3))"},
        {"batch_sequence", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"family", "LowCardinality(String) CODEC(ZSTD(3))"},
        {"rowid", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"recorded_at", "DateTime64(3, 'UTC') CODEC(Delta, ZSTD(3))"}
    };
    private static final String[][] EVENT_COLUMN_DEFINITIONS = new String[][]{
        {"dataset_id", "UUID CODEC(ZSTD(3))"},
        {"producer_id", "UUID CODEC(ZSTD(3))"},
        {"batch_sequence", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"batch_id", "UUID CODEC(ZSTD(3))"},
        {"batch_ordinal", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"family", "LowCardinality(String) CODEC(ZSTD(3))"},
        {"rowid", "UInt64 CODEC(Delta, ZSTD(3))"},
        {"time", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"user_id", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"wid", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"x", "Int32 CODEC(Delta, ZSTD(3))"},
        {"y", "Nullable(Int32) CODEC(ZSTD(3))"},
        {"z", "Int32 CODEC(Delta, ZSTD(3))"},
        {"wid_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"x_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"z_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"type", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"data", "Nullable(Int64) CODEC(ZSTD(3))"},
        {"payload", "Nullable(String) CODEC(ZSTD(3))"},
        {"meta", "Nullable(String) CODEC(ZSTD(3))"},
        {"blockdata", "Nullable(String) CODEC(ZSTD(3))"},
        {"action", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"rolled_back", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"amount", "Nullable(Int32) CODEC(ZSTD(3))"},
        {"metadata", "Nullable(String) CODEC(ZSTD(3))"},
        {"entity_spawn_rowid", "Nullable(UInt64) CODEC(ZSTD(3))"},
        {"id", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"name", "Nullable(String) CODEC(ZSTD(3))"},
        {"text", "Nullable(String) CODEC(ZSTD(3))"},
        {"message", "Nullable(String) CODEC(ZSTD(3))"},
        {"status", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"database_lock_time", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"version", "Nullable(String) CODEC(ZSTD(3))"},
        {"block_rowid", "Nullable(UInt64) CODEC(ZSTD(3))"},
        {"kill_rowid", "Nullable(UInt64) CODEC(ZSTD(3))"},
        {"block_rowid_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"kill_rowid_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"uuid", "Nullable(String) CODEC(ZSTD(3))"},
        {"user_name", "Nullable(String) CODEC(ZSTD(3))"},
        {"current_wid", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"origin_x", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"origin_y", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"origin_z", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"current_x", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"current_y", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"current_z", "Nullable(Float64) CODEC(ZSTD(3))"},
        {"yaw", "Nullable(Float32) CODEC(ZSTD(3))"},
        {"pitch", "Nullable(Float32) CODEC(ZSTD(3))"},
        {"entity_data", "Nullable(String) CODEC(ZSTD(3))"},
        {"entity_data_present", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"removed", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"color", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"color_secondary", "Nullable(UInt32) CODEC(ZSTD(3))"},
        {"sign_data", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"waxed", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"face", "Nullable(UInt8) CODEC(ZSTD(3))"},
        {"line_1", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_2", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_3", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_4", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_5", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_6", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_7", "Nullable(String) CODEC(ZSTD(3))"},
        {"line_8", "Nullable(String) CODEC(ZSTD(3))"},
        {"lookup_kind", "UInt8 CODEC(ZSTD(3))"},
        {"lookup_wid", "UInt32 CODEC(Delta, ZSTD(3))"},
        {"lookup_x", "Int32 CODEC(Delta, ZSTD(3))"},
        {"lookup_z", "Int32 CODEC(Delta, ZSTD(3))"},
        {"write_version", "UInt8 CODEC(ZSTD(3))"}
    };
    public static final List<String> EVENT_COLUMNS = eventColumns();
    public static final List<String> EVENT_COLUMN_TYPES = eventColumnTypes();
    static final List<String> RETENTION_HIGH_WATER_COLUMNS = columnNames(RETENTION_HIGH_WATER_COLUMN_DEFINITIONS);
    static final List<String> RETENTION_HIGH_WATER_COLUMN_TYPES = columnTypes(RETENTION_HIGH_WATER_COLUMN_DEFINITIONS);
    static final int PHYSICAL_TABLE_COUNT = 5;

    private ClickHouseSchema() {
        throw new IllegalStateException("Schema class");
    }

    static int eventPartitionId(ClickHouseFamily family, int time) {
        if (!family.isPurgeable()) {
            return 0;
        }

        LocalDateTime timestamp = LocalDateTime.ofEpochSecond(Integer.toUnsignedLong(time), 0, ZoneOffset.UTC);
        return timestamp.getYear() * 100 + timestamp.getMonthValue();
    }

    public static List<String> createStatements(String database, String prefix) {
        ClickHouseSchema.Names names = new ClickHouseSchema.Names(database, prefix);
        List<String> statements = new ArrayList<>();
        statements.add(createStorageMetadata(names));
        statements.add(createIdentityReservation(names));
        statements.add(createRetentionHighWater(names));
        statements.add(createEventData(names));
        statements.add(createPublicationReceipt(names));
        addCompatibilityViews(statements, names);
        return Collections.unmodifiableList(statements);
    }

    public static void validatePhysicalSchema(Connection connection, String database, String prefix) throws SQLException {
        validatePhysicalSchema(connection, database, prefix, false, 6);
    }

    public static void validateV5PhysicalSchema(Connection connection, String database, String prefix) throws SQLException {
        validatePhysicalSchema(connection, database, prefix, false, 5);
    }

    public static void validateLegacyPhysicalSchema(Connection connection, String database, String prefix) throws SQLException {
        validatePhysicalSchema(connection, database, prefix, true, 5);
    }

    private static void validatePhysicalSchema(Connection connection, String database, String prefix, boolean legacy, int version) throws SQLException {
        ClickHouseSchema.Names names = new ClickHouseSchema.Names(database, prefix);
        boolean v5OrLegacy = legacy || version == 5;
        validateTable(
            connection,
            database,
            names.rawTable("storage_metadata"),
            "MergeTree",
            "tuple()",
            "",
            v5OrLegacy ? V5_STORAGE_METADATA_COLUMN_DEFINITIONS : STORAGE_METADATA_COLUMN_DEFINITIONS,
            "fsync_after_insert=1",
            "fsync_part_directory=1"
        );
        validateTable(
            connection,
            database,
            names.rawTable("identity_reservation"),
            "MergeTree",
            "(sequence,block_start,writer_id)",
            "",
            IDENTITY_RESERVATION_COLUMN_DEFINITIONS,
            "fsync_after_insert=1",
            "fsync_part_directory=1",
            "enable_block_number_column=1"
        );
        validateTable(
            connection,
            database,
            names.rawTable("retention_high_water"),
            "MergeTree",
            "(batch_sequence,family,rowid)",
            "",
            v5OrLegacy ? V5_RETENTION_HIGH_WATER_COLUMN_DEFINITIONS : RETENTION_HIGH_WATER_COLUMN_DEFINITIONS,
            "fsync_after_insert=1",
            "fsync_part_directory=1",
            "non_replicated_deduplication_window=1000"
        );
        validateEventTable(connection, database, names.rawTable("event_data"), legacy, version);
        if (!legacy) {
            String receiptTable = names.rawTable("publication_receipt");
            if (version == 5) {
                try {
                    validateTable(
                        connection,
                        database,
                        receiptTable,
                        "MergeTree",
                        "(dataset_id,batch_sequence,partition_id,batch_id,row_count)",
                        "",
                        V5_PUBLICATION_RECEIPT_COLUMN_DEFINITIONS,
                        "fsync_after_insert=1",
                        "fsync_part_directory=1"
                    );
                } catch (SQLException v5Failure) {
                    try {
                        validateTable(
                            connection,
                            database,
                            receiptTable,
                            "MergeTree",
                            "(dataset_id,producer_id,batch_sequence,partition_id,batch_id,row_count)",
                            "",
                            PUBLICATION_RECEIPT_COLUMN_DEFINITIONS,
                            "fsync_after_insert=1",
                            "fsync_part_directory=1"
                        );
                    } catch (SQLException v6Failure) {
                        v5Failure.addSuppressed(v6Failure);
                        throw v5Failure;
                    }
                }
            } else {
                validateTable(
                    connection,
                    database,
                    receiptTable,
                    "MergeTree",
                    "(dataset_id,producer_id,batch_sequence,partition_id,batch_id,row_count)",
                    "",
                    PUBLICATION_RECEIPT_COLUMN_DEFINITIONS,
                    "fsync_after_insert=1",
                    "fsync_part_directory=1"
                );
            }
        }
    }

    public static void validateEventTable(Connection connection, String database, String table, boolean legacy) throws SQLException {
        validateEventTable(connection, database, table, legacy, 6);
    }

    private static void validateEventTable(Connection connection, String database, String table, boolean legacy, int expectedVersion) throws SQLException {
        String[][] expectedColumns;
        if (legacy) {
            expectedColumns = Arrays.copyOfRange(EVENT_COLUMN_DEFINITIONS, 2, EVENT_COLUMN_DEFINITIONS.length - 5);
        } else if (expectedVersion == 5) {
            expectedColumns = Arrays.copyOfRange(EVENT_COLUMN_DEFINITIONS, 2, EVENT_COLUMN_DEFINITIONS.length);
        } else {
            expectedColumns = EVENT_COLUMN_DEFINITIONS;
        }

        List<String> expectedSortingKeys = legacy
            ? Collections.singletonList(
                "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))"
            )
            : (
                expectedVersion == 5
                    ? List.of(
                        EVENT_SORTING_KEY,
                        "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))",
                        UPGRADED_EVENT_SORTING_KEY
                    )
                    : List.of(EVENT_SORTING_KEY, UPGRADED_EVENT_SORTING_KEY)
            );
        validateTable(
            connection,
            database,
            table,
            "CoalescingMergeTree",
            expectedSortingKeys,
            EVENT_PARTITION_KEY,
            expectedColumns,
            "fsync_after_insert=1",
            "fsync_part_directory=1",
            "non_replicated_deduplication_window=1000",
            "ratio_of_defaults_for_sparse_serialization=0.9"
        );
        if (!legacy) {
            String sql = "SELECT primary_key,create_table_query FROM system.tables WHERE database=? AND name=?";

            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, database);
                statement.setString(2, table);

                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new SQLException("ClickHouse event table is missing");
                    }

                    if (!normalizeKey(
                            "(family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),''))"
                        )
                        .equals(normalizeKey(result.getString(1)))) {
                        throw new SQLException("ClickHouse event table has an incompatible primary key: " + table);
                    }

                    String definition = normalizeSql(result.getString(2));

                    for (String required : new String[]{"CONSTRAINT coreprotect_write_version CHECK write_version=" + expectedVersion}) {
                        if (!definition.contains(normalizeSql(required))) {
                            throw new SQLException("ClickHouse event table is missing required definition: " + required);
                        }
                    }
                }
            }
        }

        validateDataSkippingIndexes(connection, database, table, EVENT_DATA_SKIPPING_INDEX_DEFINITIONS, legacy);
    }

    public static String createV5PublicationReceipt(String database, String prefix) {
        ClickHouseSchema.Names names = new ClickHouseSchema.Names(database, prefix);
        return table(names.publicationReceipt, columnDefinitions(V5_PUBLICATION_RECEIPT_COLUMN_DEFINITIONS))
            + " ENGINE = MergeTree ORDER BY (dataset_id,batch_sequence,partition_id,batch_id,row_count) SETTINGS fsync_after_insert=1,fsync_part_directory=1";
    }

    static String createPublicationReceiptTable(String qualifiedTable) {
        return table(qualifiedTable, columnDefinitions(PUBLICATION_RECEIPT_COLUMN_DEFINITIONS))
            + " ENGINE = MergeTree ORDER BY (dataset_id,producer_id,batch_sequence,partition_id,batch_id,row_count) SETTINGS fsync_after_insert=1,fsync_part_directory=1";
    }

    static String storageMetadataProducerColumnDefinition() {
        return "producer_id UUID CODEC(ZSTD(3))";
    }

    static List<String> datasetColumnDefinitions() {
        return List.of("dataset_id UUID CODEC(ZSTD(3))", "producer_id UUID CODEC(ZSTD(3))");
    }

    static List<String> compatibilityViewStatements(String database, String prefix) {
        ClickHouseSchema.Names names = new ClickHouseSchema.Names(database, prefix);
        List<String> statements = new ArrayList<>();
        addCompatibilityViews(statements, names);
        return Collections.unmodifiableList(statements);
    }

    public static List<String> lookupColumnDefinitions() {
        List<String> definitions = new ArrayList<>();

        for (int index = EVENT_COLUMN_DEFINITIONS.length - 5; index < EVENT_COLUMN_DEFINITIONS.length; index++) {
            definitions.add(String.join(" ", EVENT_COLUMN_DEFINITIONS[index]));
        }

        return definitions;
    }

    static void requireUnownedTablesEmpty(Connection connection, String database, String prefix) throws SQLException {
        ClickHouseSchema.Names names = new ClickHouseSchema.Names(database, prefix);

        for (String suffix : new String[]{"identity_reservation", "retention_high_water", "event_data", "publication_receipt"}) {
            try (
                PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM " + names.table(suffix) + " LIMIT 1");
                ResultSet resultSet = statement.executeQuery();
            ) {
                if (resultSet.next()) {
                    throw new SQLException("ClickHouse table " + names.rawTable(suffix) + " contains data without CoreProtect storage metadata");
                }
            }
        }
    }

    private static void validateTable(
        Connection connection,
        String database,
        String table,
        String expectedEngine,
        String expectedSortingKey,
        String expectedPartitionKey,
        String[][] expectedColumns,
        String... requiredSettings
    ) throws SQLException {
        validateTable(
            connection, database, table, expectedEngine, Collections.singletonList(expectedSortingKey), expectedPartitionKey, expectedColumns, requiredSettings
        );
    }

    private static void validateTable(
        Connection connection,
        String database,
        String table,
        String expectedEngine,
        List<String> expectedSortingKeys,
        String expectedPartitionKey,
        String[][] expectedColumns,
        String... requiredSettings
    ) throws SQLException {
        String tableQuery = "SELECT engine,sorting_key,partition_key,create_table_query FROM system.tables WHERE database=? AND name=? LIMIT 2";

        String normalizedSortingKey;
        try (PreparedStatement statement = connection.prepareStatement(tableQuery)) {
            statement.setString(1, database);
            statement.setString(2, table);

            try (ResultSet resultSet = statement.executeQuery()) {
                label153: {
                    if (!resultSet.next()) {
                        throw new SQLException("ClickHouse schema table is missing: " + table);
                    }

                    String engine = resultSet.getString(1);
                    String sortingKey = resultSet.getString(2);
                    String partitionKey = resultSet.getString(3);
                    String createQuery = normalizeSql(resultSet.getString(4));
                    if (resultSet.next()) {
                        throw new SQLException("ClickHouse schema table is ambiguous: " + table);
                    }

                    normalizedSortingKey = normalizeKey(sortingKey);
                    boolean sortingKeyMatches = false;

                    for (String expectedSortingKey : expectedSortingKeys) {
                        if (normalizeKey(expectedSortingKey).equals(normalizedSortingKey)) {
                            sortingKeyMatches = true;
                            break;
                        }
                    }

                    if (expectedEngine.equals(engine)
                        && sortingKeyMatches
                        && normalizeExpression(expectedPartitionKey).equals(normalizeExpression(partitionKey))) {
                        String[] var32 = requiredSettings;
                        int var33 = var32.length;
                        int var19 = 0;

                        while (true) {
                            if (var19 >= var33) {
                                break label153;
                            }

                            String setting = var32[var19];
                            if (!createQuery.contains(normalizeSql(setting))) {
                                throw new SQLException("ClickHouse table is missing required setting " + setting + ": " + table);
                            }

                            var19++;
                        }
                    }

                    throw new SQLException("ClickHouse table has an incompatible engine or key definition: " + table);
                }
            }
        }

        if (normalizeKey(UPGRADED_EVENT_SORTING_KEY).equals(normalizedSortingKey)) {
            expectedColumns = Arrays.copyOf(expectedColumns, expectedColumns.length + 1);
            expectedColumns[expectedColumns.length - 1] = new String[]{"lookup_kind_key", "UInt8 MATERIALIZED lookup_kind"};
        }

        String columnQuery = "SELECT name,type,default_kind,default_expression FROM system.columns WHERE database=? AND table=?";

        try (PreparedStatement statement = connection.prepareStatement(columnQuery)) {
            statement.setString(1, database);
            statement.setString(2, table);

            try (ResultSet resultSet = statement.executeQuery()) {
                validateColumns(resultSet, table, expectedColumns);
            }
        }
    }

    static void validateColumns(ResultSet resultSet, String table, String[][] expectedColumns) throws SQLException {
        Map<String, String[]> actualColumns = new HashMap<>();

        while (resultSet.next()) {
            String name = resultSet.getString(1);
            String[] definition = new String[]{resultSet.getString(2), resultSet.getString(3), resultSet.getString(4)};
            if (name == null || actualColumns.put(name, definition) != null) {
                throw new SQLException("ClickHouse table has an incompatible column definition: " + table);
            }
        }

        for (String[] expectedColumn : expectedColumns) {
            String[] actualColumn = actualColumns.remove(expectedColumn[0]);
            if (actualColumn == null) {
                throw new SQLException("ClickHouse table has missing columns: " + table);
            }

            String definition = expectedColumn[1];
            boolean materialized = definition.contains(" MATERIALIZED ");
            String expectedKind = materialized ? "MATERIALIZED" : "DEFAULT";
            String expectedDefault = defaultExpression(definition, expectedKind);
            String defaultKind = actualColumn[1];
            String defaultExpression = actualColumn[2];
            boolean defaultMatches = expectedDefault == null
                ? defaultKind == null || defaultKind.isEmpty()
                : expectedKind.equalsIgnoreCase(defaultKind) && normalizeSql(expectedDefault).equals(normalizeSql(defaultExpression));
            if (!normalizeSql(columnType(definition)).equals(normalizeSql(actualColumn[0])) || !defaultMatches) {
                throw new SQLException("ClickHouse table has an incompatible column definition: " + table + "." + expectedColumn[0]);
            }
        }

        if (!actualColumns.isEmpty()) {
            throw new SQLException("ClickHouse table has unexpected columns: " + table);
        }
    }

    private static String createStorageMetadata(ClickHouseSchema.Names names) {
        return table(names.storageMetadata, columnDefinitions(STORAGE_METADATA_COLUMN_DEFINITIONS))
            + " ENGINE = MergeTree ORDER BY tuple() SETTINGS fsync_after_insert=1,fsync_part_directory=1";
    }

    private static String createPublicationReceipt(ClickHouseSchema.Names names) {
        return createPublicationReceiptTable(names.publicationReceipt);
    }

    private static String createIdentityReservation(ClickHouseSchema.Names names) {
        return table(names.identityReservation, columnDefinitions(IDENTITY_RESERVATION_COLUMN_DEFINITIONS))
            + " ENGINE = MergeTree ORDER BY (sequence,block_start,writer_id) SETTINGS fsync_after_insert=1,fsync_part_directory=1,enable_block_number_column=1";
    }

    private static String createRetentionHighWater(ClickHouseSchema.Names names) {
        return table(names.retentionHighWater, columnDefinitions(RETENTION_HIGH_WATER_COLUMN_DEFINITIONS))
            + " ENGINE = MergeTree ORDER BY (batch_sequence,family,rowid) SETTINGS fsync_after_insert=1,fsync_part_directory=1,non_replicated_deduplication_window=1000";
    }

    private static String createEventData(ClickHouseSchema.Names names) {
        String[] columns = eventColumnDefinitions();
        String[] tableElements = new String[columns.length + EVENT_DATA_SKIPPING_INDEX_DEFINITIONS.length + 1];
        System.arraycopy(columns, 0, tableElements, 0, columns.length);

        for (int index = 0; index < EVENT_DATA_SKIPPING_INDEX_DEFINITIONS.length; index++) {
            String[] definition = EVENT_DATA_SKIPPING_INDEX_DEFINITIONS[index];
            tableElements[columns.length + index] = "INDEX " + definition[0] + " " + definition[1] + " TYPE " + definition[2] + " GRANULARITY " + definition[3];
        }

        tableElements[tableElements.length - 1] = "CONSTRAINT coreprotect_write_version CHECK write_version=6";
        return table(names.eventData, tableElements)
            + " ENGINE = CoalescingMergeTree PARTITION BY "
            + EVENT_PARTITION_KEY
            + " PRIMARY KEY (family,wid,x,z,if(family IN ('database_lock','user','version'),0,time),rowid,if(family='_batch_receipt',toString(batch_id),'')) ORDER BY "
            + EVENT_SORTING_KEY
            + " SETTINGS fsync_after_insert=1,fsync_part_directory=1,non_replicated_deduplication_window=1000,ratio_of_defaults_for_sparse_serialization=0.9";
    }

    private static void validateDataSkippingIndexes(Connection connection, String database, String table, String[][] expectedIndexes, boolean legacy) throws SQLException {
        String indexQuery = "SELECT type_full,expr,granularity FROM system.data_skipping_indices WHERE database=? AND table=? AND name=? LIMIT 2";

        try (PreparedStatement statement = connection.prepareStatement(indexQuery)) {
            for (String[] expectedIndex : expectedIndexes) {
                statement.setString(1, database);
                statement.setString(2, table);
                statement.setString(3, expectedIndex[0]);

                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        boolean matches = normalizeSql(expectedIndex[2]).equals(normalizeSql(resultSet.getString(1)))
                            && normalizeExpression(expectedIndex[1]).equals(normalizeExpression(resultSet.getString(2)))
                            && Long.parseLong(expectedIndex[3]) == resultSet.getLong(3);
                        if (!matches || resultSet.next()) {
                            throw new SQLException("ClickHouse table has an incompatible data-skipping index " + expectedIndex[0] + ": " + table);
                        }
                    } else if (!legacy || !ENTITY_SPAWN_INDEX[0].equals(expectedIndex[0])) {
                        throw new SQLException("ClickHouse table is missing required data-skipping index " + expectedIndex[0] + ": " + table);
                    }
                }
            }
        }
    }

    private static void addCompatibilityViews(List<String> statements, ClickHouseSchema.Names names) {
        statements.add(currentView(names, ClickHouseFamily.ART_MAP, "e.rowid AS rowid,e.id AS id,e.name AS art"));
        statements.add(rollbackView(names, ClickHouseFamily.BLOCK));
        statements.add(
            view(
                names,
                ClickHouseFamily.CHAT,
                "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.message AS message"
            )
        );
        statements.add(
            view(
                names,
                ClickHouseFamily.COMMAND,
                "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.message AS message"
            )
        );
        statements.add(rollbackView(names, ClickHouseFamily.CONTAINER));
        statements.add(rollbackView(names, ClickHouseFamily.ENTITY_CONTAINER));
        statements.add(
            view(
                names,
                ClickHouseFamily.ENTITY_INTERACTION,
                "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,e.entity_spawn_rowid AS entity_spawn_rowid,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,e.action AS action,"
                    + binary("e.metadata", "metadata")
                    + ",e.rolled_back AS rolled_back"
            )
        );
        statements.add(rollbackView(names, ClickHouseFamily.ITEM));
        statements.add(currentView(names, ClickHouseFamily.DATABASE_LOCK, "e.rowid AS rowid,e.status AS status,e.database_lock_time AS time"));
        statements.add(view(names, ClickHouseFamily.ENTITY, "e.rowid AS rowid,e.time AS time," + binary("e.payload", "data")));
        statements.add(entitySpawnView(names));
        statements.add(currentView(names, ClickHouseFamily.ENTITY_MAP, "e.rowid AS rowid,e.id AS id,e.name AS entity"));
        statements.add(currentView(names, ClickHouseFamily.MATERIAL_MAP, "e.rowid AS rowid,e.id AS id,e.name AS material"));
        statements.add(currentView(names, ClickHouseFamily.BLOCKDATA_MAP, "e.rowid AS rowid,e.id AS id,e.text AS data"));
        statements.add(
            view(
                names,
                ClickHouseFamily.SESSION,
                "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.action AS action"
            )
        );
        statements.add(rollbackView(names, ClickHouseFamily.SIGN));
        statements.add(view(names, ClickHouseFamily.SKULL, "e.rowid AS rowid,e.time AS time,e.name AS owner,e.text AS skin"));
        statements.add(
            currentView(
                names,
                ClickHouseFamily.USER,
                "e.rowid AS rowid,toUInt32(ifNull(e.data,toInt64(e.time))) AS time,e.user_name AS `user`,ifNull(e.uuid,'') AS uuid"
            )
        );
        statements.add(view(names, ClickHouseFamily.USERNAME_LOG, "e.rowid AS rowid,e.time AS time,e.uuid AS uuid,e.user_name AS `user`"));
        statements.add(currentView(names, ClickHouseFamily.VERSION, "e.rowid AS rowid,e.time AS time,e.version AS version"));
        statements.add(currentView(names, ClickHouseFamily.WORLD, "e.rowid AS rowid,e.id AS id,e.name AS world"));
    }

    private static String view(ClickHouseSchema.Names names, ClickHouseFamily family, String projection) {
        return "CREATE OR REPLACE VIEW "
            + names.table(family.getTableName())
            + " AS SELECT "
            + projection
            + locationKeys(family)
            + " FROM "
            + events(names, family)
            + " AS e";
    }

    private static String currentView(ClickHouseSchema.Names names, ClickHouseFamily family, String projection) {
        return "CREATE OR REPLACE VIEW "
            + names.table(family.getTableName())
            + " AS SELECT "
            + projection
            + locationKeys(family)
            + " FROM "
            + currentEvents(names, family)
            + " AS e";
    }

    public static String lookupTable(String prefix, String table, String keyPredicate) {
        String projection = rollbackProjection(table);
        if (projection == null) {
            return ClickHouseIdentifiers.quote(ClickHouseIdentifiers.requirePrefix(prefix) + table, "ClickHouse table");
        }

        String eventData = ClickHouseIdentifiers.quote(ClickHouseIdentifiers.requirePrefix(prefix) + "event_data", "ClickHouse table");
        return "(" + rollbackSelect(eventData, table, projection, keyPredicate) + ")";
    }

    private static String rollbackView(ClickHouseSchema.Names names, ClickHouseFamily family) {
        String table = family.getTableName();
        return "CREATE OR REPLACE VIEW " + names.table(table) + " AS " + rollbackSelect(names.eventData, table, rollbackProjection(table), "");
    }

    static String rollbackSelect(String eventData, String table, String projection, String keyPredicate) {
        return "SELECT "
            + projection
            + ","
            + (table.equals("sign") ? "ifNull(e.rolled_back,0)" : "e.rolled_back")
            + " AS rolled_back"
            + locationKeys(ClickHouseFamily.fromTableName(table))
            + " FROM ("
            + eventSource(eventData, table, keyPredicate)
            + ") AS e";
    }

    public static String eventSource(String eventData, String table, String keyPredicate) {
        String prewhere = keyPredicate.isEmpty()
            ? ""
            : " PREWHERE " + keyPredicate.replace("_key_time", "time").replace("_key_wid", "wid").replace("_key_x", "x").replace("_key_z", "z");
        return "SELECT * FROM " + eventData + " FINAL" + prewhere + " WHERE family='" + table + "' AND lookup_kind=0 AND action IS NOT NULL";
    }

    static String rollbackProjection(String table) {
        switch (table) {
            case "block":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,e.data AS data,"
                    + binary("e.meta", "meta")
                    + ","
                    + binary("e.blockdata", "blockdata")
                    + ",e.action AS action";
            case "container":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,e.data AS data,e.amount AS amount,"
                    + binary("e.metadata", "metadata")
                    + ",e.action AS action";
            case "entity_container":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,e.entity_spawn_rowid AS entity_spawn_rowid,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,e.data AS data,e.amount AS amount,"
                    + binary("e.metadata", "metadata")
                    + ",e.action AS action";
            case "entity_interaction":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,e.entity_spawn_rowid AS entity_spawn_rowid,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,e.action AS action,"
                    + binary("e.metadata", "metadata");
            case "sign":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.action AS action,e.color AS color,e.color_secondary AS color_secondary,e.sign_data AS data,e.waxed AS waxed,e.face AS face,e.line_1 AS line_1,e.line_2 AS line_2,e.line_3 AS line_3,e.line_4 AS line_4,e.line_5 AS line_5,e.line_6 AS line_6,e.line_7 AS line_7,e.line_8 AS line_8";
            case "item":
                return "e.rowid AS rowid,e.time AS time,e.user_id AS `user`,"
                    + location("wid")
                    + ","
                    + location("x")
                    + ",e.y AS y,"
                    + location("z")
                    + ",e.type AS type,"
                    + binary("e.payload", "data")
                    + ",e.amount AS amount,e.action AS action";
            default:
                return null;
        }
    }

    private static String entitySpawnView(ClickHouseSchema.Names names) {
        return "CREATE OR REPLACE VIEW "
            + names.table(ClickHouseFamily.ENTITY_SPAWN.getTableName())
            + " AS SELECT e.rowid AS rowid,e.time AS time,if(e.block_rowid_present=1,e.block_rowid,NULL) AS block_rowid,if(e.kill_rowid_present=1,e.kill_rowid,NULL) AS kill_rowid,e.uuid AS uuid,"
            + location("wid")
            + ",e.current_wid AS current_wid,e.origin_x AS origin_x,e.origin_y AS origin_y,e.origin_z AS origin_z,e.current_x AS x,e.current_y AS y,e.current_z AS z,e.yaw AS yaw,e.pitch AS pitch,"
            + binary("if(e.entity_data_present=1,e.entity_data,NULL)", "data")
            + ",e.removed AS removed"
            + locationKeys(ClickHouseFamily.ENTITY_SPAWN)
            + " FROM "
            + currentEvents(names, ClickHouseFamily.ENTITY_SPAWN)
            + " AS e WHERE e.origin_x IS NOT NULL";
    }

    static String binary(String value, String alias) {
        return value + " AS " + alias;
    }

    private static String location(String column) {
        return "if(e." + column + "_present=1,e." + column + ",NULL) AS " + column;
    }

    static String locationKeys(ClickHouseFamily family) {
        return ",e.time AS _key_time,e.wid AS _key_wid,e.x AS _key_x,e.z AS _key_z";
    }

    private static String events(ClickHouseSchema.Names names, ClickHouseFamily family) {
        return "(SELECT * FROM " + names.eventData + " WHERE family='" + family.getTableName() + "' AND lookup_kind=0)";
    }

    private static String currentEvents(ClickHouseSchema.Names names, ClickHouseFamily family) {
        return "(SELECT * FROM " + names.eventData + " FINAL WHERE family='" + family.getTableName() + "' AND lookup_kind=0)";
    }

    private static String table(String name, String... columns) {
        return "CREATE TABLE IF NOT EXISTS " + name + " (" + String.join(",", columns) + ")";
    }

    private static List<String> eventColumns() {
        return columnNames(EVENT_COLUMN_DEFINITIONS);
    }

    private static List<String> eventColumnTypes() {
        return columnTypes(EVENT_COLUMN_DEFINITIONS);
    }

    private static String[] eventColumnDefinitions() {
        return columnDefinitions(EVENT_COLUMN_DEFINITIONS);
    }

    private static List<String> columnTypes(String[][] columns) {
        List<String> types = new ArrayList<>(columns.length);

        for (String[] column : columns) {
            types.add(columnType(column[1]));
        }

        return Collections.unmodifiableList(types);
    }

    private static List<String> columnNames(String[][] columns) {
        List<String> names = new ArrayList<>(columns.length);

        for (String[] definition : columns) {
            names.add(definition[0]);
        }

        return Collections.unmodifiableList(names);
    }

    private static String columnType(String definition) {
        int end = definition.length();
        int codec = definition.indexOf(" CODEC(");
        int defaultValue = definition.indexOf(" DEFAULT ");
        int materialized = definition.indexOf(" MATERIALIZED ");
        if (codec >= 0) {
            end = Math.min(end, codec);
        }

        if (defaultValue >= 0) {
            end = Math.min(end, defaultValue);
        }

        if (materialized >= 0) {
            end = Math.min(end, materialized);
        }

        return definition.substring(0, end);
    }

    private static String defaultExpression(String definition, String kind) {
        String keyword = " " + kind + " ";
        int start = definition.indexOf(keyword);
        return start < 0 ? null : definition.substring(start + keyword.length());
    }

    private static String[] columnDefinitions(String[][] columns) {
        String[] definitions = new String[columns.length];

        for (int index = 0; index < columns.length; index++) {
            definitions[index] = columns[index][0] + " " + columns[index][1];
        }

        return definitions;
    }

    private static String purgeableFamilies() {
        StringJoiner families = new StringJoiner(",");

        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            if (family.isPurgeable()) {
                families.add("'" + family.getTableName() + "'");
            }
        }

        return families.toString();
    }

    static String normalizeKey(String value) {
        String normalized = normalizeExpression(value);
        if (normalized.startsWith("tuple(") && normalized.endsWith(")")) {
            normalized = normalized.substring("tuple".length());
        }

        if (normalized.startsWith("(") && normalized.endsWith(")")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }

        return normalized;
    }

    private static String normalizeExpression(String value) {
        String normalized = normalizeSql(value);
        int offset = 0;

        while ((offset = normalized.indexOf("if((", offset)) >= 0) {
            int open = offset + 3;
            int depth = 0;
            int close = -1;

            for (int index = open; index < normalized.length(); index++) {
                char character = normalized.charAt(index);
                if (character == '(') {
                    depth++;
                } else if (character == ')') {
                    if (--depth == 0) {
                        close = index;
                        break;
                    }
                }
            }

            if (close >= 0 && close + 1 < normalized.length() && normalized.charAt(close + 1) == ',') {
                normalized = normalized.substring(0, open) + normalized.substring(open + 1, close) + normalized.substring(close + 1);
            } else {
                offset = open + 1;
            }
        }

        return normalized;
    }

    static String normalizeSql(String value) {
        if (value != null && !value.isEmpty()) {
            StringBuilder normalized = new StringBuilder(value.length());

            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (!Character.isWhitespace(character) && character != '`') {
                    normalized.append(character);
                }
            }

            return normalized.toString().toLowerCase(Locale.ROOT);
        } else {
            return "";
        }
    }

    private static final class Names {
        private final String database;
        private final String prefix;
        private final String eventData;
        private final String retentionHighWater;
        private final String storageMetadata;
        private final String identityReservation;
        private final String publicationReceipt;

        private Names(String database, String prefix) {
            this.database = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
            this.prefix = ClickHouseIdentifiers.requirePrefix(prefix);
            this.eventData = this.table("event_data");
            this.retentionHighWater = this.table("retention_high_water");
            this.storageMetadata = this.table("storage_metadata");
            this.identityReservation = this.table("identity_reservation");
            this.publicationReceipt = this.table("publication_receipt");
        }

        private String table(String suffix) {
            return ClickHouseIdentifiers.qualified(this.database, this.rawTable(suffix));
        }

        private String rawTable(String suffix) {
            return this.prefix + suffix;
        }
    }
}
