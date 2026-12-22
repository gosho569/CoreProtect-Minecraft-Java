package net.coreprotect.api.result;

import java.util.UUID;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.action.SessionActions;
import net.coreprotect.utility.WorldUtils;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;

public class ParseResult implements CoreProtectResult {
    private final String[] parse;

    public ParseResult(String[] data) {
        this.parse = data == null ? new String[0] : (String[])data.clone();
    }

    @Override
    public int getActionId() {
        return this.isUsernameRow() ? 9 : this.getInt(7, -1);
    }

    @Override
    public String getActionString() {
        int actionID = this.getActionId();
        return this.parse.length < 13 && actionID >= 0 && this.getInt(6, -1) == 0
            ? SessionActions.getActionString(actionID)
            : LookupActions.getActionString(actionID);
    }

    @Deprecated
    public int getData() {
        return this.getInt(6, 0);
    }

    @Override
    public String getPlayer() {
        String player = this.getValue(this.isUsernameRow() ? 2 : 1);
        return player == null ? "" : player;
    }

    @Deprecated
    public int getTime() {
        return this.getInt(0, 0);
    }

    @Override
    public long getTimestamp() {
        try {
            return Math.multiplyExact(Long.parseLong(this.getValue(0)), 1000L);
        } catch (NumberFormatException | ArithmeticException ignored) {
            return 0L;
        }
    }

    public Material getType() {
        if (this.parse.length < 13) {
            return null;
        }

        int actionID = this.getActionId();
        return this.isEntityAction(actionID) ? null : BlockResultValues.material(this.getInt(5, -1), this.getData());
    }

    public BlockData getBlockData() {
        if (this.parse.length < 13) {
            return null;
        } else {
            return this.isEntityAction(this.getActionId()) ? null : BlockResultValues.blockData(this.getInt(5, -1), this.parse[12], this::getType);
        }
    }

    public EntityType getEntityType() {
        return this.parse.length >= 13 && this.isEntityAction(this.getActionId()) ? BlockResultValues.entityType(this.getInt(5, -1), this.getActionId()) : null;
    }

    @Override
    public int getX() {
        return this.parse.length >= 8 ? this.getInt(2, 0) : 0;
    }

    @Override
    public int getY() {
        return this.parse.length >= 8 ? this.getInt(3, 0) : 0;
    }

    @Override
    public int getZ() {
        return this.parse.length >= 8 ? this.getInt(4, 0) : 0;
    }

    public boolean isRolledBack() {
        return this.parse.length < 13 ? false : BlockResultValues.isRolledBack(this.getInt(8, 0));
    }

    @Override
    public String worldName() {
        int world = this.parse.length >= 8 ? this.getInt(this.parse.length < 13 ? 5 : 9, -1) : -1;
        return world < 0 ? "" : WorldUtils.getWorldName(world);
    }

    private boolean isEntityAction(int actionId) {
        return actionId != 3 && actionId != 13 ? actionId == 2 && this.parse.length > 14 && this.getInt(13, -1) == 4 : true;
    }

    private boolean isUsernameRow() {
        if (this.parse.length == 3 && this.parse[1] != null && this.parse[1].length() == 36) {
            try {
                UUID.fromString(this.parse[1]);
                return true;
            } catch (IllegalArgumentException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    private String getValue(int index) {
        return index < this.parse.length ? this.parse[index] : null;
    }

    private int getInt(int index, int fallback) {
        String value = this.getValue(index);
        if (value != null) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException var5) {
            }
        }

        return fallback;
    }
}
