package net.coreprotect.database.clickhouse;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.coreprotect.shaded.clickhouse.client.api.ServerException;
import net.coreprotect.utility.Throwables;

final class ClickHouseStorageIdentity {
    private static final int UNKNOWN_IDENTIFIER_ERROR = 47;
    private final UUID datasetId;
    private final UUID producerId;
    private final int schemaVersion;

    private ClickHouseStorageIdentity(UUID datasetId, UUID producerId, int schemaVersion) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        this.schemaVersion = schemaVersion;
    }

    public static UUID producerIdFor(UUID datasetId) {
        return UUID.nameUUIDFromBytes(("coreprotect-clickhouse-producer-v1:" + Objects.requireNonNull(datasetId, "datasetId")).getBytes(StandardCharsets.UTF_8));
    }

    static ClickHouseStorageIdentity loadOrCreate(Connection connection, String database, String prefix) throws SQLException {
        String tableName = prefix + "storage_metadata";
        String table = ClickHouseIdentifiers.qualified(database, tableName);
        ClickHouseStorageIdentity identity = read(connection, table);
        if (identity == null) {
            UUID datasetId = readTableUuid(connection, database, tableName);
            UUID producerId = producerIdFor(datasetId);
            insert(connection, table, datasetId, producerId);
            identity = read(connection, table);
        }

        if (identity == null) {
            throw new SQLException("ClickHouse storage identity is not visible after creation");
        } else {
            return identity;
        }
    }

    static ClickHouseStorageIdentity load(Connection connection, String database, String prefix) throws SQLException {
        return read(connection, ClickHouseIdentifiers.qualified(database, prefix + "storage_metadata"));
    }

    UUID getDatasetId() {
        return this.datasetId;
    }

    UUID getProducerId() {
        return this.producerId;
    }

    int getSchemaVersion() {
        return this.schemaVersion;
    }

    private static ClickHouseStorageIdentity read(Connection connection, String table) throws SQLException {
        String sql = "SELECT dataset_id,producer_id,schema_version FROM " + table + " GROUP BY dataset_id,producer_id,schema_version LIMIT 2";

        try (
            PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet resultSet = statement.executeQuery();
        ) {
            if (resultSet.next()) {
                UUID datasetId = UUID.fromString(resultSet.getString(1));
                String rawProducerId = resultSet.getString(2);
                UUID producerId = rawProducerId == null ? new UUID(0L, 0L) : UUID.fromString(rawProducerId);
                int schemaVersion = resultSet.getInt(3);
                if (resultSet.next()) {
                    throw new SQLException("ClickHouse storage metadata contains conflicting identities or schema versions");
                }

                if (schemaVersion != 5 && schemaVersion != 6) {
                    throw new SQLException("Unsupported ClickHouse schema version " + schemaVersion + " (expected 6)");
                }

                if (producerId.getMostSignificantBits() == 0L && producerId.getLeastSignificantBits() == 0L) {
                    if (schemaVersion == 6) {
                        throw new SQLException("ClickHouse storage metadata requires a non-zero producer_id for schema version 6");
                    }

                    producerId = producerIdFor(datasetId);
                }

                return new ClickHouseStorageIdentity(datasetId, producerId, schemaVersion);
            } else {
                return null;
            }
        } catch (SQLException exception) {
            if (!isMissingProducerColumn(exception)) {
                throw exception;
            } else {
                return readV5(connection, table);
            }
        }
    }

    private static ClickHouseStorageIdentity readV5(Connection connection, String table) throws SQLException {
        String sql = "SELECT dataset_id,schema_version FROM " + table + " GROUP BY dataset_id,schema_version LIMIT 2";

        try (
            PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet resultSet = statement.executeQuery();
        ) {
            if (resultSet.next()) {
                UUID datasetId = UUID.fromString(resultSet.getString(1));
                int schemaVersion = resultSet.getInt(2);
                if (resultSet.next()) {
                    throw new SQLException("ClickHouse storage metadata contains conflicting identities or schema versions");
                } else if (schemaVersion != 5) {
                    throw new SQLException("Unsupported ClickHouse schema version " + schemaVersion + " (expected 6)");
                } else {
                    return new ClickHouseStorageIdentity(datasetId, producerIdFor(datasetId), schemaVersion);
                }
            } else {
                return null;
            }
        }
    }

    private static boolean isMissingProducerColumn(SQLException failure) {
        return Throwables.anyMatch(
            failure,
            cause -> {
                int code = cause instanceof ServerException
                    ? ((ServerException)cause).getCode()
                    : (cause instanceof SQLException ? ((SQLException)cause).getErrorCode() : 0);
                String message = cause.getMessage();
                String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
                if (code != 47 || !lower.contains("producer_id") && !lower.isEmpty()) {
                    return lower.contains("unknown expression") && lower.contains("producer_id")
                        ? true
                        : lower.contains("missing column") && lower.contains("producer_id");
                } else {
                    return true;
                }
            }
        );
    }

    private static UUID readTableUuid(Connection connection, String database, String tableName) throws SQLException {
        String sql = "SELECT uuid FROM system.tables WHERE database=? AND name=? LIMIT 2";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, database);
            statement.setString(2, tableName);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("ClickHouse storage metadata table identity is not available");
                } else {
                    UUID tableUuid = UUID.fromString(resultSet.getString(1));
                    if (resultSet.next()) {
                        throw new SQLException("ClickHouse storage metadata table identity is ambiguous");
                    } else if (tableUuid.getMostSignificantBits() == 0L && tableUuid.getLeastSignificantBits() == 0L) {
                        throw new SQLException("ClickHouse storage metadata requires an Atomic database table UUID");
                    } else {
                        return tableUuid;
                    }
                }
            }
        }
    }

    private static void insert(Connection connection, String table, UUID datasetId, UUID producerId) throws SQLException {
        String sql = "INSERT INTO " + table + " (dataset_id,producer_id,schema_version,created_at) VALUES (?,?,?,now64(3, 'UTC'))";

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, datasetId);
            statement.setObject(2, producerId);
            statement.setInt(3, 6);
            statement.execute();
        }
    }
}
