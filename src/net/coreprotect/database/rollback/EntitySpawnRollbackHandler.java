package net.coreprotect.database.rollback;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.statement.EntityStatement;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.model.rollback.RollbackRowSnapshot.Builder;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.entity.EntityUtil;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

public final class EntitySpawnRollbackHandler {
    private static final long CHUNK_STEP_BUDGET_NANOS = 2000000L;
    private static final long TRANSACTION_BUDGET_WINDOW_NANOS = 50000000L;
    private static final int MAX_CHUNK_MUTATIONS_PER_STEP = 16;
    private static final int MAX_CHUNK_WORK_PER_STEP = 256;
    private static final int MAX_ENTITY_LOAD_RETRIES = 5;
    private static final int MAX_LOCATION_RETRIES = 3;
    private static final int DEFAULT_INVENTORY_MAX_STACK_SIZE = 64;
    private static final Set<Integer> activeTrackingRows = ConcurrentHashMap.newKeySet();
    private static final Object transactionBudgetLock = new Object();
    private static long transactionBudgetWindowStart = System.nanoTime();
    private static long transactionBudgetNanos;
    private static int transactionBudgetMutations;
    private static boolean transactionStepActive;

    private EntitySpawnRollbackHandler() {
        throw new IllegalStateException("Database class");
    }

    static EntitySpawnRollbackHandler.Context prepare(
        List<Object[]> rows,
        Map<Integer, EntitySpawnRecord> records,
        List<Object[]> killRows,
        Map<Integer, EntitySpawnRecord> killRecords,
        Map<Integer, List<Object>> killData,
        List<Object[]> containerRows,
        int rollbackType,
        boolean inventoryRollback,
        int preview,
        String userString,
        Location radiusOrigin,
        Integer[] radius
    ) {
        return prepare(
            rows,
            records,
            killRows,
            killRecords,
            killData,
            containerRows,
            rollbackType,
            inventoryRollback,
            preview,
            userString,
            radiusOrigin,
            radius,
            null,
            null
        );
    }

    static EntitySpawnRollbackHandler.Context prepare(
        List<Object[]> rows,
        Map<Integer, EntitySpawnRecord> records,
        List<Object[]> killRows,
        Map<Integer, EntitySpawnRecord> killRecords,
        Map<Integer, List<Object>> killData,
        List<Object[]> containerRows,
        int rollbackType,
        boolean inventoryRollback,
        int preview,
        String userString,
        Location radiusOrigin,
        Integer[] radius,
        RollbackDiagnostics diagnostics,
        Builder snapshotBuilder
    ) {
        List<EntitySpawnRollbackHandler.Work> scheduledWork = new ArrayList<>();
        List<EntitySpawnRollbackHandler.NoWorldTransition> directTransitions = new ArrayList<>();
        Set<Integer> requiredRows = new HashSet<>();
        Set<Integer> pairedKillRows = new HashSet<>();
        Set<Integer> compositeSpawnRows = new HashSet<>();
        Map<Integer, Object[]> killRowsById = new HashMap<>();
        Map<Integer, List<Object[]>> containerRowsByTrackingId = groupContainerRows(containerRows, rollbackType, inventoryRollback);
        Set<Integer> skippedCompositeRows = new HashSet<>();

        for (Object[] row : killRows) {
            int killRowId = (Integer)row[7];
            if (isEligible(row, rollbackType)) {
                killRowsById.put(killRowId, row);
            }
        }

        for (Object[] row : rows) {
            EntitySpawnRecord record = records.get((Integer)row[7]);
            if (record != null && isEligible(row, rollbackType) && record.getKillRowId() > 0) {
                Object[] killRow = killRowsById.get(record.getKillRowId());
                EntitySpawnRecord killRecord = killRecords.get(record.getKillRowId());
                if (killRow != null && killRecord != null && killRecord.getRowId() == record.getRowId()) {
                    List<Object[]> transactions = containerRowsByTrackingId.getOrDefault(record.getRowId(), Collections.emptyList());
                    if (rollbackType == 0 && record.isRemoved()) {
                        pairedKillRows.add(record.getKillRowId());
                        List<Object> data = killData.get(record.getKillRowId());
                        EntityType type = EntitySpawnTracking.resolveKillType((Integer)killRow[6], data);
                        Location location = getRowLocation(killRow);
                        if (location != null && EntitySpawnTracking.isPlacedEntityType(type)) {
                            Location exactLocation = EntitySpawnTracking.getKillRestoreLocation(location.getWorld(), data);
                            if (exactLocation != null) {
                                location = exactLocation;
                            }
                        }

                        if (data != null && location != null && type != null && type != EntityType.UNKNOWN) {
                            long spawnBlockRowId = (Long)row[0];
                            long killBlockRowId = (Long)killRow[0];
                            long spawnBlockRowTime = rowTime(row);
                            long killBlockRowTime = rowTime(killRow);
                            compositeSpawnRows.add(record.getRowId());
                            if (transactions.isEmpty() && EntitySpawnTracking.isPlacedEntityType(type)) {
                                byte[] state = serializeKillState(data);
                                if (state == null) {
                                    skippedCompositeRows.add(record.getRowId());
                                    continue;
                                }

                                directTransitions.add(
                                    EntitySpawnRollbackHandler.NoWorldTransition.compositeRollback(
                                        record, spawnBlockRowId, killBlockRowId, spawnBlockRowTime, killBlockRowTime, location, state
                                    )
                                );
                            } else {
                                scheduledWork.add(
                                    EntitySpawnRollbackHandler.Work.compositeRollback(
                                        spawnBlockRowId,
                                        killBlockRowId,
                                        spawnBlockRowTime,
                                        killBlockRowTime,
                                        record.getKillRowId(),
                                        record,
                                        type,
                                        location,
                                        data,
                                        transactions
                                    )
                                );
                            }

                            containerRowsByTrackingId.remove(record.getRowId());
                            if (preview == 0) {
                                requiredRows.add(record.getRowId());
                            }
                        } else {
                            skippedCompositeRows.add(record.getRowId());
                        }
                    } else if (rollbackType == 1 && record.isRemoved()) {
                        long spawnBlockRowId = (Long)row[0];
                        long killBlockRowId = (Long)killRow[0];
                        long spawnBlockRowTime = rowTime(row);
                        long killBlockRowTime = rowTime(killRow);
                        pairedKillRows.add(record.getKillRowId());
                        compositeSpawnRows.add(record.getRowId());
                        directTransitions.add(
                            EntitySpawnRollbackHandler.NoWorldTransition.compositeRestore(
                                record, spawnBlockRowId, killBlockRowId, spawnBlockRowTime, killBlockRowTime, transactions
                            )
                        );
                        containerRowsByTrackingId.remove(record.getRowId());
                        if (preview == 0) {
                            requiredRows.add(record.getRowId());
                        }
                    }
                }
            }
        }

        for (Object[] row : rows) {
            EntitySpawnRecord record = records.get((Integer)row[7]);
            if (record != null && !compositeSpawnRows.contains(record.getRowId()) && isEligible(row, rollbackType)) {
                long blockRowId = (Long)row[0];
                long blockRowTime = rowTime(row);
                List<Object[]> transactions = containerRowsByTrackingId.getOrDefault(record.getRowId(), Collections.emptyList());
                if (rollbackType == 0) {
                    EntitySpawnRollbackHandler.Work work = EntitySpawnRollbackHandler.Work.spawnRemoval(
                        blockRowId, blockRowTime, record, getRemovalLocation(record), transactions
                    );
                    if (record.isRemoved() || work.getLocation() == null) {
                        continue;
                    }

                    scheduledWork.add(work);
                    containerRowsByTrackingId.remove(record.getRowId());
                } else {
                    Location location = record.getLocation();
                    EntityType type = EntitySpawnTracking.resolveSpawnType((Integer)row[6], record.getState());
                    if (record.getState() == null || location == null || type == null || type == EntityType.UNKNOWN) {
                        continue;
                    }

                    EntitySpawnRollbackHandler.Work work = EntitySpawnRollbackHandler.Work.spawnRestore(
                        blockRowId, blockRowTime, record, type, location, transactions
                    );
                    scheduledWork.add(work);
                    containerRowsByTrackingId.remove(record.getRowId());
                }

                if (preview == 0) {
                    requiredRows.add(record.getRowId());
                }
            }
        }

        for (Object[] row : killRows) {
            int killRowId = (Integer)row[7];
            EntitySpawnRecord record = killRecords.get(killRowId);
            if (record != null && !pairedKillRows.contains(killRowId) && isEligible(row, rollbackType)) {
                long blockRowId = (Long)row[0];
                long blockRowTime = rowTime(row);
                List<Object[]> transactions = containerRowsByTrackingId.getOrDefault(record.getRowId(), Collections.emptyList());
                if (rollbackType == 0) {
                    List<Object> data = killData.get(killRowId);
                    EntityType type = EntitySpawnTracking.resolveKillType((Integer)row[6], data);
                    Location location = getRowLocation(row);
                    if (location != null && EntitySpawnTracking.isPlacedEntityType(type)) {
                        Location exactLocation = EntitySpawnTracking.getKillRestoreLocation(location.getWorld(), data);
                        if (exactLocation != null) {
                            location = exactLocation;
                        }
                    }

                    if (!record.isRemoved() || data == null || location == null || type == null || type == EntityType.UNKNOWN) {
                        continue;
                    }

                    scheduledWork.add(
                        EntitySpawnRollbackHandler.Work.killRollback(blockRowId, blockRowTime, killRowId, record, type, location, data, transactions)
                    );
                    containerRowsByTrackingId.remove(record.getRowId());
                } else {
                    if (record.isRemoved()) {
                        continue;
                    }

                    Location location = getRemovalLocation(record);
                    if (location == null) {
                        continue;
                    }

                    scheduledWork.add(EntitySpawnRollbackHandler.Work.killRestore(blockRowId, blockRowTime, killRowId, record, location, transactions));
                    containerRowsByTrackingId.remove(record.getRowId());
                }

                if (preview == 0) {
                    requiredRows.add(record.getRowId());
                }
            }
        }

        for (Entry<Integer, List<Object[]>> entry : containerRowsByTrackingId.entrySet()) {
            EntitySpawnRecord record = records.get(entry.getKey());
            if (record != null && !record.isRemoved()) {
                Location location = getRemovalLocation(record);
                if (location != null) {
                    scheduledWork.add(EntitySpawnRollbackHandler.Work.container(record, location, entry.getValue(), rollbackType));
                    if (preview == 0) {
                        requiredRows.add(record.getRowId());
                    }
                }
            }
        }

        if (!skippedCompositeRows.isEmpty()) {
            Rollback.warnSkippedEntityRows("Skipping tracked entity spawn rows with missing kill data", skippedCompositeRows);
        }

        EntitySpawnRollbackHandler.Context context = new EntitySpawnRollbackHandler.Context(
            userString, preview, rollbackType, inventoryRollback, null, radiusOrigin, radius, diagnostics, snapshotBuilder
        );
        Set<Integer> claimedRows = preview == 0 ? claimTrackingRows(requiredRows, context) : Collections.emptySet();
        if (claimedRows == null) {
            context.cancel();
            return context;
        }

        for (EntitySpawnRollbackHandler.Work work : scheduledWork) {
            context.add(work);
        }

        for (EntitySpawnRollbackHandler.NoWorldTransition transition : directTransitions) {
            context.add(transition);
        }

        return context;
    }

