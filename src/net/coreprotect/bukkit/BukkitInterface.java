package net.coreprotect.bukkit;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.bukkit.Art;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Wolf;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

public interface BukkitInterface {
    boolean isAttached(Block var1, Block var2, BlockData var3, int var4);

    boolean isReplaceable(Block var1);

    Vector getClickedPosition(PlayerInteractEvent var1);

    default boolean canIncrementBlockCount(BlockData blockData) {
        return false;
    }

    int getMinHeight(World var1);

    boolean isUltraWarm(World var1);

    int getLegacyBlockId(Material var1);

    Material getBucketContents(Material var1);

    boolean hasBlockType(String var1);

    BlockData createBlockData(String var1);

    BlockData createBlockDataFromString(String var1);

    default String getSkullProfileOwner(Skull skull) {
        return null;
    }

    default void setSkullProfileOwner(Skull skull, String name) {
    }

    default String getSkullSkin(Skull skull) {
        return null;
    }

    default void setSkullSkin(Skull skull, String skin) {
    }

    boolean isItemFrame(Material var1);

    boolean isInvisible(Material var1);

    boolean isDecoratedPot(Material var1);

    boolean isSuspiciousBlock(Material var1);

    boolean isSign(Material var1);

    boolean isChiseledBookshelf(Material var1);

    boolean isShelf(Material var1);

    List<Location> getShelfInteractionLocations(Block var1, BlockFace var2);

    boolean isBookshelfBook(Material var1);

    boolean isBundle(Material var1);

    Material getPlantSeeds(Material var1);

    boolean isSingleBlockPitcherCrop(BlockData var1);

    ItemStack adjustIngredient(MerchantRecipe var1, ItemStack var2);

    boolean getItemMeta(ItemMeta var1, List<Map<String, Object>> var2, List<List<Map<String, Object>>> var3, int var4);

    boolean setItemMeta(Material var1, ItemStack var2, List<Map<String, Object>> var3);

    String getItemName(ItemMeta var1);

    ItemStack getChiseledBookshelfBook(BlockState var1, PlayerInteractEvent var2);

    ItemStack getArrowMeta(Arrow var1, ItemStack var2);

    ItemStack getArrowItem(AbstractArrow var1);

    LivingEntity getFireworkRider(Firework var1);

    boolean isChunkEntitiesLoaded(Chunk var1);

    String getBoatVariant(Boat var1);

    void setBoatVariant(Boat var1, String var2);

    EntityType resolveStoredBoatType(boolean var1, String var2);

    boolean getEntityMeta(LivingEntity var1, List<Object> var2);

    boolean hasBodyItemSlot();

    ItemStack getBodyItem(EntityEquipment var1);

    void setBodyItem(EntityEquipment var1, ItemStack var2);

    boolean setEntityMeta(Entity var1, Object var2, int var3);

    void addMerchantRecipeMeta(MerchantRecipe var1, List<Object> var2);

    void setMerchantRecipeMeta(MerchantRecipe var1, List<?> var2);

    void refreshVillagerBrain(Villager var1);

    void getWolfVariant(Wolf var1, List<Object> var2);

    void setWolfVariant(Wolf var1, Object var2);

    Material getFrameType(Entity var1);

    Material getFrameType(EntityType var1);

    EntityType getEntityType(Material var1);

    Class<? extends ItemFrame> getFrameClass(Material var1);

    <T extends Entity> T spawn(World var1, Location var2, Class<T> var3, Consumer<? super T> var4);

    void sendSignUpdate(Player var1, Location var2, Sign var3);

    boolean isGlowing(Sign var1, boolean var2);

    boolean isWaxed(Sign var1);

    void setGlowing(Sign var1, boolean var2, boolean var3);

    void setColor(Sign var1, boolean var2, int var3);

    void setWaxed(Sign var1, boolean var2);

    int getColor(Sign var1, boolean var2);

    String getLine(Sign var1, int var2);

    void setLine(Sign var1, int var2, String var3);

    boolean isSignFront(SignChangeEvent var1);

    Boolean getSignInteractionSide(Sign var1, Player var2);

    boolean shouldLogExplosion(Event var1);

    Material getExplodedBlock(BlockExplodeEvent var1);

    BlockState getExplodedBlockState(BlockExplodeEvent var1);

    Object getRegistryKey(Object var1);

    Object getRegistryValue(String var1, Object var2);

    String getPaintingArtKey(Painting var1);

    Art getPaintingArt(String var1);

    String parseLegacyName(String var1);

    boolean isCrafter(InventoryType var1);

    boolean isCopperChest(Material var1);

    Set<Material> copperChestMaterials();

    Set<Material> shelfMaterials();
}
