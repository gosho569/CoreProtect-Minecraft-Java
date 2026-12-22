package net.coreprotect.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public final class ConfigCleanup {
    private ConfigCleanup() {
    }

    public static void cleanup(Path configPath, Set<String> allowedKeys) throws IOException {
        Objects.requireNonNull(configPath, "configPath");
        Objects.requireNonNull(allowedKeys, "allowedKeys");
        if (!Files.isSymbolicLink(configPath) && Files.isRegularFile(configPath, LinkOption.NOFOLLOW_LINKS)) {
            String rawContent = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);
            if (!rawContent.isEmpty()) {
                boolean hasBom = rawContent.startsWith("\ufeff");
                String content = hasBom ? rawContent.substring(1) : rawContent;
                if (!content.isEmpty()) {
                    Set<String> normalizedAllowed = normalizeAllowedKeys(allowedKeys);
                    String lineSeparator = detectLineSeparator(content);
                    List<String> lines = readLines(content);
                    List<String> output = new ArrayList<>(lines.size());
                    List<String> pendingComments = new ArrayList<>();
                    boolean lastBlank = false;
                    boolean changed = false;

                    for (String line : lines) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty()) {
                            lastBlank = flushComments(pendingComments, output, lastBlank);
                            if (lastBlank) {
                                changed = true;
                            } else {
                                output.add(line);
                                lastBlank = true;
                            }
                        } else if (trimmed.startsWith("#")) {
                            pendingComments.add(line);
                        } else {
                            String key = parseKey(line);
                            if (key == null) {
                                flushComments(pendingComments, output, lastBlank);
                                output.add(line);
                                lastBlank = false;
                            } else if (normalizedAllowed.contains(key)) {
                                flushComments(pendingComments, output, lastBlank);
                                output.add(line);
                                lastBlank = false;
                            } else {
                                pendingComments.clear();
                                changed = true;
                            }
                        }
                    }

                    flushComments(pendingComments, output, lastBlank);

                    while (!output.isEmpty() && isBlankLine(output.get(output.size() - 1))) {
                        output.remove(output.size() - 1);
                        changed = true;
                    }

                    if (changed || output.size() != lines.size()) {
                        StringBuilder rewritten = new StringBuilder(content.length());
                        if (hasBom && !output.isEmpty()) {
                            rewritten.append('\ufeff');
                        }

                        for (String line : output) {
                            rewritten.append(line).append(lineSeparator);
                        }

                        DatabaseConfigWriter.writeAtomically(configPath, rewritten.toString().getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        }
    }

    private static Set<String> normalizeAllowedKeys(Set<String> allowedKeys) {
        Set<String> normalized = new HashSet<>(allowedKeys.size());

        for (String key : allowedKeys) {
            if (key != null) {
                String trimmed = key.trim().toLowerCase(Locale.ROOT);
                if (!trimmed.isEmpty()) {
                    normalized.add(trimmed);
                }
            }
        }

        return normalized;
    }

    private static List<String> readLines(String content) throws IOException {
        List<String> lines = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(new StringReader(content))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                lines.add(line);
            }
        }

        return lines;
    }

    private static boolean flushComments(List<String> pendingComments, List<String> output, boolean lastBlank) {
        if (pendingComments.isEmpty()) {
            return lastBlank;
        }

        output.addAll(pendingComments);
        pendingComments.clear();
        return false;
    }

    private static String parseKey(String line) {
        int split = line.indexOf(58);
        if (split < 0) {
            return null;
        }

        String key = line.substring(0, split).trim();
        return key.isEmpty() ? null : key.toLowerCase(Locale.ROOT);
    }

    private static boolean isBlankLine(String line) {
        return line.trim().isEmpty();
    }

    private static String detectLineSeparator(String content) {
        int newline = content.indexOf(10);
        if (newline < 0) {
            return content.indexOf(13) >= 0 ? "\r" : "\n";
        } else {
            return newline > 0 && content.charAt(newline - 1) == '\r' ? "\r\n" : "\n";
        }
    }
}