    public static void releaseTrackingRow(int trackingRowId) {
        activeTrackingRows.remove(trackingRowId);
    }

    static CompletableFuture<Boolean> processChunk(
        EntitySpawnRollbackHandler.Context context, World world, int chunkX, int chunkZ, List<EntitySpawnRollbackHandler.Work> work
    ) {
        EntitySpawnRollbackHandler.ChunkProcessingState state = new EntitySpawnRollbackHandler.ChunkProcessingState(context, world, chunkX, chunkZ, work);
        processChunkStep(state);
        return state.completion;
    }

    static boolean requiresChunk(EntitySpawnRollbackHandler.Context context, List<EntitySpawnRollbackHandler.Work> work) {
        for (EntitySpawnRollbackHandler.Work current : work) {
            if (!current.isComplete()
                && (
                    current.operation.createsEntity() && context.preview == 0
                        || !current.operation.createsEntity() && Bukkit.getEntity(current.record.getUuid()) == null
                )) {
                return true;
            }
        }

        return false;
    }

    private static void processChunkStep(EntitySpawnRollbackHandler.ChunkProcessingState state) {
        if (!state.completion.isDone()) {
            if (state.context.isCancelled()) {
                state.pending.add(CompletableFuture.completedFuture(false));
                finishChunk(state);
            } else {
                long stepStart = System.nanoTime();
                int processed = 0;
                int mutations = 0;

                try {
                    while (!state.context.isCancelled()) {
                        if (state.phase == EntitySpawnRollbackHandler.ChunkPhase.RESOLVE) {
                            if (state.index >= state.work.size()) {
                                state.phase = EntitySpawnRollbackHandler.ChunkPhase.LOCALIZE;
                                state.index = 0;
                                continue;
                            }

                            EntitySpawnRollbackHandler.Work current = state.work.get(state.index++);
                            processed++;
                            if (!current.isComplete()) {
                                if (!sameChunk(state.chunkLocation, current.getLocation())) {
                                    mutations++;
                                    if (addMutation(state, scheduleAtLatestLocation(state.context, current, 0))) {
                                        return;
                                    }
                                } else if (current.operation.createsEntity()) {
                                    mutations++;
                                    if (addMutation(state, restoreEntity(state.context, current))) {
                                        return;
                                    }
                                } else {
                                    Entity entity = Bukkit.getEntity(current.record.getUuid());
                                    if (entity == null) {
                                        state.unresolved.add(current);
                                    } else if (!PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                                        mutations++;
                                        if (addMutation(state, scheduleForEntity(state.context, current, entity))) {
                                            return;
                                        }
                                    } else {
                                        mutations++;
                                        if (addMutation(state, mutateEntity(state.context, current, entity))) {
                                            return;
                                        }
                                    }
                                }
                            }
                        } else if (state.phase == EntitySpawnRollbackHandler.ChunkPhase.LOCALIZE) {
                            if (state.index >= state.unresolved.size()) {
                                if (state.local.isEmpty()) {
                                    finishChunk(state);
                                    return;
                                }

                                state.phase = EntitySpawnRollbackHandler.ChunkPhase.LOAD;
                                state.index = 0;
                                continue;
                            }

                            EntitySpawnRollbackHandler.Work current = state.unresolved.get(state.index++);
                            processed++;
                            if (!current.isComplete()) {
                                Location latest = getRemovalLocation(current);
                                if (!sameChunk(state.chunkLocation, latest)) {
                                    mutations++;
                                    if (addMutation(state, scheduleAtLatestLocation(state.context, current, 0))) {
                                        return;
                                    }
                                } else {
                                    state.local.add(current);
                                    state.localUuids.add(current.record.getUuid());
                                }
                            }
                        } else {
                            if (state.phase == EntitySpawnRollbackHandler.ChunkPhase.LOAD) {
                                Chunk chunk = state.world.getChunkAt(state.chunkX, state.chunkZ);
                                if (!BukkitAdapter.ADAPTER.isChunkEntitiesLoaded(chunk) && state.entityLoadRetries < 5) {
                                    state.entityLoadRetries++;
                                    scheduleChunkContinuation(state);
                                    return;
                                }

                                state.chunkEntities = chunk.getEntities();
                                state.phase = EntitySpawnRollbackHandler.ChunkPhase.SCAN;
                                state.index = 0;
                                continue;
                            }

                            if (state.phase == EntitySpawnRollbackHandler.ChunkPhase.SCAN) {
                                if (state.localUuids.isEmpty() || state.index >= state.chunkEntities.length) {
                                    state.chunkEntities = null;
                                    state.phase = EntitySpawnRollbackHandler.ChunkPhase.APPLY;
                                    state.index = 0;
                                    continue;
                                }

                                Entity entity = state.chunkEntities[state.index++];
                                processed++;
                                UUID uuid = entity.getUniqueId();
                                if (state.localUuids.remove(uuid)) {
                                    state.entities.put(uuid, entity);
                                }
                            } else {
                                if (state.phase != EntitySpawnRollbackHandler.ChunkPhase.APPLY) {
                                    finishChunk(state);
                                    return;
                                }

                                if (state.index >= state.local.size()) {
                                    finishChunk(state);
                                    return;
                                }

                                EntitySpawnRollbackHandler.Work current = state.local.get(state.index++);
                                processed++;
                                if (!current.isComplete()) {
                                    Entity entity = state.entities.remove(current.record.getUuid());
                                    if (entity != null) {
                                        if (!PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                                            mutations++;
                                            if (addMutation(state, scheduleForEntity(state.context, current, entity))) {
                                                return;
                                            }
                                        } else if (entity.isValid()) {
                                            mutations++;
                                            if (addMutation(state, mutateEntity(state.context, current, entity))) {
                                                return;
                                            }
                                        } else {
                                            entity = null;
                                        }
                                    }

                                    if (entity == null) {
                                        Location latest = getRemovalLocation(current);
                                        if (!sameChunk(state.chunkLocation, latest)) {
                                            mutations++;
                                            if (addMutation(state, scheduleAtLatestLocation(state.context, current, 0))) {
                                                return;
                                            }
                                        } else if (!completeMissingRollback(state.context, current)) {
                                            state.pending.add(CompletableFuture.completedFuture(false));
                                        }
                                    }
                                }
                            }
                        }

                        if (shouldYieldChunk(stepStart, processed, mutations)) {
                            scheduleChunkContinuation(state);
                            return;
                        }
                    }

                    state.pending.add(CompletableFuture.completedFuture(false));
                    finishChunk(state);
                } catch (Exception e) {
                    state.context.cancel();
                    state.context.reportFailure("Entity chunk processing failed", null, e);
                    state.pending.add(CompletableFuture.completedFuture(false));
                    finishChunk(state);
                }
            }
        }
    }

