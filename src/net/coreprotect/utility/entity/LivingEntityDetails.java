package net.coreprotect.utility.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.utility.BlockUtils;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;

public final class LivingEntityDetails {
    private LivingEntityDetails() {
        throw new IllegalStateException("Utility class");
    }

    public static void trimTrailingNulls(List<?> values) {
        while (!values.isEmpty() && values.get(values.size() - 1) == null) {
            values.remove(values.size() - 1);
        }
    }

    public static List<Object> serialize(LivingEntity entity) {
        List<Object> details = new ArrayList<>();
        details.add(entity.getRemoveWhenFarAway());
        details.add(entity.getCanPickupItems());
        if (entity instanceof Mob) {
            details.add(((Mob)entity).isAware());
        }

        Object body = serializeBody(entity.getEquipment());
        if (body != null) {
            if (!(entity instanceof Mob)) {
                details.add(null);
            }

            details.add(body);
        }

        return details;
    }

    public static void restore(LivingEntity entity, List<?> details) {
        if (details != null) {
            if (details.size() > 0 && details.get(0) instanceof Boolean) {
                entity.setRemoveWhenFarAway((Boolean)details.get(0));
            }

            if (details.size() > 1 && details.get(1) instanceof Boolean) {
                entity.setCanPickupItems((Boolean)details.get(1));
            }

            if (details.size() > 2 && details.get(2) instanceof Boolean && entity instanceof Mob) {
                ((Mob)entity).setAware((Boolean)details.get(2));
            }

            if (details.size() > 3) {
                restoreBody(entity.getEquipment(), details.get(3));
            }
        }
    }

    public static Object serializeBody(EntityEquipment equipment) {
        if (equipment != null && BukkitAdapter.ADAPTER.hasBodyItemSlot() && !(equipment.getHolder() instanceof Player)) {
            ItemStack item = BukkitAdapter.ADAPTER.getBodyItem(equipment);
            return item != null && !BlockUtils.isAir(item.getType()) ? item.serialize() : Boolean.FALSE;
        } else {
            return null;
        }
    }

    public static void restoreBody(EntityEquipment equipment, Object body) {
        if (equipment != null && BukkitAdapter.ADAPTER.hasBodyItemSlot() && !(equipment.getHolder() instanceof Player)) {
            ItemStack item;
            if (body instanceof Map) {
                Map<String, Object> data = (Map<String, Object>)body;
                item = ItemStack.deserialize(data);
            } else {
                if (!Boolean.FALSE.equals(body)) {
                    return;
                }

                item = null;
            }

            BukkitAdapter.ADAPTER.setBodyItem(equipment, item);
        }
    }
}
