package net.coreprotect.utility;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import net.coreprotect.language.Phrase;
import org.bukkit.command.ConsoleCommandSender;

public class ChatUtils {
    private static final DecimalFormatSymbols ROOT_DECIMAL_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.ROOT);
    private static final ThreadLocal<DecimalFormat> TIME_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("0.00", ROOT_DECIMAL_SYMBOLS));
    private static final ThreadLocal<DecimalFormat> COORDINATE_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("#.##", ROOT_DECIMAL_SYMBOLS));
    private static final DateTimeFormatter TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT);
    private static final Pattern HEX_FORMATTING_PATTERN = Pattern.compile("(?i)§x(?:§[0-9a-f]){6}");
    private static final Pattern LEGACY_FORMATTING_PATTERN = Pattern.compile("(?i)§[0-9a-fk-orx]");

    private ChatUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static String getCoordinates(String command, int worldId, int x, int y, int z, boolean displayWorld, boolean italic) {
        String display = Color.GREY + (italic ? "§o" : "") + formatCoordinates(worldId, x, y, z, displayWorld);
        return getCoordinateComponent(command, worldId, x, y, z, display);
    }

    public static String getCoordinateTooltip(int worldId, int x, int y, int z, String label, boolean italic) {
        String tooltip = Color.GREY + label + ": " + Color.WHITE + formatCoordinates(worldId, x, y, z, true);
        return createTooltip(Color.GREY + (italic ? "§o" : "") + " ⓘ", tooltip);
    }

    private static String formatCoordinates(int worldId, int x, int y, int z, boolean displayWorld) {
        String world = displayWorld ? "/" + WorldUtils.getWorldName(worldId) : "";
        return "(x" + x + "/y" + y + "/z" + z + world + ")";
    }

    private static String getCoordinateComponent(String command, int worldId, int x, int y, int z, String display) {
        StringBuilder message = new StringBuilder("<COMPONENT>COMMAND");
        DecimalFormat decimalFormat = COORDINATE_DECIMAL_FORMAT.get();
        String commandText = "/" + command + " teleport wid:" + worldId + " " + decimalFormat.format(x + 0.5) + " " + y + " " + decimalFormat.format(z + 0.5);
        message.append("|").append(Chat.escapeComponent(commandText)).append("|");
        message.append(Chat.escapeComponentTags(display));
        return message.append("</COMPONENT>").toString();
    }

    public static String getPageNavigation(String command, int page, int totalPages) {
        StringBuilder message = new StringBuilder();
        String escapedCommand = Chat.escapeComponent(command);
        String backArrow = "";
        if (page > 1) {
            backArrow = "◀ ";
            backArrow = "<COMPONENT>COMMAND|/" + escapedCommand + " l " + (page - 1) + "|" + backArrow + "</COMPONENT>";
        }

        String nextArrow = " ";
        if (page < totalPages) {
            nextArrow = " ▶ ";
            nextArrow = "<COMPONENT>COMMAND|/" + escapedCommand + " l " + (page + 1) + "|" + nextArrow + "</COMPONENT>";
        }

        StringBuilder pagination = new StringBuilder();
        if (totalPages > 1) {
            pagination.append(Color.GREY + "(");
            if (page > 3) {
                pagination.append(Color.WHITE + "<COMPONENT>COMMAND|/" + escapedCommand + " l 1|1 </COMPONENT>");
                if (page > 4 && totalPages > 7) {
                    pagination.append(Color.GREY + "... ");
                } else {
                    pagination.append(Color.GREY + "| ");
                }
            }

            int displayStart = page - 2 < 1 ? 1 : page - 2;
            int displayEnd = (int)Math.min(totalPages, page + 2L);
            if (page > 999 || page > 101 && totalPages > 99999) {
                displayStart = displayStart + 1 < displayEnd ? displayStart + 1 : displayStart;
                displayEnd = displayEnd - 1 > displayStart ? displayEnd - 1 : displayEnd;
                if (displayStart > totalPages - 3) {
                    displayStart = totalPages - 3 < 1 ? 1 : totalPages - 3;
                }
            } else {
                if (displayStart > totalPages - 5) {
                    displayStart = totalPages - 5 < 1 ? 1 : totalPages - 5;
                }

                if (displayEnd < 6) {
                    displayEnd = 6 > totalPages ? totalPages : 6;
                }
            }

            if (page > 99999) {
                displayStart = displayStart + 1 < displayEnd ? displayStart + 1 : displayStart;
                displayEnd = displayEnd - 1 >= displayStart ? displayEnd - 1 : displayEnd;
                if (page == totalPages - 1) {
                    displayEnd = totalPages - 1;
                }

                if (displayStart < displayEnd) {
                    displayStart = displayEnd;
                }
            }

            if (page > 3 && displayStart == 1) {
                displayStart = 2;
            }

            for (long displayPage = displayStart; displayPage <= displayEnd; displayPage++) {
                if (page != displayPage) {
                    pagination.append(
                        Color.WHITE
                            + "<COMPONENT>COMMAND|/"
                            + escapedCommand
                            + " l "
                            + displayPage
                            + "|"
                            + displayPage
                            + (displayPage < totalPages ? " " : "")
                            + "</COMPONENT>"
                    );
                } else {
                    pagination.append(Color.WHITE + "§n" + displayPage + "§r" + (displayPage < totalPages ? " " : ""));
                }

                if (displayPage < displayEnd) {
                    pagination.append(Color.GREY + "| ");
                }
            }

            if (displayEnd < totalPages) {
                if (displayEnd < totalPages - 1) {
                    pagination.append(Color.GREY + "... ");
                } else {
                    pagination.append(Color.GREY + "| ");
                }

                if (page != totalPages) {
                    pagination.append(Color.WHITE + "<COMPONENT>COMMAND|/" + escapedCommand + " l " + totalPages + "|" + totalPages + "</COMPONENT>");
                } else {
                    pagination.append(Color.WHITE + "§n" + totalPages);
                }
            }

            pagination.append(Color.GREY + ")");
        }

        return message.append(
                Color.WHITE + backArrow + Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_PAGE, Color.WHITE + page + "/" + totalPages) + nextArrow + pagination
            )
            .toString();
    }

    public static String getTimeSince(long resultTime, long currentTime, boolean component) {
        StringBuilder message = new StringBuilder();
        double timeSince = currentTime - (resultTime + 0.0);
        if (timeSince < 0.0) {
            timeSince = 0.0;
        }

        DecimalFormat decimalFormat = TIME_DECIMAL_FORMAT.get();
        timeSince /= 60.0;
        if (timeSince < 60.0) {
            message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, "\u0000{1}")));
        }

        if (message.length() == 0) {
            timeSince /= 60.0;
            if (timeSince < 24.0) {
                message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, "\u0000{2}")));
            }
        }

        if (message.length() == 0) {
            timeSince /= 24.0;
            message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, "\u0000{3}")));
        }

        if (component) {
            String formattedTimestamp = TIMESTAMP_FORMATTER.format(Instant.ofEpochSecond(resultTime).atZone(ZoneId.systemDefault()));
            return "<COMPONENT>POPUP|"
                + Chat.escapeComponent(Color.GREY + formattedTimestamp)
                + "|"
                + Chat.escapeComponentTags(Color.GREY + message.toString())
                + "</COMPONENT>";
        } else {
            return message.toString();
        }
    }

    public static String createTooltip(String phrase, String tooltip) {
        String safePhrase = phrase == null ? "" : phrase;
        if (tooltip != null && !tooltip.isBlank()) {
            StringBuilder message = new StringBuilder("<COMPONENT>POPUP");
            message.append("|").append(Chat.escapeComponent(tooltip)).append("|");
            message.append(Chat.escapeComponentTags(safePhrase));
            return message.append("</COMPONENT>").toString();
        } else {
            return Chat.escapeComponentTags(safePhrase);
        }
    }

    public static String normalizeTooltipType(String typeName) {
        if (typeName != null && !typeName.isEmpty()) {
            String normalized = typeName.toLowerCase(Locale.ROOT);
            if ("unknown".equals(normalized)) {
                return normalized;
            } else {
                return normalized.indexOf(58) >= 0 ? normalized : "minecraft:" + normalized;
            }
        } else {
            return null;
        }
    }

    public static String buildDetailsTooltip(String itemTooltip, String typeName, Integer slot, String dataText, boolean rolledBack) {
        List<String> lines = new ArrayList<>();
        if (itemTooltip != null && !itemTooltip.isEmpty()) {
            lines.add(itemTooltip);
        }

        if (typeName != null && !typeName.isEmpty()) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_TYPE, Color.WHITE + typeName));
        }

        if (slot != null && slot >= 0) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_SLOT, Color.WHITE + slot));
        }

        if (dataText != null && !dataText.isEmpty()) {
            String safeData = dataText.length() > 240 ? dataText.substring(0, 240) + "..." : dataText;
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_DATA, Color.WHITE + safeData));
        }

        if (rolledBack) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_ROLLED_BACK, Color.WHITE));
        }

        return String.join("\n", lines);
    }

    public static String createGiveItemComponent(String phrase, String command, Integer itemId) {
        return itemId == null
            ? ""
            : "<COMPONENT>COMMAND|" + Chat.escapeComponent("/" + command + " give #" + itemId) + "|" + Chat.escapeComponentTags(phrase) + "</COMPONENT>";
    }

    public static void sendConsoleComponentStartup(ConsoleCommandSender consoleSender, String string) {
        Chat.sendComponent(consoleSender, "§r[CoreProtect] " + string + "<COMPONENT>POPUP| | </COMPONENT>");
    }

    public static String filterComponent(boolean condition, String component) {
        return condition ? component : "";
    }

    public static String stripFormatting(String text) {
        if (text != null && !text.isEmpty()) {
            String current = text;

            while (true) {
                String stripped = HEX_FORMATTING_PATTERN.matcher(current).replaceAll("");
                stripped = LEGACY_FORMATTING_PATTERN.matcher(stripped).replaceAll("");
                if (stripped.equals(current)) {
                    return stripped;
                }

                current = stripped;
            }
        } else {
            return "";
        }
    }
}
