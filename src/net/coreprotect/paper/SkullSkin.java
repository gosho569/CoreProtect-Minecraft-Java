package net.coreprotect.paper;

import com.destroystokyo.paper.profile.ProfileProperty;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import net.coreprotect.utility.SkullProfileUtils;
import net.coreprotect.utility.VersionUtils;

final class SkullSkin {
    private static final String SIGNED_PROFILE_STORAGE_VERSION = "24.1";
    private static final String TEXTURES_PROPERTY = "textures";

    private SkullSkin() {
        throw new IllegalStateException("Utility class");
    }

    static boolean isTexturesProperty(ProfileProperty property) {
        return property != null && "textures".equals(property.getName());
    }

    static String getStorageValue(ProfileProperty property) {
        if (isTexturesProperty(property) && property.getValue() != null && !property.getValue().isBlank()) {
            String value = "profile:" + property.getValue();
            if (shouldStoreSignature() && property.getSignature() != null && property.getSignature().length() > 0) {
                value = value + ":" + property.getSignature();
            }

            return value;
        } else {
            return null;
        }
    }

    private static boolean shouldStoreSignature() {
        try {
            return !VersionUtils.newVersion(VersionUtils.getPluginVersion(), "24.1");
        } catch (Exception e) {
            return true;
        }
    }

    static ProfileProperty getTexturesProperty(String skin) {
        String value = SkullProfileUtils.getTextureValue(skin);
        if (value == null) {
            return null;
        }

        int signatureStart = "profile:".length() + value.length() + 1;
        return signatureStart >= skin.length()
            ? new ProfileProperty("textures", value)
            : new ProfileProperty("textures", value, skin.substring(signatureStart));
    }

    static String getTexturesPropertyValue(String skinUrl) {
        String json = "{\"textures\":{\"SKIN\":{\"url\":\"" + skinUrl.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}}}";
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
