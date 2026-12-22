package net.coreprotect.listener.player;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.HopperTransactionUtils;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.Validate;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

public final class HopperPullListener {
    private static final Map<String, HopperPullListener.PendingPull> pendingPulls = new ConcurrentHashMap<>();

    private HopperPullListener() {
        throw new IllegalStateException("Listener class");
    }

    static void processHopperPull(Location location, String user, InventoryHolder sourceHolder, InventoryHolder destinationHolder, ItemStack item) {
        if (location != null && location.getWorld() != null && sourceHolder != null && destinationHolder != null && item != null && item.getAmount() > 0) {
            Inventory sourceInventory = sourceHolder.getInventory();
            Inventory destinationInventory = destinationHolder.getInventory();
            String loggingChestId = HopperTransactionUtils.getHopperPullId(location);
            Object[] lastAbort = ConfigHandler.hopperAbort.get(loggingChestId);
            ItemStack[] destinationContents = destinationInventory.getContents();
            if (lastAbort == null || !((Set)lastAbort[0]).contains(item) || !Arrays.equals(destinationContents, (ItemStack[])lastAbort[1])) {
                ItemStack[] destinationContainer = ItemUtils.getContainerState(destinationContents);
                ItemStack movedItem = item.clone();
                if (!ItemUtils.canAddContainer(destinationContainer, movedItem, destinationInventory.getMaxStackSize())) {
                    ConfigHandler.hopperAbort.put(loggingChestId, HopperTransactionUtils.createAbortState(lastAbort, destinationContainer, movedItem));
                } else {
                    ConfigHandler.hopperAbort.remove(loggingChestId);
                    String transactionId = HopperTransactionUtils.getTransactionId(location);
                    HopperTransactionUtils.recordItemRemoved(transactionId, movedItem);
                    boolean hopperTransactions = Config.getConfig(location.getWorld()).HOPPER_TRANSACTIONS;
                    if (hopperTransactions) {
                        if (Validate.isContainer(destinationHolder) && Validate.isHopper(destinationHolder)) {
                            Location destinationLocation = destinationInventory.getLocation();
                            if (destinationLocation == null) {
                                return;
                            }

                            HopperTransactionUtils.recordItemAdded(HopperTransactionUtils.getTransactionId(destinationLocation), movedItem);
                        }

                        if (Config.getConfig(location.getWorld()).CONTAINER_TRANSACTIONS) {
                            if (!Config.getConfig(location.getWorld()).HOPPER_FILTER_META || movedItem.hasItemMeta()) {
                                Material sourceType = InventoryChangeListener.resolveContainerType(sourceHolder);
                                HopperPullListener.PendingPull pending = pendingPulls.compute(
                                    transactionId,
                                    (key, current) -> {
                                        HopperPullListener.PendingPull value = current;
                                        if (value == null) {
                                            value = new HopperPullListener.PendingPull(
                                                sourceInventory, location.clone(), sourceType, sourceInventory.getMaxStackSize()
                                            );
                                        }

                                        value.accumulator.add(user, movedItem);
                                        return value;
                                    }
                                );
                                if (pending.scheduled.compareAndSet(false, true)) {
                                    Scheduler.runTask(CoreProtect.getInstance(), () -> capturePendingPull(transactionId, pending), pending.location);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    static void flushPendingPull(Location location, ItemStack[] checkpoint) {
        if (location != null && location.getWorld() != null && checkpoint != null) {
            String transactionId = HopperTransactionUtils.getTransactionId(location);
            HopperPullListener.PendingPull pending = pendingPulls.remove(transactionId);
            if (pending != null) {
                submitPendingPull(pending, checkpoint);
            }
        }
    }

    static void flushPendingPull(Location location) {
        flushPendingPull(location, (Inventory)null);
    }

    static void flushPendingPull(Location location, Inventory inventory) {
        if (location != null && location.getWorld() != null && ownedByCurrentRegion(location)) {
            String transactionId = HopperTransactionUtils.getTransactionId(location);
            HopperPullListener.PendingPull pending = pendingPulls.get(transactionId);
            if (pending != null) {
                Inventory checkpointInventory = inventory == null ? pending.inventory : inventory;
                ItemStack[] checkpoint = ItemUtils.getContainerState(checkpointInventory.getContents());
                if (pendingPulls.remove(transactionId, pending)) {
                    submitPendingPull(pending, checkpoint);
                }
            }
        }
    }

    static void flushPendingPullsForShutdown() {
        for (Entry<String, HopperPullListener.PendingPull> entry : pendingPulls.entrySet()) {
            HopperPullListener.PendingPull pending = entry.getValue();

            try {
                if (!ownedByCurrentRegion(pending.location)) {
                    pendingPulls.remove(entry.getKey(), pending);
                } else {
                    ItemStack[] checkpoint = ItemUtils.getContainerState(pending.inventory.getContents());
                    if (pendingPulls.remove(entry.getKey(), pending)) {
                        submitPendingPull(pending, checkpoint);
                    }
                }
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }

    private static boolean ownedByCurrentRegion(Location location) {
        return !ConfigHandler.isFolia
            || location.isWorldLoaded()
                && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    static int pendingLocations() {
        return pendingPulls.size();
    }

    static long pendingMoves() {
        long count = 0L;

        for (HopperPullListener.PendingPull pending : pendingPulls.values()) {
            count += pending.accumulator.moveCount();
        }

        return count;
    }

    private static void capturePendingPull(String transactionId, HopperPullListener.PendingPull pending) {
        if (pendingPulls.remove(transactionId, pending)) {
            ItemStack[] checkpoint = ItemUtils.getContainerState(pending.inventory.getContents());
            submitPendingPull(pending, checkpoint);
        }
    }

    private static void submitPendingPull(HopperPullListener.PendingPull pending, ItemStack[] checkpoint) {
        if (pending != null && checkpoint != null && !pending.accumulator.isEmpty()) {
            ContainerTransactionDispatcher.submit(
                pending.location, () -> pending.accumulator.replayBatched(checkpoint, pending.maxStackSize, (user, sourceBefore, sourceAfter) -> {
                    if (pending.sourceType == Material.CHEST) {
                        InventoryChangeListener.queueHopperInventoryChange(user, pending.location, sourceBefore, sourceAfter);
                    } else {
                        InventoryChangeListener.queueHopperInventoryChange(user, pending.location, pending.sourceType, sourceBefore, sourceAfter);
                    }
                })
            );
        }
    }

    private static final class PendingPull {
        private final Inventory inventory;
        private final Location location;
        private final Material sourceType;
        private final int maxStackSize;
        private final HopperPullAccumulator accumulator = new HopperPullAccumulator();
        private final AtomicBoolean scheduled = new AtomicBoolean(false);

        private PendingPull(Inventory inventory, Location location, Material sourceType, int maxStackSize) {
            this.inventory = inventory;
            this.location = location;
            this.sourceType = sourceType == null ? Material.CHEST : sourceType;
            this.maxStackSize = maxStackSize;
        }
    }
}
