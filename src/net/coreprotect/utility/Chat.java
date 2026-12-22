package net.coreprotect.utility;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.spigot.SpigotAdapter;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

public final class Chat {
    public static final String COMPONENT_TAG_OPEN = "<COMPONENT>";
    public static final String COMPONENT_TAG_CLOSE = "</COMPONENT>";
    public static final String COMPONENT_COMMAND = "COMMAND";
    public static final String COMPONENT_POPUP = "POPUP";
    public static final String COMPONENT_PIPE = "<PIPE/>";
    public static final String COMPONENT_NEWLINE = "<NEWLINE/>";
    public static final String COMPONENT_TAG_OPEN_ESCAPED = "<COMPONENT_OPEN/>";
    public static final String COMPONENT_TAG_CLOSE_ESCAPED = "<COMPONENT_CLOSE/>";
    public static final String COMPONENT_ESCAPE = "<ESC/>";
    private static final String LINK_TARGET_TOKEN = "\u0007__CP_LINK_TARGET__\u0007";
    private static final Pattern DARK_AQUA_HEX_PATTERN = Pattern.compile("(?i)§x§3§1§b§0§e§8");

    private Chat() {
        throw new IllegalStateException("Utility class");
    }

    public static String escapeComponentTags(String text) {
        return escape(text, false);
    }

    public static String unescapeComponentTags(String text) {
        return unescape(text, false);
    }

    public static String escapeComponent(String text) {
        return escape(text, true);
    }

    public static String unescapeComponent(String text) {
        return unescape(text, true);
    }

    private static String escape(String text, boolean escapeDelimiters) {
        if (text != null && !text.isEmpty()) {
            if (text.indexOf(60) >= 0 || escapeDelimiters && (text.indexOf(124) >= 0 || text.indexOf(10) >= 0)) {
                StringBuilder out = new StringBuilder(text.length());
                int i = 0;

                while (i < text.length()) {
                    char ch = text.charAt(i);
                    if (ch == '<') {
                        if (text.startsWith("<ESC/>", i)) {
                            out.append("<ESC/>").append('E');
                            i += "<ESC/>".length();
                            continue;
                        }

                        if (text.startsWith("<COMPONENT>", i)) {
                            out.append("<COMPONENT_OPEN/>");
                            i += "<COMPONENT>".length();
                            continue;
                        }

                        if (text.startsWith("</COMPONENT>", i)) {
                            out.append("<COMPONENT_CLOSE/>");
                            i += "</COMPONENT>".length();
                            continue;
                        }

                        if (text.startsWith("<COMPONENT_OPEN/>", i)) {
                            out.append("<ESC/>").append('O');
                            i += "<COMPONENT_OPEN/>".length();
                            continue;
                        }

                        if (text.startsWith("<COMPONENT_CLOSE/>", i)) {
                            out.append("<ESC/>").append('C');
                            i += "<COMPONENT_CLOSE/>".length();
                            continue;
                        }

                        if (text.startsWith("<PIPE/>", i)) {
                            out.append("<ESC/>").append('P');
                            i += "<PIPE/>".length();
                            continue;
                        }

                        if (text.startsWith("<NEWLINE/>", i)) {
                            out.append("<ESC/>").append('N');
                            i += "<NEWLINE/>".length();
                            continue;
                        }
                    } else if (escapeDelimiters) {
                        if (ch == '|') {
                            out.append("<PIPE/>");
                            i++;
                            continue;
                        }

                        if (ch == '\n') {
                            out.append("<NEWLINE/>");
                            i++;
                            continue;
                        }
                    }

                    out.append(ch);
                    i++;
                }

                return out.toString();
            } else {
                return text;
            }
        } else {
            return "";
        }
    }

