package net.coreprotect.api.result;

public interface CoreProtectResult {
    int getActionId();

    String getActionString();

    String getPlayer();

    long getTimestamp();

    int getX();

    int getY();

    int getZ();

    String worldName();
}
