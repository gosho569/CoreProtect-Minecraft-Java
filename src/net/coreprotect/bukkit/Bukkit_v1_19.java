package net.coreprotect.bukkit;

import java.util.List;
import java.util.Locale;
import net.coreprotect.model.BlockGroup;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.MangrovePropagule;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Frog;
import org.bukkit.entity.Goat;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Tadpole;
import org.bukkit.entity.Boat.Type;
import org.bukkit.entity.Frog.Variant;

public class Bukkit_v1_19 extends Bukkit_v1_18 {
    private static final boolean HAS_FIREWORK_RIDER = hasPublicMethod(Firework.class, "getAttachedTo");

    @Override
    public LivingEntity getFireworkRider(Firework firework) {
        return HAS_FIREWORK_RIDER ? firework.getAttachedTo() : null;
    }

    @Override
    public String getBoatVariant(Boat boat) {
        if (!hasMutableBoatVariant(boat)) {
            return null;
        }

        Type variant = boat.getBoatType();
        return variant == null ? null : variant.name();
    }

    @Override
    public void setBoatVariant(Boat boat, String variant) {
        if (hasMutableBoatVariant(boat)) {
            try {
                boat.setBoatType(Type.valueOf(normalizeBoatVariant(variant)));
            } catch (IllegalArgumentException var4) {
            }
        }
    }

    private static boolean hasMutableBoatVariant(Boat boat) {
        EntityType type = boat.getType();
        return type != null && (type.name().equals("BOAT") || type.name().equals("CHEST_BOAT"));
    }

    public Bukkit_v1_19() {
        this.initializeBlockGroups();
    }

    private void initializeBlockGroups() {
        this.initializeTrackTopBlocks();
        this.initializeTrackSideBlocks();
        this.initializeDoorBlocks();
        this.initializeButtonBlocks();
        this.initializePressurePlateBlocks();
        this.initializeInteractBlocks();
        this.initializeSafeInteractBlocks();
        this.initializeNonAttachableBlocks();
        this.initializeSculkBlocks();
    }

    private void initializeTrackTopBlocks() {
        BlockGroup.TRACK_TOP.addAll(List.of(Material.MANGROVE_PROPAGULE, Material.MANGROVE_SIGN));
        BlockGroup.TRACK_BOTTOM.add(Material.MANGROVE_PROPAGULE);
    }

    @Override
    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        return blockData instanceof MangrovePropagule
            ? scanMin == (((MangrovePropagule)blockData).isHanging() ? 6 : 5)
            : super.isAttached(block, scanBlock, blockData, scanMin);
    }

    private void initializeTrackSideBlocks() {
        BlockGroup.TRACK_SIDE.add(Material.MANGROVE_WALL_SIGN);
    }

    private void initializeDoorBlocks() {
        BlockGroup.DOORS.add(Material.MANGROVE_DOOR);
    }

    private void initializeButtonBlocks() {
        BlockGroup.BUTTONS.add(Material.MANGROVE_BUTTON);
    }

    private void initializePressurePlateBlocks() {
        BlockGroup.PRESSURE_PLATES.add(Material.MANGROVE_PRESSURE_PLATE);
    }

    private void initializeInteractBlocks() {
        BlockGroup.INTERACT_BLOCKS.addAll(List.of(Material.MANGROVE_FENCE_GATE, Material.MANGROVE_TRAPDOOR));
    }

    private void initializeSafeInteractBlocks() {
        BlockGroup.SAFE_INTERACT_BLOCKS.addAll(List.of(Material.MANGROVE_TRAPDOOR, Material.MANGROVE_FENCE_GATE));
    }

    private void initializeNonAttachableBlocks() {
        BlockGroup.NON_ATTACHABLE.add(Material.MANGROVE_PROPAGULE);
    }

    private void initializeSculkBlocks() {
        BlockGroup.SCULK.addAll(List.of(Material.SCULK, Material.SCULK_VEIN, Material.SCULK_SENSOR, Material.SCULK_SHRIEKER, Material.SCULK_CATALYST));
        BlockGroup.TRACK_ANY.add(Material.SCULK_VEIN);
        BlockGroup.MULTIFACE.add(Material.SCULK_VEIN);
        BlockGroup.NON_ATTACHABLE.add(Material.SCULK_VEIN);
    }

    @Override
    public boolean getEntityMeta(LivingEntity entity, List<Object> info) {
        if (entity != null && info != null) {
            try {
                if (entity instanceof Frog) {
                    Frog frog = (Frog)entity;
                    info.add(BukkitAdapter.ADAPTER.getRegistryKey(frog.getVariant()));
                    return true;
                } else if (entity instanceof Tadpole) {
                    Tadpole tadpole = (Tadpole)entity;
                    info.add(tadpole.getAge());
                    return true;
                } else if (entity instanceof Goat) {
                    Goat goat = (Goat)entity;
                    info.add(goat.isScreaming());
                    info.add(goat.hasLeftHorn());
                    info.add(goat.hasRightHorn());
                    return true;
                } else {
                    return super.getEntityMeta(entity, info);
                }
            } catch (Exception e) {
                return false;
            }
        } else {
            return false;
        }
    }

    @Override
    public boolean setEntityMeta(Entity entity, Object value, int count) {
        if (entity != null && value != null) {
            try {
                if (entity instanceof Frog) {
                    Frog frog = (Frog)entity;
                    if (count == 0) {
                        if (value instanceof String) {
                            String key = (String)value;
                            value = BukkitAdapter.ADAPTER.getRegistryValue(key, Variant.class);
                            if (value == null) {
                                int separator = key.indexOf(58);
                                String name = separator < 0 ? key : key.substring(separator + 1).toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
                                value = BukkitAdapter.getLegacyEnumValue(Variant.class, name);
                            }

                            if (!(value instanceof Variant)) {
                                return false;
                            }
                        }

                        frog.setVariant((Variant)value);
                        return true;
                    }
                } else if (entity instanceof Tadpole) {
                    Tadpole tadpole = (Tadpole)entity;
                    if (count == 0 && value instanceof Number) {
                        tadpole.setAge(((Number)value).intValue());
                        return true;
                    }
                } else if (entity instanceof Goat) {
                    if (!(value instanceof Boolean)) {
                        return false;
                    }

                    Goat goat = (Goat)entity;
                    boolean boolValue = (Boolean)value;
                    switch (count) {
                        case 0:
                            goat.setScreaming(boolValue);
                            return true;
                        case 1:
                            goat.setLeftHorn(boolValue);
                            return true;
                        case 2:
                            goat.setRightHorn(boolValue);
                            return true;
                        default:
                            return false;
                    }
                }

                return super.setEntityMeta(entity, value, count);
            } catch (Exception e) {
                return false;
            }
        } else {
            return false;
        }
    }
}
