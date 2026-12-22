package net.coreprotect.api.result;

import net.coreprotect.model.action.SignActions;
import net.coreprotect.utility.BlockUtils;

public class SignResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int actionId;
    private final int color;
    private final int colorSecondary;
    private final int data;
    private final boolean waxed;
    private final boolean front;
    private final String[] lines;

    public SignResult(
        long time,
        String username,
        String world,
        int x,
        int y,
        int z,
        int actionId,
        int color,
        int colorSecondary,
        int data,
        boolean waxed,
        boolean front,
        String[] lines
    ) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.actionId = actionId;
        this.color = color;
        this.colorSecondary = colorSecondary;
        this.data = data;
        this.waxed = waxed;
        this.front = front;
        this.lines = new String[8];

        for (int index = 0; index < this.lines.length; index++) {
            this.lines[index] = lines != null && index < lines.length && lines[index] != null ? lines[index] : "";
        }
    }

    @Override
    public int getActionId() {
        return this.actionId;
    }

    @Override
    public String getActionString() {
        return SignActions.getActionString(this.actionId);
    }

    public int getColor() {
        return this.color;
    }

    public int getColorSecondary() {
        return this.colorSecondary;
    }

    public int getData() {
        return this.data;
    }

    public String getLine(int line) {
        return line >= 0 && line < this.lines.length ? this.lines[line] : "";
    }

    public String[] getLines() {
        return (String[])this.lines.clone();
    }

    public String getMessage() {
        StringBuilder message = new StringBuilder();
        int startLine = this.front ? 0 : 4;
        int endLine = this.front ? 4 : 8;

        for (int index = startLine; index < endLine; index++) {
            String line = this.lines[index];
            if (!line.isEmpty()) {
                message.append(line);
                if (!line.endsWith(" ")) {
                    message.append(" ");
                }
            }
        }

        return message.toString();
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

    public boolean isBackGlowing() {
        return BlockUtils.isSideGlowing(false, this.data);
    }

    public boolean isFront() {
        return this.front;
    }

    public boolean isFrontGlowing() {
        return BlockUtils.isSideGlowing(true, this.data);
    }

    public boolean isWaxed() {
        return this.waxed;
    }

    @Override
    public String worldName() {
        return this.world;
    }
}
