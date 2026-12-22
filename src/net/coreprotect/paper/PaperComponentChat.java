package net.coreprotect.paper;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiCallback;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiInlineAction;
import net.coreprotect.command.ui.UiResponse;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.Config;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.ChatComponentParser.ComponentSink;
import net.coreprotect.utility.ChatComponentParser.LegacyStyle;
import net.coreprotect.utility.ChatComponentParser.SegmentSink;
import net.coreprotect.utility.Util.SenderConnection;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent.Builder;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.event.ClickCallback.Options;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

final class PaperComponentChat {
    private static final SegmentSink NOOP_SEGMENT_SINK = new SegmentSink() {
        @Override
        public void appendText(String text, LegacyStyle style) {
        }

        @Override
        public void appendUrl(String displayText, String url, LegacyStyle style) {
        }
    };

    private PaperComponentChat() {
    }

    static boolean sendComponent(CommandSender sender, String string, String bypass) {
        if (!(sender instanceof Audience)) {
            return false;
        }

        boolean isConsole = sender instanceof ConsoleCommandSender;
        boolean linkUrls = sender instanceof Player;
        String resolvedMessage = isConsole ? Chat.downsampleDarkAqua(string) : string;
        String resolvedBypass = isConsole ? Chat.downsampleDarkAqua(bypass) : bypass;
        sender.sendMessage(toComponent(resolvedMessage, resolvedBypass, linkUrls));
        return true;
    }

    static Component toComponent(String message, String bypass, boolean linkUrls) {
        if ((message == null || message.isEmpty()) && bypass == null) {
            return Component.empty();
        }

        String safeMessage = message == null ? "" : message;
        final LegacyStyle bypassStyle = bypass != null ? trailingLegacyStyle(safeMessage) : LegacyStyle.EMPTY;
        final Builder root = Component.text();
        ChatComponentParser.parseComponentMessage(
            safeMessage,
            bypass,
            linkUrls,
            new ComponentSink() {
                @Override
                public void appendText(String text, LegacyStyle style) {
                    root.append(PaperComponentChat.applyStyle(Component.text(text), style));
                }

                @Override
                public void appendUrl(String displayText, String url, LegacyStyle style) {
                    root.append(PaperComponentChat.applyStyle(Component.text(displayText), style).clickEvent(ClickEvent.openUrl(url)));
                }

                @Override
                public void appendCommand(String rawCommand, String rawDisplay) {
                    String command = Chat.unescapeComponent(rawCommand);
                    String displayText = Chat.unescapeComponent(rawDisplay);
                    Component component = PaperComponentChat.buildLegacyComponent(displayText, null, true).clickEvent(ClickEvent.runCommand(command));
                    if (Config.getGlobal().HOVER_EVENTS) {
                        component = component.hoverEvent(
                            HoverEvent.showText(PaperComponentChat.buildLegacyComponent(StringUtils.hoverCommandFilter(command), null, false))
                        );
                    }

                    root.append(component);
                }

                @Override
                public void appendPopup(String rawHover, String rawDisplay) {
                    String hoverText = Chat.unescapeComponent(rawHover);
                    String displayText = Chat.unescapeComponent(rawDisplay);
                    Component component = PaperComponentChat.buildLegacyComponent(displayText, null, true);
                    if (Config.getGlobal().HOVER_EVENTS) {
                        component = component.hoverEvent(HoverEvent.showText(PaperComponentChat.buildLegacyComponent(hoverText, null, false)));
                    }

                    root.append(component);
                }

                @Override
                public void appendBypass(String bypassText) {
                    root.append(PaperComponentChat.applyStyle(Component.text(bypassText), bypassStyle));
                }
            }
        );
        return root.build();
    }

    private static LegacyStyle trailingLegacyStyle(String message) {
        if (message != null && !message.isEmpty()) {
            StringBuilder trailing = new StringBuilder();
            Matcher matcher = Util.tagParser.matcher(message);

            while (matcher.find()) {
                String value = matcher.group(1);
                if (value != null) {
                    String[] data = value.split("\\|", 3);
                    if (data.length < 3 || !data[0].equals("COMMAND") && !data[0].equals("POPUP")) {
                        trailing.append("<COMPONENT>").append(value).append("</COMPONENT>");
                    } else {
                        trailing.setLength(0);
                    }
                } else {
                    trailing.append(matcher.group(2));
                }
            }

            return trailing.length() == 0
                ? LegacyStyle.EMPTY
                : ChatComponentParser.appendLegacyText(Chat.unescapeComponentTags(trailing.toString()), false, null, true, NOOP_SEGMENT_SINK);
        } else {
            return LegacyStyle.EMPTY;
        }
    }

