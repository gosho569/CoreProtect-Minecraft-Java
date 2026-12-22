package net.coreprotect.database.statement;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.EntitySpawnUpdateCoordinator;
import net.coreprotect.database.Database.SavepointOperation;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntityInteractionOrigin;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.model.entity.EntitySpawnData.Operation;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.lookup.EntityLookupContext.Row;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.EntitySpawnTracking.LoadedEntityRadius;
import net.coreprotect.utility.serialize.EntityDataCodec.Kind;
import org.bukkit.Location;

public final class EntitySpawnStatement {
    private static final String SPAWN_IDENTITY_COLUMNS = "rowid AS id,uuid,wid,origin_x,origin_y,origin_z,block_rowid";
    private static final String LOOKUP_COLUMNS = "rowid AS id,block_rowid,time,uuid,current_wid,x,y,z";

    private EntitySpawnStatement() {
        throw new IllegalStateException("Database class");
    }

    public static int insert(ConsumerWriteBatch batch, int time, EntitySpawnData data, Location loggedLocation) throws Exception {
        Location currentLocation = data.getLocation();
        return batch.addEntitySpawn(
            time,
            null,
            null,
            data.getUuid(),
            WorldUtils.getWorldId(loggedLocation.getWorld().getName()),
            WorldUtils.getWorldId(currentLocation.getWorld().getName()),
            loggedLocation.getX(),
            loggedLocation.getY(),
            loggedLocation.getZ(),
            currentLocation.getX(),
            currentLocation.getY(),
            currentLocation.getZ(),
            currentLocation.getYaw(),
            currentLocation.getPitch(),
            null,
            0
        );
    }

    public static EntitySpawnIdentity insertIdentity(ConsumerWriteBatch batch, int time, UUID uuid, EntityInteractionOrigin origin, Location currentLocation) throws Exception {
        int rowId = batch.addEntitySpawn(
            time,
            null,
            null,
            uuid,
            origin.getWorldId(),
            WorldUtils.getWorldId(currentLocation.getWorld().getName()),
            origin.getX(),
            origin.getY(),
            origin.getZ(),
            currentLocation.getX(),
            currentLocation.getY(),
            currentLocation.getZ(),
            currentLocation.getYaw(),
            currentLocation.getPitch(),
            null,
            0
        );
        return new EntitySpawnIdentity(rowId, uuid, origin.getWorldId(), origin.getX(), origin.getY(), origin.getZ());
    }

    public static EntitySpawnIdentity insertTerminalIdentity(ConsumerWriteBatch batch, EntitySpawnData data) throws Exception {
        EntityInteractionOrigin origin = data.getRemovalOrigin();
        Location finalLocation = data.getLocation();
        if (origin != null && finalLocation != null && finalLocation.getWorld() != null) {
            int rowId = batch.addEntitySpawn(
                data.getRemovalTime(),
                null,
                null,
                data.getUuid(),
                origin.getWorldId(),
                WorldUtils.getWorldId(finalLocation.getWorld().getName()),
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                finalLocation.getX(),
                finalLocation.getY(),
                finalLocation.getZ(),
                finalLocation.getYaw(),
                finalLocation.getPitch(),
                null,
                1
            );
            return new EntitySpawnIdentity(rowId, data.getUuid(), origin.getWorldId(), origin.getX(), origin.getY(), origin.getZ());
        } else {
            throw new SQLException("Entity removal is missing its immutable identity snapshot");
        }
    }

    public static void linkBlock(ConsumerWriteBatch batch, int trackingRowId, long blockRowId) throws Exception {
        batch.linkEntitySpawnBlock(trackingRowId, blockRowId);
    }

    public static void addKillLink(ConsumerWriteBatch batch, String uuid, int killRowId) throws Exception {
        batch.linkEntitySpawnKill(UUID.fromString(uuid), killRowId);
    }

