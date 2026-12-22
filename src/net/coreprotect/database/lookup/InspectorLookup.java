package net.coreprotect.database.lookup;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import net.coreprotect.database.DuckDBLookupQuery;
import org.bukkit.command.CommandSender;

final class InspectorLookup {
    private static final String DEFAULT_NAMESPACE = "minecraft:";

    private InspectorLookup() {
    }

    static String resolveCommand(String command, CommandSender sender) {
        if (command != null) {
            return command;
        } else if (sender.hasPermission("coreprotect.co")) {
            return "co";
        } else if (sender.hasPermission("coreprotect.core")) {
            return "core";
        } else {
            return sender.hasPermission("coreprotect.coreprotect") ? "coreprotect" : "co";
        }
    }

    static String displayTarget(String target) {
        return target.startsWith("minecraft:") ? target.substring("minecraft:".length()) : target;
    }

    static int totalPages(long count, int limit) {
        return count == 0L ? 0 : (int)Math.min(2147483647L, 1L + (count - 1L) / limit);
    }

    static InspectorLookup.Page queryPage(
        Statement statement,
        String table,
        String spatialTable,
        String index,
        String where,
        String columns,
        String order,
        boolean orderByTime,
        int page,
        int limit
    ) throws SQLException {
        long end = (long)page * limit;
        long offset = end - limit;
        if (spatialTable != null) {
            String qualifiedColumns = "data_rows." + columns.replace(",", ",data_rows.");
            String query = DuckDBLookupQuery.pageQuery(spatialTable, table, where, qualifiedColumns, orderByTime, limit, offset);
            return new InspectorLookup.Page(query, 0L, end, true);
        }

        String from = " FROM " + table + " " + index + "WHERE " + where;

        long count;
        try (ResultSet results = statement.executeQuery("SELECT COUNT(*) AS count" + from)) {
            count = results.next() ? results.getLong("count") : 0L;
        }

        String query = "SELECT " + columns + from + " ORDER BY " + order + " LIMIT " + limit + " OFFSET " + offset;
        return new InspectorLookup.Page(query, count, end, false);
    }

    static final class Page {
        final String query;
        final long count;
        final long end;
        final boolean combinedCount;

        private Page(String query, long count, long end, boolean combinedCount) {
            this.query = query;
            this.count = count;
            this.end = end;
            this.combinedCount = combinedCount;
        }
    }
}
