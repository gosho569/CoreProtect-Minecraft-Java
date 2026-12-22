package net.coreprotect.utility.serialize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.Map.Entry;
import org.bukkit.DyeColor;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.FireworkEffect.Type;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.potion.PotionEffectType;

public final class BlockMetaCodec {
    private static final String DESCRIPTION = "Block metadata";
    private static final int MAGIC_FIRST = 67;
    private static final int MAGIC_SECOND = 66;
    private static final int VERSION = 1;
    private static final int NULL = 0;
    private static final int FALSE = 1;
    private static final int TRUE = 2;
    private static final int INTEGER = 3;
    private static final int STRING = 4;
    private static final int LIST = 5;
    private static final int MAP = 6;
    private static final int BYTE = 7;
    private static final int SHORT = 8;
    private static final int LONG = 9;
    private static final int FLOAT = 10;
    private static final int DOUBLE = 11;
    private static final int SPECIAL_DOUBLE = 12;
    private static final int UUID_VALUE = 13;
    private static final int BYTE_ARRAY = 14;
    private static final int INT_ARRAY = 15;
    private static final int LONG_ARRAY = 16;
    private static final int SET = 17;
    private static final int DYE_COLOR = 18;
    private static final int FIREWORK_TYPE = 19;
    private static final int CONFIGURATION = 20;
    private static final int ENUM = 21;
    private static final int DOUBLE_ZERO = 22;
    private static final int DOUBLE_ONE = 23;
    private static final int DOUBLE_INTEGER = 24;
    private static final int DOUBLE_FLOAT = 25;
    private static final int LEGACY_ITEM = 26;
    private static final int STRING_KEY_ITEM = 27;
    private static final int ITEM_DATA_VERSION = 1;
    private static final int ITEM_SCHEMA_VERSION = 2;
    private static final int ITEM_METADATA = 4;
    private static final int ITEM_BASE_EXTENSIONS = 8;
    private static final int ITEM_EXTENSIONS = 16;
    private static final int ITEM_FLAGS = 31;
    private static final int STRING_LITERAL = 0;
    private static final int STRING_DICTIONARY_VALUE = 1;
    private static final int STRING_MINECRAFT = 2;
    private static final int STRING_REFERENCE = 3;
    private static final String MINECRAFT_PREFIX = "minecraft:";
    private static final String[] DYE_COLORS = new String[]{
        "WHITE", "ORANGE", "MAGENTA", "LIGHT_BLUE", "YELLOW", "LIME", "PINK", "GRAY", "LIGHT_GRAY", "CYAN", "PURPLE", "BLUE", "BROWN", "GREEN", "RED", "BLACK"
    };
    private static final String[] FIREWORK_TYPES = new String[]{"BALL", "BALL_LARGE", "STAR", "CREEPER", "BURST"};
    private static final String[] STRING_DICTIONARY = new String[]{
        "meta-type",
        "enchants",
        "repair-cost",
        "display-name",
        "Damage",
        "potion-type",
        "pattern",
        "stored-enchants",
        "color",
        "power",
        "material",
        "trim",
        "ALPHA",
        "BLUE",
        "GREEN",
        "RED",
        "flicker",
        "trail",
        "type",
        "map-id",
        "internal",
        "blockMaterial",
        "item-name",
        "unhandled",
        "pages",
        "author",
        "title",
        "generation",
        "lore",
        "custom-model-data",
        "unbreakable",
        "item-flags",
        "attribute-modifiers",
        "modifiers",
        "amount",
        "operation",
        "key",
        "slot",
        "facing",
        "base-color",
        "minecraft:unbreaking",
        "minecraft:mending",
        "minecraft:efficiency",
        "minecraft:silk_touch",
        "minecraft:protection",
        "minecraft:fortune",
        "minecraft:sharpness",
        "minecraft:looting",
        "minecraft:aqua_affinity",
        "minecraft:respiration",
        "minecraft:feather_falling",
        "minecraft:riptide",
        "minecraft:sweeping_edge",
        "minecraft:impaling",
        "minecraft:loyalty",
        "minecraft:power",
        "minecraft:channeling",
        "minecraft:smite",
        "minecraft:depth_strider",
        "minecraft:flame",
        "minecraft:luck_of_the_sea",
        "minecraft:lure",
        "minecraft:punch",
        "minecraft:thorns"
    };
    private static final Map<String, Integer> STRING_IDENTIFIERS = BinaryCodecSupport.stringIdentifiers("Block metadata", STRING_DICTIONARY);

    private BlockMetaCodec() {
        throw new IllegalStateException("Codec class");
    }

