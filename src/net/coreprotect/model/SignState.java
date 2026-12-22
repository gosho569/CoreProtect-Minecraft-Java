package net.coreprotect.model;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.BlockUtils;
import org.bukkit.DyeColor;
import org.bukkit.block.Sign;

public final class SignState {
    private final String[] lines;
    private final int color;
    private final int colorSecondary;
    private final boolean frontGlowing;
    private final boolean backGlowing;
    private final boolean waxed;

    public SignState(String[] lines, int color, int colorSecondary, boolean frontGlowing, boolean backGlowing, boolean waxed) {
        if (lines.length != 8) {
            throw new IllegalArgumentException("A sign snapshot requires eight lines");
        }

        this.lines = (String[])lines.clone();
        this.color = color;
        this.colorSecondary = colorSecondary;
        this.frontGlowing = frontGlowing;
        this.backGlowing = backGlowing;
        this.waxed = waxed;
    }

    public static SignState read(ResultSet result) throws SQLException {
        String[] lines = new String[8];

        for (int index = 0; index < lines.length; index++) {
            lines[index] = result.getString("line_" + (index + 1));
        }

        int data = result.getInt("data");
        return new SignState(
            lines,
            result.getInt("color"),
            result.getInt("color_secondary"),
            BlockUtils.isSideGlowing(true, data),
            BlockUtils.isSideGlowing(false, data),
            result.getInt("waxed") == 1
        );
    }

    public static SignState capture(Sign sign) {
        String[] lines = new String[8];

        for (int index = 0; index < lines.length; index++) {
            lines[index] = PaperAdapter.ADAPTER.getLine(sign, index);
        }

        return new SignState(
            lines,
            BukkitAdapter.ADAPTER.getColor(sign, true),
            BukkitAdapter.ADAPTER.getColor(sign, false),
            BukkitAdapter.ADAPTER.isGlowing(sign, true),
            BukkitAdapter.ADAPTER.isGlowing(sign, false),
            BukkitAdapter.ADAPTER.isWaxed(sign)
        );
    }

    public String getLine(int index) {
        return this.lines[index] == null ? "" : this.lines[index];
    }

    public boolean hasText() {
        for (int index = 0; index < this.lines.length; index++) {
            if (!this.getLine(index).isEmpty()) {
                return true;
            }
        }

        return false;
    }

    public SignState withDecoration(int frontColor, int backColor, boolean frontGlow, boolean backGlow, boolean isWaxed) {
        return new SignState(this.lines, frontColor, backColor, frontGlow, backGlow, isWaxed);
    }

    public SignState withFace(SignState source, boolean front) {
        String[] merged = (String[])this.lines.clone();
        int start = front ? 0 : 4;
        System.arraycopy(source.lines, start, merged, start, 4);
        return new SignState(
            merged,
            front ? source.color : this.color,
            front ? this.colorSecondary : source.colorSecondary,
            front ? source.frontGlowing : this.frontGlowing,
            front ? this.backGlowing : source.backGlowing,
            this.waxed
        );
    }

    public int getColor(boolean front) {
        return front ? this.color : this.colorSecondary;
    }

    private int appliedColor(boolean front) {
        int rgb = this.getColor(front);
        return rgb == 0 ? DyeColor.BLACK.getColor().asRGB() : rgb;
    }

    public boolean isGlowing(boolean front) {
        return front ? this.frontGlowing : this.backGlowing;
    }

    public boolean isWaxed() {
        return this.waxed;
    }

    public void apply(Sign sign) {
        for (int index = 0; index < this.lines.length; index++) {
            BukkitAdapter.ADAPTER.setLine(sign, index, this.getLine(index));
        }

        for (int face = 0; face < 2; face++) {
            boolean front = face == 0;
            BukkitAdapter.ADAPTER.setColor(sign, front, this.appliedColor(front));
            BukkitAdapter.ADAPTER.setGlowing(sign, front, this.isGlowing(front));
        }

        BukkitAdapter.ADAPTER.setWaxed(sign, this.waxed);
    }

    public boolean hasChanges(SignState other, boolean front) {
        int firstLine = front ? 0 : 4;

        for (int index = firstLine; index < firstLine + 4; index++) {
            if (!Objects.equals(this.getLine(index), other.getLine(index))) {
                return true;
            }
        }

        return this.appliedColor(front) != other.appliedColor(front) || this.isGlowing(front) != other.isGlowing(front) || this.waxed != other.waxed;
    }

    public boolean matchesChanges(SignState source, SignState target, boolean front) {
        int firstLine = front ? 0 : 4;

        for (int index = firstLine; index < firstLine + 4; index++) {
            if (!Objects.equals(source.getLine(index), target.getLine(index)) && !Objects.equals(this.getLine(index), source.getLine(index))) {
                return false;
            }
        }

        return (source.appliedColor(front) == target.appliedColor(front) || this.appliedColor(front) == source.appliedColor(front))
            && (source.isGlowing(front) == target.isGlowing(front) || this.isGlowing(front) == source.isGlowing(front))
            && (source.waxed == target.waxed || this.waxed == source.waxed);
    }

    public void applyChanges(Sign sign, SignState source, boolean front) {
        int firstLine = front ? 0 : 4;

        for (int index = firstLine; index < firstLine + 4; index++) {
            if (!Objects.equals(source.getLine(index), this.getLine(index))) {
                BukkitAdapter.ADAPTER.setLine(sign, index, this.getLine(index));
            }
        }

        if (source.appliedColor(front) != this.appliedColor(front)) {
            BukkitAdapter.ADAPTER.setColor(sign, front, this.appliedColor(front));
        }

        if (source.isGlowing(front) != this.isGlowing(front)) {
            BukkitAdapter.ADAPTER.setGlowing(sign, front, this.isGlowing(front));
        }

        if (source.waxed != this.waxed) {
            BukkitAdapter.ADAPTER.setWaxed(sign, this.waxed);
        }
    }
}
