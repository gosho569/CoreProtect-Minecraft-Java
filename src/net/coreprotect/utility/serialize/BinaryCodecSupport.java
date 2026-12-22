package net.coreprotect.utility.serialize;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.coreprotect.bukkit.BukkitAdapter;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.potion.PotionEffectType;

final class BinaryCodecSupport {
    static final int MAX_ENCODED_LENGTH = 33554432;
    static final int MAX_CONTAINER_LENGTH = 4194304;
    static final int MAX_DEPTH = 64;
    private static final String BUKKIT_PACKAGE = "org.bukkit.";
    private static final String PAPER_PACKAGE = "io.papermc.paper.";

    private BinaryCodecSupport() {
        throw new IllegalStateException("Support class");
    }

    static boolean isPlatformConfigurationType(Class<?> type) {
        String name = type.getName();
        return ConfigurationSerializable.class.isAssignableFrom(type)
            && type.getClassLoader() == ConfigurationSerializable.class.getClassLoader()
            && (name.startsWith("org.bukkit.") || name.startsWith("io.papermc.paper.") || name.startsWith("com.destroystokyo.paper."));
    }

    static LegacyMetadataCodec.ConfigurationValue configurationValue(ConfigurationSerializable value, String description) {
        Class<? extends ConfigurationSerializable> type = (Class<? extends ConfigurationSerializable>)value.getClass();
        if (!isPlatformConfigurationType(type)) {
            throw new IllegalArgumentException("Disallowed configuration-serializable " + description + " type " + type.getName());
        } else {
            String alias = ConfigurationSerialization.getAlias(type);
            Map<String, Object> serialized = value.serialize();
            if (serialized == null) {
                throw new IllegalArgumentException("Configuration-serializable " + description + " value is null " + alias);
            } else {
                return new LegacyMetadataCodec.ConfigurationValue(alias, serialized);
            }
        }
    }

    static Object restoreConfiguration(String alias, Map<String, Object> serialized) {
        Class<? extends ConfigurationSerializable> type = ConfigurationSerialization.getClassByAlias(alias);
        if (type != null && isPlatformConfigurationType(type)) {
            try {
                Object value = ConfigurationSerialization.deserializeObject(serialized, type);
                if (value != null) {
                    return value;
                }
            } catch (RuntimeException | LinkageError var4) {
            }
        }

        return serialized;
    }

    static BinaryCodecSupport.EnumValue enumValue(Enum<?> value, String description) {
        Class<?> type = value.getDeclaringClass();
        if (!isPlatformEnumType(type)) {
            throw new IllegalArgumentException("Disallowed " + description + " enum " + type.getName());
        }

        String name = type.getName();
        return new BinaryCodecSupport.EnumValue(name.startsWith("org.bukkit.") ? name.substring("org.bukkit.".length()) : name, value.name());
    }

    private static boolean isPlatformEnumType(Class<?> type) {
        String name = type.getName();
        return type.getClassLoader() == ConfigurationSerializable.class.getClassLoader()
            && (name.startsWith("io.papermc.paper.") || name.startsWith("org.bukkit.") && !name.startsWith("org.bukkit.craftbukkit."));
    }

    static List<Object> restoreValues(List<Object> values) {
        List<Object> restored = new ArrayList<>(values.size());

        for (Object value : values) {
            restored.add(restoreValue(value));
        }

        return restored;
    }

