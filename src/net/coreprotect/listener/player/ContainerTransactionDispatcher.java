package net.coreprotect.listener.player;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.HopperTransactionUtils;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

final class ContainerTransactionDispatcher {
    private static final int STRIPE_COUNT = 4;
    private static final int CONTAINER_IDLE_TICKS = 20;
    private static final int CONTAINER_BATCH_MINIMUM_LIMIT = 64;
    private static final ContainerTransactionDispatcher.Stripe[] STRIPES = new ContainerTransactionDispatcher.Stripe[4];

    private ContainerTransactionDispatcher() {
        throw new IllegalStateException("Utility class");
    }

    static void submit(Location location, Runnable task) {
        submit(null, null, location, task);
    }

    static void submit(String user, Material type, Location location, Runnable task) {
        if (location != null && location.getWorld() != null && task != null) {
            if (type != Material.ENDER_CHEST || user != null) {
                String transactionId = HopperTransactionUtils.getTransactionId(user, type, location);
                stripe(transactionId).submit(task);
            }
        }
    }

    static void queueSnapshot(String user, Material type, Location location, ItemStack[] before, ItemStack[] after) {
        queueSnapshot(user, type, location, before, after, null);
    }

    static void queueSnapshot(String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner) {
        String transactionId = HopperTransactionUtils.getTransactionId(user, type, location);
        stripe(transactionId).queueSnapshot(transactionId, user, type, location, before, after, owner);
    }

    static void submitBoundary(Location location, Runnable task) {
        String transactionId = HopperTransactionUtils.getTransactionId(location);
        ContainerTransactionDispatcher.Stripe stripe = stripe(transactionId);
        stripe.submit(() -> {
            stripe.flushContainerBatch(transactionId);
            if (task != null) {
                task.run();
            }
        });
    }

    static void flushContainerBatch(Location location) {
        String transactionId = HopperTransactionUtils.getTransactionId(location);
        stripe(transactionId).flushContainerBatch(transactionId);
    }

    static void submitEnderChestBoundary(Player owner) {
        String transactionId = HopperTransactionUtils.getEnderChestGroupId(owner.getName());
        ContainerTransactionDispatcher.Stripe stripe = stripe(transactionId);
        stripe.submit(() -> stripe.flushOwnedContainerBatch(transactionId, owner));
    }

    private static ContainerTransactionDispatcher.Stripe stripe(String transactionId) {
        return STRIPES[(transactionId.hashCode() & 2147483647) % 4];
    }

    static int pendingTasks() {
        int pending = 0;

        for (ContainerTransactionDispatcher.Stripe stripe : STRIPES) {
            pending += stripe.queue.size();
        }

        return pending;
    }

    static void drainForShutdown() {
        for (ContainerTransactionDispatcher.Stripe stripe : STRIPES) {
            stripe.drainForShutdown();
        }
    }

    static {
        for (int i = 0; i < 4; i++) {
            STRIPES[i] = new ContainerTransactionDispatcher.Stripe();
        }
    }

    private static final class ContainerBatch {
        private final String user;
        private final Material type;
        private final Location location;
        private final Player owner;
        private final String enderChestBlock;
        private final ContainerTransactionDispatcher.ItemChange change;
        private final ItemStack[] before;
        private final int limit;
        private ItemStack[] after;
        private long amount;

        private ContainerBatch(
            String user,
            Material type,
            Location location,
            Player owner,
            String enderChestBlock,
            ContainerTransactionDispatcher.ItemChange change,
            ItemStack[] before,
            ItemStack[] after
        ) {
            this.user = user;
            this.type = type;
            this.location = location;
            this.owner = owner;
            this.enderChestBlock = enderChestBlock;
            this.change = change;
            this.before = before;
            this.after = after;
            this.limit = Math.max(64, change.item.getMaxStackSize());
            this.amount = change.amount;
        }

