package net.coreprotect.worldedit;

import com.sk89q.jnbt.CompoundTag;
import com.sk89q.worldedit.MaxChangedBlocksException;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.function.RegionFunction;
import com.sk89q.worldedit.function.block.BlockReplace;
import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.function.pattern.Pattern;
import com.sk89q.worldedit.function.visitor.RegionVisitor;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.model.BlockGroup;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Bed.Part;

public class CoreProtectLogger extends AbstractDelegateExtent {
    private final Actor eventActor;
    private final World world;
    private final Set<BlockVector3> pendingPrimarySkips = ConcurrentHashMap.newKeySet();

    protected CoreProtectLogger(Actor actor, com.sk89q.worldedit.world.World world, Extent extent) {
        super(extent);
        this.eventActor = actor;
        this.world = BukkitAdapter.adapt(world);
    }

    public <T extends BlockStateHolder<T>> boolean setBlock(BlockVector3 position, T block) throws WorldEditException {
        Extent eventExtent = this.getExtent();
        Config config = Config.getConfig(this.world);
        if (ConfigHandler.serverRunning && config.WORLDEDIT) {
            boolean skipBreak = this.pendingPrimarySkips.remove(position);
            BlockState oldBlock = eventExtent.getBlock(position);
            BlockState newBlock = block.toImmutableState();
            CompoundTag newTile = block instanceof BaseBlock ? WorldEditTileData.read((BaseBlock)block) : null;
            if (oldBlock == newBlock && newTile == null) {
                return eventExtent.setBlock(position, block);
            }

            BlockStateConversion oldConversion = BlockStateConversion.of(oldBlock);
            BlockStateConversion newConversion = BlockStateConversion.of(newBlock);
            Material oldType = oldConversion.getMaterial();
            BlockData oldBlockData = oldConversion.getBlockData();
            Location location = new Location(this.world, position.getBlockX(), position.getBlockY(), position.getBlockZ());
            CompoundTag oldTile = newTile == null && !WorldEditLogger.needsBaseBlock(oldType, config)
                ? null
                : WorldEditTileData.read(eventExtent.getFullBlock(position));
            org.bukkit.block.BlockState otherHalf = skipBreak
                    || oldType == newConversion.getMaterial() && !(oldBlockData instanceof Bed) && !WorldEditLogger.isLoggedTopHalf(oldType, oldBlockData)
                ? null
                : WorldEditLogger.getOtherHalf(eventExtent, position, location, oldBlockData);
            if (eventExtent.setBlock(position, block)) {
                if (!skipBreak && otherHalf != null && willLogOtherHalfBreak(oldType, oldBlockData, newConversion.getMaterial(), newConversion.getBlockData())) {
                    BlockVector3 otherPos = BlockVector3.at(otherHalf.getX(), otherHalf.getY(), otherHalf.getZ());
                    BlockState afterOther = eventExtent.getBlock(otherPos);
                    if (afterOther != null && WorldEditLogger.isOtherHalf(oldBlockData, BlockStateConversion.of(afterOther).getBlockData())) {
                        this.pendingPrimarySkips.add(otherPos);
                    }
                }

                if (skipBreak) {
                    WorldEditLogger.postProcess(this.eventActor, location, oldConversion, oldTile, newConversion, newTile, config, true, null, true);
                } else {
                    WorldEditLogger.postProcess(this.eventActor, location, oldConversion, oldTile, newConversion, newTile, config, true, otherHalf);
                }

                return true;
            } else {
                return false;
            }
        } else {
            return eventExtent.setBlock(position, block);
        }
    }

    private static boolean willLogOtherHalfBreak(Material oldType, BlockData oldData, Material newType, BlockData newData) {
        return oldData instanceof Bed
            ? ((Bed)oldData).getPart() == Part.HEAD && (oldType != newType || !WorldEditLogger.isSameBedHalf(oldData, newData))
            : WorldEditLogger.isLoggedTopHalf(oldType, oldData) || oldType != newType && !BlockGroup.LOGGED_BY_LOWER_HALF.contains(oldType);
    }

    public <T extends BlockStateHolder<T>> boolean setBlock(int x, int y, int z, T block) throws WorldEditException {
        return this.setBlock(BlockVector3.at(x, y, z), block);
    }

    public int replaceBlocks(Region region, Mask mask, Pattern pattern) throws MaxChangedBlocksException {
        Extent eventExtent = this.getExtent();
        if (ConfigHandler.serverRunning && Config.getConfig(this.world).WORLDEDIT) {
            BlockReplace replace = new BlockReplace(this, pattern);
            Objects.requireNonNull(mask, "mask");
            return this.processBlocks(region, position -> mask.test(position) && replace.apply(position));
        } else {
            return eventExtent.replaceBlocks(region, mask, pattern);
        }
    }

    public <B extends BlockStateHolder<B>> int setBlocks(Region region, B block) throws MaxChangedBlocksException {
        return this.setBlocks(region, (Pattern)block);
    }

    public int setBlocks(Region region, Pattern pattern) throws MaxChangedBlocksException {
        Extent eventExtent = this.getExtent();
        return ConfigHandler.serverRunning && Config.getConfig(this.world).WORLDEDIT
            ? this.processBlocks(region, new BlockReplace(this, pattern))
            : eventExtent.setBlocks(region, pattern);
    }

    public int setBlocks(Set<BlockVector3> vset, Pattern pattern) {
        Extent eventExtent = this.getExtent();
        if (ConfigHandler.serverRunning && Config.getConfig(this.world).WORLDEDIT) {
            int count = 0;

            for (BlockVector3 position : vset) {
                if (pattern.apply(this, position, position)) {
                    count++;
                }
            }

            return count;
        } else {
            return eventExtent.setBlocks(vset, pattern);
        }
    }

    private int processBlocks(Region region, RegionFunction function) {
        RegionVisitor visitor = new RegionVisitor(region, function);
        Operations.completeLegacy(visitor);
        return visitor.getAffected();
    }
}
