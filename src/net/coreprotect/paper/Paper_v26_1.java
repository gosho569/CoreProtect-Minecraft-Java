package net.coreprotect.paper;

import java.util.List;
import net.coreprotect.bukkit.BukkitAdapter;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.CopperGolem;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Chicken.SoundVariant;
import org.bukkit.entity.CopperGolem.State;

public class Paper_v26_1 extends Paper_v26_0 {
    @Override
    public boolean isCopperGolemInteracting(Entity entity) {
        if (!(entity instanceof CopperGolem)) {
            return false;
        }

        State state = ((CopperGolem)entity).getGolemState();
        return state == State.GETTING_ITEM || state == State.DROPPING_ITEM;
    }

    @Override
    public boolean getEntityMeta(LivingEntity entity, List<Object> info) {
        if (entity instanceof Chicken) {
            Chicken chicken = (Chicken)entity;
            info.add(BukkitAdapter.ADAPTER.getRegistryKey(chicken.getSoundVariant()));
            return true;
        } else if (entity.getType() == EntityType.COW) {
            return BukkitAdapter.getRegistryVariant(BukkitAdapter.ADAPTER, entity, info, "getSoundVariant");
        } else if (entity instanceof Pig) {
            Pig pig = (Pig)entity;
            info.add(BukkitAdapter.ADAPTER.getRegistryKey(pig.getSoundVariant()));
            return true;
        } else {
            return super.getEntityMeta(entity, info);
        }
    }

    @Override
    public boolean setEntityMeta(Entity entity, Object value, int count) {
        if (entity instanceof Chicken && count == 1) {
            SoundVariant variant = BukkitAdapter.resolveRegistryValue(BukkitAdapter.ADAPTER, value, SoundVariant.class);
            if (variant == null) {
                return false;
            }

            Chicken chicken = (Chicken)entity;
            chicken.setSoundVariant(variant);
            return true;
        } else {
            if (entity.getType() == EntityType.COW && count == 1) {
                return BukkitAdapter.setRegistryVariant(BukkitAdapter.ADAPTER, entity, value, "getSoundVariant", "setSoundVariant");
            }

            if (entity instanceof Pig && count == 2) {
                org.bukkit.entity.Pig.SoundVariant variant = BukkitAdapter.resolveRegistryValue(
                    BukkitAdapter.ADAPTER, value, org.bukkit.entity.Pig.SoundVariant.class
                );
                if (variant == null) {
                    return false;
                }

                Pig pig = (Pig)entity;
                pig.setSoundVariant(variant);
                return true;
            } else {
                return super.setEntityMeta(entity, value, count);
            }
        }
    }
}
