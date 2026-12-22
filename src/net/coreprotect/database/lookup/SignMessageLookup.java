package net.coreprotect.database.lookup;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBLookupQuery;
import net.coreprotect.database.LocationQuery;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.channel.PluginChannelListener;
import net.coreprotect.model.lookup.InspectSessionStore.InspectSession;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;

public class SignMessageLookup {
    private static final Pattern HEX_FORMATTING = Pattern.compile("§x(§[a-fA-F0-9]){6}");

    public static String stripHexFormatting(String message) {
        return message == null ? "" : HEX_FORMATTING.matcher(message).replaceAll("");
    }

    public static List<String> performLookup(String command, Statement statement, Location l, CommandSender commandSender, int page, int limit) {
        return performLookup(command, statement, l, commandSender, page, limit, ConfigHandler.inspectSessionStore().generation());
    }

    public static List<String> performLookup(
        String command, Statement statement, Location l, CommandSender commandSender, int page, int limit, long inspectGeneration
    ) {
        List<String> result = new ArrayList<>();

        try {
            if (l == null) {
                return result;
            }

            command = InspectorLookup.resolveCommand(command, commandSender);
            boolean found = false;
            int x = l.getBlockX();
            int y = l.getBlockY();
            int z = l.getBlockZ();
            long time = System.currentTimeMillis() / 1000L;
            int worldId = WorldUtils.getWorldId(l.getWorld().getName());
            String where = LocationQuery.predicate("wid", " = " + worldId)
                + " AND "
                + LocationQuery.predicate("x", " = " + x)
                + " AND "
                + LocationQuery.predicate("z", " = " + z)
                + " AND y = "
                + y
                + " AND action = 1 AND "
                + SignLookupText.HAS_VISIBLE_TEXT;
            String spatialTable = ConfigHandler.databaseType.isDuckDB()
                ? DuckDBLookupQuery.spatialTable(statement.getConnection(), "sign", worldId, x, x, z, z, "spatial_rows")
                : null;
            String columns = "time," + ConfigHandler.databaseType.getUserColumn() + ",face,line_1,line_2,line_3,line_4,line_5,line_6,line_7,line_8";
            InspectorLookup.Page pageQuery = InspectorLookup.queryPage(
                statement,
                ConfigHandler.prefix + "sign",
                spatialTable,
                WorldUtils.getWidIndex("sign"),
                where,
                columns,
                ConfigHandler.getDescendingEventOrder(),
                false,
                page,
                limit
            );
            long count = pageQuery.count;

            try (ResultSet results = statement.executeQuery(pageQuery.query)) {
                while (results.next()) {
                    if (pageQuery.combinedCount) {
                        count = results.getLong("count");
                        if (results.getObject("result_id") == null) {
                            continue;
                        }
                    }

                    long resultTime = results.getLong("time");
                    int resultUserId = results.getInt("user");
                    boolean isFront = results.getInt("face") == 0;
                    String message = SignLookupText.read(results, isFront);
                    String parsedMessage = HEX_FORMATTING.matcher(message).replaceAll("");
                    String resultUser = UserStatement.getName(statement.getConnection(), resultUserId);
                    String timeAgo = ChatUtils.getTimeSince(resultTime, time, true);
                    if (!found) {
                        result.add(
                            Color.WHITE
                                + "----- "
                                + Color.DARK_AQUA
                                + Phrase.build(Phrase.SIGN_HEADER)
                                + Color.WHITE
                                + " ----- "
                                + ChatUtils.getCoordinates(command, worldId, x, y, z, false, false)
                        );
                    }

                    found = true;
                    result.add(timeAgo + Color.WHITE + " - " + Color.DARK_AQUA + resultUser + ": " + Color.WHITE + "\n" + parsedMessage + Color.WHITE);
                    PluginChannelListener.getInstance().sendMessageData(commandSender, resultTime, resultUser, message, true, x, y, z, worldId);
                }
            }

            int totalPages = InspectorLookup.totalPages(count, limit);
            if (found) {
                if (count > limit) {
                    result.add(Color.WHITE + "-----");
                    result.add(ChatUtils.getPageNavigation(command, page, totalPages));
                }
            } else if (pageQuery.end > count && count > 0L) {
                result.add(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, "\u0000{2}"));
            } else {
                result.add(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_DATA_LOCATION, "\u0000{4}"));
            }

            String name = ConfigHandler.sessionIdentity(commandSender);
            String history = x + "." + y + "." + z + "." + worldId + ".8." + limit;
            long updatedAt = ConfigHandler.nextSessionTimestamp();
            InspectSession inspectSession = new InspectSession(8, x, y, z, worldId, x, y, z, page, limit, null, history, updatedAt, count);
            LookupThrottle.publish(name, () -> {
                if (ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, inspectSession)) {
                    ConfigHandler.lookupType.put(name, 8);
                    ConfigHandler.lookupPage.put(name, page);
                    ConfigHandler.lookupCommand.put(name, history);
                }
            });
        } catch (Exception e) {
            Database.reportDatabaseFailure(e);
        }

        return result;
    }
}