    private static Object restoreValue(Object value) {
        if (value instanceof BinaryCodecSupport.EnumValue) {
            return ((BinaryCodecSupport.EnumValue)value).restore();
        }

        if (value instanceof LegacyMetadataCodec.ConfigurationValue) {
            LegacyMetadataCodec.ConfigurationValue configuration = (LegacyMetadataCodec.ConfigurationValue)value;
            Map<String, Object> fields = configuration.values();
            fields.replaceAll((key, fieldValue) -> restoreValue(fieldValue));
            return restoreConfiguration(configuration.alias(), fields);
        }

        if (value instanceof List) {
            return restoreValues((List<Object>)value);
        }

        if (value instanceof Map) {
            Map<?, ?> fields = (Map<?, ?>)value;
            Map<Object, Object> restored = new LinkedHashMap<>();
            fields.forEach((key, fieldValue) -> {
                Object resolvedx = restoreValue(key);
                if (resolvedx != key && (fields.containsKey(resolvedx) || restored.containsKey(resolvedx))) {
                    resolvedx = key;
                }

                restored.put(resolvedx, restoreValue(fieldValue));
            });
            return restored;
        }

        if (!(value instanceof Set)) {
            return value;
        }

        Set<?> elements = (Set<?>)value;
        Set<Object> restored = new LinkedHashSet<>();

        for (Object element : elements) {
            Object resolved = restoreValue(element);
            if (resolved != element && (elements.contains(resolved) || restored.contains(resolved))) {
                resolved = element;
            }

            restored.add(resolved);
        }

        return restored;
    }

    static String mapKey(Object value, String description) {
        if (value instanceof LegacyMetadataCodec.RegistryValue) {
            return ((LegacyMetadataCodec.RegistryValue)value).key();
        } else if (value instanceof String || value instanceof NamespacedKey) {
            return value.toString();
        } else if (!(value instanceof Keyed) && !(value instanceof Sound) && !(value instanceof PotionEffectType)) {
            throw new IllegalArgumentException("Unsupported " + description + " map key " + (value == null ? "null" : value.getClass().getName()));
        } else {
            return registryKey(value, description);
        }
    }

    static String registryKey(Object value, String description) {
        try {
            Object key = BukkitAdapter.ADAPTER.getRegistryKey(value);
            if (key instanceof String) {
                return requireKey((String)key);
            }
        } catch (RuntimeException | LinkageError var3) {
        }

        if (value instanceof Keyed) {
            NamespacedKey key = ((Keyed)value).getKey();
            if (key != null) {
                return key.toString();
            }
        }

        if (value instanceof Sound && value instanceof Enum) {
            return requireKey("minecraft:" + ((Enum)value).name().toLowerCase(Locale.ROOT).replace('_', '.'));
        }

        if (value instanceof PotionEffectType) {
            String name = ((PotionEffectType)value).getName();
            if (name != null && !name.isEmpty()) {
                return requireKey("minecraft:" + name.toLowerCase(Locale.ROOT));
            }
        }

        throw new IllegalArgumentException("Unable to determine registry key for " + description + " type " + value.getClass().getName());
    }

    static NamespacedKey parseNamespacedKey(String value) {
        int separator = value.indexOf(58);
        if (separator > 0 && separator != value.length() - 1 && value.indexOf(58, separator + 1) < 0) {
            return new NamespacedKey(value.substring(0, separator), value.substring(separator + 1));
        } else {
            throw new IllegalArgumentException("Invalid namespaced key " + value);
        }
    }

    static String requireKey(String value) {
        parseNamespacedKey(value);
        return value;
    }

    static Map<String, Integer> stringIdentifiers(String description, String[] dictionary) {
        Map<String, Integer> identifiers = new HashMap<>();

        for (int index = 0; index < dictionary.length; index++) {
            if (identifiers.put(dictionary[index], index) != null) {
                throw new IllegalStateException("Duplicate " + description + " dictionary value " + dictionary[index]);
            }
        }

        return Collections.unmodifiableMap(identifiers);
    }

    static int compareBytes(byte[] first, byte[] second) {
        int length = Math.min(first.length, second.length);

        for (int index = 0; index < length; index++) {
            int difference = Byte.toUnsignedInt(first[index]) - Byte.toUnsignedInt(second[index]);
            if (difference != 0) {
                return difference;
            }
        }

        return Integer.compare(first.length, second.length);
    }