    public static byte[] encode(List<Object> metadata) {
        Objects.requireNonNull(metadata, "metadata");
        BlockMetaCodec.Kind kind = kind(metadata);
        BlockMetaCodec.BinaryOutput output = new BlockMetaCodec.BinaryOutput();
        output.write(67);
        output.write(66);
        output.write(1);
        output.write(kind.code);
        switch (kind) {
            case COMMAND:
                encodeCommand(output, metadata);
                break;
            case BANNER:
                encodeBanner(output, metadata);
                break;
            case SHULKER:
                encodeShulker(output, metadata);
                break;
            case GENERIC:
                encodeValue(output, metadata, 1);
                break;
            default:
                throw new IllegalStateException("Unsupported block metadata kind " + kind);
        }

        return output.toByteArray();
    }

    public static List<Object> decode(byte[] encoded) {
        return decode(encoded, true);
    }

    private static List<Object> decode(byte[] encoded, boolean resolveConfigurations) {
        Objects.requireNonNull(encoded, "encoded");
        if (encoded.length > 33554432) {
            throw new IllegalArgumentException("Block metadata exceeds the maximum encoded size");
        }

        try {
            BlockMetaCodec.BinaryInput input = new BlockMetaCodec.BinaryInput(encoded);
            BlockMetaCodec.Kind kind = input.readHeader();
            List<Object> metadata;
            switch (kind) {
                case COMMAND:
                    metadata = input.readCommand();
                    break;
                case BANNER:
                    metadata = input.readBanner();
                    break;
                case SHULKER:
                    metadata = input.readShulker();
                    break;
                case GENERIC:
                    Object value = input.readValue(1);
                    if (!(value instanceof List)) {
                        throw new IllegalArgumentException("Block metadata root is not a list");
                    }

                    List<Object> values = (List<Object>)value;
                    metadata = values;
                    break;
                default:
                    throw new IllegalStateException("Unsupported block metadata kind " + kind);
            }

            input.requireEnd();
            return resolveConfigurations ? BinaryCodecSupport.restoreValues(metadata) : metadata;
        } catch (StackOverflowError error) {
            throw new IllegalArgumentException("Block metadata exceeds the maximum nesting depth", error);
        }
    }

    public static byte[] canonicalize(byte[] encoded) {
        return encode(decode(encoded, false));
    }

    public static byte[] fromLegacy(byte[] serialized) throws IOException, ClassNotFoundException {
        return encode(LegacyMetadataCodec.decode(serialized));
    }

    public static List<Object> decodeLegacy(byte[] serialized) throws IOException, ClassNotFoundException {
        return LegacyMetadataCodec.decodeRuntime(serialized);
    }

    public static byte[] toLegacy(byte[] encoded) throws IOException, ClassNotFoundException {
        return LegacyMetadataCodec.encode(decode(encoded, false));
    }

    public static boolean isEncoded(byte[] data) {
        return data != null && data.length >= 2 && Byte.toUnsignedInt(data[0]) == 67 && Byte.toUnsignedInt(data[1]) == 66;
    }

    private static BlockMetaCodec.Kind kind(List<Object> metadata) {
        if (!metadata.isEmpty()) {
            boolean command = true;

            for (Object value : metadata) {
                if (!(value instanceof String) && !(value instanceof LegacyMetadataCodec.RegistryValue)) {
                    command = false;
                    break;
                }
            }

            if (command) {
                return BlockMetaCodec.Kind.COMMAND;
            }

            if (isBanner(metadata)) {
                return BlockMetaCodec.Kind.BANNER;
            }

            if (isShulker(metadata)) {
                return BlockMetaCodec.Kind.SHULKER;
            }
        }

        return BlockMetaCodec.Kind.GENERIC;
    }

    private static boolean isBanner(List<Object> metadata) {
        if (!(metadata.get(0) instanceof DyeColor)) {
            return false;
        }

        for (int index = 1; index < metadata.size(); index++) {
            if (!(metadata.get(index) instanceof Map)) {
                return false;
            }

            Map<?, ?> pattern = (Map<?, ?>)metadata.get(index);
            if (!(pattern.get("color") instanceof String) || colorIdentifier((String)pattern.get("color")) < 0 || !(pattern.get("pattern") instanceof String)) {
                return false;
            }
        }

        return true;
    }

    private static boolean isShulker(List<Object> metadata) {
        for (Object value : metadata) {
            if (!(value instanceof Map) || itemKeyType((Map<?, ?>)value) != 26) {
                return false;
            }
        }

        return true;
    }

    private static void encodeCommand(BlockMetaCodec.BinaryOutput output, List<Object> metadata) {
        output.writeLength(metadata.size());

        for (Object value : metadata) {
            output.writeString(value instanceof LegacyMetadataCodec.RegistryValue ? ((LegacyMetadataCodec.RegistryValue)value).key() : (String)value);
        }
    }

