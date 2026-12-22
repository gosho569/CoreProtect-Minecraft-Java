package net.coreprotect.command.ui;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public final class UiResponse {
    public static final UiResponse EMPTY = new UiResponse(Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());
    private final Map<String, String> texts;
    private final Map<String, Boolean> booleans;
    private final Map<String, Float> floats;

    public UiResponse(Map<String, String> texts, Map<String, Boolean> booleans, Map<String, Float> floats) {
        this.texts = texts != null && !texts.isEmpty() ? Collections.unmodifiableMap(new HashMap<>(texts)) : Collections.emptyMap();
        this.booleans = booleans != null && !booleans.isEmpty() ? Collections.unmodifiableMap(new HashMap<>(booleans)) : Collections.emptyMap();
        this.floats = floats != null && !floats.isEmpty() ? Collections.unmodifiableMap(new HashMap<>(floats)) : Collections.emptyMap();
    }

    public String getText(String key) {
        return key == null ? null : this.texts.get(key);
    }

    public String getText(String key, String defaultValue) {
        String value = this.getText(key);
        return value != null ? value : defaultValue;
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        if (key == null) {
            return defaultValue;
        }

        Boolean value = this.booleans.get(key);
        return value != null ? value : defaultValue;
    }

    public Float getFloat(String key) {
        return key == null ? null : this.floats.get(key);
    }
}
