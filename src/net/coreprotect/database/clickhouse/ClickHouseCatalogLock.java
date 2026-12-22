package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.UUID;

final class ClickHouseCatalogLock {
    private static final String OWNER_PREFIX = "coreprotect-writer:";
    private static final String EXCLUSIVE_WRITER_SUFFIX = "exclusive_writer";
    private final String database;
    private final String table;
    private final String owner;
    private final String tableUuid;
    private final boolean recovered;

    private ClickHouseCatalogLock(String database, String table, String owner, String tableUuid, boolean recovered) {
        this.database = database;
        this.table = table;
        this.owner = owner;
        this.tableUuid = tableUuid;
        this.recovered = recovered;
    }

    static ClickHouseCatalogLock acquire(Connection connection, String database, String prefix, UUID installation) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(installation, "installation");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String table = validatedPrefix + "exclusive_writer";
        String qualified = ClickHouseIdentifiers.qualified(database, table);
        String owner = "coreprotect-writer:" + installation;
        ClickHouseCatalogLock.Marker marker = read(connection, database, table);
        boolean recovered = marker != null;
        if (marker == null) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + qualified + " (marker UInt8) ENGINE=MergeTree ORDER BY marker COMMENT '" + owner + "'");
            }

            marker = read(connection, database, table);
        }

        if (marker != null && owner.equals(marker.owner)) {
            return new ClickHouseCatalogLock(database, table, owner, marker.uuid, recovered);
        } else {
            throw new SQLException("The ClickHouse CoreProtect database is locked by another installation. Expected owner " + owner + " for " + qualified + ".");
        }
    }

    static void requireSharedAccess(Connection connection, String database, String prefix) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        if (read(connection, database, validatedPrefix + "exclusive_writer") != null) {
            throw new ClickHouseCatalogLock.OwnershipException("ClickHouse shared access requires stopping the exclusive writer first.");
        }
    }

    void verify(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        ClickHouseCatalogLock.Marker marker = read(connection, this.database, this.table);
        if (marker == null || !this.owner.equals(marker.owner) || !this.tableUuid.equals(marker.uuid)) {
            throw new ClickHouseCatalogLock.OwnershipException("The ClickHouse CoreProtect database lock is no longer owned by this installation.");
        }
    }

    void release(Connection connection) throws SQLException {
        this.verify(connection);

        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE " + ClickHouseIdentifiers.qualified(this.database, this.table) + " SYNC");
        }
    }

    String database() {
        return this.database;
    }

    String table() {
        return this.table;
    }

    String owner() {
        return this.owner;
    }

    String tableUuid() {
        return this.tableUuid;
    }

    boolean recovered() {
        return this.recovered;
    }

    private static ClickHouseCatalogLock.Marker read(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT toString(uuid), comment FROM system.tables WHERE database=? AND name=? LIMIT 2")) {
            statement.setString(1, database);
            statement.setString(2, table);

            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    String rawUuid = result.getString(1);
                    if (rawUuid == null) {
                        throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.");
                    }

                    UUID parsedUuid;
                    try {
                        parsedUuid = UUID.fromString(rawUuid);
                    } catch (IllegalArgumentException exception) {
                        throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.", exception);
                    }

                    if ((parsedUuid.getMostSignificantBits() != 0L || parsedUuid.getLeastSignificantBits() != 0L) && !result.next()) {
                        return new ClickHouseCatalogLock.Marker(parsedUuid.toString(), result.getString(2));
                    } else {
                        throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.");
                    }
                } else {
                    return null;
                }
            }
        }
    }

    private static final class Marker {
        private final String uuid;
        private final String owner;

        private Marker(String uuid, String owner) {
            this.uuid = uuid;
            this.owner = owner;
        }
    }

    static final class OwnershipException extends SQLException {
        private static final long serialVersionUID = 1L;

        OwnershipException(String message) {
            super(message);
        }
    }
}
