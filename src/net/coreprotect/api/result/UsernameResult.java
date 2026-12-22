package net.coreprotect.api.result;

import net.coreprotect.model.action.LookupActions;

public class UsernameResult implements CoreProtectResult {
    private final long time;
    private final String uuid;
    private final String username;
    private final String player;

    public UsernameResult(long time, String uuid, String username, String player) {
        this.time = time;
        this.uuid = uuid == null ? "" : uuid;
        this.username = username == null ? "" : username;
        this.player = player == null ? "" : player;
    }

    @Override
    public int getActionId() {
        return 9;
    }

    @Override
    public String getActionString() {
        return LookupActions.getActionString(this.getActionId());
    }

    @Override
    public String getPlayer() {
        return this.player;
    }

    @Override
    public long getTimestamp() {
        return this.time * 1000L;
    }

    public String getUsername() {
        return this.username;
    }

    public String getUuid() {
        return this.uuid;
    }

    @Override
    public int getX() {
        return 0;
    }

    @Override
    public int getY() {
        return 0;
    }

    @Override
    public int getZ() {
        return 0;
    }

    @Override
    public String worldName() {
        return "";
    }
}
