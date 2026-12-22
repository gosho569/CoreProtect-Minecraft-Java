package net.coreprotect.paper;

import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.utility.Util.SenderConnection;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TextComponent.Builder;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.format.Style.Merge.Strategy;
import net.kyori.adventure.text.format.TextDecoration.State;
import org.bukkit.entity.Player;

final class PaperDialogLayout {
    static final int SIDE_PADDING = 4;
    static final int SPACE_ADVANCE = 4;
    static final int BOLD_SPACE_ADVANCE = 5;
    private static final int COLUMN_GAP = 10;
    private static final int BULLET_INDENT = 10;
    private static final Key DEFAULT_FONT = Key.key("minecraft", "default");
    private static final int[] ASCII_ADVANCES = new int[]{
        4,
        2,
        4,
        6,
        6,
        6,
        6,
        2,
        4,
        4,
        4,
        6,
        2,
        6,
        2,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        2,
        2,
        5,
        6,
        5,
        6,
        7,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        4,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        4,
        6,
        4,
        6,
        6,
        3,
        6,
        6,
        6,
        6,
        6,
        5,
        6,
        6,
        2,
        6,
        5,
        3,
        6,
        6,
        6,
        6,
        6,
        6,
        6,
        4,
        6,
        6,
        6,
        6,
        6,
        6,
        4,
        2,
        4,
        7
    };

    private PaperDialogLayout() {
    }

    static int lineWidthFor(int bodyWidth) {
        return Math.max(40, bodyWidth - 8 - 1);
    }

    static List<DialogBody> toDialogBodies(List<UiBodyLine> lines, Player player, SenderConnection connection, UiFlag capturedFlag, int minWidth, int maxWidth) {
        if (lines != null && !lines.isEmpty()) {
            List<PaperDialogLayout.BodySegment> segments = new ArrayList<>();
            int sharedLeftNaturalMax = 0;
            int index = 0;

            while (index < lines.size()) {
                UiBodyLine current = lines.get(index);
                if (current != null && !isBlankSpacer(current)) {
                    int width = clampWidth(current.width(), 320, minWidth, maxWidth);
                    int lineWidth = lineWidthFor(width);
                    List<UiBodyLine> block = new ArrayList<>();

                    while (index < lines.size()) {
                        UiBodyLine next = lines.get(index);
                        if (next == null || isBlankSpacer(next)) {
                            break;
                        }

                        int nextWidth = clampWidth(next.width(), 320, minWidth, maxWidth);
                        if (nextWidth != width) {
                            break;
                        }

                        block.add(next);
                        index++;
                    }

                    List<PaperDialogLayout.BlockLine> renderedLines = buildBlockLines(block, player, connection, capturedFlag, lineWidth);
                    if (!renderedLines.isEmpty()) {
                        int leftNaturalMax = maxMeasurableBlockWidth(renderedLines, lineWidth, true);
                        int overallNaturalMax = maxMeasurableBlockWidth(renderedLines, lineWidth, false);
                        if (leftNaturalMax > sharedLeftNaturalMax) {
                            sharedLeftNaturalMax = leftNaturalMax;
                        }

                        segments.add(new PaperDialogLayout.BodySegment(width, lineWidth, renderedLines, leftNaturalMax, overallNaturalMax));
                    }
                } else {
                    index++;
                }
            }

            List<DialogBody> bodies = new ArrayList<>(segments.size());

            for (PaperDialogLayout.BodySegment segment : segments) {
                int targetWidth = segment.leftNaturalMax > 0 ? Math.min(segment.lineWidth, sharedLeftNaturalMax) : 0;
                Component compactBlock = renderSegmentLines(segment.lines, targetWidth);
                int maxRenderedWidth = Math.max(targetWidth, segment.overallNaturalMax);
                int bodyWidth = maxRenderedWidth > 0 ? Math.min(maxWidth, Math.max(segment.width, maxRenderedWidth + 8 + 4)) : segment.width;
                bodies.add(DialogBody.plainMessage(compactBlock, bodyWidth));
            }

            return bodies;
        } else {
            return Collections.emptyList();
        }
    }

