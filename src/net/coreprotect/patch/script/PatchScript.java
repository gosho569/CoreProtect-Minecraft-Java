package net.coreprotect.patch.script;

import java.sql.Statement;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;

public interface PatchScript {
    String version();

    default String minimumPluginVersion() {
        return this.version();
    }

    boolean apply(Statement var1, DatabaseType var2);

    default boolean apply(Statement statement) {
        return this.apply(statement, ConfigHandler.databaseType);
    }
}