    private static void encodeBanner(BlockMetaCodec.BinaryOutput output, List<Object> metadata) {
        output.write(colorIdentifier(((DyeColor)metadata.get(0)).name()));
        output.writeLength(metadata.size() - 1);

        for (int index = 1; index < metadata.size(); index++) {
            Map<?, ?> pattern = (Map<?, ?>)metadata.get(index);
            output.write(colorIdentifier((String)pattern.get("color")));
            output.writeString((String)pattern.get("pattern"));
            Map<Object, Object> extensions = withoutKeys(pattern, "color", "pattern");
            output.write(extensions.isEmpty() ? 0 : 1);
            if (!extensions.isEmpty()) {
                encodeValue(output, extensions, 2);
            }
        }
    }

    private static void encodeShulker(BlockMetaCodec.BinaryOutput output, List<Object> metadata) {
        output.writeLength(metadata.size());

        for (Object value : metadata) {
            encodeItem(output, (Map<?, ?>)value, 26, 1);
        }
    }

    private static void encodeValue(BlockMetaCodec.BinaryOutput output, Object value, int depth) {
        BinaryCodecSupport.requireDepth("Block metadata", depth);
        if (value == null) {
            output.write(0);
        } else if (value instanceof Boolean) {
            output.write((Boolean)value ? 2 : 1);
        } else if (value instanceof String) {
            output.write(4);
            output.writeString((String)value);
        } else if (value instanceof Integer) {
            output.write(3);
            output.writeZigZag(((Integer)value).intValue());
        } else if (value instanceof Double) {
            encodeDouble(output, (Double)value);
        } else if (value instanceof Byte) {
            output.write(7);
            output.write((Byte)value);
        } else if (value instanceof Short) {
            output.write(8);
            output.writeZigZag(((Short)value).shortValue());
        } else if (value instanceof Long) {
            output.write(9);
            output.writeZigZag((Long)value);
        } else if (value instanceof Float) {
            output.write(10);
            output.writeInt(Float.floatToIntBits((Float)value));
        } else if (value instanceof UUID) {
            UUID uuid = (UUID)value;
            output.write(13);
            output.writeLong(uuid.getMostSignificantBits());
            output.writeLong(uuid.getLeastSignificantBits());
        } else if (value instanceof byte[]) {
            byte[] bytes = (byte[])value;
            output.write(14);
            output.writeByteLength(bytes.length);
            output.write(bytes, 0, bytes.length);
        } else if (value instanceof int[]) {
            int[] values = (int[])value;
            output.write(15);
            output.writeLength(values.length);

            for (int item : values) {
                output.writeZigZag(item);
            }
        } else if (value instanceof long[]) {
            long[] values = (long[])value;
            output.write(16);
            output.writeLength(values.length);

            for (long item : values) {
                output.writeZigZag(item);
            }
        } else if (value instanceof DyeColor) {
            output.write(18);
            output.write(colorIdentifier(((DyeColor)value).name()));
        } else if (value instanceof Type) {
            output.write(19);
            output.write(fireworkIdentifier(((Type)value).name()));
        } else if (value instanceof NamespacedKey) {
            output.write(4);
            output.writeString(value.toString());
        } else if (value instanceof LegacyMetadataCodec.ConfigurationValue) {
            encodeConfigurationValue(output, (LegacyMetadataCodec.ConfigurationValue)value, depth);
        } else if (value instanceof ConfigurationSerializable) {
            encodeConfigurationValue(output, BinaryCodecSupport.configurationValue((ConfigurationSerializable)value, "Block metadata"), depth);
        } else if (value instanceof Keyed || value instanceof Sound || value instanceof PotionEffectType) {
            output.write(4);
            output.writeString(BinaryCodecSupport.registryKey(value, "Block metadata"));
        } else if (value instanceof LegacyMetadataCodec.RegistryValue) {
            output.write(4);
            output.writeString(((LegacyMetadataCodec.RegistryValue)value).key());
        } else if (value instanceof BinaryCodecSupport.EnumValue) {
            encodeEnum(output, (BinaryCodecSupport.EnumValue)value);
        } else if (value instanceof Enum) {
            encodeEnum(output, BinaryCodecSupport.enumValue((Enum<?>)value, "Block metadata"));
        } else if (value instanceof Set) {
            encodeSet(output, (Set<?>)value, depth);
        } else if (value instanceof Collection) {
            Collection<?> values = (Collection<?>)value;
            output.write(5);
            output.writeLength(values.size());

            for (Object item : values) {
                encodeValue(output, item, depth + 1);
            }
        } else {
            if (!(value instanceof Map)) {
                throw new IllegalArgumentException("Unsupported block metadata value " + value.getClass().getName());
            }

            Map<?, ?> map = (Map<?, ?>)value;
            int itemType = itemKeyType(map);
            if (itemType != 0) {
                output.write(itemType);
                encodeItem(output, map, itemType, depth);
            } else {
                output.write(6);
                encodeMapBody(output, map, depth);
            }
        }
    }

