package net.coreprotect.paper.listener;

import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent.EquipmentChange;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ItemUtils;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.CopperGolem;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

public final class CopperGolemChestListener implements Listener {
    private static final String USERNAME = "#copper_golem";
    private static final long OPEN_INTERACTION_TIMEOUT_MILLIS = 20000L;
    private static final long CLEANUP_INTERVAL_MILLIS = 60000L;
    private static final long EMPTY_COPPER_CHEST_SKIP_TTL_MILLIS = 6000L;
    private static final long RECENT_CLOSE_TTL_MILLIS = 1500L;
    private static final long SAME_TICK_OPEN_COALESCE_MILLIS = 50L;
    private static final long CLOSE_FINALIZE_DELAY_TICKS = 1L;
    private static final int CLOSE_FINALIZE_MAX_ATTEMPTS = 3;
    private static final int CLOSE_FALLBACK_MAX_ATTEMPTS = 2;
    private final CoreProtect plugin;
    private final Map<UUID, CopperGolemChestListener.OpenInteraction> openInteractions = new ConcurrentHashMap<>();
    private final Map<UUID, CopperGolemChestListener.TransportTarget> transportTargets = new ConcurrentHashMap<>();
    private final Map<UUID, CopperGolemChestListener.RecentEmptyCopperChestSkip> recentEmptyCopperChestSkips = new ConcurrentHashMap<>();
    private final Map<CopperGolemChestListener.TransactionKey, Map<UUID, CopperGolemChestListener.OpenInteraction>> openInteractionIndexByContainerKey = new ConcurrentHashMap<>();
    private final Map<CopperGolemChestListener.TransactionKey, Set<UUID>> emptySkipGolemsByContainerKey = new ConcurrentHashMap<>();
    private final Map<CopperGolemChestListener.GolemContainerKey, Long> recentClosedInteractions = new ConcurrentHashMap<>();
    private final AtomicLong nextCleanupMillis = new AtomicLong();

