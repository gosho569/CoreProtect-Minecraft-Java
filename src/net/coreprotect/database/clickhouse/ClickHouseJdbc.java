package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import net.coreprotect.hikari.HikariConfig;
import net.coreprotect.hikari.HikariDataSource;
import net.coreprotect.shaded.clickhouse.jdbc.DataSourceImpl;

public final class ClickHouseJdbc implements AutoCloseable {
    private static final Set<String> DDL_OPERATIONS = Set.of("ALTER", "CREATE", "DROP", "RENAME", "TRUNCATE");
    private final ClickHouseJdbcConfig config;
    private final HikariDataSource dataSource;
    private final HikariDataSource auxiliaryDataSource;

    public ClickHouseJdbc(ClickHouseJdbcConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.dataSource = pool(config, "CoreProtect-ClickHouse", 10);

        try {
            this.auxiliaryDataSource = pool(config, "CoreProtect-ClickHouse-Identity", 4);
        } catch (RuntimeException | Error failure) {
            try {
                this.dataSource.close();
            } catch (RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }

            throw failure;
        }
    }

    static HikariDataSource pool(ClickHouseJdbcConfig config, String name, int maximumPoolSize) {
        HikariConfig pool = new HikariConfig();
        pool.setDataSource(new ClickHouseJdbc.HikariClickHouseDataSource(config));
        pool.setPoolName(name);
        pool.setMinimumIdle(0);
        pool.setMaximumPoolSize(maximumPoolSize);
        pool.setConnectionTimeout(10000L);
        pool.setIdleTimeout(60000L);
        pool.setMaxLifetime(120000L);
        pool.setKeepaliveTime(30000L);
        pool.setInitializationFailTimeout(-1L);
        return new HikariDataSource(pool);
    }

    public Connection openConnection() throws SQLException {
        return this.dataSource.getConnection();
    }

    public static Connection openPatchConnection(ClickHouseJdbcConfig config) throws SQLException {
        ClickHouseJdbcConfig patch = config.forPatches();
        return new DataSourceImpl(patch.getJdbcUrl(), patch.getProperties()).getConnection();
    }

    Connection openMaintenanceConnection() throws SQLException {
        return openPatchConnection(this.config);
    }

    Connection openAuxiliaryConnection() throws SQLException {
        return this.auxiliaryDataSource.getConnection();
    }

    public void executeDdl(String ddl) throws SQLException {
        try (Connection connection = this.openConnection()) {
            this.executeDdl(connection, ddl);
        }
    }

    public void executeDdl(Connection connection, String ddl) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        String statementSql = requireSingleDdl(ddl);

        try (Statement statement = connection.createStatement()) {
            statement.execute(statementSql);
        }
    }

    @Override
    public void close() {
        try {
            this.auxiliaryDataSource.close();
        } finally {
            this.dataSource.close();
        }
    }

    private static String requireSingleDdl(String ddl) {
        if (ddl == null) {
            throw new IllegalArgumentException("ClickHouse DDL cannot be null");
        }

        String normalized = ddl.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("ClickHouse DDL cannot be empty");
        }

        if (normalized.indexOf(59) >= 0) {
            throw new IllegalArgumentException("Execute one ClickHouse DDL statement at a time without a semicolon");
        }

        int separator = 0;

        while (separator < normalized.length() && !Character.isWhitespace(normalized.charAt(separator))) {
            separator++;
        }

        String operation = normalized.substring(0, separator).toUpperCase(Locale.ROOT);
        if (!DDL_OPERATIONS.contains(operation)) {
            throw new IllegalArgumentException("Unsupported ClickHouse DDL operation: " + operation);
        } else {
            return normalized;
        }
    }

    private static final class HikariClickHouseDataSource extends DataSourceImpl {
        private HikariClickHouseDataSource(ClickHouseJdbcConfig config) {
            super(config.getJdbcUrl(), config.getProperties());
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }
    }
}
