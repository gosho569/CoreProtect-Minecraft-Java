package net.coreprotect.database.clickhouse;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public final class ClickHouseLookup {
    private static final long MAX_JOIN_BYTES = 67108864L;
    private final String prefix;
    private final boolean state;
    private final boolean metadata;
    private final String users;
    private final long startTime;
    private final long endTime;
    private boolean joined;
    private long joinBytes;
    private boolean legacyJoinSpill;

    public ClickHouseLookup(String prefix, boolean state, boolean metadata, String users, long startTime, long endTime) {
        this.prefix = prefix;
        this.state = state;
        this.metadata = metadata;
        this.users = users;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    public String lookupTable(String table, String predicate) {
        if (this.metadata && ClickHouseLookupIndex.indexed(table)) {
            this.joined = this.joined | (this.state && !table.equals("entity_interaction"));
            String eventTable = ClickHouseIdentifiers.quote(this.prefix + "event_data", "ClickHouse table");
            return "(SELECT "
                + ClickHouseSchema.rollbackProjection(table)
                + ",e.rolled_back AS rolled_back"
                + ClickHouseSchema.locationKeys(ClickHouseFamily.fromTableName(table))
                + " FROM ("
                + ClickHouseLookupIndex.source(eventTable, table, predicate, this.users, this.startTime, this.endTime, this.state)
                + ") AS e)";
        } else {
            return ClickHouseSchema.lookupTable(this.prefix, table, predicate);
        }
    }

    public String query(Statement statement, String sql, boolean spill) throws SQLException {
        String settings = " SETTINGS enable_shared_storage_snapshot_in_query=1,set_overflow_mode='throw'";
        if (this.joined) {
            if (this.joinBytes == 0L) {
                try (
                    Statement options = statement.getConnection().createStatement();
                    ResultSet result = options.executeQuery(
                        "SELECT getSetting('max_bytes_in_join'),(SELECT count() FROM system.settings WHERE name='legacy_join_size_limits_trigger_spilling')"
                    );
                ) {
                    if (!result.next()) {
                        throw new SQLException("ClickHouse did not return the configured join limit");
                    }

                    long configured = result.getLong(1);
                    this.joinBytes = configured > 0L ? Math.min(configured, 67108864L) : 67108864L;
                    this.legacyJoinSpill = result.getLong(2) > 0L;
                }
            }

            settings = settings
                + ",query_plan_join_swap_table=0,join_overflow_mode='throw',max_bytes_in_join="
                + this.joinBytes
                + ",join_algorithm='"
                + (spill ? "grace_hash" : "hash")
                + "'";
            if (spill && this.legacyJoinSpill) {
                settings = settings + ",legacy_join_size_limits_trigger_spilling=1";
            }
        }

        return sql + settings;
    }

    public boolean shouldRetry(SQLException error) {
        return this.joined && error.getErrorCode() == 191 && error.getMessage() != null && error.getMessage().contains("Limit for JOIN exceeded");
    }
}