    private static boolean shouldYieldChunk(long stepStart, int processed, int mutations) {
        return processed >= 256 || mutations >= 16 || processed > 0 && System.nanoTime() - stepStart >= 2000000L;
    }

    private static boolean addMutation(EntitySpawnRollbackHandler.ChunkProcessingState state, CompletableFuture<Boolean> mutation) {
        state.pending.add(mutation);
        if (mutation.isDone()) {
            try {
                if (!Boolean.TRUE.equals(mutation.getNow(Boolean.FALSE))) {
                    state.context.cancel();
                }
            } catch (Exception e) {
                state.context.cancel();
                state.context.reportFailure("Entity rollback task failed", null, e);
            }

            return false;
        } else {
            mutation.whenComplete((result, throwable) -> {
                if (throwable != null || !Boolean.TRUE.equals(result)) {
                    state.context.cancel();
                    if (throwable != null) {
                        state.context.reportFailure("Entity rollback task failed", null, throwable);
                    }
                }

                scheduleChunkContinuation(state);
            });
            return true;
        }
    }

    private static void scheduleChunkContinuation(EntitySpawnRollbackHandler.ChunkProcessingState state) {
        try {
            Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> processChunkStep(state), state.chunkLocation, 1);
        } catch (Exception e) {
            state.context.cancel();
            state.context.reportFailure("Entity chunk processing failed", null, e);
            state.pending.add(CompletableFuture.completedFuture(false));
            finishChunk(state);
        }
    }

    private static void finishChunk(EntitySpawnRollbackHandler.ChunkProcessingState state) {
        if (state.phase != EntitySpawnRollbackHandler.ChunkPhase.COMPLETE) {
            state.phase = EntitySpawnRollbackHandler.ChunkPhase.COMPLETE;
            completeFrom(state.completion, combine(state.pending));
        }
    }

    private static CompletableFuture<Boolean> scheduleForEntity(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity) {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();

        try {
            Runnable retired = () -> completeFrom(completion, scheduleAtLatestLocation(context, work, 1));
            boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), entity, () -> {
                if (context.isCancelled()) {
                    completion.complete(false);
                } else {
                    try {
                        completeFrom(completion, mutateEntity(context, work, entity));
                    } catch (Exception e) {
                        context.cancel();
                        ErrorReporter.report(e);
                        completion.complete(false);
                    }
                }
            }, retired);
            if (!scheduled) {
                retired.run();
            }
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            completion.complete(false);
        }

        return completion;
    }

    private static CompletableFuture<Boolean> scheduleAtLatestLocation(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, int delay
    ) {
        if (context.isCancelled()) {
            return CompletableFuture.completedFuture(false);
        }

        if (work.locationRetries.incrementAndGet() > 3) {
            return CompletableFuture.completedFuture(completeUnresolved(context, work));
        }

        Location location = work.operation.createsEntity() ? work.getLocation() : getRemovalLocation(work);
        if (location != null && location.getWorld() != null) {
            CompletableFuture<Boolean> completion = new CompletableFuture<>();

            try {
                Scheduler.scheduleSyncDelayedTask(
                    CoreProtect.getInstance(),
                    () -> completeFrom(
                        completion,
                        processChunk(context, location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4, Collections.singletonList(work))
                    ),
                    location,
                    delay
                );
            } catch (Exception e) {
                context.cancel();
                ErrorReporter.report(e);
                completion.complete(false);
            }

            return completion;
        } else {
            return CompletableFuture.completedFuture(completeUnresolved(context, work));
        }
    }

    private static CompletableFuture<Boolean> mutateEntity(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity) {
        return work.operation.isContainerOnly() ? applyContainerOnly(context, work, entity) : removeEntity(context, work, entity);
    }

    private static CompletableFuture<Boolean> removeEntity(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity) {
        if (work.isComplete()) {
            return CompletableFuture.completedFuture(true);
        }

        Location currentLocation = entity.getLocation();
        if ((work.operation.enforcesCurrentRadius() || !work.transactions.isEmpty()) && !context.isWithinRadius(currentLocation)) {
            return CompletableFuture.completedFuture(context.complete(work, 0));
        }

        if (context.preview > 0) {
            return CompletableFuture.completedFuture(context.completePreview(work, 1));
        }

        if (!context.beginMutation()) {
            return CompletableFuture.completedFuture(false);
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        InventoryChangeListener.flushEntityContainer(entity);
        applyTransactions(context, work, entity).whenComplete((applied, throwable) -> {
            try {
                try {
                    if (throwable != null || !Boolean.TRUE.equals(applied) || context.isCancelled() && !work.transactionContentsApplied) {
                        if (throwable != null) {
                            context.reportFailure("Entity inventory replay failed", work, throwable);
                        }

                        context.cancel();
                        completion.complete(false);
                        return;
                    }

                    Location finalLocation = entity.getLocation();
                    EntitySpawnData transition;
                    if (work.operation == EntitySpawnRollbackHandler.WorkOperation.SPAWN_ROLLBACK) {
                        byte[] serializedState = EntityStatement.serializeData(EntitySpawnTracking.serializeState(entity));
                        if (serializedState == null) {
                            context.reportFailure("Entity state could not be serialized", work);
                            context.cancel();
                            completion.complete(false);
                            return;
                        }

                        transition = EntitySpawnData.rollback(work.blockRowId, work.record.getRowId(), finalLocation, serializedState);
                    } else {
                        transition = EntitySpawnData.killRestore(work.blockRowId, work.record.getRowId(), work.killRowId, finalLocation);
                    }

                    EntityInteractionListener.flushPendingInteractions(entity);
                    EntitySpawnTracking.removeWithoutRemovalLog(entity);
                    EntitySpawnTracking.clearTracking(entity.getUniqueId());
                    completion.complete(context.transition(work, transition, 1));
                } catch (Exception e) {
                    context.cancel();
                    ErrorReporter.report(e);
                    completion.complete(false);
                }
            } finally {
                context.endMutation();
            }
        });
        return completion;
    }

    private static CompletableFuture<Boolean> restoreEntity(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work) {
        if (work.isComplete()) {
            return CompletableFuture.completedFuture(true);
        }

        if ((work.operation.enforcesCurrentRadius() || !work.transactions.isEmpty()) && !context.isWithinRadius(work.getLocation())) {
            return CompletableFuture.completedFuture(context.complete(work, 0));
        }

        if (context.preview > 0) {
            return CompletableFuture.completedFuture(
                context.completePreview(work, work.operation == EntitySpawnRollbackHandler.WorkOperation.COMPOSITE_ROLLBACK ? 2 : 1)
            );
        }

        if (!context.beginMutation()) {
            return CompletableFuture.completedFuture(false);
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();

        try {
            prepareCreatedTransactions(context, work)
                .whenComplete(
                    (prepared, throwable) -> {
                        if (throwable == null && Boolean.TRUE.equals(prepared) && !context.isCancelled()) {
                            if (work.operation != EntitySpawnRollbackHandler.WorkOperation.KILL_ROLLBACK
                                && work.operation != EntitySpawnRollbackHandler.WorkOperation.COMPOSITE_ROLLBACK) {
                                Entity entity = null;

                                try {
                                    entity = work.location.getWorld().spawnEntity(work.location, work.type);
                                    if (entity != null && entity.isValid()) {
                                        EntitySpawnTracking.restoreState(entity, work.record.getState());
                                    }

                                    completeFrom(completion, completeRestoredEntity(context, work, entity));
                                } catch (Exception e) {
                                    context.cancel();
                                    ErrorReporter.report(e);

                                    try {
                                        discardRestoredEntity(entity);
                                    } catch (Exception cleanupException) {
                                        ErrorReporter.report(cleanupException);
                                    } finally {
                                        context.endMutation();
                                        completion.complete(false);
                                    }
                                }
                            } else {
                                completeFrom(completion, restoreKilledEntity(context, work));
                            }
                        } else {
                            if (throwable != null) {
                                ErrorReporter.report(throwable);
                            }

                            context.cancel();
                            context.endMutation();
                            completion.complete(false);
                        }
                    }
                );
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            context.endMutation();
            completion.complete(false);
        }

        return completion;
    }

    private static CompletableFuture<Boolean> restoreKilledEntity(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work) {
        CompletableFuture<Entity> spawnFuture = EntityUtil.restoreEntity(work.getLocation(), work.type, work.killData);
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        spawnFuture.whenComplete(
            (entity, throwable) -> {
                try {
                    if (throwable != null) {
                        context.reportFailure(
                            throwable instanceof TimeoutException ? "Entity restoration timed out after 30 seconds" : "Entity restoration failed",
                            work,
                            throwable
                        );
                        context.cancel();
                        completion.complete(false);
                        context.endMutation();
                        return;
                    }

                    if (context.isCancelled()) {
                        try {
                            discardRestoredEntity(entity);
                        } catch (Exception cleanupException) {
                            ErrorReporter.report(cleanupException);
                        } finally {
                            completion.complete(false);
                            context.endMutation();
                        }

                        return;
                    }

                    completeFrom(completion, completeRestoredEntity(context, work, entity));
                } catch (Exception e) {
                    context.cancel();
                    ErrorReporter.report(e);

                    try {
                        discardRestoredEntity(entity);
                    } catch (Exception cleanupException) {
                        ErrorReporter.report(cleanupException);
                    } finally {
                        context.endMutation();
                        completion.complete(false);
                    }
                }
            }
        );
        return completion;
    }

    private static void discardRestoredEntity(Entity entity) {
        if (entity != null) {
            EntitySpawnTracking.forget(entity.getUniqueId());
            if (entity.isValid()) {
                EntitySpawnTracking.removeWithoutRemovalLog(entity);
            }
        }
    }

    private static CompletableFuture<Boolean> completeRestoredEntity(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity
    ) {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        boolean retained = false;

        try {
            if (entity == null || !entity.isValid()) {
                context.reportFailure("Entity restoration did not produce a valid entity", work);
                context.cancel();
                completion.complete(false);
                return completion;
            }

            if (!applyPreparedTransactions(context, work, entity) || context.isCancelled() && !work.transactionContentsApplied) {
                context.cancel();
                completion.complete(false);
                return completion;
            }

            Location location = entity.getLocation();
            if (work.operation == EntitySpawnRollbackHandler.WorkOperation.COMPOSITE_ROLLBACK) {
                byte[] serializedState = EntityStatement.serializeData(EntitySpawnTracking.serializeState(entity));
                if (serializedState == null) {
                    context.reportFailure("Entity state could not be serialized", work);
                    context.cancel();
                    completion.complete(false);
                    return completion;
                }

                EntitySpawnData transition = EntitySpawnData.compositeRollback(
                    work.blockRowId, work.killBlockRowId, work.record.getRowId(), work.killRowId, location, serializedState
                );
                if (entity.isValid()) {
                    EntitySpawnTracking.removeWithoutRemovalLog(entity);
                }

                EntitySpawnTracking.forget(entity.getUniqueId());
                completion.complete(context.transition(work, transition, 2));
                return completion;
            }

            EntitySpawnData transition;
            if (work.operation == EntitySpawnRollbackHandler.WorkOperation.SPAWN_RESTORE) {
                transition = EntitySpawnData.restore(work.blockRowId, work.record.getRowId(), entity.getUniqueId(), location);
            } else {
                transition = EntitySpawnData.killRollback(work.blockRowId, work.record.getRowId(), work.killRowId, entity.getUniqueId(), location);
            }

            EntitySpawnTracking.track(entity);
            retained = context.transition(work, transition, 1);
            completion.complete(retained);
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            completion.complete(false);
        } finally {
            try {
                if (!retained) {
                    discardRestoredEntity(entity);
                }
            } catch (Exception cleanupException) {
                ErrorReporter.report(cleanupException);
            } finally {
                context.endMutation();
            }
        }

        return completion;
    }

    private static CompletableFuture<Boolean> applyContainerOnly(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity
    ) {
        if (work.isComplete()) {
            return CompletableFuture.completedFuture(true);
        }

        if (!context.isWithinRadius(entity.getLocation())) {
            return CompletableFuture.completedFuture(context.complete(work, 0));
        }

        if (context.preview > 0) {
            return CompletableFuture.completedFuture(context.completePreview(work, 0));
        }

        if (!context.beginMutation()) {
            return CompletableFuture.completedFuture(false);
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        InventoryChangeListener.flushEntityContainer(entity);
        applyTransactions(context, work, entity).whenComplete((applied, throwable) -> {
            try {
                if (throwable == null && Boolean.TRUE.equals(applied) && (!context.isCancelled() || work.transactionContentsApplied)) {
                    completion.complete(context.containerTransition(work));
                    return;
                }

                if (throwable != null) {
                    context.reportFailure("Entity inventory replay failed", work, throwable);
                }

                context.cancel();
                completion.complete(false);
            } catch (Exception e) {
                context.cancel();
                ErrorReporter.report(e);
                completion.complete(false);
                return;
            } finally {
                context.endMutation();
            }
        });
        return completion;
    }

    private static CompletableFuture<Boolean> applyTransactions(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity) {
        if (work.transactions.isEmpty()) {
            return CompletableFuture.completedFuture(true);
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        completion.whenComplete((result, throwable) -> context.completeTransactionWork());
        Runnable queuedStarter = () -> scheduleTransactionStart(context, work, entity, completion);
        if (context.claimTransactionWork(queuedStarter, completion)) {
            startTransaction(context, work, entity, completion);
        }

        return completion;
    }

    private static CompletableFuture<Boolean> prepareCreatedTransactions(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work) {
        if (work.transactions.isEmpty()) {
            return CompletableFuture.completedFuture(true);
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        completion.whenComplete((result, throwable) -> context.completeTransactionWork());
        Runnable queuedStarter = () -> scheduleCreatedTransactionStart(context, work, completion);
        if (context.claimTransactionWork(queuedStarter, completion)) {
            startCreatedTransaction(context, work, completion);
        }

        return completion;
    }

    private static void startTransaction(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity, CompletableFuture<Boolean> completion
    ) {
        try {
            if (context.isCancelled() || !entity.isValid() || !(entity instanceof InventoryHolder)) {
                if (!context.isCancelled()) {
                    context.reportFailure("Entity is no longer valid or has no inventory", work);
                }

                completion.complete(false);
                return;
            }

            Inventory inventory = ((InventoryHolder)entity).getInventory();
            work.initializeTransactionContents(inventory);
            applyTransactionStep(context, work, entity, inventory, completion);
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            completion.complete(false);
        }
    }

    private static void startCreatedTransaction(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, CompletableFuture<Boolean> completion
    ) {
        try {
            if (context.isCancelled() || !work.initializeCreatedTransactionContents()) {
                if (!context.isCancelled()) {
                    context.reportFailure("Recorded entity inventory state is missing or invalid", work);
                }

                completion.complete(false);
                return;
            }

            applyCreatedTransactionStep(context, work, completion);
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            completion.complete(false);
        }
    }

    private static boolean applyPreparedTransactions(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity) {
        if (work.transactions.isEmpty()) {
            return true;
        }

        if (entity instanceof InventoryHolder && work.originalTransactionContents != null && work.transactionContents != null) {
            Inventory inventory = ((InventoryHolder)entity).getInventory();
            ItemStack[] currentContents = inventory.getStorageContents();
            if (currentContents.length == work.originalTransactionContents.length
                && inventory.getMaxStackSize() == work.inventoryMaxStackSize
                && ItemUtils.compareContainers(work.originalTransactionContents, currentContents)) {
                work.commitTransactionContents(inventory);
                return true;
            } else {
                context.reportFailure("Restored entity inventory does not match its recorded contents, size, or stack limit", work);
                return false;
            }
        } else {
            context.reportFailure("Restored entity has no inventory or prepared inventory state is missing", work);
            return false;
        }
    }

    private static void applyTransactionStep(
        EntitySpawnRollbackHandler.Context context,
        EntitySpawnRollbackHandler.Work work,
        Entity entity,
        Inventory inventory,
        CompletableFuture<Boolean> completion
    ) {
        if (!completion.isDone()) {
            if (!context.isCancelled() && entity.isValid()) {
                try {
                    EntitySpawnRollbackHandler.TransactionStep result = applyTransactionRows(context, work);
                    if (result == EntitySpawnRollbackHandler.TransactionStep.FAILED) {
                        completion.complete(false);
                        return;
                    }

                    if (result == EntitySpawnRollbackHandler.TransactionStep.PENDING) {
                        scheduleTransactionContinuation(context, work, entity, inventory, completion);
                        return;
                    }

                    if (context.isCancelled()
                        || !entity.isValid()
                        || !ItemUtils.compareContainers(work.originalTransactionContents, inventory.getStorageContents())) {
                        if (!context.isCancelled()) {
                            context.reportFailure("Entity became invalid or its inventory changed during replay", work);
                        }

                        completion.complete(false);
                        return;
                    }

                    work.commitTransactionContents(inventory);
                    completion.complete(true);
                } catch (Exception e) {
                    context.cancel();
                    ErrorReporter.report(e);
                    completion.complete(false);
                }
            } else {
                if (!context.isCancelled()) {
                    context.reportFailure("Entity became invalid during inventory replay", work);
                }

                completion.complete(false);
            }
        }
    }

    private static void applyCreatedTransactionStep(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, CompletableFuture<Boolean> completion
    ) {
        if (!completion.isDone()) {
            if (context.isCancelled()) {
                completion.complete(false);
            } else {
                try {
                    EntitySpawnRollbackHandler.TransactionStep result = applyTransactionRows(context, work);
                    if (result == EntitySpawnRollbackHandler.TransactionStep.FAILED) {
                        completion.complete(false);
                    } else if (result == EntitySpawnRollbackHandler.TransactionStep.PENDING) {
                        scheduleCreatedTransactionContinuation(context, work, completion);
                    } else {
                        completion.complete(true);
                    }
                } catch (Exception e) {
                    context.cancel();
                    ErrorReporter.report(e);
                    completion.complete(false);
                }
            }
        }
    }

    private static EntitySpawnRollbackHandler.TransactionStep applyTransactionRows(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work
    ) {
        if (work.transactionIndex >= work.transactions.size()) {
            return EntitySpawnRollbackHandler.TransactionStep.COMPLETE;
        }

        EntitySpawnRollbackHandler.TransactionBudget budget = beginTransactionStep();
        if (budget == null) {
            return EntitySpawnRollbackHandler.TransactionStep.PENDING;
        }

        long stepStart = System.nanoTime();
        int processed = 0;

        try {
            while (work.transactionIndex < work.transactions.size()) {
                Object[] row = work.transactions.get(work.transactionIndex);
                int rowAction = row[8] instanceof Integer ? (Integer)row[8] : -1;
                ItemStack item = rowAction != 0 && rowAction != 1 ? null : transactionItem(row);
                if (item == null) {
                    context.reportFailure(
                        "Invalid entity inventory transaction (rowid: " + row[0] + ", material: " + row[6] + ", amount: " + row[11] + ")", work
                    );
                    return EntitySpawnRollbackHandler.TransactionStep.FAILED;
                }

                RollbackUtil.ContainerReplayResult result = RollbackUtil.replayStorageItems(
                    work.transactionContents, item, rowAction == context.rollbackType, work.inventoryMaxStackSize
                );
                if (result.applied()) {
                    work.appliedTransactions.add(row);
                    work.appliedItemCount = work.appliedItemCount + result.modifiedAmount();
                } else if (!work.operation.isContainerOnly()) {
                    context.reportFailure("Entity inventory transaction could not be applied in full (rowid: " + row[0] + ")", work);
                    return EntitySpawnRollbackHandler.TransactionStep.FAILED;
                }

                work.transactionIndex++;
                processed++;
                if (work.transactionIndex < work.transactions.size() && (processed >= budget.mutations || System.nanoTime() - stepStart >= budget.nanos)) {
                    return EntitySpawnRollbackHandler.TransactionStep.PENDING;
                }
            }

            return EntitySpawnRollbackHandler.TransactionStep.COMPLETE;
        } finally {
            endTransactionStep(processed, System.nanoTime() - stepStart);
        }
    }

    private static EntitySpawnRollbackHandler.TransactionBudget beginTransactionStep() {
        synchronized (transactionBudgetLock) {
            if (transactionStepActive) {
                return null;
            }

            long now = System.nanoTime();
            if (now - transactionBudgetWindowStart >= 50000000L) {
                transactionBudgetWindowStart = now;
                transactionBudgetNanos = 0L;
                transactionBudgetMutations = 0;
            }

            int mutations = 16 - transactionBudgetMutations;
            long nanos = 2000000L - transactionBudgetNanos;
            if (mutations > 0 && nanos > 0L) {
                transactionStepActive = true;
                return new EntitySpawnRollbackHandler.TransactionBudget(mutations, nanos);
            } else {
                return null;
            }
        }
    }

    private static void endTransactionStep(int mutations, long nanos) {
        synchronized (transactionBudgetLock) {
            transactionBudgetMutations += mutations;
            transactionBudgetNanos = transactionBudgetNanos + Math.max(0L, nanos);
            transactionStepActive = false;
        }
    }

    private static ItemStack transactionItem(Object[] row) {
        Material rowType = MaterialUtils.getType((Integer)row[6]);
        int rowAmount = (Integer)row[11];
        if (rowType != null && rowAmount > 0) {
            ItemStack itemStack = new ItemStack(rowType, rowAmount);
            Object[] populatedStack = RollbackItemHandler.populateItemStack(itemStack, (byte[])row[12]);
            ItemStack item = populatedStack[2] instanceof ItemStack ? (ItemStack)populatedStack[2] : null;
            return !ItemUtils.isEmptyContainerSlot(item) && item.getAmount() == rowAmount ? item : null;
        } else {
            return null;
        }
    }

    private static void scheduleTransactionStart(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, Entity entity, CompletableFuture<Boolean> completion
    ) {
        if (context.isCancelled()) {
            completion.complete(false);
        } else {
            Runnable start = () -> startTransaction(context, work, entity, completion);
            Runnable retired = () -> {
                context.reportFailure("Entity inventory task was retired or could not be scheduled", work);
                context.cancel();
                completion.complete(false);
            };

            try {
                boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), entity, start, retired, 1L);
                if (!scheduled) {
                    if (ConfigHandler.isFolia) {
                        retired.run();
                    } else {
                        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), start, entity, 1);
                    }
                }
            } catch (Exception e) {
                context.cancel();
                ErrorReporter.report(e);
                completion.complete(false);
            }
        }
    }

    private static void scheduleCreatedTransactionStart(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, CompletableFuture<Boolean> completion
    ) {
        if (context.isCancelled()) {
            completion.complete(false);
        } else {
            Location location = work.getLocation();
            if (location != null && location.getWorld() != null) {
                try {
                    Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> startCreatedTransaction(context, work, completion), location, 1);
                } catch (Exception e) {
                    context.cancel();
                    ErrorReporter.report(e);
                    completion.complete(false);
                }
            } else {
                context.reportFailure("Entity inventory replay location is unavailable", work);
                completion.complete(false);
            }
        }
    }

    private static void scheduleTransactionContinuation(
        EntitySpawnRollbackHandler.Context context,
        EntitySpawnRollbackHandler.Work work,
        Entity entity,
        Inventory inventory,
        CompletableFuture<Boolean> completion
    ) {
        Runnable continuation = () -> applyTransactionStep(context, work, entity, inventory, completion);
        Runnable retired = () -> {
            context.reportFailure("Entity inventory task was retired or could not be scheduled", work);
            context.cancel();
            completion.complete(false);
        };

        try {
            boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), entity, continuation, retired, 1L);
            if (!scheduled) {
                if (ConfigHandler.isFolia) {
                    retired.run();
                } else {
                    Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), continuation, entity, 1);
                }
            }
        } catch (Exception e) {
            context.cancel();
            ErrorReporter.report(e);
            completion.complete(false);
        }
    }

    private static void scheduleCreatedTransactionContinuation(
        EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work, CompletableFuture<Boolean> completion
    ) {
        Location location = work.getLocation();
        if (location != null && location.getWorld() != null) {
            try {
                Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> applyCreatedTransactionStep(context, work, completion), location, 1);
            } catch (Exception e) {
                context.cancel();
                ErrorReporter.report(e);
                completion.complete(false);
            }
        } else {
            context.reportFailure("Entity inventory replay location is unavailable", work);
            completion.complete(false);
        }
    }

    private static boolean completeMissingRollback(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work) {
        return context.complete(work, 0);
    }

    private static boolean completeUnresolved(EntitySpawnRollbackHandler.Context context, EntitySpawnRollbackHandler.Work work) {
        return work.operation.createsEntity() ? context.complete(work, 0) : completeMissingRollback(context, work);
    }

    private static CompletableFuture<Boolean> combine(List<CompletableFuture<Boolean>> futures) {
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(true);
        }

        CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
        return all.handle((ignored, throwable) -> {
            if (throwable != null) {
                return false;
            }

            for (CompletableFuture<Boolean> future : futures) {
                if (!Boolean.TRUE.equals(future.getNow(Boolean.FALSE))) {
                    return false;
                }
            }

            return true;
        });
    }

    private static void completeFrom(CompletableFuture<Boolean> target, CompletableFuture<Boolean> source) {
        source.whenComplete((result, throwable) -> {
            if (throwable != null) {
                target.completeExceptionally(throwable);
            } else {
                target.complete(Boolean.TRUE.equals(result));
            }
        });
    }

    private static Set<Integer> claimTrackingRows(Set<Integer> requiredRows, EntitySpawnRollbackHandler.Context context) {
        Set<Integer> claimedRows = context.claimedRows;

        for (Integer trackingRowId : requiredRows) {
            if (!activeTrackingRows.add(trackingRowId)) {
                for (Integer claimedRowId : claimedRows) {
                    releaseTrackingRow(claimedRowId);
                }

                claimedRows.clear();
                context.reportFailure("Entity tracking row " + trackingRowId + " is already claimed by another rollback or restore", null);
                return null;
            }

            claimedRows.add(trackingRowId);
        }

        return claimedRows;
    }

    private static boolean isEligible(Object[] row, int rollbackType) {
        return isEligible(row, rollbackType, false);
    }

    private static boolean isEligible(Object[] row, int rollbackType, boolean inventoryRollback) {
        int rolledBack = MaterialUtils.rolledBack((Integer)row[9], inventoryRollback);
        return rollbackType == 0 && rolledBack == 0 || rollbackType == 1 && rolledBack == 1;
    }

    private static Map<Integer, List<Object[]>> groupContainerRows(List<Object[]> rows, int rollbackType, boolean inventoryRollback) {
        Map<Integer, List<Object[]>> result = new HashMap<>();

        for (Object[] row : rows) {
            if (row.length > 15 && row[15] instanceof Integer && (Integer)row[15] > 0 && isEligible(row, rollbackType, inventoryRollback)) {
                result.computeIfAbsent((Integer)row[15], key -> new ArrayList<>()).add(row);
            }
        }

        if (rollbackType == 1) {
            for (List<Object[]> transactions : result.values()) {
                Collections.reverse(transactions);
            }
        }

        return result;
    }

    private static long rowTime(Object[] row) {
        return row != null && row.length > 1 && row[1] instanceof Number ? ((Number)row[1]).longValue() : -1L;
    }

    private static byte[] serializeKillState(List<Object> killData) {
        if (killData.size() > 2 && killData.get(2) instanceof List) {
            List<Object> state = (List<Object>)killData.get(2);
            return EntityStatement.serializeData(state);
        } else {
            return null;
        }
    }

    private static Location getRemovalLocation(EntitySpawnRecord record) {
        Location cached = EntitySpawnTracking.getCachedLocation(record.getUuid());
        return cached == null ? record.getLocation() : cached;
    }

    private static Location getRowLocation(Object[] row) {
        World world = Bukkit.getWorld(WorldUtils.getWorldName((Integer)row[10]));
        return world == null ? null : new Location(world, ((Integer)row[3]).intValue(), ((Integer)row[4]).intValue(), ((Integer)row[5]).intValue());
    }

    private static Location getRemovalLocation(EntitySpawnRollbackHandler.Work work) {
        Location cached = EntitySpawnTracking.getCachedLocation(work.record.getUuid());
        if (cached != null) {
            work.location = cached.clone();
        }

        return work.getLocation();
    }

    private static boolean sameChunk(Location first, Location second) {
        return first != null
            && second != null
            && first.getWorld() != null
            && second.getWorld() != null
            && first.getWorld().getUID().equals(second.getWorld().getUID())
            && first.getBlockX() >> 4 == second.getBlockX() >> 4
            && first.getBlockZ() >> 4 == second.getBlockZ() >> 4;
    }

    private static long chunkKey(Location location) {
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;
        return chunkX & 4294967295L | (chunkZ & 4294967295L) << 32;
    }

    private enum ChunkPhase {
        RESOLVE,
        LOCALIZE,
        LOAD,
        SCAN,
        APPLY,
        COMPLETE;
    }

    private static final class ChunkProcessingState {
        private final EntitySpawnRollbackHandler.Context context;
        private final World world;
        private final int chunkX;
        private final int chunkZ;
        private final Location chunkLocation;
        private final List<EntitySpawnRollbackHandler.Work> work;
        private final List<EntitySpawnRollbackHandler.Work> unresolved = new ArrayList<>();
        private final List<EntitySpawnRollbackHandler.Work> local = new ArrayList<>();
        private final Set<UUID> localUuids = new HashSet<>();
        private final Map<UUID, Entity> entities = new HashMap<>();
        private final List<CompletableFuture<Boolean>> pending = new ArrayList<>();
        private final CompletableFuture<Boolean> completion = new CompletableFuture<>();
        private EntitySpawnRollbackHandler.ChunkPhase phase = EntitySpawnRollbackHandler.ChunkPhase.RESOLVE;
        private Entity[] chunkEntities;
        private int index;
        private int entityLoadRetries;

        private ChunkProcessingState(
            EntitySpawnRollbackHandler.Context context, World world, int chunkX, int chunkZ, List<EntitySpawnRollbackHandler.Work> work
        ) {
            this.context = context;
            this.world = world;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.chunkLocation = new Location(world, chunkX << 4, 0.0, chunkZ << 4);
            this.work = work;
        }
    }

    static final class Context implements AutoCloseable {
        private final String userString;
        private final int preview;
        private final int rollbackType;
        private final boolean inventoryRollback;
        private final Set<Integer> claimedRows;
        private final UUID radiusWorldId;
        private final Integer[] radius;
        private final List<EntitySpawnRollbackHandler.Work> work = new ArrayList<>();
        private final List<EntitySpawnRollbackHandler.NoWorldTransition> directTransitions = new ArrayList<>();
        private final Map<Integer, Map<Long, List<EntitySpawnRollbackHandler.Work>>> workByWorld = new HashMap<>();
        private final List<CompletableFuture<Boolean>> pending = new ArrayList<>();
        private final Deque<EntitySpawnRollbackHandler.TransactionWork> transactionWaiters = new ArrayDeque<>();
        private final AtomicInteger items = new AtomicInteger();
        private final AtomicInteger blocks = new AtomicInteger();
        private final AtomicInteger entities = new AtomicInteger();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final RollbackDiagnostics diagnostics;
        private final Builder snapshotBuilder;
        private Map<Integer, List<Object>> legacyKillData = Collections.emptyMap();
        private int activeMutations;
        private boolean transactionWorkActive;
        private boolean transactionWorkAdvancing;

        private Context(
            String userString, int preview, int rollbackType, boolean inventoryRollback, Set<Integer> claimedRows, Location radiusOrigin, Integer[] radius
        ) {
            this(userString, preview, rollbackType, inventoryRollback, claimedRows, radiusOrigin, radius, null, null);
        }

        private Context(
            String userString,
            int preview,
            int rollbackType,
            boolean inventoryRollback,
            Set<Integer> claimedRows,
            Location radiusOrigin,
            Integer[] radius,
            RollbackDiagnostics diagnostics,
            Builder snapshotBuilder
        ) {
            this.userString = userString;
            this.preview = preview;
            this.rollbackType = rollbackType;
            this.inventoryRollback = inventoryRollback;
            this.claimedRows = claimedRows == null ? ConcurrentHashMap.newKeySet() : claimedRows;
            this.radiusWorldId = radiusOrigin != null && radiusOrigin.getWorld() != null ? radiusOrigin.getWorld().getUID() : null;
            this.radius = radius == null ? null : (Integer[])radius.clone();
            this.diagnostics = diagnostics != null ? diagnostics : new RollbackDiagnostics(userString, rollbackType, preview);
            this.snapshotBuilder = snapshotBuilder;
        }

        RollbackDiagnostics diagnostics() {
            return this.diagnostics;
        }

        Builder snapshotBuilder() {
            return this.snapshotBuilder;
        }

        void recordSnapshotRow(int target, Object[] row) {
            if (this.snapshotBuilder != null && this.preview == 0) {
                this.snapshotBuilder.recordRow(target, row);
            }
        }

        private void add(EntitySpawnRollbackHandler.Work value) {
            Location location = value.getLocation();
            int worldId = WorldUtils.getWorldId(location.getWorld().getName());
            this.work.add(value);
            this.workByWorld
                .computeIfAbsent(worldId, key -> new HashMap<>())
                .computeIfAbsent(EntitySpawnRollbackHandler.chunkKey(location), key -> new ArrayList<>())
                .add(value);
        }

        private void add(EntitySpawnRollbackHandler.NoWorldTransition value) {
            this.directTransitions.add(value);
        }

        List<EntitySpawnRollbackHandler.Work> getWork() {
            return this.work;
        }

        List<EntitySpawnRollbackHandler.Work> getWork(int worldId, long key) {
            Map<Long, List<EntitySpawnRollbackHandler.Work>> worldWork = this.workByWorld.get(worldId);
            return worldWork == null ? Collections.emptyList() : worldWork.getOrDefault(key, Collections.emptyList());
        }

        void reverseWork() {
            for (Map<Long, List<EntitySpawnRollbackHandler.Work>> worldWork : this.workByWorld.values()) {
                for (List<EntitySpawnRollbackHandler.Work> chunkWork : worldWork.values()) {
                    Collections.reverse(chunkWork);
                }
            }
        }

        synchronized void addPending(CompletableFuture<Boolean> future) {
            if (future != null && (!future.isDone() || !Boolean.TRUE.equals(future.getNow(Boolean.FALSE)))) {
                this.pending.add(future);
            }
        }

        synchronized List<CompletableFuture<Boolean>> drainPending() {
            List<CompletableFuture<Boolean>> result = new ArrayList<>(this.pending);
            this.pending.clear();
            return result;
        }

        int getEntityCount() {
            return this.entities.get();
        }

        int getItemCount() {
            return this.items.get();
        }

        int getBlockCount() {
            return this.blocks.get();
        }

        void addChunkCounts(RollbackCounters counters) {
            this.items.addAndGet(counters.getItems());
            this.blocks.addAndGet(counters.getBlocks());
            this.entities.addAndGet(counters.getEntities());
        }

        void setLegacyKillData(Map<Integer, List<Object>> legacyKillData) {
            this.legacyKillData = legacyKillData;
        }

        List<Object> getLegacyKillData(int id) {
            return this.legacyKillData.getOrDefault(id, Collections.emptyList());
        }

        void addEntityCount() {
            this.entities.incrementAndGet();
        }

        void addBlockCount() {
            this.blocks.incrementAndGet();
        }

        String actor() {
            return this.userString;
        }

        void addItemCount(int count) {
            this.items.addAndGet(count);
        }

        boolean completeDirectTransitions() {
            for (EntitySpawnRollbackHandler.NoWorldTransition transition : this.directTransitions) {
                if (this.isCancelled() || !this.transition(transition)) {
                    return false;
                }
            }

            this.directTransitions.clear();
            return true;
        }

        boolean isCancelled() {
            if (!this.cancelled.get() && this.preview == 0 && Consumer.isPersistenceHalted()) {
                this.reportFailure("Database persistence is halted", null);
                return true;
            } else {
                return this.cancelled.get();
            }
        }

        void reportFailure(String reason, EntitySpawnRollbackHandler.Work value) {
            this.reportFailure(reason, value, null);
        }

        void reportFailure(String reason, EntitySpawnRollbackHandler.Work value, Throwable failure) {
            StringBuilder details = new StringBuilder("user: ")
                .append(this.userString)
                .append(", operation: ")
                .append(this.rollbackType == 0 ? "rollback" : "restore");
            if (value != null) {
                details.append(", work: ").append(value.operation).append(", block rowid: ").append(value.blockRowId);
                if (value.record != null) {
                    details.append(", tracking rowid: ").append(value.record.getRowId()).append(", entity: ").append(value.record.getUuid());
                }

                Location location = value.getLocation();
                if (location != null) {
                    details.append(", location: ")
                        .append(location.getWorld() == null ? "unknown" : location.getWorld().getName())
                        .append(' ')
                        .append(location.getBlockX())
                        .append(' ')
                        .append(location.getBlockY())
                        .append(' ')
                        .append(location.getBlockZ());
                }
            }

            this.diagnostics.reportDetails(reason, details.toString(), failure);
        }

        void cancel() {
            this.cancelled.set(true);
        }

        private synchronized boolean claimTransactionWork(Runnable queuedStarter, CompletableFuture<Boolean> completion) {
            if (!this.transactionWorkActive) {
                this.transactionWorkActive = true;
                return true;
            } else {
                this.transactionWaiters.addLast(new EntitySpawnRollbackHandler.TransactionWork(queuedStarter, completion));
                return false;
            }
        }

        private void completeTransactionWork() {
            synchronized (this) {
                if (this.transactionWorkAdvancing) {
                    return;
                }

                this.transactionWorkAdvancing = true;
            }

            while (true) {
                EntitySpawnRollbackHandler.TransactionWork next;
                synchronized (this) {
                    next = this.transactionWaiters.pollFirst();
                    if (next == null) {
                        this.transactionWorkActive = false;
                        this.transactionWorkAdvancing = false;
                        return;
                    }
                }

                try {
                    next.starter.run();
                } catch (Exception e) {
                    this.cancel();
                    ErrorReporter.report(e);
                    next.completion.complete(false);
                }

                synchronized (this) {
                    if (!next.completion.isDone()) {
                        this.transactionWorkAdvancing = false;
                        return;
                    }
                }
            }
        }

        synchronized boolean beginMutation() {
            if (this.isCancelled()) {
                return false;
            }

            this.activeMutations++;
            return true;
        }

        synchronized void endMutation() {
            this.activeMutations--;
            this.notifyAll();
        }

        private synchronized void cancelAndAwaitMutations() {
            this.cancelled.set(true);
            boolean interrupted = false;

            while (this.activeMutations > 0) {
                try {
                    this.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }

            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private boolean isWithinRadius(Location location) {
            if (this.radius == null) {
                return true;
            } else if (location == null
                || location.getWorld() == null
                || this.radiusWorldId == null
                || !this.radiusWorldId.equals(location.getWorld().getUID())) {
                return false;
            } else {
                return location.getBlockX() >= this.radius[1]
                        && location.getBlockX() <= this.radius[2]
                        && location.getBlockZ() >= this.radius[5]
                        && location.getBlockZ() <= this.radius[6]
                    ? this.radius[3] == null || this.radius[4] == null || location.getBlockY() >= this.radius[3] && location.getBlockY() <= this.radius[4]
                    : false;
            }
        }

        private boolean complete(EntitySpawnRollbackHandler.Work value, int count) {
            if (!value.complete.compareAndSet(false, true)) {
                return true;
            }

            this.releaseClaim(value.record.getRowId());
            this.entities.addAndGet(count);
            return true;
        }

        private boolean completePreview(EntitySpawnRollbackHandler.Work value, int count) {
            if (!value.complete.compareAndSet(false, true)) {
                return true;
            }

            this.releaseClaim(value.record.getRowId());
            this.entities.addAndGet(count);
            return true;
        }

        private boolean transition(EntitySpawnRollbackHandler.Work value, EntitySpawnData data, int count) {
            if (!value.complete.compareAndSet(false, true)) {
                return true;
            }

            try {
                this.publishTransition(data, value.appliedTransactions);
                if (this.snapshotBuilder != null && this.preview == 0) {
                    if (value.blockRowId > 0L) {
                        this.snapshotBuilder.record(0, value.blockRowId, value.blockRowTime);
                    }

                    if (value.killBlockRowId > 0L) {
                        this.snapshotBuilder.record(0, value.killBlockRowId, value.killBlockRowTime);
                    }

                    this.snapshotBuilder.recordRows(5, value.appliedTransactions);
                }

                this.claimedRows.remove(value.record.getRowId());
                this.items.addAndGet(value.appliedItemCount);
                this.entities.addAndGet(count);
                return true;
            } catch (Exception e) {
                this.releaseClaim(value.record.getRowId());
                this.cancel();
                this.reportFailure("Entity rollback transition failed", value, e);
                return false;
            }
        }

        private boolean containerTransition(EntitySpawnRollbackHandler.Work value) {
            if (!value.complete.compareAndSet(false, true)) {
                return true;
            }

            try {
                this.publishTransition(EntitySpawnData.releaseClaim(value.record.getRowId()), value.appliedTransactions);
                if (this.snapshotBuilder != null && this.preview == 0) {
                    this.snapshotBuilder.recordRows(5, value.appliedTransactions);
                }

                this.claimedRows.remove(value.record.getRowId());
                this.items.addAndGet(value.appliedItemCount);
                return true;
            } catch (Exception e) {
                this.releaseClaim(value.record.getRowId());
                this.cancel();
                this.reportFailure("Entity container rollback transition failed", value, e);
                return false;
            }
        }

        private boolean transition(EntitySpawnRollbackHandler.NoWorldTransition value) {
            if (this.preview > 0) {
                this.entities.addAndGet(value.count);
                return true;
            }

            try {
                this.publishTransition(value.data, value.transactions);
                if (this.snapshotBuilder != null) {
                    if (value.data.getBlockRowId() > 0L) {
                        this.snapshotBuilder.record(0, value.data.getBlockRowId(), value.blockRowTime);
                    }

                    if (value.data.getPairedBlockRowId() > 0L) {
                        this.snapshotBuilder.record(0, value.data.getPairedBlockRowId(), value.pairedBlockRowTime);
                    }

                    this.snapshotBuilder.recordRows(5, value.transactions);
                }

                this.claimedRows.remove(value.trackingRowId);
                this.entities.addAndGet(value.count);
                return true;
            } catch (Exception e) {
                this.releaseClaim(value.trackingRowId);
                this.cancel();
                this.reportFailure("Direct entity rollback transition failed", null, e);
                return false;
            }
        }

        private void publishTransition(EntitySpawnData transition, List<Object[]> rows) {
            if (rows.isEmpty()) {
                Queue.queueEntitySpawnUpdate(transition);
            } else {
                Queue.queueEntityContainerRollbackUpdate(this.userString, transition, rows, this.rollbackType, this.inventoryRollback);
            }
        }

        private void releaseClaim(int trackingRowId) {
            if (this.claimedRows.remove(trackingRowId)) {
                EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
            }
        }

        @Override
        public void close() {
            this.cancelAndAwaitMutations();

            for (Integer trackingRowId : new HashSet<>(this.claimedRows)) {
                this.releaseClaim(trackingRowId);
            }
        }
    }

    private static final class NoWorldTransition {
        private final int trackingRowId;
        private final EntitySpawnData data;
        private final long blockRowTime;
        private final long pairedBlockRowTime;
        private final int count;
        private final List<Object[]> transactions;

        private NoWorldTransition(int trackingRowId, EntitySpawnData data, long blockRowTime, long pairedBlockRowTime, int count, List<Object[]> transactions) {
            this.trackingRowId = trackingRowId;
            this.data = data;
            this.blockRowTime = blockRowTime;
            this.pairedBlockRowTime = pairedBlockRowTime;
            this.count = count;
            this.transactions = new ArrayList<>(transactions);
        }

        private static EntitySpawnRollbackHandler.NoWorldTransition compositeRestore(
            EntitySpawnRecord record, long spawnBlockRowId, long killBlockRowId, long spawnBlockRowTime, long killBlockRowTime, List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.NoWorldTransition(
                record.getRowId(),
                EntitySpawnData.compositeRestore(spawnBlockRowId, killBlockRowId, record.getRowId(), record.getKillRowId()),
                spawnBlockRowTime,
                killBlockRowTime,
                2,
                transactions
            );
        }

        private static EntitySpawnRollbackHandler.NoWorldTransition compositeRollback(
            EntitySpawnRecord record, long spawnBlockRowId, long killBlockRowId, long spawnBlockRowTime, long killBlockRowTime, Location location, byte[] state
        ) {
            return new EntitySpawnRollbackHandler.NoWorldTransition(
                record.getRowId(),
                EntitySpawnData.compositeRollback(spawnBlockRowId, killBlockRowId, record.getRowId(), record.getKillRowId(), location, state),
                spawnBlockRowTime,
                killBlockRowTime,
                2,
                Collections.emptyList()
            );
        }
    }

    private static final class TransactionBudget {
        private final int mutations;
        private final long nanos;

        private TransactionBudget(int mutations, long nanos) {
            this.mutations = mutations;
            this.nanos = nanos;
        }
    }

    private enum TransactionStep {
        COMPLETE,
        PENDING,
        FAILED;
    }

    private static final class TransactionWork {
        private final Runnable starter;
        private final CompletableFuture<Boolean> completion;

        private TransactionWork(Runnable starter, CompletableFuture<Boolean> completion) {
            this.starter = starter;
            this.completion = completion;
        }
    }

    static final class Work {
        private final long blockRowId;
        private final long killBlockRowId;
        private final long blockRowTime;
        private final long killBlockRowTime;
        private final int killRowId;
        private final EntitySpawnRecord record;
        private final EntitySpawnRollbackHandler.WorkOperation operation;
        private final EntityType type;
        private final List<Object> killData;
        private final List<Object[]> transactions;
        private final List<Object[]> appliedTransactions = new ArrayList<>();
        private final AtomicBoolean complete = new AtomicBoolean();
        private final AtomicInteger locationRetries = new AtomicInteger();
        private int transactionIndex;
        private int appliedItemCount;
        private int inventoryMaxStackSize;
        private boolean transactionContentsApplied;
        private ItemStack[] originalTransactionContents;
        private ItemStack[] transactionContents;
        private volatile Location location;

        private Work(
            long blockRowId,
            long killBlockRowId,
            long blockRowTime,
            long killBlockRowTime,
            int killRowId,
            EntitySpawnRecord record,
            EntitySpawnRollbackHandler.WorkOperation operation,
            EntityType type,
            Location location,
            List<Object> killData,
            List<Object[]> transactions
        ) {
            this.blockRowId = blockRowId;
            this.killBlockRowId = killBlockRowId;
            this.blockRowTime = blockRowTime;
            this.killBlockRowTime = killBlockRowTime;
            this.killRowId = killRowId;
            this.record = record;
            this.operation = operation;
            this.type = type;
            this.location = location == null ? null : location.clone();
            this.killData = killData;
            this.transactions = new ArrayList<>(transactions);
        }

        private static EntitySpawnRollbackHandler.Work spawnRemoval(
            long blockRowId, long blockRowTime, EntitySpawnRecord record, Location location, List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.Work(
                blockRowId, 0L, blockRowTime, -1L, 0, record, EntitySpawnRollbackHandler.WorkOperation.SPAWN_ROLLBACK, null, location, null, transactions
            );
        }

        private static EntitySpawnRollbackHandler.Work spawnRestore(
            long blockRowId, long blockRowTime, EntitySpawnRecord record, EntityType type, Location location, List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.Work(
                blockRowId, 0L, blockRowTime, -1L, 0, record, EntitySpawnRollbackHandler.WorkOperation.SPAWN_RESTORE, type, location, null, transactions
            );
        }

        private static EntitySpawnRollbackHandler.Work killRollback(
            long blockRowId,
            long blockRowTime,
            int killRowId,
            EntitySpawnRecord record,
            EntityType type,
            Location location,
            List<Object> killData,
            List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.Work(
                blockRowId,
                0L,
                blockRowTime,
                -1L,
                killRowId,
                record,
                EntitySpawnRollbackHandler.WorkOperation.KILL_ROLLBACK,
                type,
                location,
                killData,
                transactions
            );
        }

        private static EntitySpawnRollbackHandler.Work killRestore(
            long blockRowId, long blockRowTime, int killRowId, EntitySpawnRecord record, Location location, List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.Work(
                blockRowId, 0L, blockRowTime, -1L, killRowId, record, EntitySpawnRollbackHandler.WorkOperation.KILL_RESTORE, null, location, null, transactions
            );
        }

        private static EntitySpawnRollbackHandler.Work compositeRollback(
            long spawnBlockRowId,
            long killBlockRowId,
            long spawnBlockRowTime,
            long killBlockRowTime,
            int killRowId,
            EntitySpawnRecord record,
            EntityType type,
            Location location,
            List<Object> killData,
            List<Object[]> transactions
        ) {
            return new EntitySpawnRollbackHandler.Work(
                spawnBlockRowId,
                killBlockRowId,
                spawnBlockRowTime,
                killBlockRowTime,
                killRowId,
                record,
                EntitySpawnRollbackHandler.WorkOperation.COMPOSITE_ROLLBACK,
                type,
                location,
                killData,
                transactions
            );
        }

        private static EntitySpawnRollbackHandler.Work container(EntitySpawnRecord record, Location location, List<Object[]> transactions, int rollbackType) {
            EntitySpawnRollbackHandler.WorkOperation operation = rollbackType == 0
                ? EntitySpawnRollbackHandler.WorkOperation.CONTAINER_ROLLBACK
                : EntitySpawnRollbackHandler.WorkOperation.CONTAINER_RESTORE;
            return new EntitySpawnRollbackHandler.Work(0L, 0L, -1L, -1L, 0, record, operation, null, location, null, transactions);
        }

        private void initializeTransactionContents(Inventory inventory) {
            if (this.transactionContents == null) {
                this.originalTransactionContents = ItemUtils.getContainerState(inventory.getStorageContents());
                this.transactionContents = ItemUtils.getContainerState(this.originalTransactionContents);
                this.inventoryMaxStackSize = inventory.getMaxStackSize();
            }
        }

        private void commitTransactionContents(Inventory inventory) {
            if (this.appliedItemCount > 0) {
                inventory.setStorageContents(ItemUtils.getContainerState(this.transactionContents));
            }

            this.transactionContentsApplied = true;
        }

        private boolean initializeCreatedTransactionContents() {
            if (this.transactionContents != null) {
                return true;
            }

            List<Object> state = this.record.getState();
            if (this.operation == EntitySpawnRollbackHandler.WorkOperation.KILL_ROLLBACK
                || this.operation == EntitySpawnRollbackHandler.WorkOperation.COMPOSITE_ROLLBACK) {
                if (this.killData == null || this.killData.size() <= 2 || !(this.killData.get(2) instanceof List)) {
                    return false;
                }

                List<Object> killState = (List<Object>)this.killData.get(2);
                state = killState;
            }

            ItemStack[] contents = EntitySpawnTracking.deserializeInventoryState(state);
            if (contents == null) {
                return false;
            }

            this.originalTransactionContents = ItemUtils.getContainerState(contents);
            this.transactionContents = ItemUtils.getContainerState(contents);
            this.inventoryMaxStackSize = 64;
            return true;
        }

        Location getLocation() {
            Location value = this.location;
            return value == null ? null : value.clone();
        }

        private boolean isComplete() {
            return this.complete.get();
        }
    }

    private enum WorkOperation {
        SPAWN_ROLLBACK(false, true),
        SPAWN_RESTORE(true, true),
        KILL_ROLLBACK(true, false),
        KILL_RESTORE(false, false),
        COMPOSITE_ROLLBACK(true, false),
        CONTAINER_ROLLBACK(false, true),
        CONTAINER_RESTORE(false, true);

        private final boolean createsEntity;
        private final boolean currentRadius;

        WorkOperation(boolean createsEntity, boolean currentRadius) {
            this.createsEntity = createsEntity;
            this.currentRadius = currentRadius;
        }

        private boolean createsEntity() {
            return this.createsEntity;
        }

        private boolean isContainerOnly() {
            return this == CONTAINER_ROLLBACK || this == CONTAINER_RESTORE;
        }

        private boolean enforcesCurrentRadius() {
            return this.currentRadius;
        }
    }
}
