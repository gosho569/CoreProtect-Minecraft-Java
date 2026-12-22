package net.coreprotect.paper;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.coreprotect.command.ui.UiForm;
import net.coreprotect.command.ui.UiScreen;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.Plugin;

public interface PaperInterface {
    InventoryHolder getHolder(Inventory var1, boolean var2);

    BlockState getBlockState(Block var1, boolean var2);

    boolean isStopping(Server var1);

    LivingEntity getFireworkRider(Firework var1);

    double getAverageTickTime(Server var1);

    boolean isCopperGolemInteracting(Entity var1);

    String getLine(Sign var1, int var2);

    Boolean getSignInteractionSide(Sign var1, Player var2);

    boolean isAttached(Block var1, Block var2, BlockData var3, int var4);

    boolean isReplaceable(Block var1);

    CompletableFuture<Boolean> teleportAsync(Entity var1, Location var2);

    void prefetchChunk(World var1, int var2, int var3);

    boolean isOwnedByCurrentRegion(Entity var1);

    boolean isOwnedByCurrentRegion(World var1, int var2, int var3);

    boolean executeEntityTask(Plugin var1, Entity var2, Runnable var3, Runnable var4);

    boolean executeEntityTask(Plugin var1, Entity var2, Runnable var3, Runnable var4, long var5);

    void scheduleSyncDelayedTask(Plugin var1, Runnable var2, Runnable var3, Object var4, long var5);

    Object scheduleSyncRepeatingTask(Plugin var1, Runnable var2, Object var3, long var4, long var6);

    void scheduleAsyncDelayedTask(Plugin var1, Runnable var2, long var3);

    boolean cancelScheduledTask(Object var1);

    boolean getEntityMeta(LivingEntity var1, List<Object> var2);

    boolean setEntityMeta(Entity var1, Object var2, int var3);

    String getSkullOwner(Skull var1);

    String getSkullSkin(Skull var1);

    void setSkullOwner(Skull var1, String var2);

    void setSkullSkin(Skull var1, String var2);

    List<Object> getVillagerReputations(Villager var1);

    boolean setVillagerReputations(Villager var1, List<?> var2);

    Object getVillagerRestocksToday(Villager var1);

    void setVillagerRestocksToday(Villager var1, Object var2);

    void addMerchantRecipeMeta(MerchantRecipe var1, List<Object> var2);

    void setMerchantRecipeMeta(MerchantRecipe var1, List<?> var2);

    default boolean sendComponent(CommandSender sender, String string, String bypass) {
        return false;
    }

    default boolean sendMessage(CommandSender sender, String message) {
        return false;
    }

    default boolean sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        return false;
    }

    default boolean supportsCommandUi(CommandSender sender) {
        return false;
    }

    default boolean showUiScreen(Player player, UiScreen screen) {
        return false;
    }

    default boolean showUiForm(Player player, UiForm form) {
        return false;
    }

    default void closeUi(Player player) {
    }
}
