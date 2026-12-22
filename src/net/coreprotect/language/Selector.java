package net.coreprotect.language;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import net.coreprotect.utility.Color;

public class Selector {
    public static final String FIRST = "\u0000{1}";
    public static final String SECOND = "\u0000{2}";
    public static final String THIRD = "\u0000{3}";
    public static final String FOURTH = "\u0000{4}";
    protected static final Set<String> SELECTORS = new HashSet<>(Arrays.asList("\u0000{1}", "\u0000{2}", "\u0000{3}", "\u0000{4}"));

    private Selector() {
        throw new IllegalStateException("Utility class");
    }

    protected static String processSelection(String output, String param, String color) {
        if (output != null && !output.isEmpty()) {
            int selector = getSelectorIndex(param);
            if (selector < 0) {
                return output;
            }

            int searchFrom = 0;

            while (searchFrom < output.length()) {
                int openIndex = output.indexOf(123, searchFrom);
                if (openIndex == -1) {
                    break;
                }

                int closeIndex = output.indexOf(125, openIndex + 1);
                if (closeIndex == -1) {
                    break;
                }

                String inside = output.substring(openIndex + 1, closeIndex);
                int nestedOpen = inside.indexOf(123);
                if (nestedOpen != -1) {
                    searchFrom = openIndex + 1 + nestedOpen;
                } else {
                    if (inside.contains("|")) {
                        String[] options = inside.split("\\|", -1);
                        String selected = selector < options.length ? options[selector] : options[0];
                        String replacement = color != null && !color.isEmpty() ? color + selected + Color.WHITE : selected;
                        return new StringBuilder(output.length() + replacement.length())
                            .append(output, 0, openIndex)
                            .append(replacement)
                            .append(output, closeIndex + 1, output.length())
                            .toString();
                    }

                    searchFrom = closeIndex + 1;
                }
            }

            return output;
        } else {
            return output;
        }
    }

    private static int getSelectorIndex(String param) {
        if ("\u0000{1}".equals(param) || "{1}".equals(param)) {
            return 0;
        } else if ("\u0000{2}".equals(param) || "{2}".equals(param)) {
            return 1;
        } else if ("\u0000{3}".equals(param) || "{3}".equals(param)) {
            return 2;
        } else {
            return !"\u0000{4}".equals(param) && !"{4}".equals(param) ? -1 : 3;
        }
    }
}