    private static void encodeDouble(BlockMetaCodec.BinaryOutput output, double value) {
        if (!Double.isFinite(value)) {
            output.write(12);
            output.write(Double.isNaN(value) ? 0 : (value > 0.0 ? 1 : 2));
        } else {
            switch (BinaryCodecSupport.compactDoubleType(value)) {
                case ZERO:
                    output.write(22);
                    break;
                case ONE:
                    output.write(23);
                    break;
                case INTEGER:
                    output.write(24);
                    output.writeZigZag((long)value);
                    break;
                case FLOAT:
                    output.write(25);
                    output.writeInt(Float.floatToIntBits((float)value));
                    break;
                case RAW:
                    output.write(11);
                    output.writeLong(Double.doubleToLongBits(value));
                    break;
                default:
                    throw new IllegalStateException("Unsupported compact double type");
            }
        }
    }

    private static void encodeConfigurationValue(BlockMetaCodec.BinaryOutput output, LegacyMetadataCodec.ConfigurationValue configuration, int depth) {
        output.write(20);
        output.writeString(configuration.alias());
        encodeStringMapBody(output, configuration.values(), depth);
    }

    private static void encodeEnum(BlockMetaCodec.BinaryOutput output, BinaryCodecSupport.EnumValue value) {
        output.write(21);
        output.writeString(value.typeName);
        output.writeString(value.constant);
    }

    private static void encodeSet(BlockMetaCodec.BinaryOutput output, Set<?> values, int depth) {
        List<BlockMetaCodec.EncodedValue> sorted = new ArrayList<>(values.size());

        for (Object value : values) {
            sorted.add(new BlockMetaCodec.EncodedValue(value, encodeIsolated(value, depth + 1)));
        }

        sorted.sort(Comparator.comparing(rec$ -> rec$.getEncoded(), BinaryCodecSupport::compareBytes));
        output.write(17);
        output.writeLength(sorted.size());
        byte[] previous = null;

        for (BlockMetaCodec.EncodedValue value : sorted) {
            if (previous != null && BinaryCodecSupport.compareBytes(previous, value.encoded) == 0) {
                throw new IllegalArgumentException("Block metadata set contains duplicate encoded values");
            }

            encodeValue(output, value.value, depth + 1);
            previous = value.encoded;
        }
    }

    private static void encodeMapBody(BlockMetaCodec.BinaryOutput output, Map<?, ?> values, int depth) {
        List<BlockMetaCodec.EncodedEntry> entries = new ArrayList<>(values.size());

        for (Entry<?, ?> entry : values.entrySet()) {
            entries.add(new BlockMetaCodec.EncodedEntry(entry.getKey(), entry.getValue(), encodeIsolated(entry.getKey(), depth + 1)));
        }

        entries.sort(Comparator.comparing(rec$ -> rec$.getEncodedKey(), BinaryCodecSupport::compareBytes));
        output.writeLength(entries.size());
        byte[] previous = null;

        for (BlockMetaCodec.EncodedEntry entry : entries) {
            if (previous != null && BinaryCodecSupport.compareBytes(previous, entry.encodedKey) == 0) {
                throw new IllegalArgumentException("Block metadata map contains duplicate encoded keys");
            }

            encodeValue(output, entry.key, depth + 1);
            encodeValue(output, entry.value, depth + 1);
            previous = entry.encodedKey;
        }
    }

    private static void encodeStringMapBody(BlockMetaCodec.BinaryOutput output, Map<?, ?> values, int depth) {
        Map<String, Object> sorted = new TreeMap<>();

        for (Entry<?, ?> entry : values.entrySet()) {
            String key = BinaryCodecSupport.mapKey(entry.getKey(), "Block metadata");
            BinaryCodecSupport.validateUnicode("Block metadata", key);
            if (sorted.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate block metadata map key " + key);
            }

            sorted.put(key, entry.getValue());
        }

        output.writeLength(sorted.size());

        for (Entry<String, Object> entry : sorted.entrySet()) {
            output.writeString(entry.getKey());
            encodeValue(output, entry.getValue(), depth + 1);
        }
    }

    private static byte[] encodeIsolated(Object value, int depth) {
        BlockMetaCodec.BinaryOutput output = new BlockMetaCodec.BinaryOutput();
        encodeValue(output, value, depth);
        return output.toByteArray();
    }

