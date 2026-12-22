package net.coreprotect.listener.player.inspector;

import java.util.UUID;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.BlockLookup;
import net.coreprotect.thread.Scheduler;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;

public class BlockInspector extends BaseInspector {
    public void performBlockLookup(Player player, BlockState blockState) {
        Location signLocation = blockState instanceof Sign && player.getGameMode() != GameMode.CREATIVE ? blockState.getLocation() : null;
        this.inspectHistory(player, blockState, signLocation, null);
    }

    public void performAirBlockLookup(Player player, BlockState blockState) {
        this.inspectHistory(player, blockState, null, null);
    }

    public void performEntityLookup(Player player, BlockState blockState, UUID entityUuid) {
        this.inspectHistory(player, blockState, null, entityUuid);
    }

    private void inspectHistory(Player player, BlockState blockState, Location signLocation, UUID entityUuid) {
        World world = blockState != null ? blockState.getWorld() : null;
        if (world == null && player != null) {
            world = player.getWorld();
        }

        int rows = InspectorUiSupport.inspectorRows(world);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        this.startInspection(
            player,
            () -> {
                this.withStatement(
                    player,
                    (connection, statement) -> {
                        String result = entityUuid == null
                            ? BlockLookup.performLookup(null, statement, blockState, player, 0, 1, rows, null, inspectGeneration)
                            : BlockLookup.performEntityLookup(null, statement, blockState, player, 1, rows, entityUuid, inspectGeneration);
                        InspectorUiSupport.deliverBlockResult(player, result, inspectGeneration, requestSeq);
                    }
                );
                if (signLocation != null) {
                    this.scheduleSignRefresh(player, signLocation);
                }
            }
        );
    }

    private void scheduleSignRefresh(Player player, Location location) {
        CoreProtect plugin = CoreProtect.getInstance();
        Scheduler.scheduleSyncDelayedTask(plugin, () -> {
            if (location.isWorldLoaded()) {
                World world = location.getWorld();
                if (world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                    BlockState currentState = location.getBlock().getState();
                    if (currentState instanceof Sign) {
                        Runnable send = () -> {
                            if (player.isOnline() && world.equals(player.getWorld())) {
                                BukkitAdapter.ADAPTER.sendSignUpdate(player, location, (Sign)currentState);
                            }
                        };
                        if (ConfigHandler.isFolia) {
                            Scheduler.runTask(plugin, send, player);
                        } else {
                            send.run();
                        }
                    }
                }
            }
        }, location, 30);
    }
}
