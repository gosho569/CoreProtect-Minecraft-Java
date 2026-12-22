package net.coreprotect.api;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import net.coreprotect.api.result.SessionResult;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.WorldUtils;

public class SessionLookup {
    public static final int ID = 0;

    private SessionLookup() {
        throw new IllegalStateException("API class");
    }

    public static List<String[]> performLookup(String user, int offset) {
        List<String[]> result = new ArrayList<>();
        if (!Config.getGlobal().API_ENABLED) {
            return result;
        }

        if (user == null) {
            return result;
        }

        if (CoreProtectRuntime.isReadGated() && !CoreProtectRuntime.active().canAcquireUnscopedRead()) {
            return result;
        }

        try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(false, 1000))) {
            if (connection == null) {
                return result;
            }

            String type = String.valueOf(0);
            int time = (int)(System.currentTimeMillis() / 1000L);
            int checkTime = calculateCheckTime(time, offset);
            Integer userId = LookupFilter.getUserId(connection, user);
            if (userId == null || userId < 0) {
                return result;
            }

            try (Statement statement = connection.createStatement()) {
                String query = buildSessionQuery(userId, checkTime);

                try (ResultSet results = statement.executeQuery(query)) {
                    while (results.next()) {
                        String[] sessionData = extractSessionData(connection, results, type);
                        result.add(sessionData);
                    }
                }
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
        }

        return result;
    }

    public static List<SessionResult> performLookup(LookupOptions options) {
        return LookupFilter.execute(options, (connection, filter, selected, result) -> {
            StringBuilder query = new StringBuilder("SELECT time," + ConfigHandler.databaseType.getUserColumn() + ",wid,x,y,z,action FROM ");
            query.append(filter.table(connection, "session", "")).append(' ');
            if (filter.hasLocation() && !ConfigHandler.databaseType.isDuckDB()) {
                query.append(WorldUtils.getWidIndex("session"));
            }

            filter.appendWhere(query);
            LookupFilter.appendActionWhere(query, "", selected.getSessionActions().stream().mapToInt(SessionAction::id).toArray());
            query.append(" ORDER BY ").append(ConfigHandler.getDescendingEventOrder());
            filter.appendLimit(query);

            try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
                filter.bind(statement);

                try (ResultSet results = statement.executeQuery()) {
                    while (results.next()) {
                        result.add(parseSessionResult(connection, results));
                    }
                }
            }
        });
    }

    private static int calculateCheckTime(int currentTime, int offset) {
        return offset > 0 ? currentTime - offset : 0;
    }

    private static String buildSessionQuery(int userId, int checkTime) {
        return "SELECT time,"
            + ConfigHandler.databaseType.getUserColumn()
            + ",wid,x,y,z,action FROM "
            + ConfigHandler.prefix
            + "session WHERE "
            + ConfigHandler.databaseType.getUserColumn()
            + " = "
            + userId
            + " AND time > "
            + checkTime
            + " ORDER BY "
            + ConfigHandler.getDescendingEventOrder();
    }

    private static String[] extractSessionData(Connection connection, ResultSet results, String type) throws Exception {
        String resultTime = results.getString("time");
        int resultUserId = results.getInt("user");
        String resultWorldId = results.getString("wid");
        String resultX = results.getString("x");
        String resultY = results.getString("y");
        String resultZ = results.getString("z");
        String resultAction = results.getString("action");
        String resultUser = UserStatement.getName(connection, resultUserId);
        return new String[]{resultTime, resultUser, resultX, resultY, resultZ, resultWorldId, type, resultAction};
    }

    private static SessionResult parseSessionResult(Connection connection, ResultSet results) throws Exception {
        int userId = results.getInt("user");
        String username = UserStatement.getName(connection, userId);
        return new SessionResult(
            results.getLong("time"),
            username,
            WorldUtils.getWorldName(results.getInt("wid")),
            results.getInt("x"),
            results.getInt("y"),
            results.getInt("z"),
            results.getInt("action")
        );
    }
}