    private static int itemKeyType(Map<?, ?> item) {
        boolean legacy = item.containsKey(0);
        boolean stringKey = item.containsKey("0");
        if (legacy == stringKey) {
            return 0;
        } else {
            Object baseValue = item.get(legacy ? 0 : "0");
            if (!(baseValue instanceof Map)) {
                return 0;
            } else {
                Map<?, ?> base = (Map<?, ?>)baseValue;
                if (!(base.get("id") instanceof String) || !(base.get("count") instanceof Integer)) {
                    return 0;
                } else if (base.containsKey("DataVersion") && !(base.get("DataVersion") instanceof Integer)) {
                    return 0;
                } else if (base.containsKey("schema_version") && !(base.get("schema_version") instanceof Integer)) {
                    return 0;
                } else {
                    return legacy ? 26 : 27;
                }
            }
        }
    }

    private static void encodeItem(BlockMetaCodec.BinaryOutput output, Map<?, ?> item, int itemType, int depth) {
        BinaryCodecSupport.requireDepth("Block metadata", depth);
        Object baseKey = itemType == 26 ? 0 : "0";
        Object metadataKey = itemType == 26 ? 1 : "1";
        Map<?, ?> base = (Map<?, ?>)item.get(baseKey);
        Map<Object, Object> baseExtensions = withoutKeys(base, "id", "count", "DataVersion", "schema_version");
        Map<Object, Object> extensions = withoutKeys(item, baseKey, metadataKey);
        int flags = 0;
        if (base.containsKey("DataVersion")) {
            flags |= 1;
        }

        if (base.containsKey("schema_version")) {
            flags |= 2;
        }

        if (item.containsKey(metadataKey)) {
            flags |= 4;
        }

        if (!baseExtensions.isEmpty()) {
            flags |= 8;
        }

        if (!extensions.isEmpty()) {
            flags |= 16;
        }

        output.writeString((String)base.get("id"));
        output.writeZigZag(((Integer)base.get("count")).intValue());
        output.write(flags);
        if ((flags & 1) != 0) {
            output.writeZigZag(((Integer)base.get("DataVersion")).intValue());
        }

        if ((flags & 2) != 0) {
            output.writeZigZag(((Integer)base.get("schema_version")).intValue());
        }

        if ((flags & 8) != 0) {
            encodeValue(output, baseExtensions, depth + 1);
        }

        if ((flags & 4) != 0) {
            encodeValue(output, item.get(metadataKey), depth + 1);
        }

        if ((flags & 16) != 0) {
            encodeValue(output, extensions, depth + 1);
        }
    }

    private static Map<Object, Object> withoutKeys(Map<?, ?> values, Object... excluded) {
        Set<Object> excludedKeys = new LinkedHashSet<>(Arrays.asList(excluded));
        Map<Object, Object> result = new LinkedHashMap<>();

        for (Entry<?, ?> entry : values.entrySet()) {
            if (!excludedKeys.contains(entry.getKey())) {
                result.put(entry.getKey(), entry.getValue());
            }
        }

        return result;
    }

    private static int colorIdentifier(String value) {
        for (int index = 0; index < DYE_COLORS.length; index++) {
            if (DYE_COLORS[index].equals(value)) {
                return index;
            }
        }

        return -1;
    }

    private static int fireworkIdentifier(String value) {
        for (int index = 0; index < FIREWORK_TYPES.length; index++) {
            if (FIREWORK_TYPES[index].equals(value)) {
                return index;
            }
        }

        return -1;
    }

