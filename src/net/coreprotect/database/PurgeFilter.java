package net.coreprotect.database;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import net.coreprotect.config.ConfigHandler;

public final class PurgeFilter {
    private final long timeStart;
    private final long timeEnd;
    private final int worldId;
    private final Integer[] radius;
    private final List<Integer> blockTypes;
    private final List<Integer> entityTypes;
    private final List<Integer> excludedEntityTypes;
    private final boolean killsOnly;

    public PurgeFilter(
        long timeStart,
        long timeEnd,
        int worldId,
        Integer[] radius,
        List<Integer> blockTypes,
        List<Integer> entityTypes,
        List<Integer> excludedEntityTypes,
        boolean killsOnly
    ) {
        this.timeStart = timeStart;
        this.timeEnd = timeEnd;
        this.worldId = worldId;
        this.radius = radius == null ? null : (Integer[])radius.clone();
        this.blockTypes = List.copyOf(blockTypes);
        this.entityTypes = List.copyOf(entityTypes);
        this.excludedEntityTypes = List.copyOf(excludedEntityTypes);
        this.killsOnly = killsOnly;
    }

    public long startTime() {
        return this.timeStart;
    }

    public long endTime() {
        return this.timeEnd;
    }

    public int worldId() {
        return this.worldId;
    }

    public List<Integer> blockTypes() {
        return this.blockTypes;
    }

    private boolean restrictsTables() {
        return this.radius != null || !this.blockTypes.isEmpty() || !this.entityTypes.isEmpty() || !this.excludedEntityTypes.isEmpty() || this.killsOnly;
    }

    public boolean removesKills() {
        return this.blockTypes.isEmpty() || !this.entityTypes.isEmpty() || this.killsOnly;
    }

    public boolean purgesEntitiesByTime() {
        return this.worldId <= 0 && !this.restrictsTables();
    }

    public String deleteCondition(String table) {
        return this.deleteCondition(table, ConfigHandler.prefix);
    }

    public String deleteCondition(String table, String prefix) {
        String safePrefix = safePrefix(prefix);
        if (table.equals("block")) {
            return this.blockCondition("", safePrefix);
        } else if (table.equals("entity")) {
            return !this.purgesEntitiesByTime() ? null : this.timeCondition("") + " AND " + activeEntityNotExists(safePrefix, safePrefix + "entity.rowid");
        } else if (!PurgePolicy.isPurgeable(table) || this.restrictsTables()) {
            return null;
        } else if (this.worldId <= 0) {
            return this.timeCondition("");
        } else {
            return !PurgePolicy.isWorldScoped(table) ? null : this.timeCondition("") + " AND wid = " + this.worldId;
        }
    }

    public String retainCondition(String table, String prefix) {
        String safePrefix = safePrefix(prefix);
        if (table.equals("block")) {
            return "CASE WHEN " + this.timeCondition("") + " THEN NOT COALESCE((" + this.blockExtraConditions("", safePrefix) + "), 0) ELSE 1 END";
        } else if (table.equals("entity")) {
            return !this.purgesEntitiesByTime()
                ? null
                : "CASE WHEN "
                    + this.timeCondition("")
                    + " THEN NOT COALESCE(("
                    + activeEntityNotExists(safePrefix, safePrefix + "entity.rowid")
                    + "), 0) ELSE 1 END";
        } else if (!PurgePolicy.isPurgeable(table) || this.restrictsTables()) {
            return null;
        } else if (this.worldId <= 0) {
            return "NOT COALESCE((" + this.timeCondition("") + "), 0)";
        } else {
            return !PurgePolicy.isWorldScoped(table)
                ? null
                : "CASE WHEN " + this.timeCondition("") + " THEN NOT COALESCE((wid = " + this.worldId + "), 0) ELSE 1 END";
        }
    }