    private static String unescape(String text, boolean unescapeDelimiters) {
        if (text != null && !text.isEmpty()) {
            if (text.indexOf(60) < 0) {
                return text;
            }

            StringBuilder out = new StringBuilder(text.length());
            int i = 0;

            while (i < text.length()) {
                char ch = text.charAt(i);
                if (ch == '<') {
                    if (text.startsWith("<ESC/>", i)) {
                        int codeIndex = i + "<ESC/>".length();
                        if (codeIndex < text.length()) {
                            char code = text.charAt(codeIndex);
                            String decoded = null;
                            if (code == 'E') {
                                decoded = "<ESC/>";
                            } else if (code == 'O') {
                                decoded = "<COMPONENT_OPEN/>";
                            } else if (code == 'C') {
                                decoded = "<COMPONENT_CLOSE/>";
                            } else if (code == 'P') {
                                decoded = "<PIPE/>";
                            } else if (code == 'N') {
                                decoded = "<NEWLINE/>";
                            }

                            if (decoded != null) {
                                out.append(decoded);
                                i = codeIndex + 1;
                                continue;
                            }
                        }
                    }

                    if (text.startsWith("<COMPONENT_OPEN/>", i)) {
                        out.append("<COMPONENT>");
                        i += "<COMPONENT_OPEN/>".length();
                        continue;
                    }

                    if (text.startsWith("<COMPONENT_CLOSE/>", i)) {
                        out.append("</COMPONENT>");
                        i += "<COMPONENT_CLOSE/>".length();
                        continue;
                    }

                    if (unescapeDelimiters && text.startsWith("<PIPE/>", i)) {
                        out.append('|');
                        i += "<PIPE/>".length();
                        continue;
                    }

                    if (unescapeDelimiters && text.startsWith("<NEWLINE/>", i)) {
                        out.append('\n');
                        i += "<NEWLINE/>".length();
                        continue;
                    }
                }

                out.append(ch);
                i++;
            }

            return out.toString();
        } else {
            return "";
        }
    }

    public static String translateColorCodes(String text) {
        return text == null ? null : ChatColor.translateAlternateColorCodes('&', text);
    }

    public static String downsampleDarkAqua(String text) {
        if (text != null && !text.isEmpty()) {
            String legacyDarkAqua = ChatColor.DARK_AQUA.toString();
            String result = text;
            if (Color.DARK_AQUA != null && !Color.DARK_AQUA.isEmpty() && !legacyDarkAqua.equals(Color.DARK_AQUA)) {
                result = result.replace(Color.DARK_AQUA, legacyDarkAqua);
            }

            if (result.indexOf(167) >= 0) {
                result = DARK_AQUA_HEX_PATTERN.matcher(result).replaceAll(Matcher.quoteReplacement(legacyDarkAqua));
            }

            return result;
        } else {
            return text;
        }
    }