    private static Map<?, ?> requireMap(Object value, String description) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("Block metadata " + description + " is not a map");
        } else {
            return (Map<?, ?>)value;
        }
    }

    private static final class BinaryInput extends BinaryCodecSupport.Input {
        private final List<String> localStrings = new ArrayList<>();
        private final Map<String, Integer> localStringIdentifiers = new HashMap<>();

        private BinaryInput(byte[] data) {
            super(data, "Block metadata");
        }

        private BlockMetaCodec.Kind readHeader() {
            if (this.readUnsignedByte() == 67 && this.readUnsignedByte() == 66) {
                int version = this.readUnsignedByte();
                if (version != 1) {
                    throw new IllegalArgumentException("Unsupported block metadata format version " + version);
                } else {
                    int kindCode = this.readUnsignedByte();
                    BlockMetaCodec.Kind kind = BlockMetaCodec.Kind.fromCode(kindCode);
                    if (kind == null) {
                        throw new IllegalArgumentException("Unsupported block metadata kind " + kindCode);
                    } else {
                        return kind;
                    }
                }
            } else {
                throw new IllegalArgumentException("Block metadata does not use the CoreProtect binary format");
            }
        }

        private List<Object> readCommand() {
            int length = this.readLength("command list");
            List<Object> values = new ArrayList<>(Math.min(length, 1024));

            for (int index = 0; index < length; index++) {
                values.add(this.readString());
            }

            return values;
        }

        private List<Object> readBanner() {
            List<Object> values = new ArrayList<>();
            values.add(this.readDyeColor());
            int length = this.readLength("banner pattern list");

            for (int index = 0; index < length; index++) {
                Map<Object, Object> pattern = new LinkedHashMap<>();
                pattern.put("color", this.readDyeColor().name());
                pattern.put("pattern", this.readString());
                int extensions = this.readUnsignedByte();
                if (extensions == 1) {
                    Map<?, ?> extensionValues = BlockMetaCodec.requireMap(this.readValue(2), "banner pattern extensions");

                    for (Entry<?, ?> entry : extensionValues.entrySet()) {
                        if (pattern.containsKey(entry.getKey())) {
                            throw new IllegalArgumentException("Block metadata banner pattern extension replaces a required value");
                        }

                        pattern.put(entry.getKey(), entry.getValue());
                    }
                } else if (extensions != 0) {
                    throw new IllegalArgumentException("Unsupported block metadata banner pattern flags " + extensions);
                }

                values.add(pattern);
            }

            return values;
        }

        private List<Object> readShulker() {
            int length = this.readLength("shulker item list");
            List<Object> values = new ArrayList<>(Math.min(length, 1024));

            for (int index = 0; index < length; index++) {
                values.add(this.readItem(26, 1));
            }

            return values;
        }

        private Object readValue(int depth) {
            BinaryCodecSupport.requireDepth("Block metadata", depth);
            int type = this.readUnsignedByte();
            switch (type) {
                case 0:
                    return null;
                case 1:
                    return false;
                case 2:
                    return true;
                case 3:
                    return this.checkedInteger(this.readZigZag());
                case 4:
                    return this.readString();
                case 5:
                    return this.readList(depth);
                case 6:
                    return this.readMap(depth);
                case 7:
                    return (byte)this.readUnsignedByte();
                case 8:
                    return this.checkedShort(this.readZigZag());
                case 9:
                    return this.readZigZag();
                case 10:
                    return this.readFloat();
                case 11:
                    return this.readRawDouble();
                case 12:
                    return this.readSpecialDouble();
                case 13:
                    return new UUID(this.readLong(), this.readLong());
                case 14:
                    return this.readBytes(this.readByteLength());
                case 15:
                    return this.readIntArray();
                case 16:
                    return this.readLongArray();
                case 17:
                    return this.readSet(depth);
                case 18:
                    return this.readDyeColor();
                case 19:
                    return this.readFireworkType();
                case 20:
                    String alias = this.readString();
                    Map<String, Object> serialized = this.readStringMapBody(depth);
                    return new LegacyMetadataCodec.ConfigurationValue(alias, serialized);
                case 21:
                    return new BinaryCodecSupport.EnumValue(this.readString(), this.readString());
                case 22:
                    return 0.0;
                case 23:
                    return 1.0;
                case 24:
                    return this.readIntegralDouble();
                case 25:
                    return this.readFloatDouble();
                case 26:
                case 27:
                    return this.readItem(type, depth);
                default:
                    throw new IllegalArgumentException("Unsupported block metadata type " + type);
            }
        }

        private List<Object> readList(int depth) {
            int length = this.readLength("list");
            List<Object> values = new ArrayList<>(Math.min(length, 1024));

            for (int index = 0; index < length; index++) {
                values.add(this.readValue(depth + 1));
            }

            return values;
        }

        private Map<Object, Object> readMap(int depth) {
            int length = this.readLength("map");
            Map<Object, Object> values = new LinkedHashMap<>(Math.min(length, 1024));
            byte[] previous = null;

            for (int index = 0; index < length; index++) {
                Object key = this.readValue(depth + 1);
                byte[] encodedKey = BlockMetaCodec.encodeIsolated(key, depth + 1);
                if (previous != null && BinaryCodecSupport.compareBytes(previous, encodedKey) >= 0) {
                    throw new IllegalArgumentException("Block metadata map keys are not canonical");
                }

                if (values.containsKey(key)) {
                    throw new IllegalArgumentException("Block metadata map contains duplicate keys");
                }

                values.put(key, this.readValue(depth + 1));
                previous = encodedKey;
            }

            return values;
        }

        private Map<String, Object> readStringMapBody(int depth) {
            int length = this.readLength("map");
            Map<String, Object> values = new LinkedHashMap<>(Math.min(length, 1024));
            String previous = null;

            for (int index = 0; index < length; index++) {
                String key = this.readString();
                if (previous != null && previous.compareTo(key) >= 0) {
                    throw new IllegalArgumentException("Block metadata map keys are not canonical");
                }

                values.put(key, this.readValue(depth + 1));
                previous = key;
            }

            return values;
        }

        private Set<Object> readSet(int depth) {
            int length = this.readLength("set");
            Set<Object> values = new LinkedHashSet<>(Math.min(length, 1024));
            byte[] previous = null;

            for (int index = 0; index < length; index++) {
                Object value = this.readValue(depth + 1);
                byte[] encoded = BlockMetaCodec.encodeIsolated(value, depth + 1);
                if (previous != null && BinaryCodecSupport.compareBytes(previous, encoded) >= 0) {
                    throw new IllegalArgumentException("Block metadata set values are not canonical");
                }

                if (!values.add(value)) {
                    throw new IllegalArgumentException("Block metadata set contains duplicate values");
                }

                previous = encoded;
            }

            return values;
        }

        private Object readItem(int itemType, int depth) {
            BinaryCodecSupport.requireDepth("Block metadata", depth);
            Map<Object, Object> base = new LinkedHashMap<>();
            base.put("id", this.readString());
            base.put("count", this.checkedInteger(this.readZigZag()));
            int flags = this.readUnsignedByte();
            if ((flags & -32) != 0) {
                throw new IllegalArgumentException("Unsupported block metadata item flags " + flags);
            }

            if ((flags & 1) != 0) {
                base.put("DataVersion", this.checkedInteger(this.readZigZag()));
            }

            if ((flags & 2) != 0) {
                base.put("schema_version", this.checkedInteger(this.readZigZag()));
            }

            if ((flags & 8) != 0) {
                Map<?, ?> extensions = BlockMetaCodec.requireMap(this.readValue(depth + 1), "item base extensions");

                for (Entry<?, ?> entry : extensions.entrySet()) {
                    if (base.containsKey(entry.getKey())) {
                        throw new IllegalArgumentException("Block metadata item extension replaces a required value");
                    }

                    base.put(entry.getKey(), entry.getValue());
                }
            }

            Object baseKey = itemType == 26 ? 0 : "0";
            Object metadataKey = itemType == 26 ? 1 : "1";
            Map<Object, Object> item = new LinkedHashMap<>();
            item.put(baseKey, base);
            if ((flags & 4) != 0) {
                item.put(metadataKey, this.readValue(depth + 1));
            }

            if ((flags & 16) != 0) {
                Map<?, ?> extensions = BlockMetaCodec.requireMap(this.readValue(depth + 1), "item extensions");

                for (Entry<?, ?> entry : extensions.entrySet()) {
                    if (item.containsKey(entry.getKey())) {
                        throw new IllegalArgumentException("Block metadata item extension replaces a required value");
                    }

                    item.put(entry.getKey(), entry.getValue());
                }
            }

            return item;
        }

        private DyeColor readDyeColor() {
            int identifier = this.readUnsignedByte();
            if (identifier >= BlockMetaCodec.DYE_COLORS.length) {
                throw new IllegalArgumentException("Unknown block metadata dye color " + identifier);
            }

            try {
                return DyeColor.valueOf(BlockMetaCodec.DYE_COLORS[identifier]);
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Unsupported block metadata dye color " + BlockMetaCodec.DYE_COLORS[identifier], exception);
            }
        }

        private Type readFireworkType() {
            int identifier = this.readUnsignedByte();
            if (identifier >= BlockMetaCodec.FIREWORK_TYPES.length) {
                throw new IllegalArgumentException("Unknown block metadata firework type " + identifier);
            }

            try {
                return Type.valueOf(BlockMetaCodec.FIREWORK_TYPES[identifier]);
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Unsupported block metadata firework type " + BlockMetaCodec.FIREWORK_TYPES[identifier], exception);
            }
        }

        private String readString() {
            long code = this.readVarUnsigned();
            int stringType = (int)(code & 3L);
            long value = code >>> 2;
            if (stringType == 1) {
                if (value >= BlockMetaCodec.STRING_DICTIONARY.length) {
                    throw new IllegalArgumentException("Unknown block metadata string identifier " + value);
                } else {
                    return BlockMetaCodec.STRING_DICTIONARY[(int)value];
                }
            } else if (stringType == 3) {
                if (value >= this.localStrings.size()) {
                    throw new IllegalArgumentException("Unknown block metadata string reference " + value);
                } else {
                    String result = this.localStrings.get((int)value);
                    if (BinaryCodecSupport.unsignedVarSize(code) >= this.literalSize(result)) {
                        throw new IllegalArgumentException("Block metadata string reference is not canonical");
                    } else {
                        return result;
                    }
                }
            } else if (value <= 2147483647L && value <= this.remaining()) {
                String decoded = this.readUtf8((int)value);
                String result = stringType == 2 ? "minecraft:" + decoded : decoded;
                boolean minecraft = result.startsWith("minecraft:") && result.length() > "minecraft:".length();
                if (stringType == 2 != minecraft) {
                    throw new IllegalArgumentException("Block metadata string prefix is not canonical");
                }

                if (BlockMetaCodec.STRING_IDENTIFIERS.containsKey(result)) {
                    throw new IllegalArgumentException("Block metadata dictionary string is not canonical");
                }

                int encodedSize = BinaryCodecSupport.unsignedVarSize(code) + (int)value;
                Integer identifier = this.localStringIdentifiers.get(result);
                if (identifier != null) {
                    long reference = (long)identifier.intValue() << 2 | 3L;
                    if (BinaryCodecSupport.unsignedVarSize(reference) < encodedSize) {
                        throw new IllegalArgumentException("Block metadata repeated string is not canonical");
                    }
                } else if (!result.isEmpty()) {
                    if (this.localStrings.size() >= 4194304) {
                        throw new IllegalArgumentException("Block metadata string table exceeds the maximum size");
                    }

                    this.localStringIdentifiers.put(result, this.localStrings.size());
                    this.localStrings.add(result);
                }

                return result;
            } else {
                throw new IllegalArgumentException("Block metadata string exceeds the remaining input");
            }
        }

        private int literalSize(String value) {
            byte[] bytes;
            int stringType;
            if (value.startsWith("minecraft:") && value.length() > "minecraft:".length()) {
                bytes = value.substring("minecraft:".length()).getBytes(StandardCharsets.UTF_8);
                stringType = 2;
            } else {
                bytes = value.getBytes(StandardCharsets.UTF_8);
                stringType = 0;
            }

            return BinaryCodecSupport.unsignedVarSize((long)bytes.length << 2 | stringType) + bytes.length;
        }
    }

    private static final class BinaryOutput extends BinaryCodecSupport.Output {
        private final Map<String, Integer> localStringIdentifiers = new HashMap<>();

        private BinaryOutput() {
            super("Block metadata", 256);
        }

        private void writeString(String value) {
            BinaryCodecSupport.validateUnicode("Block metadata", value);
            Integer dictionaryIdentifier = BlockMetaCodec.STRING_IDENTIFIERS.get(value);
            if (dictionaryIdentifier != null) {
                this.writeVarUnsigned((long)dictionaryIdentifier.intValue() << 2 | 1L);
            } else {
                byte[] bytes;
                int stringType;
                if (value.startsWith("minecraft:") && value.length() > "minecraft:".length()) {
                    bytes = value.substring("minecraft:".length()).getBytes(StandardCharsets.UTF_8);
                    stringType = 2;
                } else {
                    bytes = value.getBytes(StandardCharsets.UTF_8);
                    stringType = 0;
                }

                long literalCode = (long)bytes.length << 2 | stringType;
                int literalSize = BinaryCodecSupport.unsignedVarSize(literalCode) + bytes.length;
                Integer localIdentifier = this.localStringIdentifiers.get(value);
                if (localIdentifier != null) {
                    long referenceCode = (long)localIdentifier.intValue() << 2 | 3L;
                    if (BinaryCodecSupport.unsignedVarSize(referenceCode) < literalSize) {
                        this.writeVarUnsigned(referenceCode);
                        return;
                    }
                }

                this.writeVarUnsigned(literalCode);
                this.write(bytes, 0, bytes.length);
                if (!value.isEmpty() && localIdentifier == null) {
                    if (this.localStringIdentifiers.size() >= 4194304) {
                        throw new IllegalArgumentException("Block metadata string table exceeds the maximum size");
                    }

                    this.localStringIdentifiers.put(value, this.localStringIdentifiers.size());
                }
            }
        }
    }

    private static final class EncodedEntry {
        private final Object key;
        private final Object value;
        private final byte[] encodedKey;

        private EncodedEntry(Object key, Object value, byte[] encodedKey) {
            this.key = key;
            this.value = value;
            this.encodedKey = encodedKey;
        }

        private byte[] getEncodedKey() {
            return this.encodedKey;
        }
    }

    private static final class EncodedValue {
        private final Object value;
        private final byte[] encoded;

        private EncodedValue(Object value, byte[] encoded) {
            this.value = value;
            this.encoded = encoded;
        }

        private byte[] getEncoded() {
            return this.encoded;
        }
    }

    private enum Kind {
        COMMAND(1),
        BANNER(2),
        SHULKER(3),
        GENERIC(4);

        private final int code;

        Kind(int code) {
            this.code = code;
        }

        private static BlockMetaCodec.Kind fromCode(int code) {
            for (BlockMetaCodec.Kind kind : values()) {
                if (kind.code == code) {
                    return kind;
                }
            }

            return null;
        }
    }
}
