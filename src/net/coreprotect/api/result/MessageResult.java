package net.coreprotect.api.result;

import net.coreprotect.model.action.LookupActions;

public class MessageResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final String message;
    private final int actionId;

    public MessageResult(long time, String username, String world, int x, int y, int z, String message, int actionId) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.message = message == null ? "" : message;
        this.actionId = actionId;
    }

    @Override
    public int getActionId() {
        return this.actionId;
    }

    @Override
    public String getActionString() {
        return LookupActions.getActionString(this.actionId);
    }

    public String getMessage() {
        return this.message;
    }

    @Override
    public String getPlayer() {
        return this.username;
    }

    @Override
    public long getTimestamp() {
        return this.time * 1000L;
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

    @Override
    public String worldName() {
        return this.world;
    }
}
