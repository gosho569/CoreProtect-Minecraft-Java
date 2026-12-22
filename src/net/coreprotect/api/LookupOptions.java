package net.coreprotect.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;

public final class LookupOptions {
    private final String user;
    private final long time;
    private final long endTime;
    private final RollbackState rollbackState;
    private final int radius;
    private final Location location;
    private final World world;
    private final boolean invalidLocation;
    private final int limitOffset;
    private final int limitCount;
    private final List<Material> includeMaterials;
    private final List<Material> excludeMaterials;
    private final List<String> users;
    private final List<String> excludeUsers;
    private final List<String> victims;
    private final List<String> excludeVictims;
    private final List<String> textStartsWithAny;
    private final List<String> textStartsWithNone;
    private final List<ContainerAction> containerActions;
    private final List<ItemAction> itemActions;
    private final List<InventoryAction> inventoryActions;
    private final List<BlockAction> blockActions;
    private final List<SessionAction> sessionActions;
    private final List<EntityAction> entityActions;
    private final List<EntityType> includeEntities;
    private final List<EntityType> excludeEntities;

    private LookupOptions(LookupOptions.Builder builder) {
        this.user = builder.user;
        this.time = builder.time;
        this.endTime = builder.endTime;
        this.rollbackState = builder.rollbackState;
        this.radius = builder.radius;
        this.location = builder.location;
        this.world = builder.world;
        this.invalidLocation = builder.invalidLocation;
        this.limitOffset = builder.limitOffset;
        this.limitCount = builder.limitCount;
        this.includeMaterials = builder.includeMaterials;
        this.excludeMaterials = builder.excludeMaterials;
        this.users = builder.users;
        this.excludeUsers = builder.excludeUsers;
        this.victims = builder.victims;
        this.excludeVictims = builder.excludeVictims;
        this.textStartsWithAny = builder.textStartsWithAny;
        this.textStartsWithNone = builder.textStartsWithNone;
        this.containerActions = builder.containerActions;
        this.itemActions = builder.itemActions;
        this.inventoryActions = builder.inventoryActions;
        this.blockActions = builder.blockActions;
        this.sessionActions = builder.sessionActions;
        this.entityActions = builder.entityActions;
        this.includeEntities = builder.includeEntities;
        this.excludeEntities = builder.excludeEntities;
    }

    public static LookupOptions.Builder builder() {
        return new LookupOptions.Builder();
    }

    public String getUser() {
        return this.user;
    }

    public int getTime() {
        return LookupFilter.clampToInt(this.time);
    }

    long getTimeSeconds() {
        return this.time;
    }

    public long getEndTime() {
        return this.endTime;
    }

    public RollbackState getRollbackState() {
        return this.rollbackState;
    }

    public int getRadius() {
        return this.radius;
    }

    public Location getLocation() {
        return this.location == null ? null : this.location.clone();
    }

    public World getWorld() {
        return this.world;
    }

    boolean hasInvalidLocation() {
        return this.invalidLocation;
    }

    public int getLimitOffset() {
        return this.limitOffset;
    }

    public int getLimitCount() {
        return this.limitCount;
    }

    public boolean hasLimit() {
        return this.limitOffset >= 0 && this.limitCount >= 0;
    }

    public List<Material> getIncludeMaterials() {
        return this.includeMaterials;
    }

    public List<Material> getExcludeMaterials() {
        return this.excludeMaterials;
    }

    public List<String> getUsers() {
        return this.users;
    }

    public List<String> getExcludeUsers() {
        return this.excludeUsers;
    }

    public List<String> getVictims() {
        return this.victims;
    }

    public List<String> getExcludeVictims() {
        return this.excludeVictims;
    }

    public List<String> getTextStartsWithAny() {
        return this.textStartsWithAny;
    }

    public List<String> getTextStartsWithNone() {
        return this.textStartsWithNone;
    }

    public List<ContainerAction> getContainerActions() {
        return this.containerActions;
    }

    public List<ItemAction> getItemActions() {
        return this.itemActions;
    }

    public List<InventoryAction> getInventoryActions() {
        return this.inventoryActions;
    }

    public List<BlockAction> getBlockActions() {
        return this.blockActions;
    }

    public List<SessionAction> getSessionActions() {
        return this.sessionActions;
    }

    public List<EntityAction> getEntityActions() {
        return this.entityActions;
    }

    public List<EntityType> getIncludeEntities() {
        return this.includeEntities;
    }

    public List<EntityType> getExcludeEntities() {
        return this.excludeEntities;
    }

    public static final class Builder {
        private String user;
        private long time;
        private long endTime;
        private RollbackState rollbackState = RollbackState.ANY;
        private int radius = -1;
        private Location location;
        private World world;
        private boolean invalidLocation;
        private int limitOffset = -1;
        private int limitCount = -1;
        private List<Material> includeMaterials = List.of();
        private List<Material> excludeMaterials = List.of();
        private List<String> users = List.of();
        private List<String> excludeUsers = List.of();
        private List<String> victims = List.of();
        private List<String> excludeVictims = List.of();
        private List<String> textStartsWithAny = List.of();
        private List<String> textStartsWithNone = List.of();
        private List<ContainerAction> containerActions = List.of();
        private List<ItemAction> itemActions = List.of();
        private List<InventoryAction> inventoryActions = List.of();
        private List<BlockAction> blockActions = List.of();
        private List<SessionAction> sessionActions = List.of();
        private List<EntityAction> entityActions = List.of();
        private List<EntityType> includeEntities = List.of();
        private List<EntityType> excludeEntities = List.of();

