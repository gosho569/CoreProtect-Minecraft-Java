package net.coreprotect.utility;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attributable;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;

public final class AttributeUtils {
    private static final List<AttributeUtils.BaselineAttribute> BASELINE = List.of(
        new AttributeUtils.BaselineAttribute("air_drag_modifier", 1.0),
        new AttributeUtils.BaselineAttribute("armor", 0.0),
        new AttributeUtils.BaselineAttribute("armor_toughness", 0.0),
        new AttributeUtils.BaselineAttribute("attack_damage", 2.0),
        new AttributeUtils.BaselineAttribute("attack_knockback", 0.0),
        new AttributeUtils.BaselineAttribute("attack_speed", 4.0),
        new AttributeUtils.BaselineAttribute("below_name_distance", 10.0),
        new AttributeUtils.BaselineAttribute("block_break_speed", 1.0),
        new AttributeUtils.BaselineAttribute("block_interaction_range", 4.5),
        new AttributeUtils.BaselineAttribute("bounciness", 0.0),
        new AttributeUtils.BaselineAttribute("burning_time", 1.0),
        new AttributeUtils.BaselineAttribute("camera_distance", 4.0),
        new AttributeUtils.BaselineAttribute("entity_interaction_range", 3.0),
        new AttributeUtils.BaselineAttribute("explosion_knockback_resistance", 0.0),
        new AttributeUtils.BaselineAttribute("fall_damage_multiplier", 1.0),
        new AttributeUtils.BaselineAttribute("flying_speed", 0.4),
        new AttributeUtils.BaselineAttribute("follow_range", 32.0),
        new AttributeUtils.BaselineAttribute("friction_modifier", 1.0),
        new AttributeUtils.BaselineAttribute("gravity", 0.08),
        new AttributeUtils.BaselineAttribute("jump_strength", 0.42F),
        new AttributeUtils.BaselineAttribute("knockback_resistance", 0.0),
        new AttributeUtils.BaselineAttribute("luck", 0.0),
        new AttributeUtils.BaselineAttribute("max_absorption", 0.0),
        new AttributeUtils.BaselineAttribute("max_health", 20.0),
        new AttributeUtils.BaselineAttribute("mining_efficiency", 0.0),
        new AttributeUtils.BaselineAttribute("movement_efficiency", 0.0),
        new AttributeUtils.BaselineAttribute("movement_speed", 0.7),
        new AttributeUtils.BaselineAttribute("name_tag_distance", 64.0),
        new AttributeUtils.BaselineAttribute("oxygen_bonus", 0.0),
        new AttributeUtils.BaselineAttribute("safe_fall_distance", 3.0),
        new AttributeUtils.BaselineAttribute("scale", 1.0),
        new AttributeUtils.BaselineAttribute("sneaking_speed", 0.3),
        new AttributeUtils.BaselineAttribute("spawn_reinforcements", 0.0),
        new AttributeUtils.BaselineAttribute("step_height", 0.6),
        new AttributeUtils.BaselineAttribute("submerged_mining_speed", 0.2),
        new AttributeUtils.BaselineAttribute("sweeping_damage_ratio", 0.0),
        new AttributeUtils.BaselineAttribute("tempt_range", 10.0),
        new AttributeUtils.BaselineAttribute("water_movement_efficiency", 0.0),
        new AttributeUtils.BaselineAttribute("waypoint_receive_range", 0.0),
        new AttributeUtils.BaselineAttribute("waypoint_transmit_range", 0.0)
    );

    private AttributeUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static Attribute resolve(Object value) {
        if (value instanceof Attribute) {
            return (Attribute)value;
        }

        NamespacedKey key = key(value);
        Attribute exact = Registry.ATTRIBUTE.get(key);
        return exact != null ? exact : resolveKey(key, Registry.ATTRIBUTE);
    }

    static Attribute resolve(Object value, Iterable<Attribute> attributes) {
        return value instanceof Attribute ? (Attribute)value : resolveKey(key(value), attributes);
    }