        private boolean extend(
            String user,
            Material type,
            Player owner,
            String enderChestBlock,
            ContainerTransactionDispatcher.ItemChange change,
            ItemStack[] before,
            ItemStack[] after
        ) {
            if (this.user.equals(user)
                && this.type == type
                && this.owner == owner
                && Objects.equals(this.enderChestBlock, enderChestBlock)
                && this.amount + change.amount <= this.limit
                && this.change.matches(change.item, change.added)
                && this.change.sameContents(this.after, before)) {
                this.after = after;
                this.amount = this.amount + change.amount;
                return true;
            } else {
                return false;
            }
        }

        private boolean isFull() {
            return this.amount >= this.limit;
        }

        private void publish() {
            InventoryChangeListener.queueContainerTransaction(this.user, this.location, this.type, this.before, this.after);
        }
    }

    private static final class ItemChange {
        private final ItemStack item;
        private final boolean added;
        private final long amount;

        private ItemChange(ItemStack item, boolean added, long amount) {
            this.item = item;
            this.added = added;
            this.amount = amount;
        }

        private boolean matches(ItemStack item, boolean added) {
            return this.added == added && this.item.isSimilar(item);
        }

        private boolean sameContents(ItemStack[] before, ItemStack[] after) {
            if (before.length != after.length) {
                return false;
            }

            long difference = 0L;

            for (int slot = 0; slot < before.length; slot++) {
                ItemStack previous = before[slot];
                ItemStack current = after[slot];
                if (!Objects.equals(previous, current)) {
                    int previousAmount = amount(previous);
                    int currentAmount = amount(current);
                    if (previousAmount > 0 && !this.item.isSimilar(previous) || currentAmount > 0 && !this.item.isSimilar(current)) {
                        return false;
                    }

                    difference += (long)currentAmount - previousAmount;
                }
            }

            return difference == 0L;
        }

        private static ContainerTransactionDispatcher.ItemChange fromSnapshots(ItemStack[] before, ItemStack[] after) {
            if (before.length != after.length) {
                return null;
            }

            ItemStack movedItem = null;
            boolean added = false;
            long amount = 0L;

            for (int slot = 0; slot < before.length; slot++) {
                ItemStack previous = before[slot];
                ItemStack current = after[slot];
                if (!Objects.equals(previous, current)) {
                    int previousAmount = amount(previous);
                    int currentAmount = amount(current);
                    if (previousAmount != 0 || currentAmount != 0) {
                        if (previousAmount == currentAmount || previousAmount > 0 && currentAmount > 0 && !previous.isSimilar(current)) {
                            return null;
                        }

                        long difference = (long)currentAmount - previousAmount;
                        boolean slotAdded = difference > 0L;
                        ItemStack item = slotAdded ? current : previous;
                        if (movedItem == null) {
                            movedItem = item;
                            added = slotAdded;
                        } else if (added != slotAdded || !movedItem.isSimilar(item)) {
                            return null;
                        }

                        amount += Math.abs(difference);
                    }
                }
            }

            return movedItem == null ? null : new ContainerTransactionDispatcher.ItemChange(movedItem, added, amount);
        }

        private static int amount(ItemStack item) {
            return item != null && !BlockUtils.isAir(item.getType()) ? Math.max(0, item.getAmount()) : 0;
        }
    }

    private static final class Stripe {
        private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean running = new AtomicBoolean(false);
        private final Map<String, ContainerTransactionDispatcher.ContainerBatch> containerBatches = new ConcurrentHashMap<>();

        private void queueSnapshot(String transactionId, String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner) {
            HopperTransactionUtils.synchronizeTransaction(
                transactionId, () -> this.queueSnapshotLocked(transactionId, user, type, location, before, after, owner)
            );
        }