    static List<Component> buildUnpaddedBlockLines(List<UiBodyLine> block, Player player, SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<PaperDialogLayout.BlockLine> blockLines = buildBlockLines(block, player, connection, capturedFlag, lineWidth);
        List<Component> out = new ArrayList<>(blockLines.size());

        for (PaperDialogLayout.BlockLine blockLine : blockLines) {
            out.add(blockLine.component);
        }

        return out;
    }

    static List<PaperDialogLayout.BlockLine> buildBlockLines(
        List<UiBodyLine> block, Player player, SenderConnection connection, UiFlag capturedFlag, int lineWidth
    ) {
        List<PaperDialogLayout.BlockLine> out = new ArrayList<>(block.size());
        int idx = 0;

        while (idx < block.size()) {
            UiBodyLine current = block.get(idx);
            if (isGroupableKeyValueRow(current)) {
                List<UiBodyLine> group = new ArrayList<>();

                while (idx < block.size() && isGroupableKeyValueRow(block.get(idx))) {
                    group.add(block.get(idx));
                    idx++;
                }

                List<Component> kvLines = new ArrayList<>(group.size());
                appendKeyValueLinesUnpadded(group, player, connection, capturedFlag, lineWidth, kvLines);

                for (Component kvLine : kvLines) {
                    out.add(new PaperDialogLayout.BlockLine(kvLine, true));
                }
            } else if (isGroupableBulletLine(current)) {
                while (idx < block.size() && isGroupableBulletLine(block.get(idx))) {
                    Component comp = renderSingleLineComponent(block.get(idx), player, connection, capturedFlag);
                    List<Component> wrapped = new ArrayList<>(1);
                    appendWrappedUnpadded(comp, lineWidth, 10, wrapped);

                    for (Component line : wrapped) {
                        out.add(new PaperDialogLayout.BlockLine(line, true));
                    }

                    idx++;
                }
            } else {
                for (UiBodyLine cursor = current; cursor != null; cursor = cursor.subline()) {
                    boolean alignLeft = cursor.alignLeft();
                    int continuationIndent = alignLeft ? 8 : 0;
                    Component comp = renderSingleLineComponent(cursor, player, connection, capturedFlag);
                    List<Component> split = new ArrayList<>(1);
                    splitExplicitNewlines(comp, split);

                    for (Component part : split) {
                        List<Component> wrapped = new ArrayList<>(1);
                        appendWrappedUnpadded(part, lineWidth, continuationIndent, wrapped);

                        for (Component line : wrapped) {
                            out.add(new PaperDialogLayout.BlockLine(line, alignLeft));
                        }
                    }
                }

                idx++;
            }
        }

        return out;
    }

    static int maxMeasurableBlockWidth(List<PaperDialogLayout.BlockLine> lines, int lineWidth, boolean leftAlignedOnly) {
        int max = 0;

        for (PaperDialogLayout.BlockLine line : lines) {
            if (!leftAlignedOnly || line.alignLeft) {
                int w = measure(line.component);
                if (w > max && w <= lineWidth) {
                    max = w;
                }
            }
        }

        return max;
    }

    static Component renderSegmentLines(List<PaperDialogLayout.BlockLine> lines, int targetWidth) {
        List<Component> rendered = new ArrayList<>(lines.size());

        for (PaperDialogLayout.BlockLine line : lines) {
            if (line.alignLeft && targetWidth > 0) {
                int w = measure(line.component);
                if (w >= 0 && w < targetWidth) {
                    rendered.add(padToWidth(line.component, w, targetWidth));
                    continue;
                }
            }

            rendered.add(line.component);
        }

        return rendered.size() == 1 ? rendered.get(0) : Component.join(JoinConfiguration.newlines(), rendered);
    }