    static BinaryCodecSupport.CompactDoubleType compactDoubleType(double value) {
        long bits = Double.doubleToLongBits(value);
        if (bits == Double.doubleToLongBits(0.0)) {
            return BinaryCodecSupport.CompactDoubleType.ZERO;
        } else if (bits == Double.doubleToLongBits(1.0)) {
            return BinaryCodecSupport.CompactDoubleType.ONE;
        } else if (value != 0.0 && value >= -9.223372E18F && value <= 9.223372E18F && (long)value == value) {
            return BinaryCodecSupport.CompactDoubleType.INTEGER;
        } else {
            return (float)value == value ? BinaryCodecSupport.CompactDoubleType.FLOAT : BinaryCodecSupport.CompactDoubleType.RAW;
        }
    }

    static void requireDepth(String description, int depth) {
        if (depth > 64) {
            throw new IllegalArgumentException(description + " exceeds the maximum nesting depth");
        }
    }

    static int unsignedVarSize(long value) {
        int size = 1;

        while ((value & -128L) != 0L) {
            size++;
            value >>>= 7;
        }

        return size;
    }

    static void validateUnicode(String description, String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                index++;
                if (index >= value.length() || !Character.isLowSurrogate(value.charAt(index))) {
                    throw new IllegalArgumentException(description + " contains an unpaired Unicode surrogate");
                }
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException(description + " contains an unpaired Unicode surrogate");
            }
        }
    }

    enum CompactDoubleType {
        ZERO,
        ONE,
        INTEGER,
        FLOAT,
        RAW;
    }

    static final class EnumValue {
        final String typeName;
        final String constant;

        EnumValue(String typeName, String constant) {
            this.typeName = typeName;
            this.constant = constant;
            if (typeName.isEmpty() || constant.isEmpty() || this.qualifiedType().startsWith("org.bukkit.craftbukkit.")) {
                throw new IllegalArgumentException("Invalid metadata enum " + typeName + "." + constant);
            }
        }

        private String qualifiedType() {
            return this.typeName.startsWith("io.papermc.paper.") ? this.typeName : "org.bukkit." + this.typeName;
        }

        Object restore() {
            String qualifiedType = this.qualifiedType();
            String registryValue = LegacyMetadataCodec.legacyRegistryKey(qualifiedType, this.constant);

            try {
                Class<?> type = Class.forName(qualifiedType, false, ConfigurationSerializable.class.getClassLoader());
                if (BinaryCodecSupport.isPlatformEnumType(type)) {
                    if (type.isEnum()) {
                        Object value = BukkitAdapter.getLegacyEnumValue(type, this.constant);
                        if (value != null) {
                            return value;
                        }
                    } else if (Keyed.class.isAssignableFrom(type)) {
                        String key = registryValue == null ? "minecraft:" + this.constant.toLowerCase(Locale.ROOT) : registryValue;
                        Object value = BukkitAdapter.resolveRegistryValue(BukkitAdapter.ADAPTER, key, type);
                        if (value != null) {
                            return value;
                        }
                    }
                }
            } catch (ClassNotFoundException | RuntimeException | LinkageError var6) {
            }

            return registryValue == null ? this.constant : registryValue;
        }
    }

    static class Input {
        private final byte[] data;
        private final String description;
        private final String valueDescription;
        private int position;

        Input(byte[] data, String description) {
            this.data = data;
            this.description = description;
            this.valueDescription = description.toLowerCase(Locale.ROOT);
        }

        final int[] readIntArray() {
            int length = this.readLength("integer array");
            int[] values = new int[length];

            for (int index = 0; index < length; index++) {
                values[index] = this.checkedInteger(this.readZigZag());
            }

            return values;
        }

        final long[] readLongArray() {
            int length = this.readLength("long array");
            long[] values = new long[length];

            for (int index = 0; index < length; index++) {
                values[index] = this.readZigZag();
            }

            return values;
        }

        final float readFloat() {
            int bits = this.readInt();
            float value = Float.intBitsToFloat(bits);
            if (Float.floatToIntBits(value) != bits) {
                throw new IllegalArgumentException(this.description + " contains a noncanonical float");
            } else {
                return value;
            }
        }

        final double readRawDouble() {
            long bits = this.readLong();
            double value = Double.longBitsToDouble(bits);
            if (Double.isFinite(value) && BinaryCodecSupport.compactDoubleType(value) == BinaryCodecSupport.CompactDoubleType.RAW) {
                return value;
            } else {
                throw new IllegalArgumentException(this.description + " contains a noncanonical double");
            }
        }

        final double readIntegralDouble() {
            long integer = this.readZigZag();
            double value = integer;
            if ((long)value == integer && BinaryCodecSupport.compactDoubleType(value) == BinaryCodecSupport.CompactDoubleType.INTEGER) {
                return value;
            } else {
                throw new IllegalArgumentException(this.description + " contains a noncanonical integral double");
            }
        }

        final double readFloatDouble() {
            float value = this.readFloat();
            double result = value;
            if (Double.isFinite(result) && BinaryCodecSupport.compactDoubleType(result) == BinaryCodecSupport.CompactDoubleType.FLOAT) {
                return result;
            } else {
                throw new IllegalArgumentException(this.description + " contains a noncanonical float-backed double");
            }
        }

        final double readSpecialDouble() {
            switch (this.readUnsignedByte()) {
                case 0:
                    return Double.NaN;
                case 1:
                    return Double.POSITIVE_INFINITY;
                case 2:
                    return Double.NEGATIVE_INFINITY;
                default:
                    throw new IllegalArgumentException("Invalid special double " + this.valueDescription + " value");
            }
        }

        final int readLength(String valueType) {
            long value = this.readVarUnsigned();
            if (value >= 0L && value <= 4194304L) {
                return (int)value;
            } else {
                throw new IllegalArgumentException(this.description + " " + valueType + " exceeds the maximum size");
            }
        }

        final int readByteLength() {
            long value = this.readVarUnsigned();
            if (value >= 0L && value <= 33554432L) {
                return (int)value;
            } else {
                throw new IllegalArgumentException(this.description + " binary value exceeds the maximum size");
            }
        }

        final byte[] readBytes(int length) {
            if (length > this.remaining()) {
                throw new IllegalArgumentException(this.description + " value exceeds the remaining input");
            }

            byte[] value = new byte[length];
            System.arraycopy(this.data, this.position, value, 0, length);
            this.position += length;
            return value;
        }

        final String readUtf8(int length) {
            if (length > this.remaining()) {
                throw new IllegalArgumentException(this.description + " string exceeds the remaining input");
            }

            try {
                String value = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(this.data, this.position, length))
                    .toString();
                this.position += length;
                return value;
            } catch (CharacterCodingException exception) {
                throw new IllegalArgumentException(this.description + " string is not valid UTF-8", exception);
            }
        }

        final int readUnsignedByte() {
            if (this.position >= this.data.length) {
                throw new IllegalArgumentException(this.description + " ended unexpectedly");
            } else {
                return Byte.toUnsignedInt(this.data[this.position++]);
            }
        }

        final int readInt() {
            return this.readUnsignedByte() << 24 | this.readUnsignedByte() << 16 | this.readUnsignedByte() << 8 | this.readUnsignedByte();
        }

        final long readLong() {
            return (long)this.readUnsignedByte() << 56
                | (long)this.readUnsignedByte() << 48
                | (long)this.readUnsignedByte() << 40
                | (long)this.readUnsignedByte() << 32
                | (long)this.readUnsignedByte() << 24
                | (long)this.readUnsignedByte() << 16
                | (long)this.readUnsignedByte() << 8
                | this.readUnsignedByte();
        }

        final long readZigZag() {
            long value = this.readVarUnsigned();
            return value >>> 1 ^ -(value & 1L);
        }

        final long readVarUnsigned() {
            long value = 0L;
            int index = 0;

            for (int shift = 0; index < 10; shift += 7) {
                int current = this.readUnsignedByte();
                if (index == 9 && (current & 254) != 0) {
                    throw new IllegalArgumentException(this.description + " variable integer is out of range");
                }

                value |= (long)(current & 127) << shift;
                if ((current & 128) == 0) {
                    if (BinaryCodecSupport.unsignedVarSize(value) != index + 1) {
                        throw new IllegalArgumentException(this.description + " variable integer is not canonical");
                    }

                    return value;
                }

                index++;
            }

            throw new IllegalArgumentException(this.description + " variable integer is too long");
        }

        final int remaining() {
            return this.data.length - this.position;
        }

        final int position() {
            return this.position;
        }

        final byte[] bytesSince(int start) {
            if (start >= 0 && start <= this.position) {
                return Arrays.copyOfRange(this.data, start, this.position);
            } else {
                throw new IllegalArgumentException("Invalid binary input range");
            }
        }

        final short checkedShort(long value) {
            if (value >= -32768L && value <= 32767L) {
                return (short)value;
            } else {
                throw new IllegalArgumentException(this.description + " short is out of range");
            }
        }

        final int checkedInteger(long value) {
            if (value >= -2147483648L && value <= 2147483647L) {
                return (int)value;
            } else {
                throw new IllegalArgumentException(this.description + " integer is out of range");
            }
        }

        final void requireEnd() {
            if (this.position != this.data.length) {
                throw new IllegalArgumentException(this.description + " contains trailing bytes");
            }
        }
    }

    static class Output {
        private final String description;
        private byte[] data;
        private int size;

        Output(String description) {
            this(description, 128);
        }

        Output(String description, int initialCapacity) {
            this.description = description;
            this.data = new byte[initialCapacity];
        }

        final void write(int value) {
            this.requireCapacity(1);
            this.data[this.size++] = (byte)value;
        }

        final void write(byte[] value, int offset, int length) {
            Objects.checkFromIndexSize(offset, length, value.length);
            this.requireCapacity(length);
            System.arraycopy(value, offset, this.data, this.size, length);
            this.size += length;
        }

        final byte[] toByteArray() {
            return Arrays.copyOf(this.data, this.size);
        }

        final void writeInt(int value) {
            this.write(value >>> 24);
            this.write(value >>> 16);
            this.write(value >>> 8);
            this.write(value);
        }

        final void writeLong(long value) {
            this.write((int)(value >>> 56));
            this.write((int)(value >>> 48));
            this.write((int)(value >>> 40));
            this.write((int)(value >>> 32));
            this.write((int)(value >>> 24));
            this.write((int)(value >>> 16));
            this.write((int)(value >>> 8));
            this.write((int)value);
        }

        final void writeLength(int value) {
            if (value >= 0 && value <= 4194304) {
                this.writeVarUnsigned(value);
            } else {
                throw new IllegalArgumentException(this.description + " collection exceeds the maximum size");
            }
        }

        final void writeByteLength(int value) {
            if (value >= 0 && value <= 33554432) {
                this.writeVarUnsigned(value);
            } else {
                throw new IllegalArgumentException(this.description + " binary value exceeds the maximum size");
            }
        }

        final void writeZigZag(long value) {
            this.writeVarUnsigned(value << 1 ^ value >> 63);
        }

        final void writeVarUnsigned(long value) {
            while ((value & -128L) != 0L) {
                this.write((int)value & 127 | 128);
                value >>>= 7;
            }

            this.write((int)value);
        }

        private void requireCapacity(int additional) {
            if (additional >= 0 && this.size <= 33554432 - additional) {
                int required = this.size + additional;
                if (required > this.data.length) {
                    this.data = Arrays.copyOf(this.data, Math.max(required, Math.min(33554432, this.data.length << 1)));
                }
            } else {
                throw new IllegalArgumentException(this.description + " exceeds the maximum encoded size");
            }
        }
    }
}
