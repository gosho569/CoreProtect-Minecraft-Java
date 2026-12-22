package net.coreprotect.bukkit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.model.BlockGroup;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.PointedDripstone;

public class Bukkit_v26_2 extends Bukkit_v1_21_11 {
    private static final Pattern VERTICAL_DIRECTION = Pattern.compile("(?:\\[|,)vertical_direction=(up|down)(?=,|\\])");

    public Bukkit_v26_2() {
        this.initializeBlockGroups();
    }

    private void initializeBlockGroups() {
        BlockGroup.TRACK_TOP_BOTTOM.add(Material.SULFUR_SPIKE);
        BlockGroup.VERTICAL_TOP_BOTTOM.add(Material.SULFUR_SPIKE);
    }

    @Override
    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        return this.isAttached(block, scanBlock, blockData, scanMin, ConfigHandler.isPaper);
    }

    boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin, boolean paper) {
        return !paper && !(blockData instanceof PointedDripstone) && blockData != null && this.isNonPaperSpeleothem(blockData.getMaterial())
            ? isVerticalDirectionAttached(block, scanBlock, blockData)
            : super.isAttached(block, scanBlock, blockData, scanMin);
    }

    protected boolean isNonPaperSpeleothem(Material material) {
        return material == Material.SULFUR_SPIKE;
    }

    protected static boolean isVerticalDirectionAttached(Block block, Block scanBlock, BlockData blockData) {
        String state = blockData.getAsString();
        if (state == null) {
            return false;
        }

        Matcher direction = VERTICAL_DIRECTION.matcher(state);
        if (!direction.find()) {
            return false;
        }

        BlockFace support = "up".equals(direction.group(1)) ? BlockFace.DOWN : BlockFace.UP;
        return scanBlock.getRelative(support).getLocation().equals(block.getLocation());
    }
}
