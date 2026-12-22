package net.coreprotect.bukkit;

import java.util.List;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ZombieNautilus;
import org.bukkit.entity.ZombieNautilus.Variant;

public class Bukkit_v1_21_11 extends Bukkit_v1_21_5 {
    @Override
    public boolean getEntityMeta(LivingEntity entity, List<Object> info) {
        if (entity instanceof ZombieNautilus) {
            ZombieNautilus nautilus = (ZombieNautilus)entity;
            info.add(this.getRegistryKey(nautilus.getVariant()));
            return true;
        } else {
            return super.getEntityMeta(entity, info);
        }
    }

    @Override
    public boolean setEntityMeta(Entity entity, Object value, int count) {
        if (entity instanceof ZombieNautilus && count == 0) {
            Variant variant = resolveRegistryValue(this, value, Variant.class);
            if (variant == null) {
                return false;
            }

            ZombieNautilus nautilus = (ZombieNautilus)entity;
            nautilus.setVariant(variant);
            return true;
        } else {
            return super.setEntityMeta(entity, value, count);
        }
    }
}