        private Builder() {
        }

        public LookupOptions.Builder user(String user) {
            this.user = user;
            return this;
        }

        public LookupOptions.Builder time(int time) {
            return this.timeRange(time, 0L);
        }

        public LookupOptions.Builder time(long seconds) {
            return this.timeRange(seconds, 0L);
        }

        public LookupOptions.Builder timeRange(long olderSeconds, long newerSeconds) {
            if (olderSeconds < 0L || newerSeconds < 0L) {
                throw new IllegalArgumentException("Lookup time bounds must be non-negative");
            }

            if (newerSeconds > 0L && newerSeconds >= olderSeconds) {
                throw new IllegalArgumentException("Older time bound must be greater than newer time bound");
            }

            Math.multiplyExact(olderSeconds, 1000L);
            this.time = olderSeconds;
            this.endTime = newerSeconds;
            return this;
        }

        public LookupOptions.Builder rollbackState(RollbackState rollbackState) {
            this.rollbackState = Objects.requireNonNull(rollbackState, "rollbackState");
            return this;
        }

        public LookupOptions.Builder location(Location location) {
            return this.radius(location, 0);
        }

        public LookupOptions.Builder radius(Location location, int radius) {
            if (radius < 0) {
                throw new IllegalArgumentException("Radius must be non-negative");
            }

            this.location = location == null ? null : location.clone();
            this.world = null;
            this.radius = radius;
            this.invalidLocation = location == null;
            return this;
        }

        public LookupOptions.Builder world(World world) {
            this.world = world;
            this.location = null;
            this.radius = -1;
            this.invalidLocation = false;
            return this;
        }

        public LookupOptions.Builder limit(int offset, int count) {
            if (offset >= 0 && count >= 0 || offset == -1 && count == -1) {
                this.limitOffset = offset;
                this.limitCount = count;
                return this;
            } else {
                throw new IllegalArgumentException("Limit requires a non-negative offset and count or (-1, -1)");
            }
        }

        public LookupOptions.Builder includeMaterials(List<Material> materials) {
            this.includeMaterials = List.copyOf(materials);
            return this;
        }

        public LookupOptions.Builder excludeMaterials(List<Material> materials) {
            this.excludeMaterials = List.copyOf(materials);
            return this;
        }

        public LookupOptions.Builder users(List<String> users) {
            this.users = List.copyOf(users);
            return this;
        }

        public LookupOptions.Builder excludeUsers(List<String> users) {
            this.excludeUsers = List.copyOf(users);
            return this;
        }

        public LookupOptions.Builder victims(List<String> victims) {
            this.victims = victimNames(victims);
            return this;
        }

        public LookupOptions.Builder excludeVictims(List<String> victims) {
            this.excludeVictims = victimNames(victims);
            return this;
        }

        private static List<String> victimNames(List<String> victims) {
            List<String> copy = List.copyOf(victims);

            for (String victim : copy) {
                if (victim.isBlank() || victim.strip().startsWith("#")) {
                    throw new IllegalArgumentException("Victim filters require player names");
                }
            }

            return copy;
        }

        public LookupOptions.Builder textStartsWithAny(List<String> prefixes) {
            this.textStartsWithAny = textPrefixes(prefixes);
            return this;
        }

        public LookupOptions.Builder textStartsWithNone(List<String> prefixes) {
            this.textStartsWithNone = textPrefixes(prefixes);
            return this;
        }

        private static List<String> textPrefixes(List<String> prefixes) {
            List<String> copy = List.copyOf(prefixes);
            List<String> stripped = new ArrayList<>(copy.size());

            for (String prefix : copy) {
                String value = prefix.strip();
                if (value.codePointCount(0, value.length()) < 3) {
                    throw new IllegalArgumentException("Text filter prefixes must contain at least three code points");
                }

                stripped.add(value);
            }

            return List.copyOf(stripped);
        }

        public LookupOptions.Builder containerActions(List<ContainerAction> actions) {
            this.containerActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder itemActions(List<ItemAction> actions) {
            this.itemActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder inventoryActions(List<InventoryAction> actions) {
            this.inventoryActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder blockActions(List<BlockAction> actions) {
            this.blockActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder sessionActions(List<SessionAction> actions) {
            this.sessionActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder entityActions(List<EntityAction> actions) {
            this.entityActions = List.copyOf(actions);
            return this;
        }

        public LookupOptions.Builder includeEntities(List<EntityType> entities) {
            this.includeEntities = List.copyOf(entities);
            return this;
        }

        public LookupOptions.Builder excludeEntities(List<EntityType> entities) {
            this.excludeEntities = List.copyOf(entities);
            return this;
        }

        public LookupOptions build() {
            return new LookupOptions(this);
        }
    }
}
