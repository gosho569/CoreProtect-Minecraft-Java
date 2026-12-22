package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class UiScreen {
    private final String title;
    private final List<UiBodyLine> body;
    private final List<UiInput> inputs;
    private final List<UiButton> buttons;
    private final int columns;
    private final UiButton exitButton;
    private final boolean closeOnAction;

    private UiScreen(UiScreen.Builder builder) {
        this.title = builder.title == null ? "" : builder.title;
        this.body = builder.body.isEmpty() ? Collections.emptyList() : List.copyOf(builder.body);
        this.inputs = builder.inputs.isEmpty() ? Collections.emptyList() : List.copyOf(builder.inputs);
        this.buttons = builder.buttons.isEmpty() ? Collections.emptyList() : List.copyOf(builder.buttons);
        this.columns = Math.max(1, Math.min(4, builder.columns));
        this.exitButton = builder.exitButton;
        this.closeOnAction = builder.closeOnAction;
    }

    public static UiScreen.Builder builder(String title) {
        return new UiScreen.Builder(title);
    }

    public String title() {
        return this.title;
    }

    public List<UiBodyLine> body() {
        return this.body;
    }

    public List<UiInput> inputs() {
        return this.inputs;
    }

    public List<UiButton> buttons() {
        return this.buttons;
    }

    public int columns() {
        return this.columns;
    }

    public UiButton exitButton() {
        return this.exitButton;
    }

    public boolean closeOnAction() {
        return this.closeOnAction;
    }

    public static final class Builder {
        private final String title;
        private final List<UiBodyLine> body = new ArrayList<>();
        private final List<UiInput> inputs = new ArrayList<>();
        private final List<UiButton> buttons = new ArrayList<>();
        private int columns = 2;
        private UiButton exitButton;
        private boolean closeOnAction = true;

        private Builder(String title) {
            this.title = title;
        }

        public UiScreen.Builder body(List<UiBodyLine> lines) {
            this.body.clear();
            if (lines != null) {
                for (UiBodyLine line : lines) {
                    if (line != null) {
                        this.body.add(line);
                    }
                }
            }

            return this;
        }

        public UiScreen.Builder addBody(UiBodyLine line) {
            if (line != null) {
                this.body.add(line);
            }

            return this;
        }

        public UiScreen.Builder addBody(String markup) {
            if (markup != null) {
                this.body.add(UiBodyLine.of(markup));
            }

            return this;
        }

        public UiScreen.Builder addRow(String keyLabelMarkup, String valueMarkup) {
            this.body.add(UiBodyLine.row(keyLabelMarkup, valueMarkup));
            return this;
        }

        public UiScreen.Builder addRow(String keyLabelMarkup, String valuePrefixMarkup, String literalBypass) {
            this.body.add(UiBodyLine.row(keyLabelMarkup, valuePrefixMarkup, literalBypass));
            return this;
        }

        public UiScreen.Builder inputs(List<UiInput> inputs) {
            this.inputs.clear();
            if (inputs != null) {
                for (UiInput input : inputs) {
                    if (input != null) {
                        this.inputs.add(input);
                    }
                }
            }

            return this;
        }

        public UiScreen.Builder addInput(UiInput input) {
            if (input != null) {
                this.inputs.add(input);
            }

            return this;
        }

        public UiScreen.Builder buttons(List<UiButton> buttons) {
            this.buttons.clear();
            if (buttons != null) {
                for (UiButton button : buttons) {
                    if (button != null) {
                        this.buttons.add(button);
                    }
                }
            }

            return this;
        }

        public UiScreen.Builder addButton(UiButton button) {
            if (button != null) {
                this.buttons.add(button);
            }

            return this;
        }

        public UiScreen.Builder columns(int columns) {
            this.columns = columns;
            return this;
        }

        public UiScreen.Builder exitButton(UiButton exitButton) {
            this.exitButton = exitButton;
            return this;
        }

        public UiScreen.Builder closeOnAction(boolean closeOnAction) {
            this.closeOnAction = closeOnAction;
            return this;
        }

        public UiScreen build() {
            return new UiScreen(this);
        }
    }
}
