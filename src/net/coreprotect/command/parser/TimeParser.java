package net.coreprotect.command.parser;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.coreprotect.language.Phrase;

public class TimeParser {
    private static final String[] TIME_PREFIXES = new String[]{"time:", "t:"};
    private static final Pattern DURATION_TOKEN = Pattern.compile("([0-9]*\\.?[0-9]+)(mo|[ywdhms])");
    private static final String[] ROW_PREFIXES = new String[]{"rows:", "row:", "limit:"};

    public static long[] parseTime(String[] inputArguments) {
        return parseDurationArguments(inputArguments).sortedSeconds();
    }

    public static long[] parsePurgeTime(String[] inputArguments) {
        TimeParser.ParsedTime parsed = parseDurationArguments(inputArguments);
        long[] bounds = parsed.sortedSeconds();
        if (!parsed.range) {
            bounds[1] = bounds[0];
            bounds[0] = 0L;
        }

        return bounds;
    }

    public static boolean isValidDuration(String spec) {
        return parseDurationSpec(spec, new TimeParser.ParsedTime());
    }

    public static long parseDurationSeconds(String value) {
        if (value == null) {
            return 0L;
        }

        List<TimeParser.UnitEntry> entries = parseSide(value.trim().toLowerCase(Locale.ROOT).replace(" ", ""), false);
        return entries == null ? 0L : durationSeconds(entries);
    }

    private static long durationSeconds(List<TimeParser.UnitEntry> entries) {
        double total = 0.0;

        for (TimeParser.UnitEntry entry : entries) {
            total += entry.amount.doubleValue() * entry.unit.seconds;
        }

        return (long)total;
    }

    public static String parseTimeString(String[] inputArguments) {
        return parseDurationArguments(inputArguments).description();
    }

    public static TimeParser.ParsedTime parseDurationArguments(String[] inputArguments) {
        TimeParser.ParsedTime parsed = new TimeParser.ParsedTime();
        String pendingPrefix = null;

        for (int index = 1; index < inputArguments.length; index++) {
            String raw = inputArguments[index];
            String argument = ParserUtils.normalize(raw);
            String stripped = ParserUtils.stripPrefix(argument, TIME_PREFIXES);
            if (pendingPrefix != null) {
                if (stripped != null || !parseDurationSpec(argument, parsed)) {
                    parsed.invalidArgument = pendingPrefix;
                    return parsed;
                }

                pendingPrefix = null;
            } else if ("".equals(stripped)) {
                pendingPrefix = raw;
            } else if (stripped != null && !parseDurationSpec(stripped, parsed)) {
                parsed.invalidArgument = raw;
                return parsed;
            }
        }

        parsed.invalidArgument = pendingPrefix;
        return parsed;
    }

    private static boolean parseDurationSpec(String spec, TimeParser.ParsedTime parsed) {
        int dashIndex = spec.indexOf(45);
        if (dashIndex < 0) {
            List<TimeParser.UnitEntry> entries = parseSide(spec, true);
            if (entries == null) {
                return false;
            }

            (parsed.range ? parsed.second : parsed.first).merge(entries);
        } else {
            List<TimeParser.UnitEntry> startEntries = parseSide(spec.substring(0, dashIndex), true);
            List<TimeParser.UnitEntry> endEntries = parseSide(spec.substring(dashIndex + 1), true);
            if (startEntries == null || endEntries == null) {
                return false;
            }

            parsed.first.merge(startEntries);
            parsed.second.merge(endEntries);
            parsed.range = true;
            if (parsed.first.toSeconds() == parsed.second.toSeconds()) {
                parsed.invalidTimeRange = true;
                return false;
            }
        }

        return true;
    }

    private static List<TimeParser.UnitEntry> parseSide(String spec, boolean allowCommandSyntax) {
        if (spec.isEmpty()) {
            return null;
        }

        List<TimeParser.UnitEntry> entries = new ArrayList<>();
        Matcher matcher = DURATION_TOKEN.matcher(spec);
        int position = 0;

        while (position < spec.length()) {
            char first = spec.charAt(position);
            if (!allowCommandSyntax || first != ',') {
                matcher.region(position, spec.length());
                if (!allowCommandSyntax && first == '.' || !matcher.lookingAt()) {
                    return null;
                }

                String numberText = matcher.group(1);
                if (!ParserUtils.isUnsignedDecimal(numberText)) {
                    return null;
                }

                TimeParser.Unit unit = TimeParser.Unit.fromSuffix(matcher.group(2));
                if (unit == null) {
                    return null;
                }

                entries.add(new TimeParser.UnitEntry(unit, new BigDecimal(numberText)));
                position = matcher.end();
            } else {
                position++;
            }
        }

        return entries.isEmpty() ? null : entries;
    }

