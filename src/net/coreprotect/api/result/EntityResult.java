package net.coreprotect.api.result;

import java.util.UUID;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.utility.EntityUtils;
import org.bukkit.entity.EntityType;

public class EntityResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String victim;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int type;
    private final int actionId;
    private final int rolledBack;
    private final UUID entityId;

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack) {
        this(time, username, world, x, y, z, type, actionId, rolledBack, null, null);
    }

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack, UUID entityId) {
        this(time, username, world, x, y, z, type, actionId, rolledBack, entityId, null);
    }

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack, UUID entityId, String victim) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.victim = actionId == 3 && type == 0 && victim != null && !victim.isEmpty() ? victim : null;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.actionId = actionId;
        this.rolledBack = rolledBack;
        this.entityId = entityId;
    }

    @Override
    public int getActionId() {
        return this.actionId;
    }

    @Override
    public String getActionString() {
        return LookupActions.getActionString(this.actionId);
    }

    @Override
    public String getPlayer() {
        return this.username;
    }

    public String getVictim() {
        return this.victim;
    }

    @Override
    public long getTimestamp() {
        return this.time * 1000L;
    }

    public EntityType getEntityType() {
        return this.actionId == 3 && this.type == 0 ? EntityType.PLAYER : EntityUtils.getEntityType(this.type);
    }

    @Override
    public int getX() {
        return this.x;
    }

    @Override
    public int getY() {
        return this.y;
    }

    @Override
    public int getZ() {
        return this.z;
    }

    public UUID getEntityId() {
        return this.entityId;
    }

    public boolean isRolledBack() {
        return this.rolledBack == 1 || this.rolledBack == 3;
    }

    @Override
    public String worldName() {
        return this.world;
    }
}
