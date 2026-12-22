package net.coreprotect.database.rollback;

import java.util.List;
import net.coreprotect.utility.ItemUtils;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class RollbackItemHandler {
    public static Object[] populateItemStack(ItemStack itemstack, byte[] metadata) {
        return RollbackUtil.populateItemStack(itemstack, metadata);
    }

    public static void sortContainerItems(PlayerInventory inventory, List<Integer> slots) {
        ItemStack[] armor = (ItemStack[])inventory.getArmorContents().clone();
        ItemStack[] storage = (ItemStack[])inventory.getStorageContents().clone();
        boolean moved = false;

        for (int slot : slots) {
            if (slot >= 0 && slot < armor.length) {
                ItemStack item = armor[slot];
                if (!ItemUtils.isEmptyContainerSlot(item) && ItemUtils.getPlayerArmorSlot(item.getType()) != slot) {
                    for (int index = 0; index < storage.length; index++) {
                        if (ItemUtils.isEmptyContainerSlot(storage[index])) {
                            storage[index] = item.clone();
                            armor[slot] = null;
                            moved = true;
                            break;
                        }
                    }
                }
            }
        }

        if (moved) {
            inventory.setStorageContents(storage);
            inventory.setArmorContents(armor);
        }
    }
}
