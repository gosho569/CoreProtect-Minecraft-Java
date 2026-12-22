package net.coreprotect.bukkit;

import net.coreprotect.model.BlockGroup;
import org.bukkit.Material;

public class Bukkit_v26_3 extends Bukkit_v26_2 {
    public Bukkit_v26_3() {
        this.initializeBlockGroups();
    }

    private void initializeBlockGroups() {
        BlockGroup.TRACK_TOP.add(Material.RED_SHRUB);
        BlockGroup.NON_ATTACHABLE.add(Material.RED_SHRUB);
        BlockGroup.NATURAL_BLOCKS.add(Material.RED_SHRUB);
        BlockGroup.TRACK_SIDE.add(Material.SHELF_MUSHROOM);
        BlockGroup.NON_ATTACHABLE.add(Material.SHELF_MUSHROOM);
        BlockGroup.NATURAL_BLOCKS.add(Material.SHELF_MUSHROOM);
        BlockGroup.TRACK_SIDE.add(Material.STRAW_BED);
    }
}