    private static void appendKeyValueLinesUnpadded(
        List<UiBodyLine> rows, Player player, SenderConnection connection, UiFlag capturedFlag, int lineWidth, List<Component> out
    ) {
        List<Component> labels = new ArrayList<>(rows.size());
        List<Component> values = new ArrayList<>(rows.size());
        int[] labelWidths = new int[rows.size()];
        int widestLabel = 0;
        boolean canAlignTable = true;

        for (int i = 0; i < rows.size(); i++) {
            UiBodyLine row = rows.get(i);
            Component label = PaperComponentChat.toComponent(row.keyLabelMarkup(), null, false);
            Component baseVal = PaperComponentChat.toComponent(row.markup(), row.literalBypass(), true);
            Component fullVal = PaperComponentChat.appendInlineActions(baseVal, row.inlineActions(), player, connection, capturedFlag);
            if (row.suffixMarkup() != null && !row.suffixMarkup().isEmpty()) {
                fullVal = Component.text().append(fullVal).append(PaperComponentChat.toComponent(row.suffixMarkup(), null, true)).build();
            }

            labels.add(label);
            values.add(fullVal);
            int w = measure(label);
            if (w < 0) {
                canAlignTable = false;
            } else {
                labelWidths[i] = w;
                if (w > widestLabel) {
                    widestLabel = w;
                }
            }
        }

        int valueColumn = widestLabel + 10;
        if (canAlignTable && valueColumn < lineWidth - 30) {
            List<Component> formatted = new ArrayList<>(rows.size());
            boolean allFit = true;

            for (int i = 0; i < rows.size(); i++) {
                int valWidth = measure(values.get(i));
                if (valWidth < 0 || valueColumn + valWidth > lineWidth) {
                    allFit = false;
                    break;
                }

                Component midGap = spacing(valueColumn - labelWidths[i]);
                formatted.add(Component.text().append(labels.get(i)).append(midGap).append(values.get(i)).build());
            }

            if (allFit) {
                out.addAll(formatted);
                return;
            }
        }

        for (int i = 0; i < rows.size(); i++) {
            Component inline = Component.text().append(labels.get(i)).append(Component.space()).append(values.get(i)).build();
            appendWrappedUnpadded(inline, lineWidth, 10, out);
        }
    }

    private static void appendWrappedUnpadded(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        int w = measure(line);
        if (w >= 0 && w > lineWidth) {
            List<Component> wrapped = new ArrayList<>();
            if (wrapMeasuredLineUnpadded(line, lineWidth, continuationIndent, wrapped)) {
                out.addAll(wrapped);
            } else {
                out.add(line);
            }
        } else {
            out.add(line);
        }
    }

    static int maxMeasurableWidth(List<Component> lines, int lineWidth) {
        int max = 0;

        for (Component line : lines) {
            int w = measure(line);
            if (w > max && w <= lineWidth) {
                max = w;
            }
        }

        return max;
    }

    static Component padLinesToTarget(List<Component> lines, int targetWidth) {
        List<Component> padded = new ArrayList<>(lines.size());

        for (Component line : lines) {
            int w = measure(line);
            if (w >= 0 && w < targetWidth) {
                padded.add(padToWidth(line, w, targetWidth));
            } else {
                padded.add(line);
            }
        }

        return padded.size() == 1 ? padded.get(0) : Component.join(JoinConfiguration.newlines(), padded);
    }

    private static boolean isBlankSpacer(UiBodyLine line) {
        return line != null
            && (line.keyLabelMarkup() == null || line.keyLabelMarkup().isEmpty())
            && line.markup().isEmpty()
            && (line.literalBypass() == null || line.literalBypass().isEmpty())
            && line.inlineActions().isEmpty()
            && (line.suffixMarkup() == null || line.suffixMarkup().isEmpty())
            && line.subline() == null;
    }

