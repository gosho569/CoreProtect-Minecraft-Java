package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class UiBodyLine {
    public static final int DEFAULT_WIDTH = 320;
    private final String keyLabelMarkup;
    private final String markup;
    private final String literalBypass;
    private final List<UiInlineAction> inlineActions;
    private final String suffixMarkup;
    private final UiBodyLine subline;
    private final int width;
    private final boolean alignLeft;

    private UiBodyLine(
        String keyLabelMarkup,
        String markup,
        String literalBypass,
        List<UiInlineAction> inlineActions,
        String suffixMarkup,
        UiBodyLine subline,
        int width,
        boolean alignLeft
    ) {
        this.keyLabelMarkup = keyLabelMarkup;
        this.markup = markup == null ? "" : markup;
        this.literalBypass = literalBypass;
        this.inlineActions = inlineActions != null && !inlineActions.isEmpty() ? List.copyOf(inlineActions) : Collections.emptyList();
        this.suffixMarkup = suffixMarkup;
        this.subline = subline;
        this.width = width > 0 ? width : 320;
        this.alignLeft = alignLeft;
    }

    public static UiBodyLine of(String markup) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, 320, true);
    }

    public static UiBodyLine of(String markup, int width) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, width, true);
    }

    public static UiBodyLine of(String markup, String literalBypass) {
        return new UiBodyLine(null, markup, literalBypass, Collections.emptyList(), null, null, 320, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, null, null, 320, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions, int width) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, null, null, width, true);
    }

    public static UiBodyLine of(String markup, String literalBypass, List<UiInlineAction> inlineActions, String suffixMarkup) {
        return new UiBodyLine(null, markup, literalBypass, inlineActions, suffixMarkup, null, 320, true);
    }

    public static UiBodyLine row(String keyLabelMarkup, String valueMarkup) {
        return new UiBodyLine(keyLabelMarkup == null ? "" : keyLabelMarkup, valueMarkup, null, Collections.emptyList(), null, null, 320, true);
    }

    public static UiBodyLine row(String keyLabelMarkup, String valuePrefixMarkup, String literalBypass) {
        return new UiBodyLine(keyLabelMarkup == null ? "" : keyLabelMarkup, valuePrefixMarkup, literalBypass, Collections.emptyList(), null, null, 320, true);
    }

    public static UiBodyLine centered(String markup) {
        return new UiBodyLine(null, markup, null, Collections.emptyList(), null, null, 320, false);
    }

    public static UiBodyLine centered(String markup, List<UiInlineAction> inlineActions) {
        return new UiBodyLine(null, markup, null, inlineActions, null, null, 320, false);
    }

    public static UiBodyLine literal(String literalText) {
        return new UiBodyLine(null, "", literalText == null ? "" : literalText, Collections.emptyList(), null, null, 320, true);
    }

    public UiBodyLine withSubline(UiBodyLine subline) {
        return new UiBodyLine(this.keyLabelMarkup, this.markup, this.literalBypass, this.inlineActions, this.suffixMarkup, subline, this.width, this.alignLeft);
    }

    public UiBodyLine withSuffixMarkup(String suffixMarkup) {
        return new UiBodyLine(this.keyLabelMarkup, this.markup, this.literalBypass, this.inlineActions, suffixMarkup, this.subline, this.width, this.alignLeft);
    }

    public UiBodyLine withInlineAction(UiInlineAction extraAction) {
        if (extraAction == null) {
            return this;
        }

        List<UiInlineAction> combined = new ArrayList<>(this.inlineActions.size() + 1);
        combined.addAll(this.inlineActions);
        combined.add(extraAction);
        return new UiBodyLine(this.keyLabelMarkup, this.markup, this.literalBypass, combined, this.suffixMarkup, this.subline, this.width, this.alignLeft);
    }

    public boolean isKeyValueRow() {
        return this.keyLabelMarkup != null && !this.keyLabelMarkup.isEmpty();
    }

    public String keyLabelMarkup() {
        return this.keyLabelMarkup;
    }

    public String markup() {
        return this.markup;
    }

    public String literalBypass() {
        return this.literalBypass;
    }

    public List<UiInlineAction> inlineActions() {
        return this.inlineActions;
    }

    public String suffixMarkup() {
        return this.suffixMarkup;
    }

    public UiBodyLine subline() {
        return this.subline;
    }

    public int width() {
        return this.width;
    }

    public boolean alignLeft() {
        return this.alignLeft;
    }
}
