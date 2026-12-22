package net.coreprotect.paper.listener;

import io.papermc.paper.event.entity.ItemTransportingEntitySortEvent;
import org.bukkit.entity.CopperGolem;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.Event.Result;

public final class CopperGolemSortListener implements Listener {
    private final CopperGolemChestListener chestListener;

    public CopperGolemSortListener(CopperGolemChestListener chestListener) {
        this.chestListener = chestListener;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onItemTransportingEntitySort(ItemTransportingEntitySortEvent event) {
        if (event != null && event.getResult() != Result.DENY && event.getEntity() instanceof CopperGolem) {
            this.chestListener.captureSortBaseline((CopperGolem)event.getEntity(), event.getContainerInventory(), event.getItemStack());
        }
    }
}