    static Component renderBodyLineWithSublines(UiBodyLine line, Player player, SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<Component> rawLines = new ArrayList<>(2);
        boolean align = line.alignLeft();

        for (UiBodyLine cursor = line; cursor != null; cursor = cursor.subline()) {
            Component comp = renderSingleLineComponent(cursor, player, connection, capturedFlag);
            splitExplicitNewlines(comp, rawLines);
        }

        if (!align) {
            return rawLines.size() == 1 ? rawLines.get(0) : Component.join(JoinConfiguration.newlines(), rawLines);
        } else {
            return alignLines(rawLines, lineWidth, 8);
        }
    }

    static Component renderSingleLineComponent(UiBodyLine line, Player player, SenderConnection connection, UiFlag capturedFlag) {
        Component prefix = line.isKeyValueRow()
            ? Component.text()
                .append(PaperComponentChat.toComponent(line.keyLabelMarkup(), null, false))
                .append(Component.space())
                .append(PaperComponentChat.toComponent(line.markup(), line.literalBypass(), true))
                .build()
            : PaperComponentChat.toComponent(line.markup(), line.literalBypass(), true);
        Component withActions = PaperComponentChat.appendInlineActions(prefix, line.inlineActions(), player, connection, capturedFlag);
        if (line.suffixMarkup() != null && !line.suffixMarkup().isEmpty()) {
            Component suffix = PaperComponentChat.toComponent(line.suffixMarkup(), null, true);
            return Component.text().append(withActions).append(suffix).build();
        } else {
            return withActions;
        }
    }

    static Component renderKeyValueGroup(List<UiBodyLine> rows, Player player, SenderConnection connection, UiFlag capturedFlag, int lineWidth) {
        List<Component> labels = new ArrayList<>(rows.size());
        List<Component> values = new ArrayList<>(rows.size());

        for (UiBodyLine row : rows) {
            Component label = PaperComponentChat.toComponent(row.keyLabelMarkup(), null, false);
            Component baseVal = PaperComponentChat.toComponent(row.markup(), row.literalBypass(), true);
            Component fullVal = PaperComponentChat.appendInlineActions(baseVal, row.inlineActions(), player, connection, capturedFlag);
            if (row.suffixMarkup() != null && !row.suffixMarkup().isEmpty()) {
                fullVal = Component.text().append(fullVal).append(PaperComponentChat.toComponent(row.suffixMarkup(), null, true)).build();
            }

            labels.add(label);
            values.add(fullVal);
        }

        return alignColumns(labels, values, lineWidth);
    }

    static Component alignColumns(List<Component> labels, List<Component> values, int lineWidth) {
        int count = Math.min(labels.size(), values.size());
        if (count == 0) {
            return Component.empty();
        }

        int[] labelWidths = new int[count];
        int widestLabel = 0;
        boolean canAlignTable = true;

        for (int i = 0; i < count; i++) {
            int w = measure(labels.get(i));
            if (w < 0) {
                canAlignTable = false;
                break;
            }

            labelWidths[i] = w;
            if (w > widestLabel) {
                widestLabel = w;
            }
        }

        int valueColumn = widestLabel + 10;
        if (canAlignTable && valueColumn < lineWidth - 30) {
            List<Component> tableLines = new ArrayList<>(count);
            boolean allFit = true;

            for (int i = 0; i < count; i++) {
                int valWidth = measure(values.get(i));
                int gap = valueColumn - labelWidths[i];
                if (valWidth < 0 || valueColumn + valWidth > lineWidth) {
                    allFit = false;
                    break;
                }

                Component midGap = spacing(gap);
                int actualMidWidth = measure(midGap);
                int usedWidth = labelWidths[i] + actualMidWidth + valWidth;
                Component trailing = spacing(Math.max(0, lineWidth - usedWidth));
                tableLines.add(Component.text().append(labels.get(i)).append(midGap).append(values.get(i)).append(trailing).build());
            }

            if (allFit) {
                return tableLines.size() == 1 ? tableLines.get(0) : Component.join(JoinConfiguration.newlines(), tableLines);
            }
        }

        List<Component> inlineRows = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            inlineRows.add(Component.text().append(labels.get(i)).append(Component.space()).append(values.get(i)).build());
        }

