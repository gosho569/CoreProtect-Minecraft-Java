package net.coreprotect.utility.serialize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.Map.Entry;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.potion.PotionEffectType;

public final class EntityDataCodec {
    private static final String DESCRIPTION = "Entity data";
    private static final int MAGIC_FIRST = 67;
    private static final int MAGIC_SECOND = 80;
    private static final int VERSION = 1;
    private static final int NULL = 0;
    private static final int FALSE = 1;
    private static final int TRUE = 2;
    private static final int INTEGER = 3;
    private static final int DOUBLE = 4;
    private static final int STRING = 5;
    private static final int LIST = 6;
    private static final int MAP = 7;
    private static final int BYTE = 8;
    private static final int SHORT = 9;
    private static final int LONG = 10;
    private static final int FLOAT = 11;
    private static final int SPECIAL_DOUBLE = 12;
    private static final int UUID_VALUE = 13;
    private static final int BYTE_ARRAY = 14;
    private static final int INT_ARRAY = 15;
    private static final int LONG_ARRAY = 16;
    private static final int SET = 17;
    private static final int ENUM = 18;
    private static final int CONFIGURATION = 19;
    private static final int DOUBLE_ZERO = 20;
    private static final int DOUBLE_ONE = 21;
    private static final int DOUBLE_INTEGER = 22;
    private static final int DOUBLE_FLOAT = 23;
    private static final String[] STRING_DICTIONARY = new String[]{
        "minecraft:random_spawn_bonus",
        "minecraft:explosion_knockback_resistance",
        "minecraft:water_movement_efficiency",
        "minecraft:waypoint_transmit_range",
        "minecraft:fall_damage_multiplier",
        "minecraft:knockback_resistance",
        "minecraft:movement_efficiency",
        "minecraft:safe_fall_distance",
        "operation",
        "minecraft:attack_knockback",
        "minecraft:armor_toughness",
        "minecraft:camera_distance",
        "minecraft:max_absorption",
        "minecraft:movement_speed",
        "minecraft:jump_strength",
        "minecraft:burning_time",
        "minecraft:follow_range",
        "minecraft:oxygen_bonus",
        "minecraft:attack_damage",
        "minecraft:step_height",
        "minecraft:max_health",
        "minecraft:spawn_reinforcements",
        "amount",
        "minecraft:base_attack_damage",
        "minecraft:gravity",
        "minecraft:armor",
        "minecraft:scale",
        "minecraft:attacking",
        "key",
        "minecraft:zombie_random_spawn_bonus",
        "minecraft:entity_interaction_range",
        "minecraft:leader_zombie_bonus"
    };
    private static final Map<String, Integer> STRING_IDENTIFIERS = BinaryCodecSupport.stringIdentifiers("Entity data", STRING_DICTIONARY);

    private EntityDataCodec() {
        throw new IllegalStateException("Codec class");
    }