    public CopperGolemChestListener(CoreProtect plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onValidateTarget(ItemTransportingEntityValidateTargetEvent event) {
        if (event != null && event.isAllowed() && event.getEntity() instanceof CopperGolem && event.getBlock() != null && event.getBlock().getWorld() != null) {
            Config config = Config.getConfig(event.getBlock().getWorld());
            if (config != null && config.CONTAINER_TRANSACTIONS) {
                long now = System.currentTimeMillis();
                this.cleanupOpenInteractions(now);
                CopperGolem golem = (CopperGolem)event.getEntity();
                this.transportTargets
                    .put(
                        golem.getUniqueId(),
                        new CopperGolemChestListener.TransportTarget(
                            CopperGolemChestListener.TransactionKey.of(event.getBlock().getLocation()), new WeakReference<>(golem), now
                        )
                    );
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGenericGameEvent(GenericGameEvent event) {
        if (event != null && PaperAdapter.ADAPTER != null) {
            GameEvent gameEvent = event.getEvent();
            if (gameEvent == GameEvent.CONTAINER_OPEN || gameEvent == GameEvent.CONTAINER_CLOSE) {
                Entity entity = event.getEntity();
                if (gameEvent != GameEvent.CONTAINER_OPEN || entity == null || entity instanceof CopperGolem) {
                    if (!(entity instanceof CopperGolem) || PaperAdapter.ADAPTER.isOwnedByCurrentRegion((CopperGolem)entity)) {
                        Location eventLocation = event.getLocation();
                        if (eventLocation != null && eventLocation.getWorld() != null) {
                            Config config = Config.getConfig(eventLocation.getWorld());
                            if (config != null && config.CONTAINER_TRANSACTIONS) {
                                Block eventBlock = eventLocation.getBlock();
                                if (isChest(eventBlock.getType())) {
                                    BlockState blockState = PaperAdapter.ADAPTER.getBlockState(eventBlock, false);
                                    if (blockState instanceof InventoryHolder) {
                                        Location containerLocation = blockState.getLocation();
                                        if (containerLocation != null && containerLocation.getWorld() != null) {
                                            Material containerType = blockState.getType();
                                            long now = System.currentTimeMillis();
                                            this.cleanupOpenInteractions(now);
                                            InventoryHolder inventoryHolder = (InventoryHolder)blockState;
                                            Inventory inventory = inventoryHolder.getInventory();
                                            Location canonicalLocation = getCanonicalContainerLocation(containerLocation, inventory);
                                            CopperGolemChestListener.TransactionKey containerKey = CopperGolemChestListener.TransactionKey.of(canonicalLocation);
                                            if (gameEvent == GameEvent.CONTAINER_OPEN) {
                                                if (entity == null) {
                                                    entity = this.findOpeningGolem(eventLocation, inventory);
                                                    if (entity == null) {
                                                        return;
                                                    }
                                                }

                                                this.handleContainerOpen(
                                                    (CopperGolem)entity, canonicalLocation, containerKey, containerType, inventoryHolder, now
                                                );
                                            } else if (entity instanceof CopperGolem) {
                                                this.handleContainerClose((CopperGolem)entity, canonicalLocation, containerKey, containerType, now);
                                            } else if (entity == null || this.openInteractionIndexByContainerKey.containsKey(containerKey)) {
                                                this.handleContainerCloseWithoutEntity(containerKey, containerType, entity == null, now);
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityEquipmentChanged(EntityEquipmentChangedEvent event) {
        if (event != null && PaperAdapter.ADAPTER != null && event.getEntity() instanceof CopperGolem) {
            CopperGolem golem = (CopperGolem)event.getEntity();
            if (PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem)) {
                Map<EquipmentSlot, EquipmentChange> changes = event.getEquipmentChanges();
                EquipmentChange mainHandChange = changes == null ? null : changes.get(EquipmentSlot.HAND);
                if (mainHandChange != null && !Objects.equals(mainHandChange.oldItem(), mainHandChange.newItem())) {
                    Location golemLocation = golem.getLocation();
                    if (golemLocation != null && golemLocation.getWorld() != null) {
                        Config config = Config.getConfig(golemLocation.getWorld());
                        if (config != null && config.CONTAINER_TRANSACTIONS) {
                            long now = System.currentTimeMillis();
                            this.cleanupOpenInteractions(now);
                            ItemStack oldItem = mainHandChange.oldItem();
                            ItemStack newItem = mainHandChange.newItem();
                            boolean isCopperPickup = this.isEmptyItem(oldItem) && !this.isEmptyItem(newItem) && newItem.getAmount() <= 16;
                            UUID golemId = golem.getUniqueId();
                            CopperGolemChestListener.OpenInteraction interaction = this.openInteractions.get(golemId);
                            CopperGolemChestListener.ResolvedCopperChestTarget resolvedTarget = null;
                            if (interaction != null) {
                                boolean expiredOrOutOfRange = now - interaction.openedAtMillis > 20000L || !interaction.bounds.isWithinRange(golemLocation);
                                boolean overriddenByTarget = false;
                                if (!expiredOrOutOfRange && isCopperPickup && isCopperChest(interaction.containerType) && interaction.heldMaterial == null) {
                                    resolvedTarget = this.resolveInRangeCopperChestTarget(golemId, golemLocation, now);
                                    overriddenByTarget = resolvedTarget != null
                                        && !interaction.bounds.containsKey(resolvedTarget.rawKey)
                                        && !interaction.bounds.containsKey(resolvedTarget.canonicalKey);
                                }

                                if (!expiredOrOutOfRange && !overriddenByTarget) {
                                    if (!this.isRecentlyClosed(new CopperGolemChestListener.GolemContainerKey(golemId, interaction.containerKey), now)
                                        && interaction.probing.compareAndSet(false, true)) {
                                        this.scheduleCloseFinalize(golemId, interaction, true, 1);
                                    }

                                    return;
                                }

                                if (this.openInteractions.remove(golemId, interaction)) {
                                    this.unindexInteraction(golemId, interaction);
                                }
                            }

                            if (isCopperPickup) {
                                if (resolvedTarget == null) {
                                    resolvedTarget = this.resolveInRangeCopperChestTarget(golemId, golemLocation, now);
                                }

                                if (resolvedTarget != null) {
                                    CopperGolemChestListener.GolemContainerKey closedKey = new CopperGolemChestListener.GolemContainerKey(
                                        golemId, resolvedTarget.canonicalKey
                                    );
                                    if (!this.isRecentlyClosed(closedKey, now)) {
                                        this.recentClosedInteractions.put(closedKey, now);
                                        this.scheduleUntrackedCopperChestCloseFinalize(
                                            new WeakReference<>(golem), resolvedTarget.canonicalLocation.clone(), resolvedTarget.blockType, 1
                                        );
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    void captureSortBaseline(CopperGolem golem, Inventory inventory, ItemStack heldStack) {
        if (golem != null
            && inventory != null
            && !this.isEmptyItem(heldStack)
            && PaperAdapter.ADAPTER != null
            && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem)) {
            InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
            Location containerLocation = null;
            Material containerType = null;
            if (holder instanceof BlockState) {
                BlockState state = (BlockState)holder;
                containerLocation = state.getLocation();
                containerType = state.getType();
            } else if (holder instanceof DoubleChest) {
                DoubleChest doubleChest = (DoubleChest)holder;
                containerLocation = doubleChest.getLocation();
                if (doubleChest.getLeftSide() instanceof BlockState) {
                    BlockState leftSide = (BlockState)doubleChest.getLeftSide();
                    containerType = leftSide.getType();
                    if (containerLocation == null) {
                        containerLocation = leftSide.getLocation();
                    }
                } else if (doubleChest.getRightSide() instanceof BlockState) {
                    BlockState rightSide = (BlockState)doubleChest.getRightSide();
                    containerType = rightSide.getType();
                    if (containerLocation == null) {
                        containerLocation = rightSide.getLocation();
                    }
                } else {
                    containerType = Material.CHEST;
                }
            }

            if (containerLocation != null
                && containerLocation.getWorld() != null
                && containerType != null
                && isChest(containerType)
                && !isCopperChest(containerType)) {
                Config config = Config.getConfig(containerLocation.getWorld());
                if (config != null && config.CONTAINER_TRANSACTIONS) {
                    Location canonicalLocation = getCanonicalContainerLocation(containerLocation, inventory);
                    if (canonicalLocation != null && canonicalLocation.getWorld() != null) {
                        ItemStack[] contents = inventory.getContents();
                        if (contents != null && this.hasSpaceForMaterial(contents, heldStack.getType())) {
                            long now = System.currentTimeMillis();
                            this.cleanupOpenInteractions(now);
                            UUID golemId = golem.getUniqueId();
                            CopperGolemChestListener.TransactionKey containerKey = CopperGolemChestListener.TransactionKey.of(canonicalLocation);
                            if (!this.isRecentlyClosed(new CopperGolemChestListener.GolemContainerKey(golemId, containerKey), now)) {
                                CopperGolemChestListener.OpenInteraction existing = this.openInteractions.get(golemId);
                                if (existing == null || !existing.probing.get() || !existing.containerKey.equals(containerKey)) {
                                    ItemStack[] baseline = ItemUtils.getContainerState(contents);
                                    if (baseline != null) {
                                        CopperGolemChestListener.ContainerBounds bounds = CopperGolemChestListener.ContainerBounds.resolve(
                                            canonicalLocation, inventory
                                        );
                                        CopperGolemChestListener.OpenInteraction interaction = new CopperGolemChestListener.OpenInteraction(
                                            containerKey,
                                            canonicalLocation.clone(),
                                            bounds,
                                            containerType,
                                            baseline,
                                            heldStack.getType(),
                                            heldStack.getAmount(),
                                            now,
                                            golem
                                        );
                                        CopperGolemChestListener.OpenInteraction previous = this.openInteractions.put(golemId, interaction);
                                        if (previous != null) {
                                            this.unindexInteraction(golemId, previous);
                                        }

                                        this.openInteractionIndexByContainerKey.compute(containerKey, (key, entries) -> {
                                            Map<UUID, CopperGolemChestListener.OpenInteraction> open = entries == null ? new ConcurrentHashMap<>() : entries;
                                            open.put(golemId, interaction);
                                            return open;
                                        });
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private CopperGolem findOpeningGolem(Location location, Inventory inventory) {
        if (PaperAdapter.ADAPTER != null && inventory != null && inventory.getViewers().isEmpty()) {
            CopperGolemChestListener.ContainerBounds bounds = CopperGolemChestListener.ContainerBounds.resolve(location, inventory);
            CopperGolem openingGolem = null;
            long now = System.currentTimeMillis();

            for (CopperGolemChestListener.TransportTarget target : this.transportTargets.values()) {
                if (now - target.selectedAtMillis <= 20000L && bounds.containsKey(target.containerKey)) {
                    CopperGolem nearby = getOwnedGolem(target.golem);
                    if (nearby != null && PaperAdapter.ADAPTER.isCopperGolemInteracting(nearby)) {
                        Location golemLocation = nearby.getLocation();
                        if (bounds.isWithinRange(golemLocation)) {
                            if (openingGolem != null) {
                                return null;
                            }

                            openingGolem = nearby;
                        }
                    }
                }
            }

            return openingGolem;
        } else {
            return null;
        }
    }

    static Location getCanonicalContainerLocation(Location containerLocation, Inventory inventory) {
        if (PaperAdapter.ADAPTER != null && containerLocation != null && containerLocation.getWorld() != null && inventory != null) {
            InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
            if (!(holder instanceof DoubleChest)) {
                return containerLocation;
            }

            Location doubleChestLocation = ((DoubleChest)holder).getLocation();
            if (doubleChestLocation == null) {
                return containerLocation;
            }

            Location canonical = new Location(
                containerLocation.getWorld(), doubleChestLocation.getBlockX(), doubleChestLocation.getBlockY(), doubleChestLocation.getBlockZ()
            );
            return canonical.getWorld() == null ? containerLocation : canonical;
        } else {
            return containerLocation;
        }
    }

    private static boolean isChest(Material material) {
        return isCopperChest(material) || material == Material.CHEST || material == Material.TRAPPED_CHEST;
    }

    private static boolean isCompatibleContainerType(Material expected, Material actual) {
        return expected == actual ? true : isCopperChest(expected) && isCopperChest(actual);
    }

    private CopperGolemChestListener.ResolvedCopperChestTarget resolveInRangeCopperChestTarget(UUID golemId, Location golemLocation, long now) {
        CopperGolemChestListener.TransportTarget target = this.transportTargets.get(golemId);
        if (target != null && now - target.selectedAtMillis <= 20000L && isGolemWithinCoarseRange(golemLocation, target.containerKey)) {
            World targetWorld = golemLocation.getWorld();
            if (targetWorld != null && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(targetWorld, target.containerKey.x >> 4, target.containerKey.z >> 4)) {
                Block block = targetWorld.getBlockAt(target.containerKey.x, target.containerKey.y, target.containerKey.z);
                if (!isCopperChest(block.getType())) {
                    return null;
                }

                BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
                if (blockState instanceof InventoryHolder && isCopperChest(blockState.getType())) {
                    Inventory inventory = ((InventoryHolder)blockState).getInventory();
                    Location canonicalLocation = getCanonicalContainerLocation(blockState.getLocation(), inventory);
                    if (canonicalLocation != null && canonicalLocation.getWorld() != null) {
                        CopperGolemChestListener.ContainerBounds bounds = CopperGolemChestListener.ContainerBounds.resolve(canonicalLocation, inventory);
                        return !bounds.isWithinRange(golemLocation)
                            ? null
                            : new CopperGolemChestListener.ResolvedCopperChestTarget(
                                target.containerKey, CopperGolemChestListener.TransactionKey.of(canonicalLocation), canonicalLocation, blockState.getType()
                            );
                    } else {
                        return null;
                    }
                } else {
                    return null;
                }
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    private static boolean isGolemWithinCoarseRange(Location golemLocation, CopperGolemChestListener.TransactionKey key) {
        return golemLocation != null && golemLocation.getWorld() != null && key != null
            ? Objects.equals(golemLocation.getWorld().getUID(), key.worldId)
                && Math.abs(golemLocation.getX() - key.x) <= 4.0
                && Math.abs(golemLocation.getY() - key.y) <= 2.0
                && Math.abs(golemLocation.getZ() - key.z) <= 4.0
            : false;
    }

    private boolean hasMatchingHeldItem(CopperGolem golem, CopperGolemChestListener.OpenInteraction interaction) {
        CopperGolemChestListener.HeldItemSnapshot heldNow = this.getHeldItemSnapshot(golem);
        return heldNow.material == interaction.heldMaterial && heldNow.amount == interaction.heldAmount;
    }

    private static CopperGolem getOwnedGolem(WeakReference<CopperGolem> reference) {
        CopperGolem golem = reference.get();
        return golem != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem) && golem.isValid() ? golem : null;
    }

    private static boolean isCopperChest(Material material) {
        return BukkitAdapter.ADAPTER != null && BukkitAdapter.ADAPTER.isCopperChest(material);
    }

    private void handleContainerOpen(
        CopperGolem golem,
        Location containerLocation,
        CopperGolemChestListener.TransactionKey containerKey,
        Material containerType,
        InventoryHolder inventoryHolder,
        long nowMillis
    ) {
        Inventory inventory = inventoryHolder.getInventory();
        if (inventory != null) {
            CopperGolemChestListener.HeldItemSnapshot held = this.getHeldItemSnapshot(golem);
            boolean isCopperChest = isCopperChest(containerType);
            if (isCopperChest) {
                if (held.material != null) {
                    return;
                }
            } else if (held.material == null) {
                return;
            }

            UUID golemId = golem.getUniqueId();
            Material heldMaterial = isCopperChest ? null : held.material;
            int heldAmount = isCopperChest ? 0 : held.amount;
            CopperGolemChestListener.OpenInteraction existing = this.openInteractions.get(golemId);
            if (existing != null && !existing.containerKey.equals(containerKey)) {
                if (this.openInteractions.remove(golemId, existing)) {
                    this.unindexInteraction(golemId, existing);
                }
            } else if (existing != null
                && existing.containerKey.equals(containerKey)
                && !existing.probing.get()
                && existing.heldMaterial == heldMaterial
                && existing.heldAmount == heldAmount
                && nowMillis - existing.openedAtMillis <= 50L) {
                return;
            }

            ItemStack[] contents = inventory.getContents();
            if (contents != null) {
                if (isCopperChest) {
                    if (this.isInventoryEmpty(contents)) {
                        this.recentClosedInteractions.remove(new CopperGolemChestListener.GolemContainerKey(golemId, containerKey));
                        CopperGolemChestListener.RecentEmptyCopperChestSkip previous = this.recentEmptyCopperChestSkips
                            .put(golemId, new CopperGolemChestListener.RecentEmptyCopperChestSkip(containerKey, nowMillis));
                        if (previous != null) {
                            this.unindexEmptySkip(previous.containerKey, golemId);
                        }

                        this.indexEmptySkip(containerKey, golemId);
                        return;
                    }
                } else if (!this.hasSpaceForMaterial(contents, held.material)) {
                    return;
                }

                ItemStack[] baseline = ItemUtils.getContainerState(contents);
                if (baseline != null) {
                    this.recentClosedInteractions.remove(new CopperGolemChestListener.GolemContainerKey(golemId, containerKey));
                    CopperGolemChestListener.ContainerBounds bounds = CopperGolemChestListener.ContainerBounds.resolve(containerLocation, inventory);
                    CopperGolemChestListener.OpenInteraction interaction = new CopperGolemChestListener.OpenInteraction(
                        containerKey, containerLocation.clone(), bounds, containerType, baseline, heldMaterial, heldAmount, nowMillis, golem
                    );
                    CopperGolemChestListener.RecentEmptyCopperChestSkip removedSkip = this.recentEmptyCopperChestSkips.remove(golemId);
                    if (removedSkip != null) {
                        this.unindexEmptySkip(removedSkip.containerKey, golemId);
                    }

                    CopperGolemChestListener.OpenInteraction previous = this.openInteractions.put(golemId, interaction);
                    if (previous != null) {
                        this.unindexInteraction(golemId, previous);
                    }

                    this.openInteractionIndexByContainerKey.compute(containerKey, (key, entries) -> {
                        Map<UUID, CopperGolemChestListener.OpenInteraction> open = entries == null ? new ConcurrentHashMap<>() : entries;
                        open.put(golemId, interaction);
                        return open;
                    });
                }
            }
        }
    }

    private void unindexInteraction(UUID golemId, CopperGolemChestListener.OpenInteraction interaction) {
        this.openInteractionIndexByContainerKey.computeIfPresent(interaction.containerKey, (key, entries) -> {
            entries.remove(golemId, interaction);
            return entries.isEmpty() ? null : entries;
        });
    }

    private void handleContainerClose(
        CopperGolem golem, Location containerLocation, CopperGolemChestListener.TransactionKey containerKey, Material containerType, long nowMillis
    ) {
        UUID golemId = golem.getUniqueId();
        CopperGolemChestListener.GolemContainerKey closedKey = new CopperGolemChestListener.GolemContainerKey(golemId, containerKey);
        CopperGolemChestListener.OpenInteraction interaction = this.openInteractions.get(golemId);
        if (interaction != null && !interaction.containerKey.equals(containerKey)) {
            if (this.openInteractions.remove(golemId, interaction)) {
                this.unindexInteraction(golemId, interaction);
            }

            interaction = null;
        }

        if (interaction == null) {
            if (isCopperChest(containerType)) {
                if (this.isRecentlyClosed(closedKey, nowMillis)) {
                    return;
                }

                CopperGolemChestListener.RecentEmptyCopperChestSkip emptySkip = this.recentEmptyCopperChestSkips.get(golemId);
                if (emptySkip != null && emptySkip.containerKey.equals(containerKey) && nowMillis - emptySkip.skippedAtMillis <= 6000L) {
                    if (this.recentEmptyCopperChestSkips.remove(golemId, emptySkip)) {
                        this.unindexEmptySkip(emptySkip.containerKey, golemId);
                        this.recentClosedInteractions.put(closedKey, nowMillis);
                    }

                    return;
                }

                this.recentClosedInteractions.put(closedKey, nowMillis);
                this.scheduleUntrackedCopperChestCloseFinalize(new WeakReference<>(golem), containerLocation.clone(), containerType, 1);
            }
        } else {
            if (this.openInteractions.remove(golemId, interaction)) {
                this.unindexInteraction(golemId, interaction);
                this.recentClosedInteractions.put(closedKey, nowMillis);
                if (nowMillis - interaction.openedAtMillis <= 20000L) {
                    this.scheduleCloseFinalize(golemId, interaction, false, 1);
                }
            }
        }
    }

    private boolean isRecentlyClosed(CopperGolemChestListener.GolemContainerKey key, long nowMillis) {
        Long closedAt = this.recentClosedInteractions.get(key);
        return closedAt != null && nowMillis - closedAt <= 1500L;
    }

    private void handleContainerCloseWithoutEntity(
        CopperGolemChestListener.TransactionKey containerKey, Material containerType, boolean clearEmptySkips, long nowMillis
    ) {
        if (clearEmptySkips && isCopperChest(containerType)) {
            this.clearRecentEmptyCopperChestSkipsByKey(containerKey);
        }

        Map<UUID, CopperGolemChestListener.OpenInteraction> candidates = this.openInteractionIndexByContainerKey.get(containerKey);
        if (candidates != null) {
            candidates.forEach((golemId, interaction) -> {
                if (nowMillis - interaction.openedAtMillis > 20000L) {
                    if (this.openInteractions.remove(golemId, interaction)) {
                        this.unindexInteraction(golemId, interaction);
                    }
                } else if (interaction.probing.compareAndSet(false, true)) {
                    this.scheduleCloseFinalize(golemId, interaction, true, 1);
                }
            });
        }
    }

    private void clearRecentEmptyCopperChestSkipsByKey(CopperGolemChestListener.TransactionKey containerKey) {
        Set<UUID> golemIds = this.emptySkipGolemsByContainerKey.remove(containerKey);
        if (golemIds != null && !golemIds.isEmpty()) {
            for (UUID golemId : golemIds) {
                CopperGolemChestListener.RecentEmptyCopperChestSkip skip = this.recentEmptyCopperChestSkips.get(golemId);
                if (skip != null && skip.containerKey.equals(containerKey)) {
                    this.recentEmptyCopperChestSkips.remove(golemId, skip);
                }
            }
        }
    }

    private void indexEmptySkip(CopperGolemChestListener.TransactionKey containerKey, UUID golemId) {
        this.emptySkipGolemsByContainerKey.computeIfAbsent(containerKey, key -> ConcurrentHashMap.newKeySet()).add(golemId);
    }

    private void unindexEmptySkip(CopperGolemChestListener.TransactionKey containerKey, UUID golemId) {
        if (containerKey != null && golemId != null) {
            Set<UUID> golemIds = this.emptySkipGolemsByContainerKey.get(containerKey);
            if (golemIds != null) {
                golemIds.remove(golemId);
                if (golemIds.isEmpty()) {
                    this.emptySkipGolemsByContainerKey.remove(containerKey, golemIds);
                }
            }
        }
    }

    private void scheduleCloseFinalize(UUID golemId, CopperGolemChestListener.OpenInteraction interaction, boolean probe, int attempt) {
        Scheduler.scheduleSyncDelayedTask(this.plugin, () -> this.finalizeContainerClose(golemId, interaction, probe, attempt), interaction.location, 1);
    }

    private void scheduleUntrackedCopperChestCloseFinalize(WeakReference<CopperGolem> golem, Location containerLocation, Material containerType, int attempt) {
        Scheduler.scheduleSyncDelayedTask(
            this.plugin, () -> this.finalizeUntrackedCopperChestClose(golem, containerLocation, containerType, attempt), containerLocation, 1
        );
    }

    private void finalizeContainerClose(UUID golemId, CopperGolemChestListener.OpenInteraction interaction, boolean probe, int attempt) {
        if (!probe || this.openInteractions.get(golemId) == interaction) {
            CopperGolem golem = getOwnedGolem(interaction.golem);
            if (golem != null && PaperAdapter.ADAPTER != null) {
                if (probe && !interaction.bounds.isWithinRange(golem.getLocation())) {
                    this.evictFailedProbe(golemId, interaction, true);
                } else {
                    Block block = interaction.location.getBlock();
                    BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
                    if (isCompatibleContainerType(interaction.containerType, blockState.getType()) && blockState instanceof InventoryHolder) {
                        Inventory inventory = ((InventoryHolder)blockState).getInventory();
                        if (inventory == null) {
                            this.evictFailedProbe(golemId, interaction, probe);
                        } else {
                            ItemStack[] currentContents = inventory.getContents();
                            if (currentContents == null) {
                                this.evictFailedProbe(golemId, interaction, probe);
                            } else {
                                boolean changed = this.hasInventoryChanged(interaction.baselineState, currentContents);
                                if (changed && this.isAttributableToGolem(golem, interaction, currentContents)) {
                                    if (!probe || this.openInteractions.remove(golemId, interaction)) {
                                        if (probe) {
                                            this.unindexInteraction(golemId, interaction);
                                            this.recentClosedInteractions
                                                .put(
                                                    new CopperGolemChestListener.GolemContainerKey(golemId, interaction.containerKey),
                                                    System.currentTimeMillis()
                                                );
                                        }

                                        InventoryChangeListener.queueContainerSnapshots(
                                            "#copper_golem", interaction.location, blockState.getType(), interaction.baselineState, currentContents
                                        );
                                        this.updateOtherBaselines(interaction, currentContents);
                                    }
                                } else {
                                    if (attempt < 3) {
                                        this.scheduleCloseFinalize(golemId, interaction, probe, attempt + 1);
                                    } else if (System.currentTimeMillis() - interaction.openedAtMillis <= 20000L
                                        && (!probe || this.hasMatchingHeldItem(golem, interaction))) {
                                        interaction.probing.set(false);
                                    } else {
                                        this.evictFailedProbe(golemId, interaction, probe);
                                    }
                                }
                            }
                        }
                    } else {
                        this.evictFailedProbe(golemId, interaction, probe);
                    }
                }
            } else {
                this.evictFailedProbe(golemId, interaction, probe);
            }
        }
    }

    private void evictFailedProbe(UUID golemId, CopperGolemChestListener.OpenInteraction interaction, boolean probe) {
        interaction.probing.set(false);
        if (probe && this.openInteractions.remove(golemId, interaction)) {
            this.unindexInteraction(golemId, interaction);
        }
    }

    private void updateOtherBaselines(CopperGolemChestListener.OpenInteraction completed, ItemStack[] contents) {
        Map<UUID, CopperGolemChestListener.OpenInteraction> others = this.openInteractionIndexByContainerKey.get(completed.containerKey);
        if (others != null) {
            ItemStack[] snapshot = ItemUtils.getContainerState(contents);

            for (CopperGolemChestListener.OpenInteraction other : others.values()) {
                if (other != completed && !this.hasInventoryChanged(completed.baselineState, other.baselineState)) {
                    CopperGolem golem = getOwnedGolem(other.golem);
                    if (golem != null) {
                        CopperGolemChestListener.HeldItemSnapshot held = this.getHeldItemSnapshot(golem);
                        if (held.material == other.heldMaterial && held.amount == other.heldAmount) {
                            other.baselineState = snapshot;
                        }
                    }
                }
            }
        }
    }

    private void finalizeUntrackedCopperChestClose(WeakReference<CopperGolem> reference, Location containerLocation, Material containerType, int attempt) {
        CopperGolem golem = getOwnedGolem(reference);
        if (golem != null && PaperAdapter.ADAPTER != null && isCopperChest(containerType)) {
            ItemStack heldNowStack = this.getHeldItemStack(golem);
            if (!this.isEmptyItem(heldNowStack) && heldNowStack != null && heldNowStack.getAmount() > 0) {
                int heldAmount = heldNowStack.getAmount();
                if (heldAmount <= 16) {
                    BlockState blockState = PaperAdapter.ADAPTER.getBlockState(containerLocation.getBlock(), false);
                    if (blockState instanceof InventoryHolder && isCopperChest(blockState.getType())) {
                        Inventory inventory = ((InventoryHolder)blockState).getInventory();
                        if (inventory != null) {
                            ItemStack[] currentContents = inventory.getContents();
                            if (currentContents != null) {
                                ItemStack[] baselineCandidate = this.reconstructCopperChestBaseline(currentContents, heldNowStack);
                                if (baselineCandidate != null) {
                                    InventoryChangeListener.queueContainerSnapshots(
                                        "#copper_golem", containerLocation, blockState.getType(), baselineCandidate, currentContents
                                    );
                                }
                            }
                        }
                    }
                }
            } else {
                if (attempt < 2) {
                    this.scheduleUntrackedCopperChestCloseFinalize(reference, containerLocation, containerType, attempt + 1);
                }
            }
        }
    }

    private boolean isAttributableToGolem(CopperGolem golem, CopperGolemChestListener.OpenInteraction interaction, ItemStack[] currentContents) {
        boolean isCopperChest = isCopperChest(interaction.containerType);
        CopperGolemChestListener.HeldItemSnapshot heldNow = this.getHeldItemSnapshot(golem);
        if (isCopperChest) {
            if (heldNow.material != null && heldNow.amount > 0 && this.otherSlotsUnchanged(interaction.baselineState, currentContents, heldNow.material)) {
                int baselineTotal = this.sumAllItems(interaction.baselineState);
                int currentTotal = this.sumAllItems(currentContents);
                int totalRemoved = baselineTotal - currentTotal;
                if (totalRemoved != heldNow.amount) {
                    return false;
                }

                int removedSameMaterial = this.sumMaterialAmount(interaction.baselineState, heldNow.material)
                    - this.sumMaterialAmount(currentContents, heldNow.material);
                return removedSameMaterial == heldNow.amount;
            } else {
                return false;
            }
        } else {
            Material heldMaterial = interaction.heldMaterial;
            if (heldMaterial == null || interaction.heldAmount <= 0) {
                return false;
            }

            if (!this.otherSlotsUnchanged(interaction.baselineState, currentContents, heldMaterial)) {
                return false;
            }

            int baselineCount = this.sumMaterialAmount(interaction.baselineState, heldMaterial);
            int currentCount = this.sumMaterialAmount(currentContents, heldMaterial);
            int added = currentCount - baselineCount;
            if (added <= 0) {
                return false;
            }

            int heldAfter = heldNow.material == heldMaterial ? heldNow.amount : 0;
            int removedFromGolem = interaction.heldAmount - heldAfter;
            return added == removedFromGolem;
        }
    }

    private ItemStack getHeldItemStack(CopperGolem copperGolem) {
        if (copperGolem == null) {
            return null;
        }

        EntityEquipment equipment = copperGolem.getEquipment();
        if (equipment == null) {
            return null;
        }

        ItemStack mainHand = equipment.getItemInMainHand();
        return this.isEmptyItem(mainHand) ? null : mainHand.clone();
    }

    private ItemStack[] reconstructCopperChestBaseline(ItemStack[] currentContents, ItemStack heldNowStack) {
        if (currentContents != null && heldNowStack != null && !this.isEmptyItem(heldNowStack) && heldNowStack.getAmount() > 0) {
            ItemStack[] baseline = ItemUtils.getContainerState(currentContents);
            if (baseline == null) {
                return null;
            }

            int addAmount = heldNowStack.getAmount();
            int remaining = addAmount;
            int rawMaxStack = heldNowStack.getMaxStackSize();
            int maxStack = rawMaxStack > 0 ? rawMaxStack : Math.max(addAmount, 64);

            for (int i = 0; i < baseline.length && remaining > 0; i++) {
                ItemStack item = baseline[i];
                if (!this.isEmptyItem(item) && item.isSimilar(heldNowStack)) {
                    int available = maxStack - item.getAmount();
                    if (available > 0) {
                        int toAdd = Math.min(remaining, available);
                        item.setAmount(item.getAmount() + toAdd);
                        remaining -= toAdd;
                    }
                }
            }

            for (int i = 0; i < baseline.length && remaining > 0; i++) {
                ItemStack item = baseline[i];
                if (this.isEmptyItem(item)) {
                    int toAdd = Math.min(remaining, maxStack);
                    ItemStack placed = heldNowStack.clone();
                    placed.setAmount(toAdd);
                    baseline[i] = placed;
                    remaining -= toAdd;
                }
            }

            return remaining == 0 ? baseline : null;
        } else {
            return null;
        }
    }

    private void cleanupOpenInteractions(long nowMillis) {
        long next = this.nextCleanupMillis.get();
        if (nowMillis >= next && this.nextCleanupMillis.compareAndSet(next, nowMillis + 60000L)) {
            this.transportTargets.values().removeIf(target -> nowMillis - target.selectedAtMillis > 20000L || target.golem.get() == null);
            this.openInteractions
                .forEach(
                    (golemId, interaction) -> {
                        if ((nowMillis - interaction.openedAtMillis > 20000L || interaction.golem.get() == null)
                            && this.openInteractions.remove(golemId, interaction)) {
                            this.unindexInteraction(golemId, interaction);
                        }
                    }
                );
            this.recentEmptyCopperChestSkips.forEach((golemId, skip) -> {
                if (nowMillis - skip.skippedAtMillis > 6000L && this.recentEmptyCopperChestSkips.remove(golemId, skip)) {
                    this.unindexEmptySkip(skip.containerKey, golemId);
                }
            });
            this.recentClosedInteractions.entrySet().removeIf(entry -> nowMillis - entry.getValue() > 1500L);
        }
    }

    private boolean hasInventoryChanged(ItemStack[] previousState, ItemStack[] currentState) {
        if (previousState != null && currentState != null) {
            if (previousState.length != currentState.length) {
                return true;
            }

            for (int i = 0; i < previousState.length; i++) {
                ItemStack previousItem = previousState[i];
                ItemStack currentItem = currentState[i];
                if (previousItem != null || currentItem != null) {
                    if (previousItem == null || currentItem == null) {
                        return true;
                    }

                    if (!previousItem.equals(currentItem)) {
                        return true;
                    }
                }
            }

            return false;
        } else {
            return true;
        }
    }

    private boolean isInventoryEmpty(ItemStack[] state) {
        if (state == null) {
            return true;
        }

        for (ItemStack item : state) {
            if (!this.isEmptyItem(item)) {
                return false;
            }
        }

        return true;
    }

    private boolean isEmptyItem(ItemStack item) {
        return item == null || BlockUtils.isAir(item.getType()) || item.getAmount() <= 0;
    }

    private boolean otherSlotsUnchanged(ItemStack[] before, ItemStack[] after, Material material) {
        if (before.length != after.length) {
            return false;
        }

        for (int slot = 0; slot < before.length; slot++) {
            ItemStack oldItem = before[slot];
            ItemStack newItem = after[slot];
            if (!Objects.equals(oldItem, newItem)
                && (!this.isEmptyItem(oldItem) && oldItem.getType() != material || !this.isEmptyItem(newItem) && newItem.getType() != material)) {
                return false;
            }
        }

        return true;
    }

    private boolean hasSpaceForMaterial(ItemStack[] state, Material material) {
        if (state != null && material != null) {
            for (ItemStack item : state) {
                if (this.isEmptyItem(item)) {
                    return true;
                }

                if (item.getType() == material && item.getAmount() < item.getMaxStackSize()) {
                    return true;
                }
            }

            return false;
        } else {
            return false;
        }
    }

    private int sumMaterialAmount(ItemStack[] state, Material material) {
        if (state != null && material != null) {
            int total = 0;

            for (ItemStack item : state) {
                if (!this.isEmptyItem(item) && item.getType() == material) {
                    total += item.getAmount();
                }
            }

            return total;
        } else {
            return 0;
        }
    }

    private int sumAllItems(ItemStack[] state) {
        if (state == null) {
            return 0;
        }

        int total = 0;

        for (ItemStack item : state) {
            if (!this.isEmptyItem(item)) {
                total += item.getAmount();
            }
        }

        return total;
    }

    private CopperGolemChestListener.HeldItemSnapshot getHeldItemSnapshot(CopperGolem copperGolem) {
        if (copperGolem == null) {
            return CopperGolemChestListener.HeldItemSnapshot.EMPTY;
        }

        EntityEquipment equipment = copperGolem.getEquipment();
        if (equipment == null) {
            return CopperGolemChestListener.HeldItemSnapshot.EMPTY;
        }

        ItemStack mainHand = equipment.getItemInMainHand();
        return this.isEmptyItem(mainHand)
            ? CopperGolemChestListener.HeldItemSnapshot.EMPTY
            : new CopperGolemChestListener.HeldItemSnapshot(mainHand.getType(), mainHand.getAmount());
    }

    private static final class ContainerBounds {
        private final UUID worldId;
        private final int minX;
        private final int maxX;
        private final int y;
        private final int minZ;
        private final int maxZ;

        private ContainerBounds(UUID worldId, int minX, int maxX, int y, int minZ, int maxZ) {
            this.worldId = worldId;
            this.minX = minX;
            this.maxX = maxX;
            this.y = y;
            this.minZ = minZ;
            this.maxZ = maxZ;
        }

        private static CopperGolemChestListener.ContainerBounds resolve(Location fallbackLocation, Inventory inventory) {
            UUID worldId = fallbackLocation.getWorld().getUID();
            int minX = fallbackLocation.getBlockX();
            int maxX = minX;
            int y = fallbackLocation.getBlockY();
            int minZ = fallbackLocation.getBlockZ();
            int maxZ = minZ;
            if (PaperAdapter.ADAPTER != null && inventory != null) {
                InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
                if (holder instanceof DoubleChest) {
                    DoubleChest doubleChest = (DoubleChest)holder;
                    if (doubleChest.getLeftSide() instanceof BlockState) {
                        Location leftLoc = ((BlockState)doubleChest.getLeftSide()).getLocation();
                        if (leftLoc != null && leftLoc.getWorld() != null && worldId.equals(leftLoc.getWorld().getUID())) {
                            minX = Math.min(minX, leftLoc.getBlockX());
                            maxX = Math.max(maxX, leftLoc.getBlockX());
                            minZ = Math.min(minZ, leftLoc.getBlockZ());
                            maxZ = Math.max(maxZ, leftLoc.getBlockZ());
                        }
                    }

                    if (doubleChest.getRightSide() instanceof BlockState) {
                        Location rightLoc = ((BlockState)doubleChest.getRightSide()).getLocation();
                        if (rightLoc != null && rightLoc.getWorld() != null && worldId.equals(rightLoc.getWorld().getUID())) {
                            minX = Math.min(minX, rightLoc.getBlockX());
                            maxX = Math.max(maxX, rightLoc.getBlockX());
                            minZ = Math.min(minZ, rightLoc.getBlockZ());
                            maxZ = Math.max(maxZ, rightLoc.getBlockZ());
                        }
                    }

                    if (minX == maxX && minZ == maxZ) {
                        Location dcLoc = doubleChest.getLocation();
                        if (dcLoc != null) {
                            if (Math.abs(dcLoc.getX() - Math.floor(dcLoc.getX()) - 0.5) < 0.01) {
                                int baseX = (int)Math.floor(dcLoc.getX());
                                minX = Math.min(minX, baseX);
                                maxX = Math.max(maxX, baseX + 1);
                            }

                            if (Math.abs(dcLoc.getZ() - Math.floor(dcLoc.getZ()) - 0.5) < 0.01) {
                                int baseZ = (int)Math.floor(dcLoc.getZ());
                                minZ = Math.min(minZ, baseZ);
                                maxZ = Math.max(maxZ, baseZ + 1);
                            }
                        }
                    }
                }
            }

            return new CopperGolemChestListener.ContainerBounds(worldId, minX, maxX, y, minZ, maxZ);
        }

        private boolean containsKey(CopperGolemChestListener.TransactionKey key) {
            return key != null
                && this.worldId.equals(key.worldId)
                && key.y == this.y
                && key.x >= this.minX
                && key.x <= this.maxX
                && key.z >= this.minZ
                && key.z <= this.maxZ;
        }

        private boolean isWithinRange(Location golemLocation) {
            return golemLocation != null && golemLocation.getWorld() != null
                ? Objects.equals(golemLocation.getWorld().getUID(), this.worldId)
                    && golemLocation.getX() >= this.minX - 3.0
                    && golemLocation.getX() <= this.maxX + 3.0
                    && Math.abs(golemLocation.getY() - this.y) <= 2.0
                    && golemLocation.getZ() >= this.minZ - 3.0
                    && golemLocation.getZ() <= this.maxZ + 3.0
                : false;
        }
    }

    private static final class GolemContainerKey {
        private final UUID golemId;
        private final CopperGolemChestListener.TransactionKey containerKey;

        private GolemContainerKey(UUID golemId, CopperGolemChestListener.TransactionKey containerKey) {
            this.golemId = golemId;
            this.containerKey = containerKey;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof CopperGolemChestListener.GolemContainerKey)) {
                return false;
            }

            CopperGolemChestListener.GolemContainerKey other = (CopperGolemChestListener.GolemContainerKey)obj;
            return this.golemId.equals(other.golemId) && this.containerKey.equals(other.containerKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.golemId, this.containerKey);
        }
    }

    private static final class HeldItemSnapshot {
        private static final CopperGolemChestListener.HeldItemSnapshot EMPTY = new CopperGolemChestListener.HeldItemSnapshot(null, 0);
        private final Material material;
        private final int amount;

        private HeldItemSnapshot(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }
    }

    private static final class OpenInteraction {
        private final CopperGolemChestListener.TransactionKey containerKey;
        private final Location location;
        private final CopperGolemChestListener.ContainerBounds bounds;
        private final Material containerType;
        private ItemStack[] baselineState;
        private final Material heldMaterial;
        private final int heldAmount;
        private final long openedAtMillis;
        private final WeakReference<CopperGolem> golem;
        private final AtomicBoolean probing = new AtomicBoolean();

        private OpenInteraction(
            CopperGolemChestListener.TransactionKey containerKey,
            Location location,
            CopperGolemChestListener.ContainerBounds bounds,
            Material containerType,
            ItemStack[] baselineState,
            Material heldMaterial,
            int heldAmount,
            long openedAtMillis,
            CopperGolem golem
        ) {
            this.containerKey = containerKey;
            this.location = location;
            this.bounds = bounds;
            this.containerType = containerType;
            this.baselineState = baselineState;
            this.heldMaterial = heldMaterial;
            this.heldAmount = heldAmount;
            this.openedAtMillis = openedAtMillis;
            this.golem = new WeakReference<>(golem);
        }
    }

    private static final class RecentEmptyCopperChestSkip {
        private final CopperGolemChestListener.TransactionKey containerKey;
        private final long skippedAtMillis;

        private RecentEmptyCopperChestSkip(CopperGolemChestListener.TransactionKey containerKey, long skippedAtMillis) {
            this.containerKey = containerKey;
            this.skippedAtMillis = skippedAtMillis;
        }
    }

    private static final class ResolvedCopperChestTarget {
        private final CopperGolemChestListener.TransactionKey rawKey;
        private final CopperGolemChestListener.TransactionKey canonicalKey;
        private final Location canonicalLocation;
        private final Material blockType;

        private ResolvedCopperChestTarget(
            CopperGolemChestListener.TransactionKey rawKey,
            CopperGolemChestListener.TransactionKey canonicalKey,
            Location canonicalLocation,
            Material blockType
        ) {
            this.rawKey = rawKey;
            this.canonicalKey = canonicalKey;
            this.canonicalLocation = canonicalLocation;
            this.blockType = blockType;
        }
    }

    private static final class TransactionKey {
        private final UUID worldId;
        private final int x;
        private final int y;
        private final int z;

        private TransactionKey(UUID worldId, int x, int y, int z) {
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private static CopperGolemChestListener.TransactionKey of(Location location) {
            if (location != null && location.getWorld() != null) {
                return new CopperGolemChestListener.TransactionKey(
                    location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ()
                );
            } else {
                throw new IllegalArgumentException("Location must have world");
            }
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof CopperGolemChestListener.TransactionKey)) {
                return false;
            }

            CopperGolemChestListener.TransactionKey other = (CopperGolemChestListener.TransactionKey)obj;
            return this.worldId.equals(other.worldId) && this.x == other.x && this.y == other.y && this.z == other.z;
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.worldId, this.x, this.y, this.z);
        }
    }

    private static final class TransportTarget {
        private final CopperGolemChestListener.TransactionKey containerKey;
        private final WeakReference<CopperGolem> golem;
        private final long selectedAtMillis;

        private TransportTarget(CopperGolemChestListener.TransactionKey containerKey, WeakReference<CopperGolem> golem, long selectedAtMillis) {
            this.containerKey = containerKey;
            this.golem = golem;
            this.selectedAtMillis = selectedAtMillis;
        }
    }
}
