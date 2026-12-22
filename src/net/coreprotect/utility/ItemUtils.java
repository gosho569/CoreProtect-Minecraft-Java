package net.coreprotect.utility;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.database.rollback.RollbackUtil;
import net.coreprotect.database.rollback.RollbackUtil.ContainerItem;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.utility.serialize.ItemMetaHandler;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.configuration.serialization.DelegateDeserialization;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.io.BukkitObjectOutputStream;

public class ItemUtils {
    private static final int MAX_GIVABLE_ITEMS = 4096;
    private static final Map<Integer, ItemStack> GIVABLE_ITEMS = new LinkedHashMap<>(16, 0.75F, true);
    private static final Map<ItemStack, Integer> GIVABLE_ITEM_IDS = new HashMap<>();
    private static long nextGivableItemId = 1L;
    private static final Object UNSERIALIZABLE_VALUE = new Object();
    private static final Logger LOGGER = Logger.getLogger("CoreProtect");
    private static final int MAX_SANITIZE_ATTEMPTS = 2;
    private static final Pattern TYPE_TOKEN_PATTERN = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$\\.]*)\\{");
    private static final Pattern REGISTRY_LOCATION_PATTERN = Pattern.compile("location=([^,\\]\\s]+)");

    private ItemUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static synchronized ItemStack getGivableItem(int id) {
        ItemStack item = GIVABLE_ITEMS.get(id);
        return item == null ? null : item.clone();
    }

    public static synchronized Integer makeGivableItem(ItemStack item) {
        if (item == null) {
            return null;
        }

        ItemStack snapshot = item.clone();
        Integer id = GIVABLE_ITEM_IDS.get(snapshot);
        if (id != null) {
            GIVABLE_ITEMS.get(id);
            return id;
        }

        if (nextGivableItemId > 2147483647L) {
            return null;
        }

        id = (int)(nextGivableItemId++);
        GIVABLE_ITEMS.put(id, snapshot);
        GIVABLE_ITEM_IDS.put(snapshot, id);
        if (GIVABLE_ITEMS.size() > 4096) {
            Iterator<Entry<Integer, ItemStack>> iterator = GIVABLE_ITEMS.entrySet().iterator();
            GIVABLE_ITEM_IDS.remove(iterator.next().getValue());
            iterator.remove();
        }

        return id;
    }

    public static void mergeItems(Material material, ItemStack[] items) {
        if (material == null || !material.equals(Material.ARMOR_STAND) && !BukkitAdapter.ADAPTER.isItemFrame(material)) {
            try {
                int c1 = 0;

                for (ItemStack o1 : items) {
                    if (o1 != null && o1.getAmount() > 0) {
                        int c2 = 0;

                        for (ItemStack o2 : items) {
                            if (o2 != null && c2 > c1 && o1.isSimilar(o2) && !BlockUtils.isAir(o1.getType())) {
                                int namount = o1.getAmount() + o2.getAmount();
                                o1.setAmount(namount);
                                o2.setAmount(0);
                            }

                            c2++;
                        }
                    }

                    c1++;
                }
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }

    public static ItemStack[] getContainerState(ItemStack[] array) {
        ItemStack[] result = array == null ? null : (ItemStack[])array.clone();
        if (result == null) {
            return result;
        }

        int count = 0;

        for (ItemStack itemStack : array) {
            ItemStack clonedItem = null;
            if (itemStack != null) {
                clonedItem = itemStack.clone();
                if (clonedItem == null) {
                    clonedItem = itemStack;
                }
            }

            result[count] = clonedItem;
            count++;
        }

        return result;
    }

    public static ItemStack[] getSharedContainerState(ItemStack[] array, ItemStack[] previousState) {
        if (array == null) {
            return null;
        }

        if (previousState != null && previousState.length == array.length) {
            ItemStack[] result = new ItemStack[array.length];
            boolean unchanged = true;

            for (int i = 0; i < array.length; i++) {
                ItemStack itemStack = array[i];
                ItemStack previousItem = previousState[i];
                if (itemStack == null ? previousItem != null : !itemStack.equals(previousItem)) {
                    result[i] = itemStack == null ? null : itemStack.clone();
                    unchanged = false;
                } else {
                    result[i] = previousItem;
                }
            }

            return unchanged ? previousState : result;
        } else {
            return getContainerState(array);
        }
    }

    public static boolean compareContainers(ItemStack[] oldContainer, ItemStack[] newContainer) {
        if (oldContainer.length != newContainer.length) {
            return false;
        }

        for (int i = 0; i < oldContainer.length; i++) {
            ItemStack oldItem = oldContainer[i];
            ItemStack newItem = newContainer[i];
            if ((oldItem != null || newItem != null) && (oldItem == null || !oldItem.equals(newItem))) {
                return false;
            }
        }

        return true;
    }

    public static boolean canAddContainer(ItemStack[] container, ItemStack item, int forceMaxStack) {
        for (ItemStack containerItem : container) {
            if (isEmptyContainerSlot(containerItem)
                || containerItem.isSimilar(item) && containerItem.getAmount() < getContainerStackLimit(containerItem, forceMaxStack)) {
                return true;
            }
        }

        return false;
    }

    public static long insertIntoContainerSnapshot(ItemStack[] contents, ItemStack item, long remaining, int inventoryMaxStackSize) {
        for (int slot = 0; slot < contents.length && remaining > 0L; slot++) {
            ItemStack existing = contents[slot];
            if (!isEmptyContainerSlot(existing) && existing.isSimilar(item)) {
                int amount = existing.getAmount();
                int capacity = getContainerStackLimit(existing, inventoryMaxStackSize) - amount;
                if (capacity > 0) {
                    int added = (int)Math.min(remaining, capacity);
                    ItemStack updated = existing.clone();
                    updated.setAmount(amount + added);
                    contents[slot] = updated;
                    remaining -= added;
                }
            }
        }

        if (remaining <= 0L) {
            return remaining;
        }

        int stackLimit = getContainerStackLimit(item, inventoryMaxStackSize);

        for (int slot = 0; slot < contents.length && remaining > 0L; slot++) {
            if (isEmptyContainerSlot(contents[slot])) {
                int added = (int)Math.min(remaining, stackLimit);
                ItemStack inserted = item.clone();
                inserted.setAmount(added);
                contents[slot] = inserted;
                remaining -= added;
            }
        }

        return remaining;
    }

    public static int getContainerStackLimit(ItemStack item, int inventoryMaxStackSize) {
        int stackLimit = item.getMaxStackSize();
        return inventoryMaxStackSize <= 0 || inventoryMaxStackSize >= stackLimit && stackLimit > 0 ? Math.max(1, stackLimit) : inventoryMaxStackSize;
    }

    public static boolean isEmptyContainerSlot(ItemStack item) {
        return item == null || BlockUtils.isAir(item.getType()) || item.getAmount() <= 0;
    }

    public static int getPlayerArmorSlot(Material type) {
        String itemName = type.name();
        if (itemName.endsWith("_HELMET") || itemName.endsWith("_HEAD") || itemName.endsWith("_SKULL") || itemName.endsWith("_PUMPKIN")) {
            return 3;
        } else if (type == Material.ELYTRA || itemName.endsWith("_CHESTPLATE")) {
            return 2;
        } else if (itemName.endsWith("_LEGGINGS")) {
            return 1;
        } else {
            return itemName.endsWith("_BOOTS") ? 0 : -1;
        }
    }

    public static int setPlayerArmor(PlayerInventory inventory, ItemStack itemStack) {
        int slot = getPlayerArmorSlot(itemStack.getType());
        if (slot == 3 && isEmptyContainerSlot(inventory.getHelmet())) {
            inventory.setHelmet(itemStack);
            return 3;
        } else if (slot == 2 && isEmptyContainerSlot(inventory.getChestplate())) {
            inventory.setChestplate(itemStack);
            return 2;
        } else if (slot == 1 && isEmptyContainerSlot(inventory.getLeggings())) {
            inventory.setLeggings(itemStack);
            return 1;
        } else if (slot == 0 && isEmptyContainerSlot(inventory.getBoots())) {
            inventory.setBoots(itemStack);
            return 0;
        } else {
            return -1;
        }
    }

    public static ItemStack[] getArmorStandContents(EntityEquipment equipment) {
        ItemStack[] contents = new ItemStack[6];
        if (equipment != null) {
            ItemStack[] armorContent = equipment.getArmorContents();
            System.arraycopy(armorContent, 0, contents, 0, 4);
            contents[4] = equipment.getItemInMainHand();
            contents[5] = equipment.getItemInOffHand();
        } else {
            Arrays.fill(contents, new ItemStack(Material.AIR));
        }

        return contents;
    }

    public static boolean isItemFrame(Material type) {
        if (type == null) {
            return false;
        } else {
            return BukkitAdapter.ADAPTER != null
                ? BukkitAdapter.ADAPTER.isItemFrame(type)
                : type == Material.ITEM_FRAME || "GLOW_ITEM_FRAME".equals(type.name());
        }
    }

    public static ItemStack[] getContainerContents(Material type, Object container, Location location) {
        if (type != null && location != null) {
            boolean itemFrame = isItemFrame(type);
            if (!itemFrame && !BlockGroup.CONTAINERS.contains(type)) {
                return null;
            }

            boolean armorStand = type == Material.ARMOR_STAND;
            Config config = Config.getConfig(location.getWorld());
            if (config != null && (!armorStand && !itemFrame ? config.CONTAINER_TRANSACTIONS : config.ITEM_TRANSACTIONS)) {
                ItemStack[] contents = null;

                try {
                    if (armorStand) {
                        if (container instanceof LivingEntity) {
                            EntityEquipment equipment = getEntityEquipment((LivingEntity)container);
                            if (equipment != null) {
                                contents = getArmorStandContents(equipment);
                            }
                        }
                    } else if (itemFrame) {
                        if (container instanceof ItemFrame) {
                            contents = getItemFrameItem((ItemFrame)container);
                        }
                    } else {
                        Block block = container == null ? location.getBlock() : (Block)container;
                        if (type == Material.JUKEBOX) {
                            Jukebox blockState = (Jukebox)block.getState();
                            contents = BlockUtils.getJukeboxItem(blockState);
                        } else {
                            Inventory inventory = BlockUtils.getContainerInventory(block.getState(), true);
                            if (inventory != null) {
                                contents = inventory.getContents();
                            }
                        }
                    }

                    if (contents != null && (armorStand || itemFrame)) {
                        for (ItemStack item : contents) {
                            if (!isEmptyContainerSlot(item)) {
                                return getContainerState(contents);
                            }
                        }

                        return null;
                    } else {
                        return getContainerState(contents);
                    }
                } catch (Exception e) {
                    ErrorReporter.report(e);
                    return null;
                }
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    public static EntityEquipment getEntityEquipment(LivingEntity entity) {
        EntityEquipment equipment = null;

        try {
            equipment = entity.getEquipment();
        } catch (Exception e) {
            ErrorReporter.report(e);
        }

        return equipment;
    }

    public static ItemStack[] getItemFrameItem(ItemFrame entity) {
        ItemStack[] contents = null;

        try {
            contents = new ItemStack[]{entity.getItem()};
        } catch (Exception e) {
            ErrorReporter.report(e);
        }

        return contents;
    }

    public static Material itemFilter(Material material, boolean blockTable) {
        if (material != null && (blockTable || !material.isItem())) {
            if (BukkitAdapter.ADAPTER != null) {
                material = BukkitAdapter.ADAPTER.getPlantSeeds(material);
            }

            if (material.name().contains("WALL_")) {
                Material baseMaterial = Material.getMaterial(material.name().replace("WALL_", ""));
                if (baseMaterial != null) {
                    material = baseMaterial;
                }
            }

            return material;
        } else {
            return material;
        }
    }

    public static Material inventoryItemFilter(Material material, boolean blockTable) {
        material = itemFilter(material, blockTable);
        if (material == null
            || BlockUtils.isAir(material)
            || "AIR".equals(material.name())
            || "CAVE_AIR".equals(material.name())
            || "VOID_AIR".equals(material.name())) {
            return null;
        } else if (material == Material.LAVA) {
            return Material.LAVA_BUCKET;
        } else if (material == Material.WATER) {
            return Material.WATER_BUCKET;
        } else if (material.name().equals("POWDER_SNOW")) {
            return Material.getMaterial("POWDER_SNOW_BUCKET");
        } else {
            return material.isItem() ? material : null;
        }
    }

    public static void updateInventory(Player player) {
        player.updateInventory();
    }

    public static byte[] convertByteData(Object data) {
        if (data == null) {
            return null;
        }

        try {
            return serializeByteData(data);
        } catch (Exception initialException) {
            Object workingData = data;
            Exception failure = initialException;
            Set<String> problematicTypes = new LinkedHashSet<>();
            String registryLocation = null;
            boolean sanitized = false;

            for (int attempt = 0; attempt < 2; attempt++) {
                ItemUtils.FailureContext failureContext = parseSerializationFailure(failure);
                problematicTypes.addAll(failureContext.typeTokens);
                if (registryLocation == null && failureContext.registryLocation != null) {
                    registryLocation = failureContext.registryLocation;
                }

                if (!problematicTypes.isEmpty()) {
                    Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
                    ItemUtils.SanitizationResult sanitizationResult = sanitizeByteData(workingData, problematicTypes, active);
                    if (sanitizationResult.modified && sanitizationResult.value != UNSERIALIZABLE_VALUE) {
                        sanitized = true;
                        workingData = sanitizationResult.value;

                        try {
                            byte[] result = serializeByteData(workingData);
                            if (ConfigHandler.EDITION_BRANCH.contains("-dev")) {
                                logSanitizedMetadata(problematicTypes, registryLocation);
                            }

                            return result;
                        } catch (Exception retryException) {
                            failure = retryException;
                            continue;
                        }
                    }
                }
                break;
            }

            if (sanitized && ConfigHandler.EDITION_BRANCH.contains("-dev")) {
                LOGGER.warning("CoreProtect failed to serialize metadata after targeted type sanitization.");
            }

            ErrorReporter.report(failure, ConfigHandler.EDITION_BRANCH.contains("-dev"));
            return null;
        }
    }

    private static byte[] serializeByteData(Object data) throws Exception {
        try (
            ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
            BukkitObjectOutputStream objectStream = new BukkitObjectOutputStream(byteStream);
        ) {
            objectStream.writeObject(data);
            objectStream.flush();
            return byteStream.toByteArray();
        }
    }

    private static ItemUtils.FailureContext parseSerializationFailure(Throwable throwable) {
        Set<String> typeTokens = new LinkedHashSet<>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        String registryLocation = null;

        for (Throwable current = throwable; current != null && visited.add(current); current = current.getCause()) {
            String message = current.getMessage();
            if (message != null) {
                Matcher typeMatcher = TYPE_TOKEN_PATTERN.matcher(message);

                while (typeMatcher.find()) {
                    addTypeToken(typeTokens, typeMatcher.group(1));
                }

                if (registryLocation == null) {
                    Matcher locationMatcher = REGISTRY_LOCATION_PATTERN.matcher(message);
                    if (locationMatcher.find()) {
                        registryLocation = locationMatcher.group(1);
                    }
                }
            }

            for (StackTraceElement frame : current.getStackTrace()) {
                if ("serialize".equals(frame.getMethodName())) {
                    addTypeToken(typeTokens, frame.getClassName());
                }
            }
        }

        return new ItemUtils.FailureContext(typeTokens, registryLocation);
    }

    private static void addTypeToken(Set<String> typeTokens, String token) {
        String normalizedToken = normalizeTypeToken(token);
        if (normalizedToken != null) {
            typeTokens.add(normalizedToken);
        }
    }

    private static String normalizeTypeToken(String token) {
        if (token == null) {
            return null;
        }

        String normalized = token.trim();
        if (normalized.isEmpty()) {
            return null;
        }

        int dotIndex = normalized.lastIndexOf(46);
        if (dotIndex >= 0 && dotIndex + 1 < normalized.length()) {
            normalized = normalized.substring(dotIndex + 1);
        }

        int dollarIndex = normalized.lastIndexOf(36);
        if (dollarIndex >= 0 && dollarIndex + 1 < normalized.length()) {
            normalized = normalized.substring(dollarIndex + 1);
        }

        StringBuilder safeToken = new StringBuilder(normalized.length());

        for (int i = 0; i < normalized.length(); i++) {
            char currentChar = normalized.charAt(i);
            if (currentChar >= 'A' && currentChar <= 'Z'
                || currentChar >= 'a' && currentChar <= 'z'
                || currentChar >= '0' && currentChar <= '9'
                || currentChar == '_') {
                safeToken.append(currentChar);
            }
        }

        return safeToken.length() == 0 ? null : safeToken.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean isProblematicType(Object value, Set<String> problematicTypes) {
        Class<?> valueType = value.getClass();
        if (!(value instanceof String)
            && !(value instanceof Boolean)
            && !(value instanceof Character)
            && !(value instanceof UUID)
            && !valueType.isArray()
            && (!(value instanceof Number) || valueType.getModule() != Number.class.getModule())) {
            String typeToken = normalizeTypeToken(valueType.getSimpleName());
            if (typeToken == null) {
                return false;
            }

            for (String problematicType : problematicTypes) {
                if (typeToken.startsWith(problematicType)) {
                    return true;
                }
            }

            return false;
        } else {
            return false;
        }
    }

    private static ItemUtils.SanitizationResult sanitizeByteData(Object data, Set<String> problematicTypes, Set<Object> active) {
        if (data == null) {
            return new ItemUtils.SanitizationResult(null, false);
        }

        if (!(data instanceof Map) && !(data instanceof List) && !(data instanceof Set) && !(data instanceof Object[])) {
            return isProblematicType(data, problematicTypes)
                ? new ItemUtils.SanitizationResult(UNSERIALIZABLE_VALUE, true)
                : new ItemUtils.SanitizationResult(data, false);
        }

        if (!active.add(data)) {
            return new ItemUtils.SanitizationResult(UNSERIALIZABLE_VALUE, true);
        }

        try {
            return sanitizeByteDataContainer(data, problematicTypes, active);
        } finally {
            active.remove(data);
        }
    }

    private static ItemUtils.SanitizationResult sanitizeByteDataContainer(Object data, Set<String> problematicTypes, Set<Object> active) {
        if (!(data instanceof Map)) {
            if (data instanceof List) {
                List<?> sourceList = (List<?>)data;
                List<Object> sanitizedList = new ArrayList<>(sourceList.size());
                boolean modified = false;

                for (Object value : sourceList) {
                    ItemUtils.SanitizationResult sanitizedValue = sanitizeByteData(value, problematicTypes, active);
                    if (sanitizedValue.value == UNSERIALIZABLE_VALUE) {
                        sanitizedList.add(null);
                        modified = true;
                    } else {
                        sanitizedList.add(sanitizedValue.value);
                        modified |= sanitizedValue.modified;
                    }
                }

                return !modified ? new ItemUtils.SanitizationResult(data, false) : new ItemUtils.SanitizationResult(sanitizedList, true);
            } else if (data instanceof Set) {
                Set<Object> sanitizedSet = new LinkedHashSet<>();
                boolean modified = false;

                for (Object value : (Set)data) {
                    ItemUtils.SanitizationResult sanitizedValue = sanitizeByteData(value, problematicTypes, active);
                    if (sanitizedValue.value != UNSERIALIZABLE_VALUE) {
                        sanitizedSet.add(sanitizedValue.value);
                    }

                    modified |= sanitizedValue.modified;
                }

                return new ItemUtils.SanitizationResult(modified ? sanitizedSet : data, modified);
            } else {
                Object[] sourceArray = (Object[])data;
                Object[] sanitizedArray = (Object[])sourceArray.clone();
                Class<?> componentType = sourceArray.getClass().getComponentType();
                boolean modified = false;

                for (int index = 0; index < sourceArray.length; index++) {
                    ItemUtils.SanitizationResult sanitizedValue = sanitizeByteData(sourceArray[index], problematicTypes, active);
                    Object value = sanitizedValue.value == UNSERIALIZABLE_VALUE ? null : sanitizedValue.value;
                    if (value != null && !componentType.isInstance(value)) {
                        sanitizedArray = Arrays.copyOf(sanitizedArray, sanitizedArray.length, Object[].class);
                        componentType = Object.class;
                    }

                    sanitizedArray[index] = value;
                    modified |= sanitizedValue.modified;
                }

                return new ItemUtils.SanitizationResult(modified ? sanitizedArray : data, modified);
            }
        } else {
            Map<?, ?> sourceMap = (Map<?, ?>)data;
            Map<Object, Object> sanitizedMap = new LinkedHashMap<>();
            boolean modified = false;

            for (Entry<?, ?> entry : sourceMap.entrySet()) {
                ItemUtils.SanitizationResult sanitizedKey = sanitizeByteData(entry.getKey(), problematicTypes, active);
                ItemUtils.SanitizationResult sanitizedValue = sanitizeByteData(entry.getValue(), problematicTypes, active);
                if (sanitizedKey.value != UNSERIALIZABLE_VALUE && sanitizedValue.value != UNSERIALIZABLE_VALUE) {
                    modified |= sanitizedKey.modified || sanitizedValue.modified;
                    sanitizedMap.put(sanitizedKey.value, sanitizedValue.value);
                } else {
                    modified = true;
                }
            }

            return !modified ? new ItemUtils.SanitizationResult(data, false) : new ItemUtils.SanitizationResult(sanitizedMap, true);
        }
    }

    private static void logSanitizedMetadata(Set<String> problematicTypes, String registryLocation) {
        StringBuilder message = new StringBuilder("CoreProtect sanitized unsupported metadata during byte serialization (types: ");
        message.append(String.join(", ", problematicTypes));
        if (registryLocation != null) {
            message.append(", missing key: ").append(registryLocation);
        }

        message.append(").");
        LOGGER.warning(message.toString());
    }

    public static ItemMeta deserializeItemMeta(Class<? extends ItemMeta> itemMetaClass, Map<String, Object> args) {
        try {
            DelegateDeserialization delegate = itemMetaClass.getAnnotation(DelegateDeserialization.class);
            Class<? extends ConfigurationSerializable> targetClass = delegate != null ? delegate.value() : itemMetaClass;
            return (ItemMeta)ConfigurationSerialization.deserializeObject(args, targetClass);
        } catch (Exception e) {
            ErrorReporter.report(e, ConfigHandler.EDITION_BRANCH.contains("-dev"));
            return null;
        }
    }

    public static ItemStack getItemStack(byte[] metadata, int type, int amount) {
        if (metadata != null && amount > 0) {
            Material material = MaterialUtils.getType(type);
            if (material != null && !BlockUtils.isAir(material) && material.isItem()) {
                ItemStack item = new ItemStack(material, amount);
                return (ItemStack)Rollback.populateItemStack(item, metadata)[2];
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    public static ContainerItem decodeContainerItem(byte[] metadata, int type, int amount) {
        if (metadata != null && metadata.length != 0 && amount > 0) {
            Material material = MaterialUtils.getType(type);
            if (material != null && !BlockUtils.isAir(material) && material.isItem()) {
                ItemStack item = new ItemStack(material, amount);
                return RollbackUtil.decodeContainerItem(item, metadata);
            } else {
                return null;
            }
        } else {
            return null;
        }
    }

    public static String getEnchantments(byte[] metadata, int type, int amount) {
        ItemStack item = getItemStack(metadata, type, amount);
        if (item != null && item.hasItemMeta()) {
            ItemMeta itemMeta = item.getItemMeta();
            if (itemMeta == null) {
                return "";
            }

            boolean customName = itemMeta.hasDisplayName();
            String displayName = customName ? itemMeta.getDisplayName() : BukkitAdapter.ADAPTER.getItemName(itemMeta);
            List<String> enchantments = ItemMetaHandler.getEnchantments(itemMeta);
            if (displayName.isEmpty() && enchantments.isEmpty()) {
                return "";
            }

            StringBuilder message = new StringBuilder(enchantments.isEmpty() ? Color.WHITE : Color.AQUA);
            if (displayName.isEmpty()) {
                displayName = StringUtils.capitalize(item.getType().name().replace("_", " "), true);
            } else if (customName) {
                message.append("§o");
            }

            message.append(displayName).append(Color.GREY);

            for (String enchantment : enchantments) {
                message.append('\n').append(enchantment);
            }

            return message.toString();
        } else {
            return "";
        }
    }

    public static Map<Integer, Object> serializeItemStackLegacy(ItemStack itemStack, String faceData, int slot) {
        Map<Integer, Object> result = new HashMap<>();
        Map<String, Object> itemMap = serializeItemStack(itemStack, faceData, slot);
        if (itemMap.size() > 1) {
            result.put(0, itemMap.get("0"));
            result.put(1, itemMap.get("1"));
        }

        return result;
    }

    public static ItemStack unserializeItemStackLegacy(Object value) {
        ItemStack result = null;
        if (value instanceof Map) {
            Map<String, Object> newMap = new HashMap<>();
            Map<Integer, Object> itemMap = (Map<Integer, Object>)value;
            newMap.put("0", itemMap.get(0));
            newMap.put("1", itemMap.get(1));
            result = unserializeItemStack(newMap);
        }

        return result;
    }

    public static Map<String, Object> serializeItemStack(ItemStack itemStack, String faceData, int slot) {
        Map<String, Object> itemMap = new HashMap<>();
        if (itemStack != null && !itemStack.getType().equals(Material.AIR)) {
            ItemStack item = itemStack.clone();
            List<List<Map<String, Object>>> metadata = ItemMetaHandler.serialize(item, null, faceData, slot);
            item.setItemMeta(null);
            itemMap.put("0", item.serialize());
            itemMap.put("1", metadata);
        }

        return itemMap;
    }

    public static ItemStack unserializeItemStack(Object value) {
        if (!(value instanceof Map)) {
            return null;
        } else {
            Map<?, ?> itemMap = (Map<?, ?>)value;
            Object stackData = itemMap.get("0");
            if (stackData instanceof Map && !((Map)stackData).isEmpty()) {
                ItemStack item = ItemStack.deserialize((Map<String, Object>)stackData);
                Object metadata = itemMap.get("1");
                return metadata instanceof List ? (ItemStack)Rollback.populateItemStack(item, metadata)[2] : item;
            } else {
                return null;
            }
        }
    }

    private static final class FailureContext {
        private final Set<String> typeTokens;
        private final String registryLocation;

        private FailureContext(Set<String> typeTokens, String registryLocation) {
            this.typeTokens = typeTokens;
            this.registryLocation = registryLocation;
        }
    }

    private static final class SanitizationResult {
        private final Object value;
        private final boolean modified;

        private SanitizationResult(Object value, boolean modified) {
            this.value = value;
            this.modified = modified;
        }
    }
}