    private static Attribute resolveKey(NamespacedKey key, Iterable<Attribute> attributes) {
        String normalized = normalize(key.getKey());
        Attribute alias = null;

        for (Attribute candidate : attributes) {
            NamespacedKey candidateKey = candidate.getKey();
            if (key.equals(candidateKey)) {
                return candidate;
            }

            if (alias == null
                && key.getNamespace().equals("minecraft")
                && candidateKey.getNamespace().equals("minecraft")
                && normalized.equals(normalize(candidateKey.getKey()))) {
                alias = candidate;
            }
        }

        if (alias != null) {
            return alias;
        } else {
            throw new IllegalArgumentException("Unknown attribute key " + key);
        }
    }

    private static NamespacedKey key(Object value) {
        if (value instanceof NamespacedKey) {
            return (NamespacedKey)value;
        }

        if (value instanceof Keyed) {
            return ((Keyed)value).getKey();
        }

        if (!(value instanceof String)) {
            throw new IllegalArgumentException("Invalid attribute key " + value);
        }

        String name = (String)value;
        if (name.indexOf(58) < 0 && name.equals(name.toUpperCase(Locale.ROOT))) {
            name = name.toLowerCase(Locale.ROOT);
            int separator = name.indexOf(95);
            if (separator > 0 && isLegacyCategory(name.substring(0, separator))) {
                name = name.substring(0, separator) + "." + name.substring(separator + 1);
            }
        }

        NamespacedKey key = NamespacedKey.fromString(name);
        if (key == null) {
            throw new IllegalArgumentException("Invalid attribute key " + value);
        } else {
            return key;
        }
    }

    private static String normalize(String key) {
        int separator = key.indexOf(46);
        return separator > 0 && isLegacyCategory(key.substring(0, separator)) ? key.substring(separator + 1) : key;
    }

    private static boolean isLegacyCategory(String category) {
        return category.equals("generic") || category.equals("player") || category.equals("horse") || category.equals("zombie");
    }

    public static int baselineBit(AttributeInstance attributeInstance) {
        if (!attributeInstance.getModifiers().isEmpty()) {
            return -1;
        }

        NamespacedKey key = attributeInstance.getAttribute().getKey();
        if (!key.getNamespace().equals("minecraft")) {
            return -1;
        }

        String name = normalize(key.getKey());

        for (int bit = 0; bit < BASELINE.size(); bit++) {
            AttributeUtils.BaselineAttribute baseline = BASELINE.get(bit);
            if (baseline.key.equals(name)) {
                return Double.compare(attributeInstance.getBaseValue(), baseline.value) == 0 ? bit : -1;
            }
        }

        return -1;
    }

    public static void restoreBaseline(Attributable attributable, long baselineBits) {
        for (int bit = 0; bit < BASELINE.size(); bit++) {
            if ((baselineBits & 1L << bit) != 0L) {
                AttributeUtils.BaselineAttribute baseline = BASELINE.get(bit);
                Attribute attribute = AttributeUtils.ResolvedBaseline.ATTRIBUTES[bit];
                if (attribute != null) {
                    AttributeInstance attributeInstance = attributable.getAttribute(attribute);
                    if (attributeInstance != null) {
                        attributeInstance.setBaseValue(baseline.value);

                        for (AttributeModifier modifier : new ArrayList<>(attributeInstance.getModifiers())) {
                            attributeInstance.removeModifier(modifier);
                        }
                    }
                }
            }
        }
    }

    private static final class BaselineAttribute {
        private final String key;
        private final double value;

        private BaselineAttribute(String key, double value) {
            this.key = key;
            this.value = value;
        }
    }

    private static final class ResolvedBaseline {
        private static final Attribute[] ATTRIBUTES = load();

        private static Attribute[] load() {
            Attribute[] attributes = new Attribute[AttributeUtils.BASELINE.size()];

            for (int bit = 0; bit < AttributeUtils.BASELINE.size(); bit++) {
                try {
                    attributes[bit] = AttributeUtils.resolve(NamespacedKey.minecraft(AttributeUtils.BASELINE.get(bit).key));
                } catch (IllegalArgumentException var3) {
                }
            }

            return attributes;
        }
    }
}
