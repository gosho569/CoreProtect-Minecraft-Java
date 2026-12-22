package net.coreprotect.command.ui;

import java.util.Objects;

public final class UiAction {
    private final UiAction.Type type;
    private final String value;
    private final UiCallback callback;

    private UiAction(UiAction.Type type, String value, UiCallback callback) {
        this.type = Objects.requireNonNull(type, "type");
        this.value = value;
        this.callback = callback;
    }

    public static UiAction runCommand(String command) {
        return new UiAction(UiAction.Type.RUN_COMMAND, Objects.requireNonNull(command, "command"), null);
    }

    public static UiAction suggestOrCopy(String text) {
        return new UiAction(UiAction.Type.SUGGEST_OR_COPY, Objects.requireNonNull(text, "text"), null);
    }

    public static UiAction openUrl(String url) {
        return new UiAction(UiAction.Type.OPEN_URL, Objects.requireNonNull(url, "url"), null);
    }

    public static UiAction callback(UiCallback callback) {
        return new UiAction(UiAction.Type.BOUND_CALLBACK, null, Objects.requireNonNull(callback, "callback"));
    }

    public UiAction.Type type() {
        return this.type;
    }

    public String value() {
        return this.value;
    }

    public UiCallback callback() {
        return this.callback;
    }

    public enum Type {
        RUN_COMMAND,
        SUGGEST_OR_COPY,
        OPEN_URL,
        BOUND_CALLBACK;
    }
}
