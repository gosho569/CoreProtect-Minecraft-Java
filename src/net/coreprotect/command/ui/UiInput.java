package net.coreprotect.command.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

public abstract class UiInput {
    private final String key;
    private final String label;

    UiInput(String key, String label) {
        Objects.requireNonNull(key, "key");
        if (!isValidInputKey(key)) {
            throw new IllegalArgumentException("key must be a valid input name: " + key);
        }

        this.key = key;
        this.label = label == null ? "" : label;
    }

    private static boolean isValidInputKey(String key) {
        if (key.isEmpty()) {
            return false;
        }

        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean valid = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
            if (!valid) {
                return false;
            }
        }

        return true;
    }

    public String key() {
        return this.key;
    }

    public String label() {
        return this.label;
    }

    public static UiInput.Text text(String key, String label, String initial) {
        return new UiInput.Text(key, label, initial, 200, 256);
    }

    public static UiInput.Text text(String key, String label, String initial, int width, int maxLength) {
        return new UiInput.Text(key, label, initial, width, maxLength);
    }

    public static UiInput.SingleOption singleOption(String key, String label, List<UiInput.Option> options) {
        return new UiInput.SingleOption(key, label, options, 200);
    }

    public static UiInput.SingleOption singleOption(String key, String label, List<UiInput.Option> options, int width) {
        return new UiInput.SingleOption(key, label, options, width);
    }

    public static UiInput.Option option(String id, String display, boolean initial) {
        return UiInput.Option.of(id, display, initial);
    }

    public static UiInput.BooleanToggle bool(String key, String label, boolean initial) {
        return new UiInput.BooleanToggle(key, label, initial, null, null);
    }

    public static UiInput.BooleanToggle bool(String key, String label, boolean initial, String onTrue, String onFalse) {
        return new UiInput.BooleanToggle(key, label, initial, onTrue, onFalse);
    }

    public static final class BooleanToggle extends UiInput {
        private final boolean initial;
        private final String onTrue;
        private final String onFalse;

        private BooleanToggle(String key, String label, boolean initial, String onTrue, String onFalse) {
            super(key, label);
            this.initial = initial;
            this.onTrue = onTrue;
            this.onFalse = onFalse;
        }

        public boolean initial() {
            return this.initial;
        }

        public String onTrue() {
            return this.onTrue;
        }

        public String onFalse() {
            return this.onFalse;
        }
    }

    public static final class Option {
        private final String id;
        private final String display;
        private final boolean initial;

        private Option(String id, String display, boolean initial) {
            this.id = Objects.requireNonNull(id, "id");
            this.display = display == null ? id : display;
            this.initial = initial;
        }

        public static UiInput.Option of(String id, String display, boolean initial) {
            return new UiInput.Option(id, display, initial);
        }

        public String id() {
            return this.id;
        }

        public String display() {
            return this.display;
        }

        public boolean initial() {
            return this.initial;
        }
    }

    public static final class SingleOption extends UiInput {
        public static final int DEFAULT_WIDTH = 200;
        private final List<UiInput.Option> options;
        private final int width;

        private SingleOption(String key, String label, List<UiInput.Option> options, int width) {
            super(key, label);
            this.options = options != null && !options.isEmpty() ? List.copyOf(options) : Collections.emptyList();
            this.width = width > 0 ? width : 200;
        }

        public List<UiInput.Option> options() {
            return this.options;
        }

        public int width() {
            return this.width;
        }
    }

    public static final class Text extends UiInput {
        public static final int DEFAULT_WIDTH = 200;
        public static final int DEFAULT_MAX_LENGTH = 256;
        private final String initial;
        private final int width;
        private final int maxLength;

        private Text(String key, String label, String initial, int width, int maxLength) {
            super(key, label);
            this.initial = initial == null ? "" : initial;
            this.width = width > 0 ? width : 200;
            this.maxLength = maxLength > 0 ? maxLength : 256;
        }

        public String initial() {
            return this.initial;
        }

        public int width() {
            return this.width;
        }

        public int maxLength() {
            return this.maxLength;
        }
    }
}
