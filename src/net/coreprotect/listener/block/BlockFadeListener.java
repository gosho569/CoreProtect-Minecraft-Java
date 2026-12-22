package net.coreprotect.listener.block;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntityUtils;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.util.BoundingBox;

public final class BlockFadeListener extends Queue implements Listener {
    private static final long SCAFFOLDING_ATTRIBUTION_TTL_MS = 2500L;
    private static final long BRITTLE_ICE_PENDING_TTL_MS = 1000L;
    private static final long BRITTLE_ICE_LAST_ACTOR_TTL_MS = 5000L;
    private static final long BRITTLE_ICE_PROPAGATION_TTL_MS = 250L;
    private static final long BRITTLE_ICE_LOGGED_BREAK_TTL_MS = 100L;
    private static final int[] ORTHOGONAL_OFFSETS = new int[]{1, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, -1, 0, 1, 0, 0, -1, 0};
    private static final ConcurrentHashMap<String, BlockFadeListener.BrittleIceActor> BRITTLE_ICE_PENDING_ACTORS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BlockFadeListener.BrittleIceActor> BRITTLE_ICE_LAST_ACTORS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BlockFadeListener.BrittleIceActor> BRITTLE_ICE_PROPAGATIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> BRITTLE_ICE_LOGGED_BREAKS = new ConcurrentHashMap<>();

    static String scaffoldingCacheKey(World world, int x, int y, int z) {
        return (world != null ? CacheHandler.locationKey(world, x, y, z) : x + ":" + y + ":" + z) + ".SCAFFOLDING";
    }

    static void trackScaffoldingBreak(String user, World world, int x, int y, int z) {
        if (user != null && !user.isEmpty() && world != null) {
            CacheHandler.interactCache.put(scaffoldingCacheKey(world, x, y, z), new Object[]{System.currentTimeMillis(), Material.SCAFFOLDING, user});
        }
    }

    private static String consumeScaffoldingBreaker(World world, int x, int y, int z) {
        Object[] data = CacheHandler.interactCache.remove(scaffoldingCacheKey(world, x, y, z));
        return data != null && data.length >= 3 && data[0] instanceof Long && data[2] instanceof String && System.currentTimeMillis() - (Long)data[0] <= 2500L
            ? (String)data[2]
            : "#physics";
    }

    public static boolean isBrittleIce(Material type) {
        return type != null && "BRITTLE_ICE".equals(type.name());
    }

    public static void recordBrittleIceActor(Block block, String user, boolean isPlayer) {
        if (block != null && block.getWorld() != null && user != null && !user.isEmpty()) {
            long now = System.currentTimeMillis();
            if (BRITTLE_ICE_PENDING_ACTORS.size() >= 64) {
                clearExpiredBrittleIceCache(now);
            }

            String key = brittleIceKey(block);
            BRITTLE_ICE_PROPAGATIONS.remove(key);
            BRITTLE_ICE_PENDING_ACTORS.put(key, new BlockFadeListener.BrittleIceActor(user, isPlayer, now));
        }
    }

    public static void markBrittleIceBreakLogged(Block block) {
        if (block != null && block.getWorld() != null) {
            BRITTLE_ICE_LOGGED_BREAKS.put(brittleIceKey(block), System.currentTimeMillis());
        }
    }

    public static void clearExpiredBrittleIceCache(long now) {
        BRITTLE_ICE_PENDING_ACTORS.values().removeIf(actor -> now - actor.timestamp > 1000L);
        BRITTLE_ICE_LAST_ACTORS.values().removeIf(actor -> now - actor.timestamp > 5000L);
        BRITTLE_ICE_PROPAGATIONS.values().removeIf(actor -> now - actor.timestamp > 250L);
        BRITTLE_ICE_LOGGED_BREAKS.values().removeIf(timestamp -> now - timestamp > 100L);
    }

    public static void clearBrittleIceCache() {
        BRITTLE_ICE_PENDING_ACTORS.clear();
        BRITTLE_ICE_LAST_ACTORS.clear();
        BRITTLE_ICE_PROPAGATIONS.clear();
        BRITTLE_ICE_LOGGED_BREAKS.clear();
    }

