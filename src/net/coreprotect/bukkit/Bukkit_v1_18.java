package net.coreprotect.bukkit;

import java.net.URL;
import java.util.UUID;
import net.coreprotect.utility.SkullProfileUtils;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Skull;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;

public class Bukkit_v1_18 extends Bukkit_v1_17 {
    private static final boolean HAS_RECIPE_ADJUST = hasPublicMethod(MerchantRecipe.class, "adjust", ItemStack.class);
    private static final boolean HAS_SKULL_PROFILES = hasPublicMethod(Skull.class, "getOwnerProfile");

    @Override
    public boolean isUltraWarm(World world) {
        return world.isUltraWarm();
    }

    protected static boolean hasPublicMethod(Class<?> type, String name, Class<?>... parameters) {
        try {
            type.getMethod(name, parameters);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    @Override
    public ItemStack adjustIngredient(MerchantRecipe recipe, ItemStack itemStack) {
        if (itemStack != null && HAS_RECIPE_ADJUST) {
            try {
                ItemStack adjustedStack = itemStack.clone();
                recipe.adjust(adjustedStack);
                return adjustedStack;
            } catch (RuntimeException e) {
                return super.adjustIngredient(recipe, itemStack);
            }
        } else {
            return super.adjustIngredient(recipe, itemStack);
        }
    }

    @Override
    public String getSkullProfileOwner(Skull skull) {
        return HAS_SKULL_PROFILES ? Bukkit_v1_18.SkullProfiles.getOwner(skull) : null;
    }

    @Override
    public void setSkullProfileOwner(Skull skull, String name) {
        if (HAS_SKULL_PROFILES && SkullProfileUtils.isOwnerName(name)) {
            Bukkit_v1_18.SkullProfiles.setOwner(skull, name);
        }
    }

    @Override
    public String getSkullSkin(Skull skull) {
        return HAS_SKULL_PROFILES ? Bukkit_v1_18.SkullProfiles.getSkin(skull) : null;
    }

    @Override
    public void setSkullSkin(Skull skull, String skin) {
        if (HAS_SKULL_PROFILES) {
            Bukkit_v1_18.SkullProfiles.setSkin(skull, skin);
        }
    }

    private static final class SkullProfiles {
        private static PlayerProfile getProfile(Skull skull) {
            try {
                return skull.getOwnerProfile();
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        private static String getOwner(Skull skull) {
            PlayerProfile profile = getProfile(skull);
            if (profile == null) {
                return null;
            }

            UUID uuid = profile.getUniqueId();
            return uuid == null ? profile.getName() : uuid.toString();
        }

        private static void setOwner(Skull skull, String name) {
            try {
                skull.setOwnerProfile(Bukkit.createPlayerProfile(name));
            } catch (IllegalArgumentException var3) {
            }
        }

        private static String getSkin(Skull skull) {
            PlayerProfile profile = getProfile(skull);
            URL skin = profile == null ? null : profile.getTextures().getSkin();
            return skin == null ? null : skin.toString();
        }

        private static void setSkin(Skull skull, String skin) {
            URL url = SkullProfileUtils.getSkinUrl(skin);
            if (url != null) {
                try {
                    PlayerProfile profile = getProfile(skull);
                    if (profile == null || profile.getUniqueId() == null && !SkullProfileUtils.isOwnerName(profile.getName())) {
                        profile = Bukkit.createPlayerProfile(UUID.randomUUID());
                    }

                    PlayerTextures textures = profile.getTextures();
                    textures.setSkin(url);
                    profile.setTextures(textures);
                    skull.setOwnerProfile(profile);
                } catch (IllegalArgumentException var5) {
                }
            }
        }
    }
}