        private void queueSnapshotLocked(
            String transactionId, String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner
        ) {
            CoreProtect plugin = CoreProtect.getInstance();
            boolean groupTransfers = !user.startsWith("#") || "#hopper".equals(user) || "#dropper".equals(user);
            ContainerTransactionDispatcher.ItemChange change = groupTransfers && !ConfigHandler.shutdownDrainRunning && plugin != null && plugin.isEnabled()
                ? ContainerTransactionDispatcher.ItemChange.fromSnapshots(before, after)
                : null;
            String enderChestBlock = type == Material.ENDER_CHEST ? HopperTransactionUtils.getLoggingIdSuffix(location) : null;
            ContainerTransactionDispatcher.ContainerBatch previous = this.containerBatches.get(transactionId);
            if (change != null && previous != null && previous.extend(user, type, owner, enderChestBlock, change, before, after)) {
                if (previous.isFull()) {
                    this.publishContainerBatch(transactionId, previous);
                }
            } else {
                if (previous != null) {
                    this.publishContainerBatch(transactionId, previous);
                }

                if (change == null) {
                    InventoryChangeListener.queueContainerTransaction(user, location, type, before, after);
                } else {
                    ContainerTransactionDispatcher.ContainerBatch batch = new ContainerTransactionDispatcher.ContainerBatch(
                        user, type, location, owner, enderChestBlock, change, before, after
                    );
                    this.containerBatches.put(transactionId, batch);
                    if (batch.isFull()) {
                        this.publishContainerBatch(transactionId, batch);
                    } else {
                        this.scheduleExpiration(plugin, transactionId, batch);
                    }
                }
            }
        }

        private void scheduleExpiration(CoreProtect plugin, String transactionId, ContainerTransactionDispatcher.ContainerBatch batch) {
            long observedAmount = batch.amount;

            try {
                Scheduler.scheduleAsyncDelayedTask(
                    plugin,
                    () -> this.submit(
                        () -> HopperTransactionUtils.synchronizeTransaction(
                            transactionId, () -> this.expireContainerBatch(plugin, transactionId, batch, observedAmount)
                        )
                    ),
                    20
                );
            } catch (RuntimeException e) {
                this.publishContainerBatch(transactionId, batch);
                ErrorReporter.report(e);
            }
        }

        private void expireContainerBatch(CoreProtect plugin, String transactionId, ContainerTransactionDispatcher.ContainerBatch batch, long observedAmount) {
            if (this.containerBatches.get(transactionId) == batch) {
                if (batch.amount == observedAmount) {
                    this.publishContainerBatch(transactionId, batch);
                } else {
                    this.scheduleExpiration(plugin, transactionId, batch);
                }
            }
        }

        private void flushContainerBatch(String transactionId) {
            HopperTransactionUtils.synchronizeTransaction(transactionId, () -> {
                ContainerTransactionDispatcher.ContainerBatch batch = this.containerBatches.remove(transactionId);
                if (batch != null) {
                    batch.publish();
                }
            });
        }

        private void flushOwnedContainerBatch(String transactionId, Player owner) {
            HopperTransactionUtils.synchronizeTransaction(transactionId, () -> {
                ContainerTransactionDispatcher.ContainerBatch batch = this.containerBatches.get(transactionId);
                if (batch != null && batch.owner == owner) {
                    this.publishContainerBatch(transactionId, batch);
                }
            });
        }

        private void publishContainerBatch(String transactionId, ContainerTransactionDispatcher.ContainerBatch batch) {
            if (this.containerBatches.remove(transactionId, batch)) {
                batch.publish();
            }
        }

        private synchronized void drainForShutdown() {
            this.drain();

            for (String transactionId : this.containerBatches.keySet()) {
                this.queue.add(() -> this.flushContainerBatch(transactionId));
            }

            this.drain();
        }

        private void submit(Runnable task) {
            this.queue.add(task);
            this.start();
        }

        private void start() {
            CoreProtect plugin = CoreProtect.getInstance();
            if (ConfigHandler.shutdownDrainRunning || plugin == null || !plugin.isEnabled()) {
                this.drain();
            } else if (this.running.compareAndSet(false, true)) {
                try {
                    Scheduler.runTaskAsynchronously(plugin, this::drain);
                } catch (RuntimeException e) {
                    this.drain();
                }
            }
        }

        private void drain() {
            synchronized (this) {
                Runnable task;
                try {
                    while ((task = this.queue.poll()) != null) {
                        try {
                            task.run();
                        } catch (Exception e) {
                            ErrorReporter.report(e);
                        }
                    }
                } finally {
                    this.running.set(false);
                    if (!this.queue.isEmpty()) {
                        this.start();
                    }
                }
            }
        }
    }
}