    private static String brittleIceKey(Block block) {
        return brittleIceKey(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    private static String brittleIceKey(World world, int x, int y, int z) {
        return world != null ? CacheHandler.locationKey(world, x, y, z) : x + ":" + y + ":" + z;
    }

    private static BlockFadeListener.BrittleIceActor consumeActor(
        ConcurrentHashMap<String, BlockFadeListener.BrittleIceActor> cache, Block block, long now, long ttlMs
    ) {
        BlockFadeListener.BrittleIceActor actor = cache.remove(brittleIceKey(block));
        if (actor == null) {
            return null;
        }

        long age = now - actor.timestamp;
        return age >= 0L && age <= ttlMs ? actor : null;
    }

    private static boolean consumeLoggedBrittleIceBreak(Block block, long now) {
        Long timestamp = BRITTLE_ICE_LOGGED_BREAKS.remove(brittleIceKey(block));
        if (timestamp == null) {
            return false;
        }

        long age = now - timestamp;
        return age >= 0L && age <= 100L;
    }

    private static void recordBrittleIcePropagation(Block block, Material brittleIceType, BlockFadeListener.BrittleIceActor actor, long now) {
        World world = block.getWorld();
        if (world != null) {
            if (BRITTLE_ICE_PROPAGATIONS.size() >= 64) {
                clearExpiredBrittleIceCache(now);
            }

            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();

            for (int i = 0; i < ORTHOGONAL_OFFSETS.length; i += 3) {
                Block neighbour = world.getBlockAt(x + ORTHOGONAL_OFFSETS[i], y + ORTHOGONAL_OFFSETS[i + 1], z + ORTHOGONAL_OFFSETS[i + 2]);
                if (neighbour != null && neighbour.getType() == brittleIceType) {
                    BRITTLE_ICE_PROPAGATIONS.put(brittleIceKey(neighbour), new BlockFadeListener.BrittleIceActor(actor.user, actor.isPlayer, now));
                }
            }
        }
    }

    private static BlockFadeListener.BrittleIceActor findStandingBrittleIceActor(Block block, long now, BlockFadeListener.BrittleIceActor preferred) {
        World world = block.getWorld();
        if (world == null) {
            return null;
        }

        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        BoundingBox supportBox = new BoundingBox(x, y + 1.0, z, x + 1.0, y + 1.2, z + 1.0);
        Collection<Entity> nearby = world.getNearbyEntities(supportBox);
        if (nearby != null && !nearby.isEmpty()) {
            Tag<EntityType> immuneTag = getDoesNotBreakBrittleIceTag();
            List<Entity> candidates = new ArrayList<>();
            List<Entity> overBlock = new ArrayList<>();

            for (Entity entity : nearby) {
                if (entity instanceof LivingEntity
                    && entity.isOnGround()
                    && (!(entity instanceof Player) || ((Player)entity).getGameMode() != GameMode.SPECTATOR)) {
                    EntityType entityType = entity.getType();
                    if (immuneTag == null || entityType == null || !immuneTag.isTagged(entityType)) {
                        BoundingBox entityBox = entity.getBoundingBox();
                        if (entityBox == null || !(entityBox.getMinY() < y + 0.99) && !(entityBox.getMinY() > y + 1.21)) {
                            candidates.add(entity);
                            Location location = entity.getLocation();
                            if (location != null && location.getBlockX() == x && location.getBlockZ() == z) {
                                overBlock.add(entity);
                            }
                        }
                    }
                }
            }

            List<Entity> eligible;
            if (!overBlock.isEmpty()) {
                eligible = overBlock;
            } else if (candidates.size() == 1) {
                eligible = candidates;
            } else {
                eligible = new ArrayList<>();

                for (Entity entity : candidates) {
                    Location location = entity.getLocation();
                    if (location != null && BlockUtils.isAir(world.getBlockAt(location.getBlockX(), y, location.getBlockZ()).getType())) {
                        eligible.add(entity);
                    }
                }

                if (eligible.isEmpty()) {
                    return null;
                }
            }

            double centerX = x + 0.5;
            double centerZ = z + 0.5;
            BlockFadeListener.BrittleIceActor bestActor = null;
            int bestPriority = -1;
            double bestDistanceSq = Double.MAX_VALUE;

            for (Entity entity : eligible) {
                String user = EntityUtils.getBreakUser(entity, "#entity");
                if (user != null && !user.isEmpty()) {
                    boolean isPlayer = entity instanceof Player;
                    int priority = isPlayer ? 2 : 0;
                    if (preferred != null && user.equals(preferred.user)) {
                        priority++;
                    }

                    Location location = entity.getLocation();
                    double distanceSq = location == null
                        ? Double.MAX_VALUE
                        : (location.getX() - centerX) * (location.getX() - centerX) + (location.getZ() - centerZ) * (location.getZ() - centerZ);
                    if (priority > bestPriority || priority == bestPriority && distanceSq < bestDistanceSq) {
                        bestPriority = priority;
                        bestDistanceSq = distanceSq;
                        bestActor = new BlockFadeListener.BrittleIceActor(user, isPlayer, now);
                    }
                }
            }

            return bestActor;
        } else {
            return null;
        }
    }

    private static Tag<EntityType> getDoesNotBreakBrittleIceTag() {
        if (Bukkit.getServer() == null) {
            return null;
        }

        try {
            return Bukkit.getTag("entity_types", NamespacedKey.minecraft("does_not_break_brittle_ice"), EntityType.class);
        } catch (IllegalStateException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void handleBrittleIceFade(BlockFadeEvent event, Block block, Material type, World world) {
        BlockState newState = event.getNewState();
        Material newType = newState != null ? newState.getType() : Material.AIR;
        boolean cracking = newType == type;
        long now = System.currentTimeMillis();
        if (cracking || !consumeLoggedBrittleIceBreak(block, now)) {
            boolean directBreak = false;
            BlockFadeListener.BrittleIceActor actor;
            if (cracking) {
                BlockFadeListener.BrittleIceActor pending = consumeActor(BRITTLE_ICE_PENDING_ACTORS, block, now, 1000L);
                if (pending != null) {
                    BRITTLE_ICE_PROPAGATIONS.remove(brittleIceKey(block));
                    actor = pending;
                    BRITTLE_ICE_LAST_ACTORS.put(brittleIceKey(block), new BlockFadeListener.BrittleIceActor(actor.user, actor.isPlayer, now));
                } else {
                    BlockFadeListener.BrittleIceActor propagated = consumeActor(BRITTLE_ICE_PROPAGATIONS, block, now, 250L);
                    if (propagated != null) {
                        actor = propagated;
                    } else {
                        BlockFadeListener.BrittleIceActor standing = findStandingBrittleIceActor(block, now, null);
                        if (standing != null) {
                            actor = standing;
                            BRITTLE_ICE_LAST_ACTORS.put(brittleIceKey(block), new BlockFadeListener.BrittleIceActor(actor.user, actor.isPlayer, now));
                        } else {
                            actor = new BlockFadeListener.BrittleIceActor("#brittle_ice", false, now);
                        }
                    }
                }
            } else {
                BlockFadeListener.BrittleIceActor pending = consumeActor(BRITTLE_ICE_PENDING_ACTORS, block, now, 1000L);
                BlockFadeListener.BrittleIceActor last = consumeActor(BRITTLE_ICE_LAST_ACTORS, block, now, 5000L);
                BlockFadeListener.BrittleIceActor propagated = consumeActor(BRITTLE_ICE_PROPAGATIONS, block, now, 250L);
                if (pending != null) {
                    actor = pending;
                    directBreak = true;
                } else if (propagated != null) {
                    actor = propagated;
                } else {
                    BlockFadeListener.BrittleIceActor standing = findStandingBrittleIceActor(block, now, last);
                    if (standing != null) {
                        actor = standing;
                    } else {
                        actor = new BlockFadeListener.BrittleIceActor("#brittle_ice", false, now);
                    }

                    directBreak = true;
                }

                if (directBreak) {
                    recordBrittleIcePropagation(block, type, actor, now);
                }
            }

            Config config = Config.getConfig(world);
            if (config != null && (actor.isPlayer || config.ENTITY_CHANGE)) {
                if (cracking) {
                    if (config.BLOCK_PLACE) {
                        BlockState before = block.getState();
                        BlockData newData = newState.getBlockData();
                        Queue.queueBlockPlace(actor.user, before, type, before, newType, -1, 0, newData != null ? newData.getAsString() : null);
                    }
                } else if (config.BLOCK_BREAK) {
                    BlockBreakListener.processBlockBreak(null, actor.user, block, true, 0);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockFade(BlockFadeEvent event) {
        Block block = event.getBlock();
        Material type = block.getType();
        if (event.isCancelled()) {
            if (isBrittleIce(type)) {
                String key = brittleIceKey(block);
                BRITTLE_ICE_PENDING_ACTORS.remove(key);
                BRITTLE_ICE_PROPAGATIONS.remove(key);
            }
        } else {
            World world = block.getWorld();
            if (BlockGroup.FIRE.contains(type)) {
                if (!Config.getConfig(world).FIRE_EXTINGUISH) {
                    return;
                }

                BlockState newState = event.getNewState();
                Material newType = newState.getType();
                if (newType == Material.AIR || newType == Material.CAVE_AIR || newType == Material.VOID_AIR) {
                    Queue.queueBlockBreak("#fire", block.getState(), type, block.getBlockData().getAsString(), 0);
                }
            } else if (type.equals(Material.TURTLE_EGG)) {
                if (!Config.getConfig(world).ENTITY_CHANGE) {
                    return;
                }

                Queue.queueBlockBreak("#turtle", block.getState(), type, block.getBlockData().getAsString(), 0);
            } else if (type == Material.SCAFFOLDING) {
                if (event.getNewState().getType() == Material.SCAFFOLDING) {
                    return;
                }

                if (BlockUtil.isFloatingScaffolding(block.getBlockData())) {
                    return;
                }

                if (!Config.getConfig(world).NATURAL_BREAK) {
                    CacheHandler.interactCache.remove(scaffoldingCacheKey(world, block.getX(), block.getY(), block.getZ()));
                    return;
                }

                String user = consumeScaffoldingBreaker(world, block.getX(), block.getY(), block.getZ());
                BlockBreakListener.processBlockBreak(null, user, block, true, 0);
            } else if (isBrittleIce(type)) {
                handleBrittleIceFade(event, block, type, world);
            }
        }
    }

    private static final class BrittleIceActor {
        private final String user;
        private final boolean isPlayer;
        private final long timestamp;

        private BrittleIceActor(String user, boolean isPlayer, long timestamp) {
            this.user = user;
            this.isPlayer = isPlayer;
            this.timestamp = timestamp;
        }
    }
}
