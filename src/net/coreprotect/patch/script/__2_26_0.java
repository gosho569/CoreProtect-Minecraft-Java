package net.coreprotect.patch.script;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.sql.Statement;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigCleanup;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Bukkit;

public class __2_26_0 implements PatchScript {
    @Override
    public String version() {
        return "2.26.0";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        if (databaseType == null) {
            return true;
        }

        if (databaseType.isClickHouse()) {
            return patchClickHouse(statement);
        }

        if (databaseType.isDuckDB()) {
            return patchDuckDB(statement);
        }

        try {
            if (databaseType.isMySQL()) {
                widenMySQLUsernameColumn(statement, ConfigHandler.prefix + "user");
                widenMySQLUsernameColumn(statement, ConfigHandler.prefix + "username_log");
            }

            return cleanupConfig();
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patchClickHouse(Statement statement) {
        return cleanupConfig();
    }

    protected static boolean patchDuckDB(Statement statement) {
        return cleanupConfig();
    }

    protected static boolean patch(Statement statement) {
        return new __2_26_0().apply(statement, Config.getGlobal().MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    private static boolean cleanupConfig() {
        try {
            Path dataDirectory = resolveDataDirectory();
            if (dataDirectory != null) {
                ConfigCleanup.cleanup(dataDirectory.resolve("config.yml"), Config.usedKeys());
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
            if (Bukkit.getServer() != null) {
                Bukkit.getServer().getLogger().warning("[CoreProtect] Unable to clean up config.yml during 2.26.0 upgrade: " + e.getMessage());
            }
        }

        return true;
    }

    private static Path resolveDataDirectory() {
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin != null && plugin.getDataFolder() != null) {
            return plugin.getDataFolder().toPath();
        } else {
            return ConfigHandler.path != null && !ConfigHandler.path.trim().isEmpty() ? Paths.get(ConfigHandler.path) : null;
        }
    }

    private static void widenMySQLUsernameColumn(Statement statement, String table) throws SQLException {
        String type = MySqlColumnPatch.type(statement, table, "user");
        if (type.equals("tinytext")) {
            MySqlColumnPatch.widen(statement, table, "user", type, "TEXT");
        } else if (!hasMySQLUsernameCapacity(table, type)) {
            MySqlColumnPatch.widen(statement, table, "user", type, "VARCHAR(100)");
        }
    }

    private static boolean hasMySQLUsernameCapacity(String table, String type) throws SQLException {
        if (!type.equals("text") && !type.equals("mediumtext") && !type.equals("longtext")) {
            int openParen = type.indexOf(40);
            int closeParen = type.indexOf(41, openParen + 1);
            if ((type.startsWith("varchar(") || type.startsWith("char(")) && closeParen > openParen + 1 && closeParen == type.length() - 1) {
                int length;
                try {
                    length = Integer.parseInt(type.substring(openParen + 1, closeParen));
                } catch (NumberFormatException exception) {
                    throw new SQLException("Unsupported MySQL " + table + ".user type: " + type, exception);
                }

                if (length <= 0) {
                    throw new SQLException("Unsupported MySQL " + table + ".user type: " + type);
                } else {
                    return length >= 100;
                }
            } else {
                throw new SQLException("Unsupported MySQL " + table + ".user type: " + type);
            }
        } else {
            return true;
        }
    }
}