    public static int parseRows(String[] inputArguments) {
        int rows = 0;
        int next = 0;

        for (int index = 1; index < inputArguments.length; index++) {
            String argument = ParserUtils.normalize(inputArguments[index]);
            if (ParserUtils.equalsAny(argument, ROW_PREFIXES)) {
                next = 1;
            } else {
                String stripped = ParserUtils.stripPrefix(argument, ROW_PREFIXES);
                if (next != 1 && stripped == null) {
                    next = 0;
                } else {
                    String rowSpec = (stripped != null ? stripped : argument).trim();
                    next = 0;
                    if (isPositiveRowCount(rowSpec)) {
                        rows = Integer.parseInt(rowSpec);
                    }
                }
            }
        }

        return rows;
    }

    public static int parseRows(String rowSpec) {
        if (rowSpec == null) {
            return 0;
        }

        String trimmed = rowSpec.trim();
        if (!trimmed.isEmpty() && trimmed.length() <= 10) {
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (c < '0' || c > '9') {
                    return 0;
                }
            }

            try {
                int parsed = Integer.parseInt(trimmed);
                return parsed > 0 ? parsed : 0;
            } catch (NumberFormatException e) {
                return 0;
            }
        } else {
            return 0;
        }
    }

    private static boolean isPositiveRowCount(String value) {
        if (!value.isEmpty() && value.length() < 10) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }

            return true;
        } else {
            return false;
        }
    }

    private static String timeString(BigDecimal input) {
        return input.stripTrailingZeros().toPlainString();
    }

    private static final class DurationSide {
        private final Set<TimeParser.Unit> seen = EnumSet.noneOf(TimeParser.Unit.class);
        private final List<TimeParser.UnitEntry> entries = new ArrayList<>();

        void merge(List<TimeParser.UnitEntry> parsedEntries) {
            for (TimeParser.UnitEntry entry : parsedEntries) {
                if (this.seen.add(entry.unit)) {
                    this.entries.add(entry);
                }
            }
        }

        long toSeconds() {
            return TimeParser.durationSeconds(this.entries);
        }

        void appendFormatted(StringBuilder builder, boolean compactRange) {
            for (TimeParser.UnitEntry entry : this.entries) {
                if (builder.length() > 0) {
                    builder.append(' ');
                }

                String formattedAmount = TimeParser.timeString(entry.amount);
                if (compactRange) {
                    builder.append(formattedAmount).append(entry.unit.suffix);
                } else {
                    String selector = entry.amount.compareTo(BigDecimal.ONE) == 0 ? "\u0000{1}" : "\u0000{2}";
                    builder.append(Phrase.build(entry.unit.phrase, formattedAmount, selector));
                }
            }
        }

        boolean isEmpty() {
            return this.entries.isEmpty();
        }
    }

    public static final class ParsedTime {
        private final TimeParser.DurationSide first = new TimeParser.DurationSide();
        private final TimeParser.DurationSide second = new TimeParser.DurationSide();
        private boolean range;
        private String invalidArgument;
        private boolean invalidTimeRange;

        public long[] sortedSeconds() {
            long firstSeconds = this.first.toSeconds();
            long secondSeconds = this.range ? this.second.toSeconds() : 0L;
            return new long[]{Math.max(firstSeconds, secondSeconds), Math.min(firstSeconds, secondSeconds)};
        }

        public String invalidArgument() {
            return this.invalidArgument;
        }

        public boolean isInvalidTimeRange() {
            return this.invalidTimeRange;
        }

        public String description() {
            if (this.first.isEmpty()) {
                return "";
            }

            StringBuilder builder = new StringBuilder();
            this.first.appendFormatted(builder, this.range);
            if (this.range && !this.second.isEmpty()) {
                builder.append(" -");
                this.second.appendFormatted(builder, true);
            }

            return builder.toString();
        }
    }

    private enum Unit {
        YEARS("y", 31536000L, Phrase.TIME_YEARS),
        MONTHS("mo", 2592000L, Phrase.TIME_MONTHS),
        WEEKS("w", 604800L, Phrase.TIME_WEEKS),
        DAYS("d", 86400L, Phrase.TIME_DAYS),
        HOURS("h", 3600L, Phrase.TIME_HOURS),
        MINUTES("m", 60L, Phrase.TIME_MINUTES),
        SECONDS("s", 1L, Phrase.TIME_SECONDS);

        private final String suffix;
        private final long seconds;
        private final Phrase phrase;

        Unit(String suffix, long seconds, Phrase phrase) {
            this.suffix = suffix;
            this.seconds = seconds;
            this.phrase = phrase;
        }

        static TimeParser.Unit fromSuffix(String suffix) {
            for (TimeParser.Unit unit : values()) {
                if (unit.suffix.equals(suffix)) {
                    return unit;
                }
            }

            return null;
        }
    }

    private static final class UnitEntry {
        private final TimeParser.Unit unit;
        private final BigDecimal amount;

        private UnitEntry(TimeParser.Unit unit, BigDecimal amount) {
            this.unit = unit;
            this.amount = amount;
        }
    }
}
