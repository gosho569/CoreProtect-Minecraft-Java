package net.coreprotect.bukkit;

import net.coreprotect.model.BlockGroup;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;

public class Bukkit_v26_4 extends Bukkit_v26_3 {
    public Bukkit_v26_4() {
        this.initializeBlockGroups();
    }

    @Override
    void initializeBlockGroups() {
        BlockGroup.TRACK_ANY.add(Material.ICE_CRYSTAL);
        BlockGroup.UPDATE_STATE.add(Material.ICE_CRYSTAL);
        BlockGroup.NON_ATTACHABLE.add(Material.ICE_CRYSTAL);
        BlockGroup.TRACK_TOP_BOTTOM.add(Material.ICICLE);
        BlockGroup.VERTICAL_TOP_BOTTOM.add(Material.ICICLE);
        BlockGroup.NON_ATTACHABLE.add(Material.ICICLE);
    }

    @Override
    protected boolean isNonPaperSpeleothem(Material material) {
        return material == Material.ICICLE || super.isNonPaperSpeleothem(material);
    }

    @Override
    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        if (blockData instanceof Directional && blockData.getMaterial() == Material.ICE_CRYSTAL) {
            BlockFace facing = ((Directional)blockData).getFacing();
            return scanBlock.getRelative(facing.getOppositeFace()).getLocation().equals(block.getLocation());
        } else {
            return super.isAttached(block, scanBlock, blockData, scanMin);
        }
    }
}