    public static Integer findRowIdByUuid(Connection connection, UUID uuid) throws SQLException {
        String query = "SELECT rowid AS id FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid=? LIMIT 1";

        try (PreparedStatement statement = connection.prepareStatement(query)) {
            statement.setString(1, uuid.toString());

            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getInt("id") : null;
            }
        }
    }

    public static Map<Integer, EntitySpawnRecord> loadRecords(Connection connection, Collection<Integer> rowIds) throws SQLException {
        return loadRecords(connection, rowIds, false, true);
    }

    public static Map<Integer, EntitySpawnRecord> loadLocationRecords(Connection connection, Collection<Integer> rowIds) throws SQLException {
        return loadRecords(connection, rowIds, false, false);
    }

    public static Map<Integer, EntitySpawnRecord> loadRecordsByKillRowIds(Connection connection, Collection<Integer> killRowIds) throws SQLException {
        return loadRecords(connection, killRowIds, true, false);
    }

    private static Map<Integer, EntitySpawnRecord> loadRecords(Connection connection, Collection<Integer> rowIds, boolean byKillRowId, boolean includeState) throws SQLException {
        Map<Integer, EntitySpawnRecord> records = new HashMap<>();
        String keyColumn = byKillRowId ? "kill_rowid" : "rowid";
        String columns = "rowid AS id,kill_rowid,uuid,wid,origin_x,origin_y,origin_z,current_wid,x,y,z,yaw,pitch,removed" + (includeState ? ",data" : "");
        String query = "SELECT " + columns + " FROM " + ConfigHandler.prefix + "entity_spawn WHERE " + keyColumn;
        StatementBatches.selectIn(
            connection,
            query,
            rowIds,
            PreparedStatement::setInt,
            row -> {
                int rowId = row.getInt("id");
                int killRowId = row.getInt("kill_rowid");
                List<Object> state = includeState ? EntityStatement.readData(row, "data", Kind.ENTITY_SPAWN) : null;
                if (state != null && state.size() < 4) {
                    state = null;
                }

                EntitySpawnRecord record = new EntitySpawnRecord(
                    rowId,
                    killRowId,
                    UUID.fromString(row.getString("uuid")),
                    row.getInt("wid"),
                    row.getDouble("origin_x"),
                    row.getDouble("origin_y"),
                    row.getDouble("origin_z"),
                    row.getInt("current_wid"),
                    row.getDouble("x"),
                    row.getDouble("y"),
                    row.getDouble("z"),
                    row.getFloat("yaw"),
                    row.getFloat("pitch"),
                    row.getInt("removed") == 1,
                    state
                );
                records.put(byKillRowId ? killRowId : rowId, record);
            }
        );
        return records;
    }

    public static Map<UUID, EntitySpawnIdentity> loadIdentities(Connection connection, Collection<UUID> uuids) throws SQLException {
        Map<UUID, EntitySpawnIdentity> identities = new HashMap<>();
        String query = "SELECT rowid AS id,uuid,wid,origin_x,origin_y,origin_z,block_rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid";
        StatementBatches.selectIn(connection, query, uuids, (statement, index, uuid) -> statement.setString(index, uuid.toString()), row -> {
            EntitySpawnIdentity identity = readIdentity(row);
            identities.put(identity.getUuid(), identity);
        });
        return identities;
    }

    public static Map<Integer, EntitySpawnIdentity> loadIdentitiesByRowIds(Connection connection, Collection<Integer> rowIds) throws SQLException {
        Map<Integer, EntitySpawnIdentity> identities = new HashMap<>();
        String query = "SELECT rowid AS id,uuid,wid,origin_x,origin_y,origin_z,block_rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE rowid";
        StatementBatches.selectIn(connection, query, rowIds, PreparedStatement::setInt, row -> {
            EntitySpawnIdentity identity = readIdentity(row);
            identities.put(identity.getRowId(), identity);
        });
        return identities;
    }

    private static EntitySpawnIdentity readIdentity(ResultSet row) throws SQLException {
        return new EntitySpawnIdentity(
            row.getInt("id"),
            UUID.fromString(row.getString("uuid")),
            row.getInt("wid"),
            row.getDouble("origin_x"),
            row.getDouble("origin_y"),
            row.getDouble("origin_z"),
            row.getObject("block_rowid") != null
        );
    }

    public static Set<UUID> loadActiveUuids(Connection connection, Location location, Integer[] radius) throws Exception {
        return loadActiveUuids(connection, location, radius, 0L, 0L);
    }

    public static Set<UUID> loadActiveUuids(Connection connection, Location location, Integer[] radius, long startTime, long endTime) throws Exception {
        Set<UUID> uuids = new HashSet<>();
        readChunkRows(connection, "uuid", true, location, radius, startTime, endTime, row -> uuids.add(UUID.fromString(row.getString("uuid"))));
        return uuids;
    }

    public static EntityLookupContext loadLookupContext(Connection connection, Location location, Integer[] radius) throws Exception {
        return loadLookupContext(connection, location, radius, 0L, 0L);
    }

    public static EntityLookupContext loadLookupContext(Connection connection, Location location, Integer[] radius, long startTime, long endTime) throws Exception {
        if (location != null && location.getWorld() != null && radius != null) {
            Map<UUID, Row> rows = new LinkedHashMap<>();
            Set<UUID> databaseCandidates = new HashSet<>();
            readChunkRows(
                connection, "rowid AS id,block_rowid,time,uuid,current_wid,x,y,z,removed", false, location, radius, startTime, endTime, resultSet -> {
                    Row rowx = lookupRow(resultSet);
                    rows.put(rowx.getUuid(), rowx);
                    if (resultSet.getInt("removed") == 0) {
                        databaseCandidates.add(rowx.getUuid());
                    }
                }
            );
            LoadedEntityRadius loadedEntities = EntitySpawnTracking.findLoadedEntities(location, radius, databaseCandidates);
            Set<UUID> missing = new HashSet<>(loadedEntities.getInside());
            missing.removeAll(rows.keySet());
            if (!missing.isEmpty()) {
                for (Row row : loadLookupRows(connection, missing)) {
                    rows.put(row.getUuid(), row);
                }
            }

            return EntityLookupContext.reusable(loadedEntities.getInside(), loadedEntities.getLoadedCandidates(), rows.values());
        } else {
            return EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet());
        }
    }

    private static void readChunkRows(
        Connection connection,
        String columns,
        boolean activeOnly,
        Location location,
        Integer[] radius,
        long startTime,
        long endTime,
        StatementBatches.RowReader read
    ) throws Exception {
        StringBuilder query = new StringBuilder("SELECT ")
            .append(columns)
            .append(" FROM ")
            .append(ConfigHandler.prefix)
            .append("entity_spawn WHERE current_wid=? AND x>=? AND x<? AND z>=? AND z<?");
        if (activeOnly) {
            query.append(" AND removed=0");
        }

        if (startTime > 0L) {
            query.append(" AND time>?");
        }

        if (endTime > 0L) {
            query.append(" AND time<=?");
        }

        try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
            statement.setInt(1, WorldUtils.getWorldId(location.getWorld().getName()));
            statement.setLong(2, chunkStart(radius[1]));
            statement.setLong(3, chunkStart(radius[2]) + 16L);
            statement.setLong(4, chunkStart(radius[5]));
            statement.setLong(5, chunkStart(radius[6]) + 16L);
            int parameterIndex = 6;
            if (startTime > 0L) {
                statement.setLong(parameterIndex++, startTime);
            }

            if (endTime > 0L) {
                statement.setLong(parameterIndex, endTime);
            }

            StatementBatches.readRows(statement, read);
        }
    }

    private static long chunkStart(int coordinate) {
        return Math.floorDiv(coordinate, 16L) * 16L;
    }

    private static List<Row> loadLookupRows(Connection connection, Collection<UUID> uuids) throws SQLException {
        List<Row> rows = new ArrayList<>();
        String query = "SELECT rowid AS id,block_rowid,time,uuid,current_wid,x,y,z FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid";
        StatementBatches.selectIn(
            connection, query, uuids, (statement, index, uuid) -> statement.setString(index, uuid.toString()), row -> rows.add(lookupRow(row))
        );
        return rows;
    }

    private static Row lookupRow(ResultSet resultSet) throws SQLException {
        long blockRowId = resultSet.getLong("block_rowid");
        Long linkedBlockRowId = resultSet.wasNull() ? null : blockRowId;
        long time = resultSet.getLong("time");
        Long lookupTime = resultSet.wasNull() ? null : time;
        return new Row(
            resultSet.getInt("id"),
            linkedBlockRowId,
            lookupTime,
            UUID.fromString(resultSet.getString("uuid")),
            nullableInteger(resultSet, "current_wid"),
            nullableDouble(resultSet, "x"),
            nullableDouble(resultSet, "y"),
            nullableDouble(resultSet, "z")
        );
    }

    private static Integer nullableInteger(ResultSet resultSet, String column) throws SQLException {
        int value = resultSet.getInt(column);
        return resultSet.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet resultSet, String column) throws SQLException {
        double value = resultSet.getDouble(column);
        return resultSet.wasNull() ? null : value;
    }

    public static final class Updates implements ConsumerEntitySpawnUpdates {
        private final ConsumerWriteBatch batch;
        private final List<Statement> statements = new ArrayList<>();
        private final PreparedStatement location;
        private final PreparedStatement currentLocation;
        private final PreparedStatement removed;
        private final PreparedStatement revived;
        private final PreparedStatement revivedActive;
        private final PreparedStatement rollback;
        private final PreparedStatement restore;
        private final PreparedStatement killRollback;
        private final PreparedStatement killRestore;
        private final PreparedStatement compositeRollback;
        private final PreparedStatement compositeRestore;
        private final PreparedStatement blockState;
        private final PreparedStatement exists;
        private final PreparedStatement identity;
        private final PreparedStatement trackingRowExists;
        private final PreparedStatement trackingKillStateMatches;
        private final PreparedStatement blockStateMatches;
        private final Statement transitionStatement;
        private final EntitySpawnUpdateCoordinator coordinator = new EntitySpawnUpdateCoordinator();
        private final Set<UUID> processedRemovals = new HashSet<>();
        private final DatabaseType databaseType;

        public Updates(Connection connection) throws Exception {
            this(connection, null, ConfigHandler.databaseType);
        }

        public Updates(Connection connection, ConsumerWriteBatch batch) throws Exception {
            this(connection, batch, ConfigHandler.databaseType);
        }

        public Updates(Connection connection, ConsumerWriteBatch batch, DatabaseType databaseType) throws Exception {
            this.batch = batch;
            this.databaseType = databaseType;

            try {
                this.location = this.own(
                    connection.prepareStatement(
                        "UPDATE " + ConfigHandler.prefix + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=? WHERE uuid=? AND removed=0"
                    )
                );
                this.currentLocation = this.own(
                    connection.prepareStatement("SELECT current_wid,x,y,z FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid=? AND removed=0 LIMIT 2")
                );
                this.removed = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,removed=1 WHERE uuid=? AND removed=0"
                    )
                );
                this.revived = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET uuid=?,current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,removed=0 WHERE uuid=? AND removed=1"
                    )
                );
                this.revivedActive = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET uuid=?,current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,removed=0 WHERE uuid=? AND removed=0"
                    )
                );
                this.rollback = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=?,kill_rowid=NULL,removed=1 WHERE rowid=?"
                    )
                );
                this.restore = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET uuid=?,current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,kill_rowid=NULL,removed=0 WHERE rowid=?"
                    )
                );
                this.killRollback = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET uuid=?,current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,removed=0 WHERE rowid=? AND kill_rowid=?"
                    )
                );
                this.killRestore = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=NULL,removed=1 WHERE rowid=? AND kill_rowid=?"
                    )
                );
                this.compositeRollback = this.own(
                    connection.prepareStatement(
                        "UPDATE "
                            + ConfigHandler.prefix
                            + "entity_spawn SET current_wid=?,x=?,y=?,z=?,yaw=?,pitch=?,data=?,removed=1 WHERE rowid=? AND kill_rowid=?"
                    )
                );
                this.compositeRestore = this.own(
                    connection.prepareStatement("UPDATE " + ConfigHandler.prefix + "entity_spawn SET data=NULL,removed=1 WHERE rowid=? AND kill_rowid=?")
                );
                this.blockState = this.own(connection.prepareStatement("UPDATE " + ConfigHandler.prefix + "block SET rolled_back=? WHERE rowid=? AND action=?"));
                this.exists = this.own(connection.prepareStatement("SELECT 1 FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid=? AND removed=0 LIMIT 1"));
                this.identity = this.own(
                    connection.prepareStatement(
                        "SELECT rowid AS id,wid,origin_x,origin_y,origin_z,block_rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE uuid=? LIMIT 2"
                    )
                );
                this.trackingRowExists = this.own(connection.prepareStatement("SELECT 1 FROM " + ConfigHandler.prefix + "entity_spawn WHERE rowid=? LIMIT 1"));
                this.trackingKillStateMatches = this.own(
                    connection.prepareStatement("SELECT uuid,removed FROM " + ConfigHandler.prefix + "entity_spawn WHERE rowid=? AND kill_rowid=? LIMIT 1")
                );
                this.blockStateMatches = this.own(
                    connection.prepareStatement("SELECT 1 FROM " + ConfigHandler.prefix + "block WHERE rowid=? AND action=? AND rolled_back=? LIMIT 1")
                );
                this.transitionStatement = this.own(connection.createStatement());
            } catch (Exception exception) {
                this.closeStatements(exception);
                throw exception;
            }
        }

        private <T extends Statement> T own(T statement) {
            this.statements.add(statement);
            return statement;
        }

        @Override
        public EntitySpawnIdentity apply(EntitySpawnData data) {
            if (!this.coordinator.begin(data)) {
                return null;
            }

            if (data.getOperation() != Operation.REMOVED) {
                this.clearProcessedRemovals();
            }

            EntitySpawnIdentity createdIdentity = null;

            try {
                switch (data.getOperation()) {
                    case VERIFY:
                        if (this.exists(data.getUuid())) {
                            this.coordinator.verificationFound(data);
                        } else {
                            this.coordinator.verificationMissing(data);
                        }
                        break;
                    case LOCATION:
                        Location targetLocation = data.getLocation();
                        int worldId = WorldUtils.getWorldId(targetLocation.getWorld().getName());
                        EntitySpawnStatement.Updates.LocationMatch match = this.matchActiveLocation(data.getUuid(), worldId, targetLocation);
                        if (match == EntitySpawnStatement.Updates.LocationMatch.MISSING) {
                            this.coordinator.locationMissing(data);
                        } else {
                            if (match == EntitySpawnStatement.Updates.LocationMatch.CHANGED) {
                                this.setLocation(this.location, worldId, targetLocation, 1);
                                this.location.setString(7, data.getUuid().toString());
                                this.location.executeUpdate();
                            }

                            this.coordinator.locationFound(data);
                        }
                        break;
                    case REMOVED:
                        createdIdentity = this.remove(data);
                        break;
                    case REVIVED:
                        this.revived.setString(1, data.getUuid().toString());
                        this.setLocation(this.revived, data.getLocation(), 2);
                        this.revived.setString(8, data.getPreviousUuid().toString());
                        int revivedCount = this.revived.executeUpdate();
                        if (revivedCount == 0) {
                            this.revivedActive.setString(1, data.getUuid().toString());
                            this.setLocation(this.revivedActive, data.getLocation(), 2);
                            this.revivedActive.setString(8, data.getPreviousUuid().toString());
                            revivedCount = this.revivedActive.executeUpdate();
                        }

                        if (revivedCount <= 0 && !this.exists(data.getUuid())) {
                            this.coordinator.entityMissing(data.getUuid());
                            break;
                        }

                        this.coordinator.entityFound(data.getUuid());
                        break;
                    case ROLLBACK:
                    case RESTORE:
                    case KILL_ROLLBACK:
                    case KILL_RESTORE:
                    case COMPOSITE_ROLLBACK:
                    case COMPOSITE_RESTORE:
                    case CLAIM_RELEASE:
                        this.applyTransition(data);
                }

                this.coordinator.applied(data);
            } catch (EntitySpawnStatement.Updates.PermanentTransitionException e) {
                if (this.coordinator.permanentTransitionFailed(data, e)) {
                    Database.acknowledgeRollbackOnlyTransaction();
                }

                ErrorReporter.report(e);
            } catch (Exception e) {
                this.coordinator.failed(data);
                this.clearProcessedRemovals();
                Database.handleWriteFailure(e);
            }

            return createdIdentity;
        }

        @Override
        public void applyCombined(EntityContainerRollbackUpdate update, SavepointOperation rowUpdate) {
            this.clearProcessedRemovals();
            EntitySpawnData data = update.getTransition();
            int trackingRowId = data.getTrackingRowId();
            this.coordinator.beginCombined(update);

            try {
                Database.executeSavepoint(this.transitionStatement, "entity_container_transition", () -> {
                    this.applyTransition(data);
                    rowUpdate.execute();
                });
                this.coordinator.combinedApplied(trackingRowId);
            } catch (EntitySpawnStatement.Updates.PermanentTransitionException e) {
                if (this.coordinator.permanentCombinedFailed(data, e)) {
                    Database.acknowledgeRollbackOnlyTransaction();
                }

                ErrorReporter.report(e);
            } catch (Exception e) {
                this.coordinator.combinedFailed(data);
                Database.handleWriteFailure(e);
            }
        }

        @Override
        public void identityFound(UUID uuid) {
            this.clearProcessedRemovals();
            this.coordinator.entityFound(uuid);
        }

        private void applyTransition(EntitySpawnData data) throws Exception {
            switch (data.getOperation()) {
                case ROLLBACK:
                    this.applyRollback(data);
                    break;
                case RESTORE:
                    this.applyRestore(data);
                    break;
                case KILL_ROLLBACK:
                    this.applyKillRollback(data);
                    break;
                case KILL_RESTORE:
                    this.applyKillRestore(data);
                    break;
                case COMPOSITE_ROLLBACK:
                    this.applyCompositeRollback(data);
                    break;
                case COMPOSITE_RESTORE:
                    this.applyCompositeRestore(data);
                    break;
                case CLAIM_RELEASE:
                    if (!this.trackingRowExists(data.getTrackingRowId())) {
                        throw new EntitySpawnStatement.Updates.PermanentTransitionException("Missing entity spawn tracking row for claim release");
                    }

                    this.coordinator.transitionApplied(data.getTrackingRowId());
                    break;
                default:
                    throw new EntitySpawnStatement.Updates.PermanentTransitionException("Unsupported combined entity spawn transition " + data.getOperation());
            }
        }

        private void applyRollback(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(this.transitionStatement, "entity_spawn_transition", () -> {
                byte[] serializedState = data.getState();
                Location rollbackLocation = data.getLocation();
                this.setLocation(this.rollback, rollbackLocation, 1);
                this.setNullableData(this.rollback, 7, serializedState);
                this.rollback.setInt(8, data.getTrackingRowId());
                this.requireTrackingUpdate(this.rollback.executeUpdate(), data.getTrackingRowId(), "entity spawn tracking rollback");
                this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 13);
            });
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private void applyRestore(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(this.transitionStatement, "entity_spawn_transition", () -> {
                this.restore.setString(1, data.getUuid().toString());
                this.setLocation(this.restore, data.getLocation(), 2);
                this.restore.setInt(8, data.getTrackingRowId());
                this.requireTrackingUpdate(this.restore.executeUpdate(), data.getTrackingRowId(), "entity spawn tracking restore");
                this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 13);
            });
            this.coordinator.entityFound(data.getUuid());
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private void applyKillRollback(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(
                this.transitionStatement,
                "entity_spawn_kill_transition",
                () -> {
                    this.killRollback.setString(1, data.getUuid().toString());
                    this.setLocation(this.killRollback, data.getLocation(), 2);
                    this.killRollback.setInt(8, data.getTrackingRowId());
                    this.killRollback.setInt(9, data.getKillRowId());
                    this.requireTrackingKillUpdate(
                        this.killRollback.executeUpdate(), data.getTrackingRowId(), data.getKillRowId(), false, data.getUuid(), "tracked entity kill rollback"
                    );
                    this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 3);
                }
            );
            this.coordinator.entityFound(data.getUuid());
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private void applyKillRestore(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(
                this.transitionStatement,
                "entity_spawn_kill_transition",
                () -> {
                    this.setLocation(this.killRestore, data.getLocation(), 1);
                    this.killRestore.setInt(7, data.getTrackingRowId());
                    this.killRestore.setInt(8, data.getKillRowId());
                    this.requireTrackingKillUpdate(
                        this.killRestore.executeUpdate(), data.getTrackingRowId(), data.getKillRowId(), true, null, "tracked entity kill restore"
                    );
                    this.updateBlockState(data.getBlockRowId(), data.getRolledBack(), 3);
                }
            );
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private void applyCompositeRestore(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(
                this.transitionStatement,
                "entity_spawn_composite_transition",
                () -> {
                    this.compositeRestore.setInt(1, data.getTrackingRowId());
                    this.compositeRestore.setInt(2, data.getKillRowId());
                    this.requireTrackingKillUpdate(
                        this.compositeRestore.executeUpdate(), data.getTrackingRowId(), data.getKillRowId(), true, null, "tracked entity composite restore"
                    );
                    this.updateBlockState(data.getBlockRowId(), 0, 13);
                    this.updateBlockState(data.getPairedBlockRowId(), 0, 3);
                }
            );
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private void applyCompositeRollback(EntitySpawnData data) throws Exception {
            Database.executeSavepoint(
                this.transitionStatement,
                "entity_spawn_composite_transition",
                () -> {
                    this.setLocation(this.compositeRollback, data.getLocation(), 1);
                    this.setNullableData(this.compositeRollback, 7, data.getState());
                    this.compositeRollback.setInt(8, data.getTrackingRowId());
                    this.compositeRollback.setInt(9, data.getKillRowId());
                    this.requireTrackingKillUpdate(
                        this.compositeRollback.executeUpdate(), data.getTrackingRowId(), data.getKillRowId(), true, null, "tracked entity composite rollback"
                    );
                    this.updateBlockState(data.getBlockRowId(), 1, 13);
                    this.updateBlockState(data.getPairedBlockRowId(), 1, 3);
                }
            );
            this.coordinator.transitionApplied(data.getTrackingRowId());
        }

        private EntitySpawnIdentity remove(EntitySpawnData data) throws Exception {
            this.setLocation(this.removed, data.getLocation(), 1);
            this.removed.setString(7, data.getUuid().toString());
            boolean cacheRemoval = this.batch != null && this.databaseType.isDuckDB() && !this.identity.getConnection().getAutoCommit();
            if (cacheRemoval && this.processedRemovals.contains(data.getUuid())) {
                return null;
            }

            int updated = this.removed.executeUpdate();
            if (updated > 1) {
                throw new SQLException("Entity removal matched multiple active tracking rows: " + data.getUuid());
            }

            EntitySpawnIdentity createdIdentity = null;
            if (updated != 1 && this.loadIdentity(data.getUuid()) == null) {
                if (this.batch == null) {
                    throw new SQLException("Entity removal cannot create a terminal tracking row without a consumer write batch");
                }

                createdIdentity = EntitySpawnStatement.insertTerminalIdentity(this.batch, data);
            }

            if (cacheRemoval) {
                this.processedRemovals.add(data.getUuid());
            }

            return createdIdentity;
        }

        private void updateBlockState(long blockRowId, int rolledBack, int action) throws Exception {
            this.blockState.setInt(1, rolledBack);
            this.blockState.setLong(2, blockRowId);
            this.blockState.setInt(3, action);
            int updated = this.blockState.executeUpdate();
            if (updated != 1 && (updated != 0 || !this.blockStateMatches(blockRowId, rolledBack, action))) {
                throw new EntitySpawnStatement.Updates.PermanentTransitionException(
                    "Expected one row for entity spawn block rollback state, updated " + updated
                );
            }
        }

        private void requireTrackingUpdate(int updated, int trackingRowId, String operation) throws Exception {
            if (updated != 1 && (updated != 0 || !this.trackingRowExists(trackingRowId))) {
                throw new EntitySpawnStatement.Updates.PermanentTransitionException("Expected one row for " + operation + ", updated " + updated);
            }
        }

        private void requireTrackingKillUpdate(int updated, int trackingRowId, int killRowId, boolean removedState, UUID uuid, String operation) throws Exception {
            if (updated != 1 && (updated != 0 || !this.trackingKillStateMatches(trackingRowId, killRowId, removedState, uuid))) {
                throw new EntitySpawnStatement.Updates.PermanentTransitionException("Expected one row for " + operation + ", updated " + updated);
            }
        }

        private void setLocation(PreparedStatement statement, Location value, int offset) throws Exception {
            this.setLocation(statement, WorldUtils.getWorldId(value.getWorld().getName()), value, offset);
        }

        private void setLocation(PreparedStatement statement, int worldId, Location value, int offset) throws Exception {
            statement.setInt(offset, worldId);
            statement.setDouble(offset + 1, value.getX());
            statement.setDouble(offset + 2, value.getY());
            statement.setDouble(offset + 3, value.getZ());
            statement.setFloat(offset + 4, value.getYaw());
            statement.setFloat(offset + 5, value.getPitch());
        }

        private EntitySpawnStatement.Updates.LocationMatch matchActiveLocation(UUID uuid, int worldId, Location value) throws Exception {
            this.currentLocation.setString(1, uuid.toString());

            try (ResultSet resultSet = this.currentLocation.executeQuery()) {
                if (!resultSet.next()) {
                    return EntitySpawnStatement.Updates.LocationMatch.MISSING;
                }

                int storedWorldId = resultSet.getInt(1);
                boolean hasWorld = !resultSet.wasNull();
                double storedX = resultSet.getDouble(2);
                boolean hasX = !resultSet.wasNull();
                double storedY = resultSet.getDouble(3);
                boolean hasY = !resultSet.wasNull();
                double storedZ = resultSet.getDouble(4);
                boolean hasZ = !resultSet.wasNull();
                return !resultSet.next()
                        && hasWorld
                        && hasX
                        && hasY
                        && hasZ
                        && storedWorldId == worldId
                        && Location.locToBlock(storedX) == value.getBlockX()
                        && Location.locToBlock(storedY) == value.getBlockY()
                        && Location.locToBlock(storedZ) == value.getBlockZ()
                    ? EntitySpawnStatement.Updates.LocationMatch.UNCHANGED
                    : EntitySpawnStatement.Updates.LocationMatch.CHANGED;
            }
        }

        private void setNullableData(PreparedStatement statement, int index, byte[] value) throws Exception {
            if (value == null) {
                statement.setNull(index, 2004);
            } else {
                statement.setBytes(index, value);
            }
        }

        private boolean exists(UUID uuid) throws Exception {
            this.exists.setString(1, uuid.toString());

            try (ResultSet resultSet = this.exists.executeQuery()) {
                return resultSet.next();
            }
        }

        private EntitySpawnIdentity loadIdentity(UUID uuid) throws Exception {
            this.identity.setString(1, uuid.toString());

            try (ResultSet resultSet = this.identity.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                } else {
                    EntitySpawnIdentity value = new EntitySpawnIdentity(
                        resultSet.getInt("id"),
                        uuid,
                        resultSet.getInt("wid"),
                        resultSet.getDouble("origin_x"),
                        resultSet.getDouble("origin_y"),
                        resultSet.getDouble("origin_z"),
                        resultSet.getObject("block_rowid") != null
                    );
                    if (resultSet.next()) {
                        throw new SQLException("Entity UUID resolves to multiple tracking rows: " + uuid);
                    } else {
                        return value;
                    }
                }
            }
        }

        private boolean trackingRowExists(int trackingRowId) throws Exception {
            this.trackingRowExists.setInt(1, trackingRowId);

            try (ResultSet resultSet = this.trackingRowExists.executeQuery()) {
                return resultSet.next();
            }
        }

        private boolean trackingKillStateMatches(int trackingRowId, int killRowId, boolean removedState, UUID uuid) throws Exception {
            this.trackingKillStateMatches.setInt(1, trackingRowId);
            this.trackingKillStateMatches.setInt(2, killRowId);

            try (ResultSet resultSet = this.trackingKillStateMatches.executeQuery()) {
                return resultSet.next() && resultSet.getInt("removed") == 1 == removedState
                    ? uuid == null || uuid.toString().equals(resultSet.getString("uuid"))
                    : false;
            }
        }

        private boolean blockStateMatches(long blockRowId, int rolledBack, int action) throws Exception {
            this.blockStateMatches.setLong(1, blockRowId);
            this.blockStateMatches.setInt(2, action);
            this.blockStateMatches.setInt(3, rolledBack);

            try (ResultSet resultSet = this.blockStateMatches.executeQuery()) {
                return resultSet.next();
            }
        }

        @Override
        public void afterCommit(boolean committed) {
            this.clearProcessedRemovals();
            this.coordinator.afterCommit(committed);
        }

        @Override
        public void afterRetain() {
            this.clearProcessedRemovals();
            this.coordinator.afterRetain();
        }

        @Override
        public void afterDiscard() {
            this.clearProcessedRemovals();
            this.coordinator.afterDiscard();
        }

        public void clearProcessedRemovals() {
            this.processedRemovals.clear();
        }

        @Override
        public void close() throws Exception {
            Exception failure = null;

            try {
                this.afterCommit(false);
            } catch (Exception exception) {
                failure = exception;
            } finally {
                this.coordinator.clearDeferred();
                failure = this.closeStatements(failure);
            }

            if (failure != null) {
                throw failure;
            }
        }

        private Exception closeStatements(Exception failure) {
            for (int index = this.statements.size() - 1; index >= 0; index--) {
                try {
                    this.statements.get(index).close();
                } catch (Exception exception) {
                    if (failure == null) {
                        failure = exception;
                    } else if (failure != exception) {
                        failure.addSuppressed(exception);
                    }
                }
            }

            this.statements.clear();
            return failure;
        }

        private enum LocationMatch {
            MISSING,
            UNCHANGED,
            CHANGED;
        }

        private static final class PermanentTransitionException extends SQLException {
            private static final long serialVersionUID = 1L;

            private PermanentTransitionException(String message) {
                super(message);
            }
        }
    }
}