    public String unreferencedSpawnCondition(String prefix) {
        String safePrefix = safePrefix(prefix);
        String spawn = safePrefix + "entity_spawn";
        return this.timeCondition("")
            + (this.worldId > 0 ? " AND wid = " + this.worldId : "")
            + " AND removed=1 AND block_rowid IS NULL AND kill_rowid IS NULL AND NOT EXISTS (SELECT 1 FROM "
            + safePrefix
            + "entity_container WHERE entity_spawn_rowid="
            + spawn
            + ".rowid) AND NOT EXISTS (SELECT 1 FROM "
            + safePrefix
            + "entity_interaction WHERE entity_spawn_rowid="
            + spawn
            + ".rowid)";
    }

    private String blockCondition(String qualifier, String prefix) {
        String safePrefix = safePrefix(prefix);
        return this.timeCondition(qualifier) + " AND " + this.blockExtraConditions(qualifier, safePrefix);
    }

    private String blockExtraConditions(String qualifier, String safePrefix) {
        String blockRef = qualifier.isEmpty() ? safePrefix + "block." : qualifier;
        StringBuilder condition = new StringBuilder();
        if (this.worldId > 0) {
            appendAnd(condition, qualifier + "wid = " + this.worldId);
        }

        if (this.radius != null) {
            appendAnd(condition, qualifier + "x >= " + this.radius[1] + " AND " + qualifier + "x <= " + this.radius[2]);
            if (this.radius[3] != null) {
                appendAnd(condition, qualifier + "y >= " + this.radius[3] + " AND " + qualifier + "y <= " + this.radius[4]);
            }

            appendAnd(condition, qualifier + "z >= " + this.radius[5] + " AND " + qualifier + "z <= " + this.radius[6]);
        }

        List<String> restrictions = new ArrayList<>();
        if (!this.blockTypes.isEmpty()) {
            restrictions.add("(" + qualifier + "action NOT IN(3,13) AND " + qualifier + "type IN(" + joinIds(this.blockTypes) + "))");
        }

        if (!this.entityTypes.isEmpty()) {
            restrictions.add("(" + qualifier + "action = 3 AND " + qualifier + "type IN(" + joinIds(this.entityTypes) + "))");
        } else if (this.killsOnly) {
            restrictions.add(qualifier + "action = 3");
        }

        if (!restrictions.isEmpty()) {
            appendAnd(condition, "(" + String.join(" OR ", restrictions) + ")");
        }

        if (!this.excludedEntityTypes.isEmpty()) {
            appendAnd(condition, "NOT (" + qualifier + "action = 3 AND " + qualifier + "type IN(" + joinIds(this.excludedEntityTypes) + "))");
        }

        appendAnd(condition, activeBlockNotExists(safePrefix, blockRef));
        return condition.toString();
    }

    private static void appendAnd(StringBuilder condition, String clause) {
        if (condition.length() > 0) {
            condition.append(" AND ");
        }

        condition.append(clause);
    }

    public String deleteEntitiesOfPurgedKills(DatabaseType databaseType, String prefix) {
        String safePrefix = safePrefix(prefix);
        return databaseType.isMySQL()
            ? "DELETE e FROM "
                + safePrefix
                + "entity AS e INNER JOIN "
                + safePrefix
                + "block AS b ON b.data = e.rowid WHERE "
                + killReference("b.")
                + " AND "
                + this.blockCondition("b.", safePrefix)
            : "DELETE FROM "
                + safePrefix
                + "entity WHERE rowid IN(SELECT data FROM "
                + safePrefix
                + "block WHERE "
                + killReference("")
                + " AND "
                + this.blockCondition("", safePrefix)
                + ")";
    }

    public String entityRetainCondition(String retainedBlockTable) {
        return this.entityRetainCondition(retainedBlockTable, ConfigHandler.prefix);
    }