        return alignLines(inlineRows, lineWidth, 10);
    }

    static Component alignLines(List<Component> lines, int lineWidth, int continuationIndent) {
        if (lines != null && !lines.isEmpty()) {
            List<Component> out = new ArrayList<>(lines.size());

            for (Component line : lines) {
                if (line != null) {
                    int width = measure(line);
                    if (width < 0) {
                        out.add(line);
                    } else if (width <= lineWidth) {
                        out.add(padToWidth(line, width, lineWidth));
                    } else {
                        List<Component> wrapped = new ArrayList<>();
                        if (wrapMeasuredLine(line, lineWidth, continuationIndent, wrapped)) {
                            out.addAll(wrapped);
                        } else {
                            out.add(line);
                        }
                    }
                }
            }

            return out.size() == 1 ? out.get(0) : Component.join(JoinConfiguration.newlines(), out);
        } else {
            return Component.empty();
        }
    }

    static Component padToWidth(Component line, int currentWidth, int targetWidth) {
        int remaining = targetWidth - currentWidth;
        if (remaining < 4) {
            return line;
        }

        Component pad = spacing(remaining);
        return isEmptyText(pad) ? line : Component.text().append(line).append(pad).build();
    }

    static Component spacing(int targetPixels) {
        if (targetPixels < 4) {
            return Component.empty();
        }

        int boldSpaces = targetPixels % 4;
        int regularWidth = targetPixels - boldSpaces * 5;
        if (regularWidth >= 0) {
            int regularSpaces = regularWidth / 4;
            if (boldSpaces == 0) {
                return Component.text(" ".repeat(regularSpaces));
            } else {
                return regularSpaces == 0
                    ? Component.text(" ".repeat(boldSpaces), Style.style(TextDecoration.BOLD))
                    : Component.text()
                        .append(Component.text(" ".repeat(regularSpaces)))
                        .append(Component.text(" ".repeat(boldSpaces), Style.style(TextDecoration.BOLD)))
                        .build();
            }
        } else {
            int nearestRegular = targetPixels / 4;
            return nearestRegular > 0 ? Component.text(" ".repeat(nearestRegular)) : Component.empty();
        }
    }

    static int advance(int codePoint, boolean bold) {
        int base = baseAdvance(codePoint);
        if (base < 0) {
            return -1;
        } else {
            return bold ? base + 1 : base;
        }
    }

    private static int baseAdvance(int codePoint) {
        if (codePoint >= 32 && codePoint <= 126) {
            return ASCII_ADVANCES[codePoint - 32];
        }

        switch (codePoint) {
            case 160:
                return 4;
            case 171:
            case 187:
            case 8211:
            case 8230:
            case 8595:
            case 8627:
                return 6;
            case 183:
                return 3;
            case 8212:
            case 9654:
            case 9664:
                return 7;
            case 8226:
                return 5;
            case 9432:
                return 8;
            default:
                if (codePoint >= 192 && codePoint <= 255) {
                    return (codePoint < 204 || codePoint > 207) && (codePoint < 236 || codePoint > 239) ? 6 : 4;
                } else {
                    return -1;
                }
        }
    }

    static int measure(Component component) {
        if (component == null) {
            return 0;
        }

        List<PaperDialogLayout.Span> spans = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        if (!collect(component, Style.empty(), text, spans)) {
            return -1;
        }

        int total = 0;

        for (PaperDialogLayout.Span span : spans) {
            boolean bold = span.style.decoration(TextDecoration.BOLD) == State.TRUE;
            int i = span.start;

            while (i < span.end) {
                int cp = text.codePointAt(i);
                int adv = advance(cp, bold);
                if (adv < 0) {
                    return -1;
                }

                total += adv;
                i += Character.charCount(cp);
            }
        }

        return total;
    }

    private static boolean wrapMeasuredLine(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        return wrapMeasuredLineInternal(line, lineWidth, continuationIndent, true, out);
    }

    private static boolean wrapMeasuredLineUnpadded(Component line, int lineWidth, int continuationIndent, List<Component> out) {
        return wrapMeasuredLineInternal(line, lineWidth, continuationIndent, false, out);
    }

    private static boolean wrapMeasuredLineInternal(Component line, int lineWidth, int continuationIndent, boolean padEachSlice, List<Component> out) {
        StringBuilder text = new StringBuilder();
        List<PaperDialogLayout.Span> spans = new ArrayList<>();
        if (!collect(line, Style.empty(), text, spans)) {
            return false;
        }

        if (text.length() == 0) {
            out.add(padEachSlice ? padToWidth(Component.empty(), 0, lineWidth) : Component.empty());
            return true;
        }

        boolean[] boldAt = new boolean[text.length()];

        for (PaperDialogLayout.Span span : spans) {
            boolean isBold = span.style.decoration(TextDecoration.BOLD) == State.TRUE;
            if (isBold) {
                for (int i = span.start; i < span.end; i++) {
                    boldAt[i] = true;
                }
            }
        }

        int start = 0;

        while (start < text.length()) {
            int indent = start == 0 ? 0 : Math.max(0, continuationIndent);
            int width = indent;
            int end = start;
            int lastBreak = -1;
            int widthBeforeBreak = indent;

            while (end < text.length()) {
                int cp = text.codePointAt(end);
                int charLen = Character.charCount(cp);
                if (cp == 32 && end > start && !hasInteractiveBoundaryAt(spans, end)) {
                    lastBreak = end;
                    widthBeforeBreak = width;
                }

                int adv = advance(cp, boldAt[end]);
                if (adv < 0) {
                    return false;
                }

                if (width + adv > lineWidth) {
                    break;
                }

                width += adv;
                end += charLen;
            }

            int nextStart = end;
            if (end < text.length()) {
                if (lastBreak < 0) {
                    return false;
                }

                end = lastBreak;
                width = widthBeforeBreak;
                nextStart = lastBreak + 1;

                while (nextStart < text.length() && text.charAt(nextStart) == ' ') {
                    nextStart++;
                }
            }

            Component slice = buildSlice(text, spans, start, end, indent);
            if (padEachSlice) {
                int actualIndent = indent > 0 ? measure(spacing(indent)) : 0;
                int actualWidth = width - indent + actualIndent;
                out.add(padToWidth(slice, actualWidth, lineWidth));
            } else {
                out.add(slice);
            }

            start = nextStart;
        }

        return true;
    }

    private static boolean hasInteractiveBoundaryAt(List<PaperDialogLayout.Span> spans, int index) {
        for (PaperDialogLayout.Span span : spans) {
            if (index > span.start && index < span.end) {
                return span.style.clickEvent() != null || span.style.hoverEvent() != null;
            }
        }

        return false;
    }

    private static Component buildSlice(StringBuilder text, List<PaperDialogLayout.Span> spans, int start, int end, int indentPixels) {
        Builder builder = Component.text();
        if (indentPixels > 0) {
            Component indentComp = spacing(indentPixels);
            if (!isEmptyText(indentComp)) {
                builder.append(indentComp);
            }
        }

        for (PaperDialogLayout.Span span : spans) {
            int from = Math.max(start, span.start);
            int to = Math.min(end, span.end);
            if (from < to) {
                builder.append(Component.text(text.substring(from, to), span.style));
            }
        }

        return builder.build();
    }

    private static boolean collect(Component component, Style inherited, StringBuilder text, List<PaperDialogLayout.Span> spans) {
        if (!(component instanceof TextComponent)) {
            return false;
        }

        Style merged = component.style().merge(inherited, Strategy.IF_ABSENT_ON_TARGET);
        String content = ((TextComponent)component).content();
        if (!content.isEmpty()) {
            if (merged.font() != null && !DEFAULT_FONT.equals(merged.font())
                || merged.decoration(TextDecoration.OBFUSCATED) == State.TRUE
                || content.indexOf(10) >= 0) {
                return false;
            }

            int i = 0;

            while (i < content.length()) {
                int cp = content.codePointAt(i);
                if (baseAdvance(cp) < 0) {
                    return false;
                }

                i += Character.charCount(cp);
            }

            i = text.length();
            text.append(content);
            spans.add(new PaperDialogLayout.Span(i, text.length(), merged));
        }

        for (Component child : component.children()) {
            if (!collect(child, merged, text, spans)) {
                return false;
            }
        }

        return true;
    }

    private static void splitExplicitNewlines(Component component, List<Component> dest) {
        if (!containsNewline(component)) {
            dest.add(component);
        } else {
            List<Builder> lines = new ArrayList<>();
            lines.add(Component.text());
            flattenByNewline(component, Style.empty(), lines);

            for (Builder lineBuilder : lines) {
                dest.add(lineBuilder.build());
            }
        }
    }

    private static boolean containsNewline(Component component) {
        if (component instanceof TextComponent && ((TextComponent)component).content().indexOf(10) >= 0) {
            return true;
        }

        for (Component child : component.children()) {
            if (containsNewline(child)) {
                return true;
            }
        }

        return false;
    }

    private static void flattenByNewline(Component component, Style inherited, List<Builder> lines) {
        Style merged = component.style().merge(inherited, Strategy.IF_ABSENT_ON_TARGET);
        if (!(component instanceof TextComponent)) {
            lines.get(lines.size() - 1).append(component.style(merged));
        } else {
            String content = ((TextComponent)component).content();
            if (!content.isEmpty()) {
                int start = 0;

                int nl;
                while ((nl = content.indexOf(10, start)) >= 0) {
                    if (nl > start) {
                        lines.get(lines.size() - 1).append(Component.text(content.substring(start, nl), merged));
                    }

                    lines.add(Component.text());
                    start = nl + 1;
                }

                if (start < content.length()) {
                    lines.get(lines.size() - 1).append(Component.text(content.substring(start), merged));
                }
            }

            for (Component child : component.children()) {
                flattenByNewline(child, merged, lines);
            }
        }
    }

    private static boolean isGroupableKeyValueRow(UiBodyLine line) {
        return line != null && line.alignLeft() && line.isKeyValueRow() && line.subline() == null;
    }

    private static boolean isGroupableBulletLine(UiBodyLine line) {
        if (line != null && line.alignLeft() && !line.isKeyValueRow() && line.subline() == null && line.inlineActions().isEmpty()) {
            String raw = line.markup();
            return raw != null && !raw.isEmpty() ? raw.startsWith("* ") || raw.startsWith("- ") || raw.contains("| ") : false;
        } else {
            return false;
        }
    }

    private static boolean isEmptyText(Component component) {
        return component instanceof TextComponent && ((TextComponent)component).content().isEmpty() && component.children().isEmpty();
    }

    private static int clampWidth(int requested, int defaultWidth, int minWidth, int maxWidth) {
        int width = requested <= 0 ? defaultWidth : requested;
        return Math.max(minWidth, Math.min(maxWidth, width));
    }

    static final class BlockLine {
        final Component component;
        final boolean alignLeft;

        BlockLine(Component component, boolean alignLeft) {
            this.component = component;
            this.alignLeft = alignLeft;
        }
    }

    private static final class BodySegment {
        final int width;
        final int lineWidth;
        final List<PaperDialogLayout.BlockLine> lines;
        final int leftNaturalMax;
        final int overallNaturalMax;

        BodySegment(int width, int lineWidth, List<PaperDialogLayout.BlockLine> lines, int leftNaturalMax, int overallNaturalMax) {
            this.width = width;
            this.lineWidth = lineWidth;
            this.lines = lines;
            this.leftNaturalMax = leftNaturalMax;
            this.overallNaturalMax = overallNaturalMax;
        }
    }

    private static final class Span {
        final int start;
        final int end;
        final Style style;

        Span(int start, int end, Style style) {
            this.start = start;
            this.end = end;
            this.style = style;
        }
    }
}