    public static void sendComponent(CommandSender sender, String string, String bypass) {
        if (sender != null && string != null) {
            if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.sendComponent(sender, string, bypass)) {
                if (SpigotAdapter.ADAPTER != null) {
                    SpigotAdapter.ADAPTER.sendComponent(sender, string, bypass);
                } else {
                    String plain = bypass == null ? string : string + bypass;
                    sendMessage(sender, plain);
                }
            }
        }
    }

    public static void sendComponent(CommandSender sender, String string) {
        sendComponent(sender, string, null);
    }

    public static void sendLookupComponents(CommandSender sender, String result) {
        if (result.indexOf(10) >= 0) {
            for (String line : result.split("\n")) {
                sendComponent(sender, line);
            }
        } else if (!result.isEmpty()) {
            sendComponent(sender, result);
        }
    }

    public static void sendLookupComponents(CommandSender sender, Iterable<String> results) {
        for (String line : results) {
            sendComponent(sender, line);
        }
    }

    public static void sendSignLookupComponents(CommandSender sender, Iterable<String> results) {
        for (String row : results) {
            String[] parts = row.split("\n", 2);
            if (!parts[0].isEmpty()) {
                sendComponent(sender, parts[0], parts.length == 2 ? parts[1] : null);
            }
        }
    }

    public static void sendMessage(CommandSender sender, String message) {
        if (sender != null && message != null) {
            if (sender instanceof ConsoleCommandSender) {
                message = downsampleDarkAqua(message);
            } else if (sender instanceof Player && containsUrlCandidate(message)) {
                if (PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.sendMessage(sender, message)) {
                    return;
                }

                if (SpigotAdapter.ADAPTER != null) {
                    SpigotAdapter.ADAPTER.sendMessage(sender, message);
                    return;
                }
            }

            sender.sendMessage(message);
        }
    }

    public static void sendLink(CommandSender sender, String label, String display, String url) {
        sendLink(sender, label, display, null, url);
    }

    public static void sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        if (sender != null) {
            String safeLabel = label == null ? "" : label;
            String safeDisplay = display == null ? "" : display;
            String safeSuffix = suffix == null ? "" : suffix;
            if (sender instanceof ConsoleCommandSender || !(sender instanceof Player) || !isValidHttpUrl(url)) {
                String plain = safeLabel + safeDisplay + safeSuffix;
                if (sender instanceof ConsoleCommandSender) {
                    plain = downsampleDarkAqua(plain);
                }

                sender.sendMessage(plain);
            } else if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.sendLink(sender, safeLabel, safeDisplay, safeSuffix, url)) {
                if (SpigotAdapter.ADAPTER == null) {
                    sender.sendMessage(safeLabel + safeDisplay + safeSuffix);
                } else {
                    if (safeSuffix.isEmpty()) {
                        SpigotAdapter.ADAPTER.sendLink(sender, safeLabel, safeDisplay, url);
                    } else {
                        SpigotAdapter.ADAPTER.sendLink(sender, safeLabel, safeDisplay, safeSuffix, url);
                    }
                }
            }
        }
    }

    public static void sendLink(CommandSender sender, String prefix, Phrase phrase, String valueColor, String display, String url) {
        String safePrefix = prefix == null ? "" : prefix;
        String safeDisplay = display == null ? "" : display;
        String safeValueColor = valueColor == null ? "" : valueColor;
        String token = selectLinkTargetToken(phrase);
        boolean phraseColor = Color.WHITE.equals(safeValueColor) || Color.DARK_AQUA.equals(safeValueColor);
        String built = phraseColor ? Phrase.build(phrase, safeValueColor, token) : Phrase.build(phrase, token);
        int tokenIndex = built.indexOf(token);
        if (tokenIndex >= 0 && !safeDisplay.isEmpty()) {
            String before = built.substring(0, tokenIndex);
            String after = built.substring(tokenIndex + token.length());
            String label = safePrefix + before;
            String styledDisplay = !safeValueColor.isEmpty() && !before.endsWith(safeValueColor) ? safeValueColor + safeDisplay : safeDisplay;
            String cleanAfter = after.indexOf(token) >= 0 ? after.replace(token, styledDisplay) : after;
            sendLink(sender, label, styledDisplay, cleanAfter, url);
        } else {
            String fallback = tokenIndex >= 0 ? built.replace(token, safeDisplay) : built;
            sendMessage(sender, safePrefix + fallback);
        }
    }

    private static String selectLinkTargetToken(Phrase phrase) {
        String translated = phrase == null ? null : phrase.getTranslatedPhrase();
        String user = phrase == null ? null : phrase.getUserPhrase();
        String base = phrase == null ? null : phrase.getPhrase();
        String token = "\u0007__CP_LINK_TARGET__\u0007";
        int suffix = 0;

        while (translated != null && translated.contains(token) || user != null && user.contains(token) || base != null && base.contains(token)) {
            token = "\u0007__CP_LINK_TARGET_" + suffix++ + "__\u0007";
        }

        return token;
    }

    public static void sendConsoleMessage(String string) {
        if (string != null) {
            string = downsampleDarkAqua(string);
        }

        Bukkit.getServer().getConsoleSender().sendMessage(string);
    }

    private static boolean containsUrlCandidate(String message) {
        if (message != null && message.length() >= 4) {
            String lower = message.toLowerCase(Locale.ROOT);
            return lower.contains("http://") || lower.contains("https://") || lower.contains("www.");
        } else {
            return false;
        }
    }

    private static boolean isValidHttpUrl(String url) {
        if (url == null) {
            return false;
        }

        String value = url.trim();
        if (value.isEmpty()) {
            return false;
        }

        boolean wasWww = value.regionMatches(true, 0, "www.", 0, 4);
        if (wasWww) {
            value = "https://" + value;
        }

        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")) && host != null && !host.isEmpty()) {
                boolean hasAlnum = false;

                for (int i = 0; i < host.length(); i++) {
                    char ch = host.charAt(i);
                    if (ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9') {
                        hasAlnum = true;
                        break;
                    }
                }

                if (!hasAlnum) {
                    return false;
                }

                if (!wasWww) {
                    return true;
                }

                int dotAfterWww = host.indexOf(46, 4);
                return dotAfterWww > 4 && dotAfterWww < host.length() - 1;
            } else {
                return false;
            }
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public static void console(String string) {
        if (!string.startsWith("-") && !string.startsWith("[")) {
            Bukkit.getLogger().log(Level.INFO, "[CoreProtect] " + string);
        } else {
            Bukkit.getLogger().log(Level.INFO, string);
        }
    }

    public static void sendGlobalMessage(CommandSender user, String string) {
        if (user instanceof ConsoleCommandSender) {
            sendMessage(user, Color.DARK_AQUA + "[CoreProtect] " + Color.WHITE + string);
        } else {
            Server server = Bukkit.getServer();
            server.getConsoleSender().sendMessage("[CoreProtect] " + string);

            for (Player player : server.getOnlinePlayers()) {
                if (player.isOp() && !player.getName().equals(user.getName())) {
                    sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + string);
                }
            }

            if (user instanceof Player && ((Player)user).isOnline()) {
                sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + string);
            }
        }
    }
}
