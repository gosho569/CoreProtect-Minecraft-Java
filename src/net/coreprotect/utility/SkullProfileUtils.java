package net.coreprotect.utility;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

public final class SkullProfileUtils {
    public static final String PROFILE_PROPERTY_PREFIX = "profile:";

    private SkullProfileUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static UUID parseOwnerUuid(String owner) {
        if (owner != null && owner.length() == 36) {
            try {
                UUID uuid = UUID.fromString(owner);
                return uuid.toString().equalsIgnoreCase(owner) ? uuid : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        } else {
            return null;
        }
    }

    public static boolean isOwnerName(String owner) {
        return owner != null && owner.length() <= 16 && !owner.isBlank();
    }

    public static String getTextureValue(String skin) {
        if (skin != null && skin.startsWith("profile:")) {
            int start = "profile:".length();
            int signatureIndex = skin.indexOf(58, start);
            String value = signatureIndex < 0 ? skin.substring(start) : skin.substring(start, signatureIndex);
            return value.isBlank() ? null : value;
        } else {
            return null;
        }
    }

    public static URL getSkinUrl(String skin) {
        if (skin != null && !skin.isBlank()) {
            try {
                String url = skin.startsWith("profile:") ? decodeSkinUrl(getTextureValue(skin)) : skin;
                return url == null ? null : URI.create(url).toURL();
            } catch (IllegalArgumentException | JsonParseException | MalformedURLException e) {
                return null;
            }
        } else {
            return null;
        }
    }

    private static String decodeSkinUrl(String value) {
        if (value == null) {
            return null;
        }

        String json = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        JsonElement root = new JsonParser().parse(json);
        JsonElement skin = getChild(getChild(root, "textures"), "SKIN");
        JsonElement url = getChild(skin, "url");
        return url != null && url.isJsonPrimitive() && url.getAsJsonPrimitive().isString() ? url.getAsString() : null;
    }

    private static JsonElement getChild(JsonElement parent, String name) {
        JsonObject object = parent != null && parent.isJsonObject() ? parent.getAsJsonObject() : null;
        return object == null ? null : object.get(name);
    }
}
