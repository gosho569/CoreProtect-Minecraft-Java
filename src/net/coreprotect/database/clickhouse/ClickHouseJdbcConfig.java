package net.coreprotect.database.clickhouse;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Properties;
import net.coreprotect.shaded.clickhouse.client.api.ClientConfigProperties;

public final class ClickHouseJdbcConfig {
    private static final String SERVER_SETTING_PREFIX = "clickhouse_setting_";
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final boolean tls;
    private final String jdbcUrl;
    private final Properties properties;

    public ClickHouseJdbcConfig(String host, int port, String database, String username, String password, boolean tls) {
        String validatedHost = validateHost(host);
        if (port >= 1 && port <= 65535) {
            String validatedDatabase = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
            if (username == null || username.isEmpty()) {
                throw new IllegalArgumentException("ClickHouse username cannot be empty");
            }

            if (password == null) {
                throw new IllegalArgumentException("ClickHouse password cannot be null");
            }

            this.host = validatedHost;
            this.port = port;
            this.database = validatedDatabase;
            this.username = username;
            this.password = password;
            this.tls = tls;
            this.jdbcUrl = createJdbcUrl(validatedHost, port, validatedDatabase, tls);
            this.properties = new Properties();
            this.properties.setProperty("user", username);
            this.properties.setProperty("password", password);
            this.properties.setProperty("connection_timeout", "10000");
            this.properties.setProperty("socket_timeout", "300000");
            this.properties.setProperty("retry", "0");
            this.properties.setProperty(ClientConfigProperties.HTTP_KEEP_ALIVE_TIMEOUT.getKey(), "5000");
            this.properties.setProperty("clickhouse_setting_async_insert", "0");
            this.properties.setProperty("clickhouse_setting_network_compression_method", "LZ4");
            this.properties.setProperty("clickhouse_setting_do_not_merge_across_partitions_select_final", "1");
            this.properties.setProperty("clickhouse_setting_wait_end_of_query", "1");
            this.properties.setProperty("clickhouse_setting_prefer_column_name_to_alias", "1");
            this.properties.setProperty("ssl", Boolean.toString(tls));
            this.properties.setProperty("jdbc_ignore_unsupported_values", "false");
            this.properties.setProperty(ClientConfigProperties.BINARY_STRING_SUPPORT.getKey(), "true");
        } else {
            throw new IllegalArgumentException("ClickHouse port must be between 1 and 65535");
        }
    }

    public String getJdbcUrl() {
        return this.jdbcUrl;
    }

    public String getDatabase() {
        return this.database;
    }

    String getEndpoint() {
        return (this.tls ? "https" : "http") + "://" + formatHost(this.host) + ":" + this.port;
    }

    String getUsername() {
        return this.username;
    }

    String getPassword() {
        return this.password;
    }

    public ClickHouseJdbcConfig withDatabase(String database) {
        return new ClickHouseJdbcConfig(this.host, this.port, database, this.username, this.password, this.tls);
    }

    public ClickHouseJdbcConfig forMigrationReads() {
        ClickHouseJdbcConfig config = new ClickHouseJdbcConfig(this.host, this.port, this.database, this.username, this.password, this.tls);
        config.properties.setProperty("socket_timeout", "0");
        config.properties.setProperty("clickhouse_setting_wait_end_of_query", "0");
        return config;
    }

    ClickHouseJdbcConfig forPatches() {
        ClickHouseJdbcConfig config = new ClickHouseJdbcConfig(this.host, this.port, this.database, this.username, this.password, this.tls);
        config.properties.setProperty("socket_timeout", "0");
        return config;
    }

    public Properties getProperties() {
        Properties copy = new Properties();
        copy.putAll(this.properties);
        return copy;
    }

    private static String validateHost(String host) {
        if (host != null && !host.isEmpty() && host.equals(host.trim())) {
            String normalized = host;
            if (host.startsWith("[") && host.endsWith("]")) {
                normalized = host.substring(1, host.length() - 1);
            }

            try {
                URI uri = new URI("http", null, normalized, 1, null, null, null);
                if (uri.getHost() == null) {
                    throw new IllegalArgumentException("Invalid ClickHouse host: " + host);
                } else {
                    return normalized;
                }
            } catch (URISyntaxException exception) {
                throw new IllegalArgumentException("Invalid ClickHouse host: " + host, exception);
            }
        } else {
            throw new IllegalArgumentException("ClickHouse host cannot be empty or contain surrounding whitespace");
        }
    }

    private static String createJdbcUrl(String host, int port, String database, boolean tls) {
        try {
            URI endpoint = new URI(tls ? "https" : "http", null, host, port, "/" + database, null, null);
            return "jdbc:clickhouse:" + endpoint.toASCIIString();
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("Invalid ClickHouse connection configuration", exception);
        }
    }

    private static String formatHost(String host) {
        return host.indexOf(58) >= 0 ? "[" + host + "]" : host;
    }
}
