package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.List;
import net.coreprotect.consumer.Queue;
import net.coreprotect.model.SignState;
import net.coreprotect.model.rollback.SignRollbackChange;
import net.coreprotect.model.rollback.RollbackRowSnapshot.Builder;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;

public final class RollbackSignHandler extends Queue {
    private RollbackSignHandler() {
    }

    public static boolean process(Block block, Object[] row, int rollbackType) {
        if ((Integer)row[9] != rollbackType) {
            return false;
        }

        SignRollbackChange change = (SignRollbackChange)row[14];
        if (change.getBefore() != null && change.allows(block.getType())) {
            BlockState state = block.getState();
            if (!(state instanceof Sign)) {
                return false;
            } else {
                Sign sign = (Sign)state;
                SignState source = rollbackType == 0 ? change.getAfter() : change.getBefore();
                SignState target = rollbackType == 0 ? change.getBefore() : change.getAfter();
                if (source.hasChanges(target, change.isFront()) && SignState.capture(sign).matchesChanges(source, target, change.isFront())) {
                    target.applyChanges(sign, source, change.isFront());
                    return sign.update(false, false);
                } else {
                    return false;
                }
            }
        } else {
            return false;
        }
    }

    public static void processChunk(World world, List<Object[]> rows, int rollbackType, String user, RollbackCounters counters) {
        processChunk(world, rows, rollbackType, user, counters, null);
    }

    static void processChunk(World world, List<Object[]> rows, int rollbackType, String user, RollbackCounters counters, Builder snapshotBuilder) {
        List<Object[]> updates = new ArrayList<>();

        try {
            for (Object[] row : rows) {
                if (process(world.getBlockAt((Integer)row[3], (Integer)row[4], (Integer)row[5]), row, rollbackType)) {
                    counters.addBlocks(1);
                    updates.add(row);
                }
            }
        } finally {
            if (!updates.isEmpty()) {
                queueRollbackUpdate(user, null, updates, 36, rollbackType);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(6, updates);
                }
            }
        }
    }
}
