package net.coreprotect.database.rollback;

import java.util.HashMap;
import java.util.Map;
import net.coreprotect.utility.BlockUtils;
import org.bukkit.block.data.BlockData;

public final class RollbackBlockDataCache {
    private final Map<String, BlockData> parsedBlockData = new HashMap<>();
    private final Map<Integer, BlockData> defaultBlockData = new HashMap<>();

    BlockData getParsedBlockData(String blockDataString) {
        if (blockDataString != null && blockDataString.contains(":")) {
            if (!this.parsedBlockData.containsKey(blockDataString)) {
                BlockData blockData = null;

                try {
                    blockData = BlockUtils.parseBlockDataFromString(blockDataString);
                } catch (Exception var4) {
                }

                this.parsedBlockData.put(blockDataString, blockData);
            }

            return cloneBlockData(this.parsedBlockData.get(blockDataString));
        } else {
            return null;
        }
    }

    BlockData getDefaultBlockData(int rowTypeRaw) {
        if (!this.defaultBlockData.containsKey(rowTypeRaw)) {
            this.defaultBlockData.put(rowTypeRaw, BlockUtils.createBlockData(rowTypeRaw));
        }

        return cloneBlockData(this.defaultBlockData.get(rowTypeRaw));
    }

    private static BlockData cloneBlockData(BlockData blockData) {
        return blockData != null ? blockData.clone() : null;
    }
}
