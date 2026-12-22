package net.coreprotect.listener.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.coreprotect.utility.ItemUtils;
import org.bukkit.inventory.ItemStack;

final class HopperPullAccumulator {
    private final List<HopperPullAccumulator.MoveRun> runs = new ArrayList<>();
    private long moveCount;

    void add(String user, ItemStack item) {
        if (user != null && !user.isEmpty() && item != null && item.getAmount() > 0) {
            int amount = item.getAmount();
            HopperPullAccumulator.MoveRun tail = this.runs.isEmpty() ? null : this.runs.get(this.runs.size() - 1);
            if (tail != null && tail.user.equals(user) && tail.amount == amount && tail.item.isSimilar(item)) {
                tail.repetitions++;
            } else {
                ItemStack prototype = item.clone();
                prototype.setAmount(amount);
                this.runs.add(new HopperPullAccumulator.MoveRun(user, prototype, amount));
            }

            this.moveCount++;
        }
    }

    boolean isEmpty() {
        return this.runs.isEmpty();
    }

    int runCount() {
        return this.runs.size();
    }

    long moveCount() {
        return this.moveCount;
    }

    void replay(ItemStack[] checkpoint, int inventoryMaxStackSize, HopperPullAccumulator.MoveConsumer consumer) {
        if (checkpoint != null && consumer != null && !this.runs.isEmpty()) {
            ItemStack[] state = (ItemStack[])checkpoint.clone();

            for (int i = this.runs.size() - 1; i >= 0; i--) {
                HopperPullAccumulator.MoveRun run = this.runs.get(i);
                state = addToState(state, run.item, run.totalAmount(), inventoryMaxStackSize);
            }

            for (HopperPullAccumulator.MoveRun run : this.runs) {
                for (long repetition = 0L; repetition < run.repetitions; repetition++) {
                    ItemStack[] after = removeFromState(state, run.item, run.amount);
                    consumer.accept(run.user, state, after);
                    state = after;
                }
            }
        }
    }

    void replayBatched(ItemStack[] checkpoint, int inventoryMaxStackSize, HopperPullAccumulator.MoveConsumer consumer) {
        if (checkpoint != null && consumer != null && !this.runs.isEmpty()) {
            ItemStack[] state = (ItemStack[])checkpoint.clone();

            for (int i = this.runs.size() - 1; i >= 0; i--) {
                HopperPullAccumulator.MoveRun run = this.runs.get(i);
                state = addToState(state, run.item, run.totalAmount(), inventoryMaxStackSize);
            }

            for (HopperPullAccumulator.MoveRun run : this.runs) {
                ItemStack[] after = removeFromState(state, run.item, run.totalAmount());
                consumer.accept(run.user, state, after);
                state = after;
            }
        }
    }

    private static ItemStack[] addToState(ItemStack[] state, ItemStack item, long amount, int inventoryMaxStackSize) {
        ItemStack[] result = (ItemStack[])state.clone();
        long remaining = ItemUtils.insertIntoContainerSnapshot(result, item, amount, inventoryMaxStackSize);
        if (remaining <= 0L) {
            return result;
        }

        int maxStackSize = ItemUtils.getContainerStackLimit(item, inventoryMaxStackSize);
        long additionalSlots = 1L + (remaining - 1L) / maxStackSize;
        if (additionalSlots > Integer.MAX_VALUE - result.length) {
            throw new IllegalStateException("Hopper pull reconstruction exceeds maximum inventory size");
        }

        ItemStack[] expanded = Arrays.copyOf(result, result.length + (int)additionalSlots, ItemStack[].class);

        for (int slot = result.length; slot < expanded.length; slot++) {
            int added = (int)Math.min(remaining, maxStackSize);
            ItemStack inserted = item.clone();
            inserted.setAmount(added);
            expanded[slot] = inserted;
            remaining -= added;
        }

        return expanded;
    }

    private static ItemStack[] removeFromState(ItemStack[] state, ItemStack item, long totalAmount) {
        ItemStack[] result = (ItemStack[])state.clone();
        long remaining = totalAmount;

        for (int i = 0; i < result.length && remaining > 0L; i++) {
            ItemStack existing = result[i];
            if (existing != null && existing.getAmount() > 0 && existing.isSimilar(item)) {
                int removed = (int)Math.min(remaining, existing.getAmount());
                if (removed == existing.getAmount()) {
                    result[i] = null;
                } else {
                    ItemStack updated = existing.clone();
                    updated.setAmount(existing.getAmount() - removed);
                    result[i] = updated;
                }

                remaining -= removed;
            }
        }

        return result;
    }

    @FunctionalInterface
    interface MoveConsumer {
        void accept(String var1, ItemStack[] var2, ItemStack[] var3);
    }

    private static final class MoveRun {
        private final String user;
        private final ItemStack item;
        private final int amount;
        private long repetitions = 1L;

        private MoveRun(String user, ItemStack item, int amount) {
            this.user = user;
            this.item = item;
            this.amount = amount;
        }

        private long totalAmount() {
            try {
                return Math.multiplyExact(this.amount, this.repetitions);
            } catch (ArithmeticException e) {
                throw new IllegalStateException("Hopper pull amount overflow", e);
            }
        }
    }
}