    static Component toLegacyComponent(String text) {
        return text != null && !text.isEmpty() ? buildLegacyComponent(text, null, true) : Component.empty();
    }

    static Component appendInlineActions(Component base, List<UiInlineAction> actions, Player expectedPlayer, SenderConnection connection) {
        return appendInlineActions(base, actions, expectedPlayer, connection, UiContext.current());
    }

    static Component appendInlineActions(Component base, List<UiInlineAction> actions, Player expectedPlayer, SenderConnection connection, UiFlag capturedFlag) {
        Component safeBase = base == null ? Component.empty() : base;
        if (actions != null && !actions.isEmpty()) {
            Builder builder = Component.text().append(safeBase);
            UiFlag flagToBind = capturedFlag == null ? UiFlag.DEFAULT : capturedFlag;

            for (UiInlineAction inlineAction : actions) {
                if (inlineAction != null) {
                    UiAction action = inlineAction.action();
                    Component actionComponent = toLegacyComponent(inlineAction.displayMarkup());
                    if (inlineAction.tooltip() != null && !inlineAction.tooltip().isEmpty()) {
                        actionComponent = actionComponent.hoverEvent(HoverEvent.showText(buildLegacyComponent(inlineAction.tooltip(), null, false)));
                    }

                    if (action != null) {
                        switch (action.type()) {
                            case RUN_COMMAND:
                                if (action.value() != null) {
                                    actionComponent = actionComponent.clickEvent(ClickEvent.runCommand(action.value()));
                                }
                                break;
                            case SUGGEST_OR_COPY:
                                if (action.value() != null) {
                                    actionComponent = actionComponent.clickEvent(ClickEvent.copyToClipboard(action.value()));
                                }
                                break;
                            case OPEN_URL:
                                URI uri = ChatComponentParser.parseHttpUri(action.value());
                                if (uri != null) {
                                    actionComponent = actionComponent.clickEvent(ClickEvent.openUrl(uri.toString()));
                                }
                                break;
                            case BOUND_CALLBACK:
                                UiCallback callback = action.callback();
                                if (callback != null && expectedPlayer != null && connection != null) {
                                    Options options = Options.builder().uses(1).lifetime(Duration.ofMinutes(5L)).build();
                                    actionComponent = actionComponent.clickEvent(ClickEvent.callback(audience -> {
                                        if (audience == expectedPlayer && connection.isConnected()) {
                                            Scheduler.executeEntityTask(CoreProtect.getInstance(), expectedPlayer, () -> {
                                                if (connection.isConnected()) {
                                                    try (Scope ignored = UiContext.push(flagToBind)) {
                                                        callback.accept(expectedPlayer, UiResponse.EMPTY);
                                                    }
                                                }
                                            }, null);
                                        }
                                    }, options));
                                }
                        }
                    }

                    builder.append(actionComponent);
                }
            }

            return builder.build();
        } else {
            return safeBase;
        }
    }

    static boolean sendMessage(CommandSender sender, String message) {
        if (sender instanceof Audience && !(sender instanceof ConsoleCommandSender) && sender instanceof Player) {
            final Builder root = Component.text();
            ChatComponentParser.appendLegacyText(message, true, null, true, new SegmentSink() {
                @Override
                public void appendText(String text, LegacyStyle style) {
                    root.append(PaperComponentChat.applyStyle(Component.text(text), style));
                }

                @Override
                public void appendUrl(String displayText, String url, LegacyStyle style) {
                    root.append(PaperComponentChat.applyStyle(Component.text(displayText), style).clickEvent(ClickEvent.openUrl(url)));
                }
            });
            sender.sendMessage(root.build());
            return true;
        } else {
            return false;
        }
    }

