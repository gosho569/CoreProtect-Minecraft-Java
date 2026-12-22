package net.coreprotect.bukkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.utility.AdapterMethods;
import net.coreprotect.utility.BlockTypeUtils;
import org.bukkit.Art;
import org.bukkit.Bukkit;
import org.bukkit.ExplosionResult;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockType;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.SideChaining;
import org.bukkit.block.data.SideChaining.ChainPart;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Wolf;
import org.bukkit.entity.Wolf.Variant;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public class Bukkit_v1_21 extends Bukkit_v1_20 {
    private final Set<Material> copperChests = blockMaterials("copper_chests", "COPPER_CHEST");
    private final Set<Material> shelves = blockMaterials("wooden_shelves", "_SHELF");

    @Override
    public boolean hasBodyItemSlot() {
        return true;
    }

    @Override
    public ItemStack getBodyItem(EntityEquipment equipment) {
        return equipment.getItem(EquipmentSlot.BODY);
    }

    @Override
    public void setBodyItem(EntityEquipment equipment, ItemStack item) {
        equipment.setItem(EquipmentSlot.BODY, item);
    }

    public Bukkit_v1_21() {
        this.initializeBlockGroups();
        BlockGroup.LANTERNS.addAll(blockMaterials("lanterns", "COPPER_LANTERN"));
        this.initializeTrapdoorBlocks();
        BlockGroup.INTERACT_BLOCKS.addAll(this.copperChestMaterials());
        BlockGroup.CONTAINERS.addAll(this.copperChestMaterials());
        BlockGroup.UPDATE_STATE.addAll(this.copperChestMaterials());
        BlockGroup.CONTAINERS.addAll(this.shelfMaterials());
    }

    private void initializeBlockGroups() {
        BlockGroup.CONTAINERS.add(Material.CRAFTER);
        BlockGroup.INTERACT_BLOCKS.add(Material.CRAFTER);
        BlockGroup.UPDATE_STATE.add(Material.CRAFTER);
        Material paleHangingMoss = Material.getMaterial("PALE_HANGING_MOSS");
        if (paleHangingMoss != null) {
            BlockGroup.TRACK_BOTTOM.add(paleHangingMoss);
            BlockGroup.VERTICAL_BOTTOM.add(paleHangingMoss);
            BlockGroup.NON_ATTACHABLE.add(paleHangingMoss);
        }

        Material resinClump = Material.getMaterial("RESIN_CLUMP");
        if (resinClump != null) {
            BlockGroup.TRACK_ANY.add(resinClump);
            BlockGroup.MULTIFACE.add(resinClump);
            BlockGroup.NON_ATTACHABLE.add(resinClump);
        }

        Material copperTorch = Material.getMaterial("COPPER_TORCH");
        if (copperTorch != null) {
            BlockGroup.TRACK_TOP.add(copperTorch);
            BlockGroup.NON_ATTACHABLE.add(copperTorch);
            BlockGroup.UPDATE_STATE.add(copperTorch);
        }

        Material copperWallTorch = Material.getMaterial("COPPER_WALL_TORCH");
        if (copperWallTorch != null) {
            BlockGroup.TRACK_SIDE.add(copperWallTorch);
            BlockGroup.NON_ATTACHABLE.add(copperWallTorch);
            BlockGroup.UPDATE_STATE.add(copperWallTorch);
        }
    }

    private void initializeTrapdoorBlocks() {
        for (Material value : Tag.TRAPDOORS.getValues()) {
            if (value != Material.IRON_TRAPDOOR) {
                BlockGroup.INTERACT_BLOCKS.add(value);
                BlockGroup.SAFE_INTERACT_BLOCKS.add(value);
            }
        }
    }

    @Override
    public boolean hasBlockType(String key) {
        return this.getBlockType(key) != null;
    }

    @Override
    public BlockData createBlockData(String key) {
        try {
            BlockType blockType = this.getBlockType(key);
            return blockType == null ? null : blockType.createBlockData();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public BlockData createBlockDataFromString(String blockData) {
        try {
            BlockType blockType = this.getBlockType(BlockTypeUtils.getBlockDataKey(blockData));
            if (blockType == null) {
                return null;
            }

            String states = BlockTypeUtils.getBlockDataStates(blockData);
            return states == null ? blockType.createBlockData() : blockType.createBlockData(states);
        } catch (Exception e) {
            return null;
        }
    }

    private BlockType getBlockType(String key) {
        NamespacedKey namespacedKey = NamespacedKey.fromString(BlockTypeUtils.normalizeKey(key));
        if (namespacedKey == null) {
            return null;
        }

        if ("minecraft".equals(namespacedKey.getNamespace())) {
            Material material = Material.matchMaterial(namespacedKey.getKey());
            if (material == null || !material.isBlock()) {
                return null;
            }
        }

        return org.bukkit.Registry.BLOCK.get(namespacedKey);
    }

    @Override
    public EntityType getEntityType(Material material) {
        switch (material) {
            case END_CRYSTAL:
                return EntityType.valueOf("END_CRYSTAL");
            default:
                return EntityType.UNKNOWN;
        }
    }

    @Override
    public Object getRegistryKey(Object value) {
        if (!(value instanceof Keyed)) {
            return null;
        }

        try {
            NamespacedKey key = ((Keyed)value).getKey();
            return key == null ? null : key.toString();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    @Override
    public Object getRegistryValue(String key, Object tClass) {
        if (key != null && tClass instanceof Class && Keyed.class.isAssignableFrom((Class<?>)tClass)) {
            NamespacedKey namespacedKey = NamespacedKey.fromString(key);
            if (namespacedKey == null) {
                return null;
            }

            org.bukkit.Registry<?> registry = Bukkit.getRegistry((Class)tClass);
            return registry == null ? null : registry.get(namespacedKey);
        } else {
            return null;
        }
    }

    @Override
    public String getPaintingArtKey(Painting painting) {
        try {
            NamespacedKey key = org.bukkit.Registry.ART.getKey(painting.getArt());
            if (key != null) {
                return this.normalizePaintingArtKey(key.toString());
            }
        } catch (Exception var3) {
        }

        return this.normalizePaintingArtKey(super.getPaintingArtKey(painting));
    }

    @Override
    public Art getPaintingArt(String name) {
        NamespacedKey key = NamespacedKey.fromString(this.normalizePaintingArtLookupKey(name));
        if (key != null) {
            Art art = org.bukkit.Registry.ART.get(key);
            if (art != null) {
                return art;
            }
        }

        return super.getPaintingArt(name);
    }

    private String normalizePaintingArtKey(String name) {
        if (name == null) {
            return "";
        }

        String normalized = name.toLowerCase(Locale.ROOT).trim();
        return normalized.startsWith("minecraft:") ? normalized.substring("minecraft:".length()) : normalized;
    }

    private String normalizePaintingArtLookupKey(String name) {
        String normalized = this.normalizePaintingArtKey(name);
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }

    @Override
    public void getWolfVariant(Wolf wolf, List<Object> info) {
        info.add(this.getRegistryKey(wolf.getVariant()));
    }

    @Override
    public void setWolfVariant(Wolf wolf, Object value) {
        Variant variant = resolveRegistryValue(this, value, Variant.class);
        if (variant != null) {
            wolf.setVariant(variant);
        }
    }

    @Override
    public boolean isCrafter(InventoryType type) {
        return type == InventoryType.CRAFTER;
    }

    @Override
    public boolean isCopperChest(Material material) {
        return material != Material.CHEST && this.copperChests.contains(material);
    }

    @Override
    public boolean isShelf(Material material) {
        return this.shelves.contains(material);
    }

    @Override
    public Set<Material> copperChestMaterials() {
        return this.copperChests;
    }

    @Override
    public Set<Material> shelfMaterials() {
        return this.shelves;
    }

    static Set<Material> blockMaterials(String tagName, String fallbackSuffix) {
        Set<Material> materials = new HashSet<>();
        Tag<Material> tag = getMaterialTag("blocks", tagName);
        if (tag != null) {
            materials.addAll(tag.getValues());
            materials.remove(null);
        }

        if (materials.isEmpty()) {
            addMaterialsEndingWith(materials, fallbackSuffix);
        }

        return Collections.unmodifiableSet(materials);
    }

    @Override
    public List<Location> getShelfInteractionLocations(Block block, BlockFace blockFace) {
        List<Location> locations = new ArrayList<>();
        BlockData blockData = block.getBlockData();
        BlockFace facing = getShelfFacing(blockData);
        if (facing == null) {
            locations.add(block.getLocation());
            return locations;
        }

        if (blockFace != facing) {
            return locations;
        }

        String sideChain = getShelfSideChain(blockData);
        if ("UNCONNECTED".equals(sideChain)) {
            locations.add(block.getLocation());
            return locations;
        }

        Block center = block;
        int directionX = facing.getModX();
        int directionZ = facing.getModZ();
        if ("LEFT".equals(sideChain)) {
            center = center.getRelative(directionZ, 0, -directionX);
        } else if ("RIGHT".equals(sideChain)) {
            center = center.getRelative(-directionZ, 0, directionX);
        }

        String centerSideChain = getShelfSideChain(center.getBlockData());
        if (centerSideChain == null) {
            locations.add(block.getLocation());
            return locations;
        } else {
            locations.add(center.getLocation());
            if (!"CENTER".equals(centerSideChain)) {
                locations.add(block.getLocation());
                return locations;
            } else {
                locations.add(center.getRelative(-directionZ, 0, directionX).getLocation());
                locations.add(center.getRelative(directionZ, 0, -directionX).getLocation());
                return locations;
            }
        }
    }

    private static Tag<Material> getMaterialTag(String registry, String key) {
        return Bukkit.getTag(registry, NamespacedKey.minecraft(key), Material.class);
    }

    private static void addMaterialsEndingWith(Set<Material> materials, String suffix) {
        for (Material material : Material.values()) {
            if (material.name().endsWith(suffix)) {
                materials.add(material);
            }
        }
    }

    private static BlockFace getShelfFacing(BlockData blockData) {
        return blockData instanceof Directional ? ((Directional)blockData).getFacing() : null;
    }

    private static String getShelfSideChain(BlockData blockData) {
        try {
            if (blockData instanceof SideChaining) {
                ChainPart part = ((SideChaining)blockData).getSideChain();
                return part == null ? null : part.name();
            }
        } catch (LinkageError var3) {
        }

        try {
            Object part = AdapterMethods.invokeNoArguments(blockData, "getSideChain");
            return part instanceof Enum ? ((Enum)part).name() : null;
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    @Override
    public boolean shouldLogExplosion(Event event) {
        ExplosionResult result = null;
        if (event instanceof EntityExplodeEvent) {
            result = ((EntityExplodeEvent)event).getExplosionResult();
        } else if (event instanceof BlockExplodeEvent) {
            result = ((BlockExplodeEvent)event).getExplosionResult();
        }

        return result != ExplosionResult.KEEP && result != ExplosionResult.TRIGGER_BLOCK;
    }
}