    public static byte[] encode(EntityDataCodec.Kind kind, List<Object> data) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(data, "data");
        EntityDataCodec.BinaryOutput output = new EntityDataCodec.BinaryOutput();
        output.write(67);
        output.write(80);
        output.write(1);
        output.write(kind.code);
        encodeValue(output, data, false, 1);
        return output.toByteArray();
    }

    public static List<Object> decode(EntityDataCodec.Kind expectedKind, byte[] encoded) {
        return decode(expectedKind, encoded, true);
    }

    private static List<Object> decode(EntityDataCodec.Kind expectedKind, byte[] encoded, boolean resolveConfigurations) {
        Objects.requireNonNull(expectedKind, "expectedKind");
        Objects.requireNonNull(encoded, "encoded");
        if (encoded.length > 33554432) {
            throw new IllegalArgumentException("Entity data exceeds the maximum encoded size");
        }

        try {
            EntityDataCodec.BinaryInput input = new EntityDataCodec.BinaryInput(encoded);
            input.requireHeader(expectedKind);
            Object value = input.readValue(1);
            input.requireEnd();
            if (!(value instanceof List)) {
                throw new IllegalArgumentException("Entity data root is not a list");
            }

            List<Object> data = (List<Object>)value;
            return resolveConfigurations ? BinaryCodecSupport.restoreValues(data) : data;
        } catch (StackOverflowError error) {
            throw new IllegalArgumentException("Entity data exceeds the maximum nesting depth", error);
        }
    }

    public static byte[] canonicalize(EntityDataCodec.Kind expectedKind, byte[] encoded) {
        return encode(expectedKind, decode(expectedKind, encoded, false));
    }

    public static byte[] fromLegacy(EntityDataCodec.Kind kind, byte[] serialized) throws IOException, ClassNotFoundException {
        return encode(kind, LegacyMetadataCodec.decode(serialized));
    }

    public static byte[] toLegacy(EntityDataCodec.Kind kind, byte[] encoded) throws IOException, ClassNotFoundException {
        return LegacyMetadataCodec.encode(decode(kind, encoded, false));
    }

    public static boolean isEncoded(byte[] data) {
        return data != null
            && data.length >= 4
            && Byte.toUnsignedInt(data[0]) == 67
            && Byte.toUnsignedInt(data[1]) == 80
            && Byte.toUnsignedInt(data[2]) == 1
            && EntityDataCodec.Kind.fromCode(Byte.toUnsignedInt(data[3])) != null;
    }

    private static void encodeValue(EntityDataCodec.BinaryOutput output, Object value, boolean configurationValue, int depth) {
        BinaryCodecSupport.requireDepth("Entity data", depth);
        if (value == null) {
            output.write(0);
        } else if (value instanceof Boolean) {
            output.write((Boolean)value ? 2 : 1);
        } else if (value instanceof String) {
            output.write(5);
            output.writeString((String)value);
        } else if (value instanceof Integer) {
            output.write(3);
            output.writeZigZag(((Integer)value).intValue());
        } else if (value instanceof Double) {
            encodeDouble(output, (Double)value);
        } else if (value instanceof Byte) {
            output.write(8);
            output.write((Byte)value);
        } else if (value instanceof Short) {
            output.write(9);
            output.writeZigZag(((Short)value).shortValue());
        } else if (value instanceof Long) {
            output.write(10);
            output.writeZigZag((Long)value);
        } else if (value instanceof Float) {
            output.write(11);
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
        } else if (value instanceof NamespacedKey) {
            output.write(5);
            output.writeString(value.toString());
        } else if (value instanceof LegacyMetadataCodec.ConfigurationValue) {
            encodeConfigurationValue(output, (LegacyMetadataCodec.ConfigurationValue)value, depth);
        } else if (value instanceof ConfigurationSerializable) {
            encodeConfigurationValue(output, BinaryCodecSupport.configurationValue((ConfigurationSerializable)value, "Entity data"), depth);
        } else if (value instanceof Keyed || value instanceof Sound || value instanceof PotionEffectType) {
            output.write(5);
            output.writeString(BinaryCodecSupport.registryKey(value, "Entity data"));
        } else if (value instanceof LegacyMetadataCodec.RegistryValue) {
            output.write(5);
            output.writeString(((LegacyMetadataCodec.RegistryValue)value).key());
        } else if (value instanceof BinaryCodecSupport.EnumValue) {
            encodeEnum(output, (BinaryCodecSupport.EnumValue)value);
        } else if (value instanceof Enum) {
            Enum<?> enumValue = (Enum<?>)value;
            if (configurationValue) {
                encodeEnum(output, BinaryCodecSupport.enumValue(enumValue, "Entity data"));
            } else {
                output.write(5);
                output.writeString(enumValue.name());
            }
        } else if (value instanceof Set) {
            encodeSet(output, (Set<?>)value, configurationValue, depth);
        } else if (value instanceof Collection) {
            Collection<?> values = (Collection<?>)value;
            output.write(6);
            output.writeLength(values.size());

            for (Object item : values) {
                encodeValue(output, item, configurationValue, depth + 1);
            }
        } else {
            if (!(value instanceof Map)) {
                throw new IllegalArgumentException("Unsupported entity data value " + value.getClass().getName());
            }

            output.write(7);
            encodeMapBody(output, (Map<?, ?>)value, configurationValue, depth);
        }
    }

    private static void encodeDouble(EntityDataCodec.BinaryOutput output, double value) {
        if (!Double.isFinite(value)) {
            output.write(12);
            output.write(Double.isNaN(value) ? 0 : (value > 0.0 ? 1 : 2));
        } else {
            switch (BinaryCodecSupport.compactDoubleType(value)) {
                case ZERO:
                    output.write(20);
                    break;
                case ONE:
                    output.write(21);
                    break;
                case INTEGER:
                    output.write(22);
                    output.writeZigZag((long)value);
                    break;
                case FLOAT:
                    output.write(23);
                    output.writeInt(Float.floatToIntBits((float)value));
                    break;
                case RAW:
                    output.write(4);
                    output.writeLong(Double.doubleToLongBits(value));
                    break;
                default:
                    throw new IllegalStateException("Unsupported compact double type");
            }
        }
    }

    private static void encodeConfigurationValue(EntityDataCodec.BinaryOutput output, LegacyMetadataCodec.ConfigurationValue configuration, int depth) {
        output.write(19);
        output.writeString(configuration.alias());
        encodeMapBody(output, configuration.values(), true, depth);
    }

    private static void encodeEnum(EntityDataCodec.BinaryOutput output, BinaryCodecSupport.EnumValue value) {
        output.write(18);
        output.writeString(value.typeName);
        output.writeString(value.constant);
    }

    private static void encodeSet(EntityDataCodec.BinaryOutput output, Set<?> values, boolean configurationValue, int depth) {
        List<byte[]> encodedValues = new ArrayList<>(values.size());

        for (Object value : values) {
            EntityDataCodec.BinaryOutput item = new EntityDataCodec.BinaryOutput();
            encodeValue(item, value, configurationValue, depth + 1);
            encodedValues.add(item.toByteArray());
        }

        encodedValues.sort(BinaryCodecSupport::compareBytes);
        byte[] previous = null;
        output.write(17);
        output.writeLength(encodedValues.size());

        for (byte[] encoded : encodedValues) {
            if (previous != null && BinaryCodecSupport.compareBytes(previous, encoded) == 0) {
                throw new IllegalArgumentException("Entity data set contains duplicate encoded values");
            }

            output.write(encoded, 0, encoded.length);
            previous = encoded;
        }
    }

    private static void encodeMapBody(EntityDataCodec.BinaryOutput output, Map<?, ?> values, boolean configurationValue, int depth) {
        Map<String, Object> sorted = new TreeMap<>();

        for (Entry<?, ?> entry : values.entrySet()) {
            String key = BinaryCodecSupport.mapKey(entry.getKey(), "Entity data");
            BinaryCodecSupport.validateUnicode("Entity data", key);
            if (sorted.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate entity data map key " + key);
            }

            sorted.put(key, entry.getValue());
        }

        output.writeLength(sorted.size());

        for (Entry<String, Object> entry : sorted.entrySet()) {
            output.writeString(entry.getKey());
            encodeValue(output, entry.getValue(), configurationValue, depth + 1);
        }
    }

    private static final class BinaryInput extends BinaryCodecSupport.Input {
        private BinaryInput(byte[] data) {
            super(data, "Entity data");
        }

        private void requireHeader(EntityDataCodec.Kind expectedKind) {
            if (this.readUnsignedByte() == 67 && this.readUnsignedByte() == 80) {
                int version = this.readUnsignedByte();
                if (version != 1) {
                    throw new IllegalArgumentException("Unsupported entity data format version " + version);
                }

                int kindCode = this.readUnsignedByte();
                EntityDataCodec.Kind kind = EntityDataCodec.Kind.fromCode(kindCode);
                if (kind == null) {
                    throw new IllegalArgumentException("Unsupported entity data kind " + kindCode);
                }

                if (kind != expectedKind) {
                    throw new IllegalArgumentException("Entity data kind " + kind.id + " cannot be read as " + expectedKind.id);
                }
            } else {
                throw new IllegalArgumentException("Entity data does not use the CoreProtect binary format");
            }
        }

        private Object readValue(int depth) {
            BinaryCodecSupport.requireDepth("Entity data", depth);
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
                    return this.readRawDouble();
                case 5:
                    return this.readString();
                case 6:
                    return this.readList(depth);
                case 7:
                    return this.readMap(depth);
                case 8:
                    return (byte)this.readUnsignedByte();
                case 9:
                    return this.checkedShort(this.readZigZag());
                case 10:
                    return this.readZigZag();
                case 11:
                    return this.readFloat();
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
                    return new BinaryCodecSupport.EnumValue(this.readString(), this.readString());
                case 19:
                    String alias = this.readString();
                    Map<String, Object> serialized = this.readMapBody(depth);
                    return new LegacyMetadataCodec.ConfigurationValue(alias, serialized);
                case 20:
                    return 0.0;
                case 21:
                    return 1.0;
                case 22:
                    return this.readIntegralDouble();
                case 23:
                    return this.readFloatDouble();
                default:
                    throw new IllegalArgumentException("Unsupported entity data type " + type);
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

        private Map<String, Object> readMap(int depth) {
            return this.readMapBody(depth);
        }

        private Map<String, Object> readMapBody(int depth) {
            int length = this.readLength("map");
            Map<String, Object> values = new LinkedHashMap<>(Math.min(length, 1024));
            String previous = null;

            for (int index = 0; index < length; index++) {
                String key = this.readString();
                if (previous != null && previous.compareTo(key) >= 0) {
                    throw new IllegalArgumentException("Entity data map keys are not canonical");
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
                int start = this.position();
                Object value = this.readValue(depth + 1);
                byte[] encoded = this.bytesSince(start);
                if (previous != null && BinaryCodecSupport.compareBytes(previous, encoded) >= 0) {
                    throw new IllegalArgumentException("Entity data set values are not canonical");
                }

                values.add(value);
                previous = encoded;
            }

            return values;
        }

        private String readString() {
            long code = this.readVarUnsigned();
            if (code < 0L) {
                throw new IllegalArgumentException("Entity data string identifier is out of range");
            }

            if ((code & 1L) != 0L) {
                long identifier = code >>> 1;
                if (identifier >= EntityDataCodec.STRING_DICTIONARY.length) {
                    throw new IllegalArgumentException("Unknown entity data string identifier " + identifier);
                } else {
                    return EntityDataCodec.STRING_DICTIONARY[(int)identifier];
                }
            } else {
                long length = code >>> 1;
                if (length <= 2147483647L && length <= this.remaining()) {
                    String value = this.readUtf8((int)length);
                    if (EntityDataCodec.STRING_IDENTIFIERS.containsKey(value)) {
                        throw new IllegalArgumentException("Entity data dictionary string is not canonical");
                    } else {
                        return value;
                    }
                } else {
                    throw new IllegalArgumentException("Entity data string exceeds the remaining input");
                }
            }
        }
    }

    private static final class BinaryOutput extends BinaryCodecSupport.Output {
        private BinaryOutput() {
            super("Entity data");
        }

        private void writeString(String value) {
            BinaryCodecSupport.validateUnicode("Entity data", value);
            Integer identifier = EntityDataCodec.STRING_IDENTIFIERS.get(value);
            if (identifier != null) {
                this.writeVarUnsigned((long)identifier.intValue() << 1 | 1L);
            } else {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                this.writeVarUnsigned((long)bytes.length << 1);
                this.write(bytes, 0, bytes.length);
            }
        }
    }

    public enum Kind {
        ENTITY("entity", 1),
        ENTITY_SPAWN("entity_spawn", 2);

        private final String id;
        private final int code;

        Kind(String id, int code) {
            this.id = id;
            this.code = code;
        }

        private static EntityDataCodec.Kind fromCode(int code) {
            for (EntityDataCodec.Kind kind : values()) {
                if (kind.code == code) {
                    return kind;
                }
            }

            return null;
        }
    }
}
