package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.PendingBlockChange;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.rollback.RollbackRowSnapshot.Builder;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.Teleport;
import net.coreprotect.utility.entity.EntityUtil;
import net.coreprotect.utility.entity.HangingUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.RedstoneWire;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class RollbackProcessor extends Queue {
    private static void normalizeRollbackBlockData(BlockData blockData) {
        if (blockData instanceof Powerable && blockData.getMaterial() == Material.NOTE_BLOCK) {
            ((Powerable)blockData).setPowered(false);
        }
    }

    private static boolean isEntityPlacementMaterial(Material material) {
        return BukkitAdapter.ADAPTER.isItemFrame(material)
            || material == Material.PAINTING
            || material == Material.ARMOR_STAND
            || material == Material.END_CRYSTAL;
    }

    public static boolean processChunk(
        int finalChunkX,
        int finalChunkZ,
        long chunkKey,
        ArrayList<Object[]> blockList,
        ArrayList<Object[]> itemList,
        int rollbackType,
        int preview,
        String finalUserString,
        Player finalUser,
        World bukkitRollbackWorld,
        boolean inventoryRollback,
        RollbackBlockDataCache blockDataCache,
        EntitySpawnRollbackHandler.Context inventoryContext,
        RollbackCounters counters
    ) {
        return processChunk(
            finalChunkX,
            finalChunkZ,
            chunkKey,
            blockList,
            itemList,
            rollbackType,
            preview,
            finalUserString,
            finalUser,
            bukkitRollbackWorld,
            inventoryRollback,
            blockDataCache,
            inventoryContext,
            counters,
            null,
            null
        );
    }

    static boolean processChunk(
        int finalChunkX,
        int finalChunkZ,
        long chunkKey,
        ArrayList<Object[]> blockList,
        ArrayList<Object[]> itemList,
        int rollbackType,
        int preview,
        String finalUserString,
        Player finalUser,
        World bukkitRollbackWorld,
        boolean inventoryRollback,
        RollbackBlockDataCache blockDataCache,
        EntitySpawnRollbackHandler.Context inventoryContext,
        RollbackCounters counters,
        Builder snapshotBuilder,
        RollbackDiagnostics diagnostics
    ) {
        RollbackProcessor.ChunkBlockChanges chunkChanges = new RollbackProcessor.ChunkBlockChanges();

        try {
            if (preview > 0 && finalUser == null) {
                return true;
            }

            boolean clearInventories = Config.getGlobal().ROLLBACK_ITEMS;
            ArrayList<Object[]> data = blockList != null ? blockList : new ArrayList<>();
            ArrayList<Object[]> itemData = itemList != null ? itemList : new ArrayList<>();
            loadChunk(bukkitRollbackWorld, finalChunkX, finalChunkZ, inventoryRollback);
            if (!data.isEmpty() && (Integer)data.get(0)[8] == 10) {
                if (preview == 0) {
                    RollbackSignHandler.processChunk(bukkitRollbackWorld, data, rollbackType, finalUserString, counters, snapshotBuilder);
                }

                data.clear();
            }

            for (Object[] row : data) {
                int rowX = (Integer)row[3];
                int rowY = (Integer)row[4];
                int rowZ = (Integer)row[5];
                int rowTypeRaw = (Integer)row[6];
                int rowData = (Integer)row[7];
                int rowAction = (Integer)row[8];
                int rowRolledBack = MaterialUtils.rolledBack((Integer)row[9], false);
                int rowWorldId = (Integer)row[10];
                byte[] rowMeta = (byte[])row[12];
                byte[] rowBlockData = (byte[])row[13];
                String blockDataString = BlockUtils.byteDataToString(rowBlockData, rowTypeRaw);
                Material rowType = MaterialUtils.getType(rowTypeRaw);
                List<Object> meta = null;
                if (rowMeta != null) {
                    meta = RollbackUtil.deserializeMetadata(rowMeta);
                }

                BlockData blockData = blockDataCache.getParsedBlockData(blockDataString);
                BlockData rawBlockData = null;
                if (blockData != null) {
                    rawBlockData = blockData.clone();
                }

                if (rawBlockData == null) {
                    rawBlockData = blockDataCache.getDefaultBlockData(rowTypeRaw);
                }

                if (rowType == Material.NOTE_BLOCK) {
                    normalizeRollbackBlockData(blockData);
                    normalizeRollbackBlockData(rawBlockData);
                }

                String rowUser = ConfigHandler.playerIdCacheReversed.getOrDefault((Integer)row[2], "");
                int oldTypeRaw = rowTypeRaw;
                Material oldTypeMaterial = MaterialUtils.getType(oldTypeRaw);
                if (rowAction == 1 && rollbackType == 0) {
                    rowType = Material.AIR;
                    blockData = null;
                    rowTypeRaw = 0;
                } else if (rowAction == 0 && rollbackType == 1) {
                    rowType = Material.AIR;
                    blockData = null;
                    rowTypeRaw = 0;
                } else if (rowAction == 4 && rollbackType == 0) {
                    rowType = null;
                    rowTypeRaw = 0;
                } else if (rowAction == 3 && rollbackType == 1) {
                    rowType = null;
                    rowTypeRaw = 0;
                }

                if (preview > 0) {
                    if (rowAction == 3) {
                        counters.addEntities(1);
                    } else if (rowAction != 13 && !isEntityPlacementMaterial(oldTypeMaterial) && !isEntityPlacementMaterial(rowType)) {
                        Block block = bukkitRollbackWorld.getBlockAt(rowX, rowY, rowZ);
                        if (preview == 2) {
                            BlockUtils.prepareTypeAndData(chunkChanges, block, block.getType(), block.getBlockData(), true);
                        } else {
                            BlockUtils.prepareTypeAndData(chunkChanges, block, rowType, blockData, true);
                        }

                        counters.addBlocks(1);
                    }
                } else if (rowAction == 3 && rollbackType == 0 && inventoryContext != null) {
                    if (rowRolledBack == 0) {
                        restoreLegacyKill(inventoryContext, bukkitRollbackWorld, row);
                    }
                } else if (rowAction == 3) {
                    AtomicBoolean removalStarted = new AtomicBoolean();
                    int entities = RollbackEntityHandler.processEntity(
                        bukkitRollbackWorld,
                        oldTypeRaw,
                        rowTypeRaw,
                        rowData,
                        rowAction,
                        rowRolledBack,
                        rowX,
                        rowY,
                        rowZ,
                        rowWorldId,
                        rowUser,
                        inventoryContext == null ? null : () -> beginDeferredMutation(inventoryContext, removalStarted),
                        inventoryContext == null
                            ? null
                            : removal -> publishDeferredChange(inventoryContext, removalStarted, removal, row, rollbackType, false, true)
                    );
                    counters.addEntities(entities);
                    if (entities > 0) {
                        chunkChanges.recordReplay(null, row, RollbackBlockHandler.BlockReplayResult.APPLIED, true);
                    }
                } else {
                    Block block = bukkitRollbackWorld.getBlockAt(rowX, rowY, rowZ);
                    boolean changeBlock = true;
                    boolean countBlock = true;
                    Material changeType = block.getType();
                    BlockData changeBlockData = block.getBlockData();
                    PendingBlockChange pendingChange = chunkChanges.get(block);
                    BlockData pendingChangeData = pendingChange != null ? pendingChange.blockData() : null;
                    Material pendingChangeType = changeType;
                    if (pendingChangeData != null) {
                        pendingChangeType = pendingChangeData.getMaterial();
                    } else {
                        pendingChangeData = changeBlockData;
                    }

                    if (rowRolledBack == 1 && rollbackType == 0) {
                        countBlock = false;
                    }

                    if (rowType == pendingChangeType && !isEntityPlacementMaterial(oldTypeMaterial)) {
                        BlockData checkData = rowType == Material.AIR ? blockData : rawBlockData;
                        if (checkData != null) {
                            if ((
                                    checkData.getAsString().equals(pendingChangeData.getAsString())
                                        || checkData instanceof MultipleFacing
                                        || checkData instanceof Stairs
                                        || checkData instanceof RedstoneWire
                                )
                                && rowType != Material.CHEST
                                && rowType != Material.TRAPPED_CHEST
                                && !BukkitAdapter.ADAPTER.isCopperChest(rowType)) {
                                changeBlock = false;
                            }
                        } else if (rowType == Material.AIR) {
                            changeBlock = false;
                        }

                        countBlock = false;
                    } else if (pendingChangeType != Material.AIR && pendingChangeType != Material.CAVE_AIR) {
                        countBlock = true;
                    }

                    if (pendingChangeType == Material.WATER
                        && rowType != Material.AIR
                        && rowType != Material.CAVE_AIR
                        && blockData != null
                        && blockData instanceof Waterlogged
                        && Material.WATER.createBlockData().equals(pendingChangeData)) {
                        Waterlogged waterlogged = (Waterlogged)blockData;
                        waterlogged.setWaterlogged(true);
                    }

                    RollbackBlockHandler.BlockReplayResult result = RollbackBlockHandler.processBlockChange(
                        bukkitRollbackWorld,
                        block,
                        row,
                        rollbackType,
                        clearInventories,
                        chunkChanges,
                        countBlock,
                        oldTypeMaterial,
                        pendingChangeType,
                        pendingChangeData,
                        counters,
                        rawBlockData,
                        changeType,
                        changeBlock,
                        changeBlockData,
                        meta != null ? new ArrayList<>(meta) : null,
                        blockData,
                        rowUser,
                        rowType,
                        rowX,
                        rowY,
                        rowZ,
                        rowTypeRaw,
                        rowData,
                        rowAction,
                        rowWorldId,
                        blockDataString,
                        inventoryContext
                    );
                    boolean markApplied = result.applied() && oldTypeMaterial != null && rowType != null && rowRolledBack == rollbackType;
                    chunkChanges.recordReplay(block, row, result, markApplied);
                }
            }

            data.clear();
            RollbackProcessor.ChunkBlockChanges var53 = chunkChanges;
            RollbackBlockHandler.applyBlockChanges(chunkChanges, preview, finalUser, x$0 -> var53.confirmPendingWrite(x$0));
            chunkChanges.publishAppliedRows(finalUserString, rollbackType, counters, snapshotBuilder);
            if (preview > 0) {
                return true;
            }

            if (inventoryRollback) {
                processInventoryRows(itemData, rollbackType, finalUserString, inventoryContext, counters, snapshotBuilder, diagnostics);
            } else {
                counters.addItems(
                    replayContainerRows(
                        bukkitRollbackWorld,
                        null,
                        itemData,
                        rollbackType,
                        finalUserString,
                        () -> inventoryContext != null && inventoryContext.isCancelled(),
                        snapshotBuilder
                    )
                );
            }

            itemData.clear();
            if (!inventoryRollback) {
                for (Entity entity : bukkitRollbackWorld.getChunkAt(finalChunkX, finalChunkZ).getEntities()) {
                    if (entity instanceof Player) {
                        Player player = (Player)entity;
                        if (PaperAdapter.ADAPTER == null || PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player)) {
                            Scheduler.runTask(
                                CoreProtect.getInstance(),
                                () -> {
                                    Location currentLocation = player.getLocation();
                                    if (bukkitRollbackWorld.equals(currentLocation.getWorld())
                                        && currentLocation.getBlockX() >> 4 == finalChunkX
                                        && currentLocation.getBlockZ() >> 4 == finalChunkZ) {
                                        Teleport.performSafeTeleport(player, currentLocation, false);
                                    }
                                },
                                player
                            );
                        }
                    }
                }
            }

            return true;
        } catch (Exception e) {
            try {
                chunkChanges.publishAppliedRows(finalUserString, rollbackType, counters, snapshotBuilder);
            } catch (Exception publicationFailure) {
                e.addSuppressed(publicationFailure);
            }

            if (diagnostics != null) {
                diagnostics.report("Chunk rollback processing failed", bukkitRollbackWorld, finalChunkX << 4, 0, finalChunkZ << 4, e);
            } else {
                ErrorReporter.report(e);
            }

            return false;
        }
    }

    static void restoreLegacyKill(EntitySpawnRollbackHandler.Context context, World world, Object[] row) {
        int storedTypeId = (Integer)row[6];
        int dataId = (Integer)row[7];
        List<Object> data = context.getLegacyKillData(dataId);
        EntityType type = EntitySpawnTracking.resolveKillType(storedTypeId, data);
        if (type != null && type != EntityType.UNKNOWN && !context.isCancelled()) {
            Location location = new Location(world, ((Integer)row[3]).intValue(), ((Integer)row[4]).intValue(), ((Integer)row[5]).intValue());
            AtomicBoolean started = new AtomicBoolean();
            CompletableFuture<Boolean> restored = EntityUtil.restoreLegacyEntity(
                    location, type, data, storedTypeId, () -> beginDeferredMutation(context, started)
                )
                .thenApply(entity -> entity != null);
            publishDeferredChange(context, started, restored, row, 0, false, true);
        }
    }

    static boolean beginDeferredMutation(EntitySpawnRollbackHandler.Context context, AtomicBoolean started) {
        if (!context.beginMutation()) {
            return false;
        }

        started.set(true);
        return true;
    }

    static void publishDeferredChange(
        EntitySpawnRollbackHandler.Context context,
        AtomicBoolean started,
        CompletableFuture<Boolean> change,
        Object[] row,
        int rollbackType,
        boolean countBlock,
        boolean countEntity
    ) {
        CompletableFuture<Boolean> publication = change.handle((applied, error) -> {
            try {
                if (error != null) {
                    context.reportFailure("Deferred rollback change did not finish", null, error);
                    return false;
                }

                if (applied) {
                    Queue.queueRollbackUpdate(context.actor(), null, List.<Object[]>of(row), 7, rollbackType);
                    context.recordSnapshotRow(0, row);
                    if (countBlock) {
                        context.addBlockCount();
                    }

                    if (countEntity) {
                        context.addEntityCount();
                    }
                }

                return true;
            } finally {
                if (started.get()) {
                    context.endMutation();
                }
            }
        });
        context.addPending(publication);
    }

    public static int replayContainerRows(World world, Block inspectedBlock, List<Object[]> rows, int rollbackType, String actor, BooleanSupplier cancelled) {
        return replayContainerRows(world, inspectedBlock, rows, rollbackType, actor, cancelled, null);
    }

    public static int replayContainerRows(
        World world, Block inspectedBlock, List<Object[]> rows, int rollbackType, String actor, BooleanSupplier cancelled, Builder snapshotBuilder
    ) {
        if (rows != null && !rows.isEmpty() && (cancelled == null || !cancelled.getAsBoolean())) {
            Map<RollbackProcessor.ContainerTargetKey, RollbackProcessor.TargetBucket> targets = new LinkedHashMap<>();

            for (Object[] row : rows) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return 0;
                }

                int rowAction = (Integer)row[8];
                int rowAmount = (Integer)row[11];
                Material material = MaterialUtils.getType((Integer)row[6]);
                if (material != null && rowAmount > 0 && rowAction >= 0 && rowAction <= 1 && MaterialUtils.rolledBack((Integer)row[9], false) == rollbackType) {
                    byte[] rawMeta = (byte[])row[12];
                    RollbackUtil.ContainerItem decoded = RollbackUtil.decodeContainerItem(new ItemStack(material, 1), rawMeta);
                    if ((!decoded.armorStand() || decoded.slot() >= 0 && decoded.slot() <= 5)
                        && (decoded.faceData().isEmpty() || HangingUtil.parseFrameFace(decoded.faceData()) != null)) {
                        boolean useInspectedBlock = inspectedBlock != null;
                        int x = useInspectedBlock ? 0 : (Integer)row[3];
                        int y = useInspectedBlock ? 0 : (Integer)row[4];
                        int z = useInspectedBlock ? 0 : (Integer)row[5];
                        RollbackProcessor.ContainerTargetKey targetKey = new RollbackProcessor.ContainerTargetKey(
                            useInspectedBlock, x, y, z, decoded.armorStand(), decoded.faceData()
                        );
                        RollbackProcessor.TargetBucket bucket = targets.computeIfAbsent(targetKey, key -> new RollbackProcessor.TargetBucket(key, decoded));
                        int itemSlot = decoded.armorStand() ? decoded.slot() : 0;
                        RollbackProcessor.ContainerItemKey itemKey = new RollbackProcessor.ContainerItemKey(material, itemSlot, rawMeta, decoded.stack());
                        RollbackProcessor.ItemDeltaAccumulator accumulator = bucket.items.get(itemKey);
                        if (accumulator == null) {
                            accumulator = new RollbackProcessor.ItemDeltaAccumulator(material, rawMeta);
                            bucket.items.put(itemKey, accumulator);
                        }

                        long delta = rowAction == rollbackType ? rowAmount : -rowAmount;
                        accumulator.netDelta += delta;
                        accumulator.rows.add(row);
                    }
                }
            }

            if (targets.isEmpty()) {
                return 0;
            }

            List<Object[]> applied = new ArrayList<>();
            int modified = 0;

            try {
                boolean aborted = false;

                for (RollbackProcessor.TargetBucket bucket : targets.values()) {
                    if (aborted || cancelled != null && cancelled.getAsBoolean()) {
                        break;
                    }

                    List<RollbackProcessor.ItemDeltaAccumulator> removals = new ArrayList<>();
                    List<RollbackProcessor.ItemDeltaAccumulator> additions = new ArrayList<>();
                    List<Object[]> netZeroRows = new ArrayList<>();

                    for (RollbackProcessor.ItemDeltaAccumulator accumulator : bucket.items.values()) {
                        if (accumulator.netDelta < 0L) {
                            removals.add(accumulator);
                        } else if (accumulator.netDelta > 0L) {
                            additions.add(accumulator);
                        } else {
                            netZeroRows.addAll(accumulator.rows);
                        }
                    }

                    if (!removals.isEmpty() || !additions.isEmpty()) {
                        Block block = inspectedBlock != null ? inspectedBlock : world.getBlockAt(bucket.key.x, bucket.key.y, bucket.key.z);
                        RollbackUtil.ContainerTarget target = RollbackUtil.resolveContainer(block, bucket.sampleItem);
                        if (target != null) {
                            if (target.container() instanceof Inventory) {
                                InventoryChangeListener.flushPendingContainer((Inventory)target.container(), block.getLocation());
                            }

                            boolean anyApplied = false;

                            for (RollbackProcessor.ItemDeltaAccumulator removal : removals) {
                                if (cancelled != null && cancelled.getAsBoolean()) {
                                    aborted = true;
                                    break;
                                }

                                long absDelta = -removal.netDelta;
                                if (absDelta <= 2147483647L) {
                                    RollbackUtil.ContainerItem applyItem = RollbackUtil.decodeContainerItem(
                                        new ItemStack(removal.material, (int)absDelta), removal.sampleMeta
                                    );
                                    RollbackUtil.ContainerReplayResult result = RollbackUtil.replayContainerItems(
                                        target.type(), target.container(), applyItem.slot(), applyItem.stack(), 0
                                    );
                                    if (result.applied()) {
                                        anyApplied = true;
                                        applied.addAll(removal.rows);
                                        modified += result.modifiedAmount();
                                    }
                                }
                            }

                            for (RollbackProcessor.ItemDeltaAccumulator addition : additions) {
                                if (aborted || cancelled != null && cancelled.getAsBoolean()) {
                                    aborted = true;
                                    break;
                                }

                                long absDelta = addition.netDelta;
                                if (absDelta <= 2147483647L) {
                                    RollbackUtil.ContainerItem applyItem = RollbackUtil.decodeContainerItem(
                                        new ItemStack(addition.material, (int)absDelta), addition.sampleMeta
                                    );
                                    RollbackUtil.ContainerReplayResult result = RollbackUtil.replayContainerItems(
                                        target.type(), target.container(), applyItem.slot(), applyItem.stack(), 1
                                    );
                                    if (result.applied()) {
                                        anyApplied = true;
                                        applied.addAll(addition.rows);
                                        modified += result.modifiedAmount();
                                    }
                                }
                            }

                            if (anyApplied && !netZeroRows.isEmpty()) {
                                applied.addAll(netZeroRows);
                            }
                        }
                    }
                }
            } finally {
                if (!applied.isEmpty()) {
                    Queue.queueRollbackUpdate(actor, null, applied, 8, rollbackType);
                    if (snapshotBuilder != null) {
                        snapshotBuilder.recordRows(1, applied);
                    }
                }
            }

            return modified;
        } else {
            return 0;
        }
    }

    private static void processInventoryRows(
        List<Object[]> rows,
        int rollbackType,
        String actor,
        EntitySpawnRollbackHandler.Context context,
        RollbackCounters counters,
        Builder snapshotBuilder,
        RollbackDiagnostics diagnostics
    ) {
        Map<Player, List<RollbackProcessor.InventoryRow>> inventoryRows = new LinkedHashMap<>();

        for (Object[] row : rows) {
            if (MaterialUtils.rolledBack((Integer)row[9], true) == rollbackType && (Integer)row[11] > 0) {
                Material type = MaterialUtils.getType((Integer)row[6]);
                Material inventoryItem = type == null ? null : ItemUtils.inventoryItemFilter(type, (Integer)row[14] == 0);
                String rowUser = ConfigHandler.playerIdCacheReversed.get((Integer)row[2]);
                if (inventoryItem != null && rowUser != null) {
                    String uuid = ConfigHandler.uuidCache.get(rowUser.toLowerCase(Locale.ROOT));
                    Player player = uuid != null && !uuid.isEmpty() ? Bukkit.getServer().getPlayer(UUID.fromString(uuid)) : null;
                    if (player != null) {
                        inventoryRows.computeIfAbsent(player, key -> new ArrayList<>()).add(new RollbackProcessor.InventoryRow(row, inventoryItem));
                    }
                }
            }
        }

        for (Entry<Player, List<RollbackProcessor.InventoryRow>> playerRows : inventoryRows.entrySet()) {
            Player player = playerRows.getKey();
            if (ConfigHandler.isFolia && context != null) {
                scheduleInventoryRows(context, actor, player, playerRows.getValue(), rollbackType);
            } else {
                counters.addItems(applyInventoryRows(actor, player, playerRows.getValue(), rollbackType, context, snapshotBuilder));
            }
        }
    }

    private static int applyInventoryRows(
        String actor,
        Player player,
        List<RollbackProcessor.InventoryRow> rows,
        int rollbackType,
        EntitySpawnRollbackHandler.Context context,
        Builder snapshotBuilder
    ) {
        if (!player.isOnline()) {
            return 0;
        }

        List<Integer> sortSlots = new ArrayList<>();
        List<Object[]> applied = new ArrayList<>();
        int items = 0;

        try {
            for (RollbackProcessor.InventoryRow inventoryRow : rows) {
                if (context != null && context.isCancelled()) {
                    break;
                }

                RollbackUtil.ContainerReplayResult result = applyInventoryRow(player, inventoryRow.row, inventoryRow.item, rollbackType);
                if (result != null && result.applied()) {
                    int modifiedArmor = result.modifiedArmorSlot();
                    if (modifiedArmor > -1 && !sortSlots.contains(modifiedArmor)) {
                        sortSlots.add(modifiedArmor);
                    }

                    applied.add(inventoryRow.row);
                    items += result.modifiedAmount();
                }
            }

            if (!sortSlots.isEmpty()) {
                RollbackItemHandler.sortContainerItems(player.getInventory(), sortSlots);
            }
        } finally {
            publishInventoryRows(actor, applied, rollbackType, snapshotBuilder);
        }

        return items;
    }

    private static RollbackUtil.ContainerReplayResult applyInventoryRow(Player player, Object[] row, Material inventoryItem, int rollbackType) {
        int rowAction = (Integer)row[8];
        int inventoryAction = ItemTransactionActions.getInventoryActionId(rowAction);
        int action = rollbackType == 0 ? inventoryAction ^ 1 : inventoryAction;
        ItemStack itemstack = new ItemStack(inventoryItem, (Integer)row[11]);
        RollbackUtil.ContainerItem item = RollbackUtil.decodeContainerItem(itemstack, (byte[])row[12]);
        PlayerInventory inventory = player.getInventory();
        if (rowAction != 4 && rowAction != 5) {
            return RollbackUtil.replayContainerItems(null, inventory, item.slot(), item.stack(), action);
        }

        Inventory ender = player.getEnderChest();
        Inventory source = action == 1 ? ender : inventory;
        Inventory destination = action == 1 ? inventory : ender;
        ItemStack[] sourceContents = ItemUtils.getContainerState(source instanceof PlayerInventory ? source.getContents() : source.getStorageContents());
        RollbackUtil.ContainerReplayResult removed = RollbackUtil.replayContainerItems(null, source, item.slot(), item.stack(), 0);
        if (removed.applied() && removed.modifiedAmount() != 0) {
            RollbackUtil.ContainerReplayResult added = null;

            try {
                return RollbackUtil.replayContainerItems(null, destination, item.slot(), item.stack(), 1);
            } finally {
                if (added == null || !added.applied()) {
                    if (source instanceof PlayerInventory) {
                        source.setContents(sourceContents);
                    } else {
                        source.setStorageContents(sourceContents);
                    }
                }
            }
        } else {
            return null;
        }
    }

    private static void publishInventoryRows(String actor, List<Object[]> rows, int rollbackType, Builder snapshotBuilder) {
        Map<Integer, List<Object[]>> updates = new LinkedHashMap<>();

        for (Object[] row : rows) {
            updates.computeIfAbsent((Integer)row[14], key -> new ArrayList<>()).add(row);
        }

        for (Entry<Integer, List<Object[]>> update : updates.entrySet()) {
            int target = update.getKey();
            if (target == 3) {
                Queue.queueEntityContainerRollbackUpdate(actor, (Location)null, update.getValue(), rollbackType, true);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(5, update.getValue());
                }
            } else {
                int process;
                int snapshotTarget;
                if (target == 2) {
                    process = 27;
                    snapshotTarget = 2;
                } else if (target == 1) {
                    process = 28;
                    snapshotTarget = 3;
                } else {
                    process = 29;
                    snapshotTarget = 4;
                }

                Queue.queueRollbackUpdate(actor, null, update.getValue(), process, rollbackType);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(snapshotTarget, update.getValue());
                }
            }
        }
    }

    private static void scheduleInventoryRows(
        EntitySpawnRollbackHandler.Context context, String actor, Player player, List<RollbackProcessor.InventoryRow> rows, int rollbackType
    ) {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        Runnable task = () -> {
            if (!context.beginMutation()) {
                completion.complete(false);
            } else {
                boolean succeeded = false;

                try {
                    context.addItemCount(applyInventoryRows(actor, player, rows, rollbackType, context, context.snapshotBuilder()));
                    succeeded = true;
                } catch (Exception e) {
                    context.cancel();
                    context.reportFailure("Deferred player inventory rollback failed", null, e);
                } finally {
                    context.endMutation();
                    completion.complete(succeeded);
                }
            }
        };
        Runnable retired = () -> completion.complete(true);
        if (!PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), player, task, retired)) {
            retired.run();
        }

        context.addPending(completion);
    }

    private static void loadChunk(World world, int chunkX, int chunkZ, boolean inventoryRollback) {
        if (!inventoryRollback && world != null) {
            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                world.getChunkAt(chunkX, chunkZ);
            }
        }
    }

    private static final class ChunkBlockChanges extends LinkedHashMap<Block, PendingBlockChange> {
        private static final long serialVersionUID = 1L;
        private final Map<Block, RollbackProcessor.PendingWrite> pendingWrites = new HashMap<>();
        private final List<RollbackProcessor.PendingWrite> supersededWrites = new ArrayList<>();
        private final List<RollbackProcessor.ReplayedBlockRow> rows = new ArrayList<>();

        public PendingBlockChange remove(Object block) {
            RollbackProcessor.PendingWrite superseded = this.pendingWrites.remove(block);
            if (superseded != null) {
                this.supersededWrites.add(superseded);
            }

            return (PendingBlockChange)super.remove(block);
        }

        private void recordReplay(Block block, Object[] row, RollbackBlockHandler.BlockReplayResult result, boolean publishMarker) {
            if (result.applied()) {
                this.supersededWrites.forEach(writex -> writex.applied = true);
            }

            this.supersededWrites.clear();
            if (result.counted() || publishMarker) {
                RollbackProcessor.PendingWrite write = this.containsKey(block)
                    ? this.pendingWrites.computeIfAbsent(block, key -> new RollbackProcessor.PendingWrite())
                    : null;
                this.rows.add(new RollbackProcessor.ReplayedBlockRow(row, write, result.counted(), publishMarker));
            }
        }

        private void confirmPendingWrite(Block block) {
            RollbackProcessor.PendingWrite write = this.pendingWrites.remove(block);
            if (write != null) {
                write.applied = true;
            }
        }

        private void publishAppliedRows(String actor, int rollbackType, RollbackCounters counters, Builder snapshotBuilder) {
            if (!this.rows.isEmpty()) {
                List<Object[]> applied = new ArrayList<>();

                for (RollbackProcessor.ReplayedBlockRow replay : this.rows) {
                    if (replay.write == null || replay.write.applied) {
                        if (replay.counted) {
                            counters.addBlocks(1);
                        }

                        if (replay.publishMarker) {
                            applied.add(replay.row);
                        }
                    }
                }

                this.rows.clear();
                if (!applied.isEmpty()) {
                    RollbackProcessor.queueRollbackUpdate(actor, null, applied, 7, rollbackType);
                    if (snapshotBuilder != null) {
                        snapshotBuilder.recordRows(0, applied);
                    }
                }
            }
        }
    }

    private static final class ContainerItemKey {
        private static final byte[] EMPTY_META = new byte[0];
        private final Material material;
        private final int slot;
        private final byte[] normalizedMeta;
        private final ItemStack sampleStack;

        private ContainerItemKey(Material material, int slot, byte[] rawMeta, ItemStack sampleStack) {
            this.material = material;
            this.slot = slot;
            this.normalizedMeta = rawMeta != null && rawMeta.length != 0 ? rawMeta : EMPTY_META;
            this.sampleStack = sampleStack;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            } else if (!(obj instanceof RollbackProcessor.ContainerItemKey)) {
                return false;
            } else {
                RollbackProcessor.ContainerItemKey other = (RollbackProcessor.ContainerItemKey)obj;
                if (this.material != other.material || this.slot != other.slot) {
                    return false;
                } else {
                    return Arrays.equals(this.normalizedMeta, other.normalizedMeta)
                        ? true
                        : this.sampleStack != null && other.sampleStack != null && this.sampleStack.isSimilar(other.sampleStack);
                }
            }
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.material, this.slot);
        }
    }

    private static final class ContainerTargetKey {
        private final boolean useInspectedBlock;
        private final int x;
        private final int y;
        private final int z;
        private final boolean armorStand;
        private final String faceData;

        private ContainerTargetKey(boolean useInspectedBlock, int x, int y, int z, boolean armorStand, String faceData) {
            this.useInspectedBlock = useInspectedBlock;
            this.x = x;
            this.y = y;
            this.z = z;
            this.armorStand = armorStand;
            this.faceData = faceData == null ? "" : faceData;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof RollbackProcessor.ContainerTargetKey)) {
                return false;
            }

            RollbackProcessor.ContainerTargetKey other = (RollbackProcessor.ContainerTargetKey)obj;
            return this.useInspectedBlock == other.useInspectedBlock
                && this.x == other.x
                && this.y == other.y
                && this.z == other.z
                && this.armorStand == other.armorStand
                && this.faceData.equals(other.faceData);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.useInspectedBlock, this.x, this.y, this.z, this.armorStand, this.faceData);
        }
    }

    private static final class InventoryRow {
        private final Object[] row;
        private final Material item;

        private InventoryRow(Object[] row, Material item) {
            this.row = row;
            this.item = item;
        }
    }

    private static final class ItemDeltaAccumulator {
        private final Material material;
        private final byte[] sampleMeta;
        private final List<Object[]> rows = new ArrayList<>();
        private long netDelta;

        private ItemDeltaAccumulator(Material material, byte[] sampleMeta) {
            this.material = material;
            this.sampleMeta = sampleMeta;
        }
    }

    private static final class PendingWrite {
        private boolean applied;
    }

    private static final class ReplayedBlockRow {
        private final Object[] row;
        private final RollbackProcessor.PendingWrite write;
        private final boolean counted;
        private final boolean publishMarker;

        private ReplayedBlockRow(Object[] row, RollbackProcessor.PendingWrite write, boolean counted, boolean publishMarker) {
            this.row = row;
            this.write = write;
            this.counted = counted;
            this.publishMarker = publishMarker;
        }
    }

    private static final class TargetBucket {
        private final RollbackProcessor.ContainerTargetKey key;
        private final RollbackUtil.ContainerItem sampleItem;
        private final Map<RollbackProcessor.ContainerItemKey, RollbackProcessor.ItemDeltaAccumulator> items = new LinkedHashMap<>();

        private TargetBucket(RollbackProcessor.ContainerTargetKey key, RollbackUtil.ContainerItem sampleItem) {
            this.key = key;
            this.sampleItem = sampleItem;
        }
    }
}