    public String entityRetainCondition(String retainedBlockTable, String entitySpawnPrefix) {
        String safePrefix = safePrefix(entitySpawnPrefix);
        return "NOT ("
            + this.timeCondition("")
            + ") OR rowid IN("
            + killReferences(retainedBlockTable)
            + ") OR EXISTS (SELECT 1 FROM "
            + safePrefix
            + "entity_spawn AS es WHERE es.removed = 0 AND es.kill_rowid = "
            + safePrefix
            + "entity.rowid)";
    }

    public String deleteUnreferencedEntities(String entityTable, String blockTable) {
        return this.deleteUnreferencedEntities(entityTable, blockTable, ConfigHandler.prefix);
    }

    public String deleteUnreferencedEntities(String entityTable, String blockTable, String entitySpawnPrefix) {
        String safePrefix = safePrefix(entitySpawnPrefix);
        return "DELETE FROM "
            + entityTable
            + " WHERE "
            + this.timeCondition("")
            + " AND rowid NOT IN("
            + killReferences(blockTable)
            + ") AND "
            + activeEntityNotExists(safePrefix, entityTable + ".rowid");
    }

    public static List<String> mysqlOrphanSweepSetup(String prefix) {
        String safePrefix = safePrefix(prefix);
        String keepTable = safePrefix + "entity_keep";
        List<String> statements = new ArrayList<>();
        statements.add("DROP TEMPORARY TABLE IF EXISTS " + keepTable);
        statements.add("CREATE TEMPORARY TABLE " + keepTable + " (rowid INT NOT NULL PRIMARY KEY) ENGINE=InnoDB");
        statements.add("INSERT IGNORE INTO " + keepTable + " (rowid) " + killReferences(safePrefix + "block"));
        statements.add(
            "INSERT IGNORE INTO " + keepTable + " (rowid) SELECT kill_rowid FROM " + safePrefix + "entity_spawn WHERE removed = 0 AND kill_rowid IS NOT NULL"
        );
        return statements;
    }

    public String mysqlOrphanSweepDelete(String prefix) {
        String safePrefix = safePrefix(prefix);
        return "DELETE e FROM "
            + safePrefix
            + "entity AS e LEFT JOIN "
            + safePrefix
            + "entity_keep AS k ON k.rowid = e.rowid WHERE k.rowid IS NULL AND "
            + this.timeCondition("e.");
    }

    public static String mysqlOrphanSweepTeardown(String prefix) {
        return "DROP TEMPORARY TABLE IF EXISTS " + safePrefix(prefix) + "entity_keep";
    }

    private static String safePrefix(String prefix) {
        return prefix == null ? "" : prefix;
    }

    private static String activeBlockNotExists(String prefix, String blockRef) {
        return "NOT EXISTS (SELECT 1 FROM "
            + prefix
            + "entity_spawn AS es WHERE es.removed = 0 AND es.block_rowid = "
            + blockRef
            + "rowid) AND NOT EXISTS (SELECT 1 FROM "
            + prefix
            + "entity_spawn AS es WHERE es.removed = 0 AND "
            + blockRef
            + "action = 3 AND "
            + blockRef
            + "type <> 0 AND es.kill_rowid = "
            + blockRef
            + "data)";
    }

    private static String activeEntityNotExists(String prefix, String entityRowIdRef) {
        return "NOT EXISTS (SELECT 1 FROM " + prefix + "entity_spawn AS es WHERE es.removed = 0 AND es.kill_rowid = " + entityRowIdRef + ")";
    }

    private String timeCondition(String qualifier) {
        return qualifier + "time < " + this.timeEnd + " AND " + qualifier + "time >= " + this.timeStart;
    }

    private static String killReferences(String blockTable) {
        return "SELECT data FROM " + blockTable + " WHERE " + killReference("") + " AND data IS NOT NULL";
    }

    private static String killReference(String qualifier) {
        return qualifier + "action = 3 AND " + qualifier + "type <> 0";
    }

    private static String joinIds(List<Integer> ids) {
        StringJoiner joiner = new StringJoiner(",");

        for (Integer id : ids) {
            joiner.add(String.valueOf(id));
        }

        return joiner.toString();
    }
}