    static boolean sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        URI uri = ChatComponentParser.parseHttpUri(url);
        if (sender instanceof Audience && !(sender instanceof ConsoleCommandSender) && sender instanceof Player && uri != null) {
            String safeLabel = label == null ? "" : label;
            String safeDisplay = display == null ? "" : display;
            String safeSuffix = suffix == null ? "" : suffix;
            final Builder root = Component.text();
            LegacyStyle style = ChatComponentParser.appendLegacyText(safeLabel, false, null, true, new SegmentSink() {
                @Override
                public void appendText(String text, LegacyStyle partStyle) {
                    root.append(PaperComponentChat.applyStyle(Component.text(text), partStyle));
                }

                @Override
                public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                    root.append(PaperComponentChat.applyStyle(Component.text(displayText), partStyle));
                }
            });
            if (!safeDisplay.isEmpty()) {
                final ClickEvent clickEvent = ClickEvent.openUrl(uri.toString());
                style = ChatComponentParser.appendLegacyText(safeDisplay, false, style, true, new SegmentSink() {
                    @Override
                    public void appendText(String text, LegacyStyle partStyle) {
                        root.append(PaperComponentChat.applyStyle(Component.text(text), partStyle).clickEvent(clickEvent));
                    }

                    @Override
                    public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                        root.append(PaperComponentChat.applyStyle(Component.text(displayText), partStyle).clickEvent(clickEvent));
                    }
                });
            }

            if (!safeSuffix.isEmpty()) {
                ChatComponentParser.appendLegacyText(safeSuffix, false, style, true, new SegmentSink() {
                    @Override
                    public void appendText(String text, LegacyStyle partStyle) {
                        root.append(PaperComponentChat.applyStyle(Component.text(text), partStyle));
                    }

                    @Override
                    public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                        root.append(PaperComponentChat.applyStyle(Component.text(displayText), partStyle));
                    }
                });
            }

            sender.sendMessage(root.build());
            return true;
        } else {
            return false;
        }
    }

    private static Component buildLegacyComponent(String text, LegacyStyle initialStyle, boolean allowObfuscated) {
        final Builder builder = Component.text();
        ChatComponentParser.appendLegacyText(text, false, initialStyle, allowObfuscated, new SegmentSink() {
            @Override
            public void appendText(String segment, LegacyStyle style) {
                builder.append(PaperComponentChat.applyStyle(Component.text(segment), style));
            }

            @Override
            public void appendUrl(String displayText, String url, LegacyStyle style) {
                builder.append(PaperComponentChat.applyStyle(Component.text(displayText), style));
            }
        });
        return builder.build();
    }

    private static Component applyStyle(Component component, LegacyStyle style) {
        if (style != null && style != LegacyStyle.EMPTY) {
            Component styled = component;
            if (style.hexColor() != null) {
                styled = styled.color(TextColor.color(Integer.parseInt(style.hexColor(), 16)));
            } else if (style.legacyColorChar() != 0) {
                NamedTextColor namedColor = namedColor(style.legacyColorChar());
                if (namedColor != null) {
                    styled = styled.color(namedColor);
                }
            }

            if (style.bold()) {
                styled = styled.decoration(TextDecoration.BOLD, true);
            }

            if (style.italic()) {
                styled = styled.decoration(TextDecoration.ITALIC, true);
            }

            if (style.underlined()) {
                styled = styled.decoration(TextDecoration.UNDERLINED, true);
            }

            if (style.strikethrough()) {
                styled = styled.decoration(TextDecoration.STRIKETHROUGH, true);
            }

            if (style.obfuscated()) {
                styled = styled.decoration(TextDecoration.OBFUSCATED, true);
            }

            return styled;
        } else {
            return component;
        }
    }

    private static NamedTextColor namedColor(char code) {
        switch (code) {
            case '0':
                return NamedTextColor.BLACK;
            case '1':
                return NamedTextColor.DARK_BLUE;
            case '2':
                return NamedTextColor.DARK_GREEN;
            case '3':
                return NamedTextColor.DARK_AQUA;
            case '4':
                return NamedTextColor.DARK_RED;
            case '5':
                return NamedTextColor.DARK_PURPLE;
            case '6':
                return NamedTextColor.GOLD;
            case '7':
                return NamedTextColor.GRAY;
            case '8':
                return NamedTextColor.DARK_GRAY;
            case '9':
                return NamedTextColor.BLUE;
            case ':':
            case ';':
            case '<':
            case '=':
            case '>':
            case '?':
            case '@':
            case 'A':
            case 'B':
            case 'C':
            case 'D':
            case 'E':
            case 'F':
            case 'G':
            case 'H':
            case 'I':
            case 'J':
            case 'K':
            case 'L':
            case 'M':
            case 'N':
            case 'O':
            case 'P':
            case 'Q':
            case 'R':
            case 'S':
            case 'T':
            case 'U':
            case 'V':
            case 'W':
            case 'X':
            case 'Y':
            case 'Z':
            case '[':
            case '\\':
            case ']':
            case '^':
            case '_':
            case '`':
            default:
                return null;
            case 'a':
                return NamedTextColor.GREEN;
            case 'b':
                return NamedTextColor.AQUA;
            case 'c':
                return NamedTextColor.RED;
            case 'd':
                return NamedTextColor.LIGHT_PURPLE;
            case 'e':
                return NamedTextColor.YELLOW;
            case 'f':
                return NamedTextColor.WHITE;
        }
    }
}
