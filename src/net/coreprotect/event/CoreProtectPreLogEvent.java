package net.coreprotect.event;

import net.coreprotect.utility.StringUtils;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

public class CoreProtectPreLogEvent extends Event implements Cancellable {
    private static final HandlerList handlers = new HandlerList();
    private boolean cancelled = false;
    private String user;
    private Location location;
    private final CoreProtectPreLogEvent.Action action;
    private final int actionId;
    private final Material material;
    private final EntityType entityType;
    private final String message;

    public CoreProtectPreLogEvent(String user, Location location) {
        this(user, location, CoreProtectPreLogEvent.Action.UNKNOWN, -1, null, null, null);
    }

    public CoreProtectPreLogEvent(
        String user, Location location, CoreProtectPreLogEvent.Action action, int actionId, Material material, EntityType entityType, String message
    ) {
        super(Bukkit.getServer() == null || !Bukkit.isPrimaryThread());
        this.user = StringUtils.normalizeUsername(user);
        this.location = cloneLocation(location);
        this.action = action == null ? CoreProtectPreLogEvent.Action.UNKNOWN : action;
        this.actionId = actionId;
        this.material = material;
        this.entityType = entityType;
        this.message = message;
    }

    @Deprecated
    public CoreProtectPreLogEvent(String user) {
        this(user, null);
    }

    public String getUser() {
        return this.user;
    }

    public Location getLocation() {
        return cloneLocation(this.location);
    }

    public CoreProtectPreLogEvent.Action getAction() {
        return this.action;
    }

    public int getActionId() {
        return this.actionId;
    }

    public Material getMaterial() {
        return this.material;
    }

    public EntityType getEntityType() {
        return this.entityType;
    }

    public String getMessage() {
        return this.message;
    }

    @Override
    public boolean isCancelled() {
        return this.cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    public void setUser(String newUser) {
        if (newUser != null && !newUser.isEmpty()) {
            this.user = StringUtils.normalizeUsername(newUser);
        } else {
            throw new IllegalArgumentException("Invalid user");
        }
    }

    public void setLocation(Location newLocation) {
        if (newLocation == null) {
            throw new IllegalArgumentException("Invalid location");
        }

        Location copy = cloneLocation(newLocation);
        if (copy.getWorld() == null) {
            throw new IllegalArgumentException("Invalid location");
        }

        this.location = copy;
    }

    private static Location cloneLocation(Location location) {
        if (location == null) {
            return null;
        }

        Location cloned = location.clone();
        return cloned != null ? cloned : location;
    }

    @Override
    public HandlerList getHandlers() {
        return handlers;
    }

    public static HandlerList getHandlerList() {
        return handlers;
    }

    public enum Action {
        UNKNOWN,
        BLOCK_BREAK,
        BLOCK_PLACE,
        PLAYER_INTERACTION,
        ENTITY_KILL,
        PLAYER_KILL,
        SIGN_TEXT,
        CONTAINER_TRANSACTION,
        ITEM_TRANSACTION,
        PLAYER_COMMAND,
        ENTITY_SPAWN,
        ENTITY_INTERACTION,
        PLAYER_CHAT,
        PLAYER_SESSION;
    }
}
