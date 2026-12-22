package net.coreprotect.spigot;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.model.entity.VillagerReputationData;
import net.coreprotect.model.entity.VillagerReputationData.Value;
import net.coreprotect.utility.AdapterMethods;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.ChatComponentParser.ComponentSink;
import net.coreprotect.utility.ChatComponentParser.LegacyStyle;
import net.coreprotect.utility.ChatComponentParser.SegmentSink;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.HoverEvent.Action;
import net.md_5.bungee.api.chat.hover.content.Content;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.CommandSender.Spigot;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;

public class SpigotHandler extends SpigotAdapter implements SpigotInterface {
    private static final Class<?> REPUTATION_TYPE = AdapterMethods.findType("org.bukkit.entity.Villager$ReputationType");
    public static ChatColor DARK_AQUA = ChatColor.of("#31b0e8");

    public SpigotHandler() {
        Color.DARK_AQUA = DARK_AQUA.toString();
    }

    @Override
    public DyeColor getCushionColor(Entity entity) {
        try {
            Object handle = AdapterMethods.invokeNoArguments(entity, "getHandle");
            Object color = AdapterMethods.invokeNoArguments(handle, "getColor");
            Object id = AdapterMethods.invokeNoArguments(color, "getId");
            return !(id instanceof Number) ? null : DyeColor.getByWoolData(((Number)id).byteValue());
        } catch (ReflectiveOperationException | LinkageError e) {
            ErrorReporter.report(e);
            return null;
        }
    }

    @Override
    public void setCushionColor(Entity entity, DyeColor color) {
        if (color != null) {
            try {
                Object handle = AdapterMethods.invokeNoArguments(entity, "getHandle");
                if (handle == null) {
                    return;
                }

                Method getter = AdapterMethods.find(handle.getClass(), "getColor");
                if (getter == null) {
                    return;
                }

                Class<?> colorClass = getter.getReturnType();
                Method resolveColor = AdapterMethods.find(colorClass, "byId", int.class);
                Method setColor = AdapterMethods.find(handle.getClass(), "setColor", colorClass);
                if (resolveColor != null && setColor != null) {
                    Object value = resolveColor.invoke(null, Integer.valueOf(color.getWoolData()));
                    if (value != null) {
                        setColor.invoke(handle, value);
                    }
                }
            } catch (ReflectiveOperationException | LinkageError e) {
                ErrorReporter.report(e);
            }
        }
    }

    @Override
    public void addHoverComponent(Object message, String[] data) {
        if (data != null && data.length >= 3) {
            try {
                TextComponent component = new TextComponent();
                appendLegacyText(component, this.processComponent(data[2]), false, null, true);
                if (Config.getGlobal().HOVER_EVENTS) {
                    component.setHoverEvent(new HoverEvent(Action.SHOW_TEXT, new Content[]{new Text(buildHoverComponents(this.processComponent(data[1])))}));
                }

                ((TextComponent)message).addExtra(component);
            } catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }

    @Override
    public void setHoverEvent(Object component, String text) {
        if (Config.getGlobal().HOVER_EVENTS) {
            ((TextComponent)component).setHoverEvent(new HoverEvent(Action.SHOW_TEXT, new Content[]{new Text(buildHoverComponents(text))}));
        }
    }

    @Override
    public void sendComponent(CommandSender sender, String string, String bypass) {
        if (sender != null && string != null) {
            Spigot spigot = sender.spigot();
            if (spigot == null) {
                super.sendComponent(sender, string, bypass);
            } else {
                final TextComponent message = new TextComponent();
                boolean isConsole = sender instanceof ConsoleCommandSender;
                boolean linkUrls = sender instanceof Player;
                if (isConsole) {
                    string = Chat.downsampleDarkAqua(string);
                    bypass = Chat.downsampleDarkAqua(bypass);
                }

                ChatComponentParser.parseComponentMessage(string, bypass, linkUrls, new ComponentSink() {
                    @Override
                    public void appendText(String text, LegacyStyle style) {
                        message.addExtra(SpigotHandler.applyStyle(new TextComponent(text), style));
                    }

                    @Override
                    public void appendUrl(String displayText, String url, LegacyStyle style) {
                        TextComponent linkComponent = SpigotHandler.applyStyle(new TextComponent(displayText), style);
                        linkComponent.setClickEvent(new ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL, url));
                        message.addExtra(linkComponent);
                    }

                    @Override
                    public void appendCommand(String rawCommand, String rawDisplay) {
                        String command = SpigotHandler.this.processComponent(rawCommand);
                        TextComponent component = new TextComponent();
                        SpigotHandler.appendLegacyText(component, SpigotHandler.this.processComponent(rawDisplay), false, null, true);
                        component.setClickEvent(new ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND, command));
                        SpigotAdapter.ADAPTER.setHoverEvent(component, StringUtils.hoverCommandFilter(command));
                        message.addExtra(component);
                    }

                    @Override
                    public void appendPopup(String rawHover, String rawDisplay) {
                        SpigotAdapter.ADAPTER.addHoverComponent(message, new String[]{"POPUP", rawHover, rawDisplay});
                    }

                    @Override
                    public void appendBypass(String bypassText) {
                        message.addExtra(bypassText);
                    }
                });
                spigot.sendMessage(message);
            }
        }
    }

    @Override
    public void sendMessage(CommandSender sender, String message) {
        if (sender != null && message != null) {
            if (!(sender instanceof ConsoleCommandSender) && sender instanceof Player) {
                org.bukkit.entity.Player.Spigot spigot = ((Player)sender).spigot();
                if (spigot != null) {
                    TextComponent root = new TextComponent();
                    appendLegacyText(root, message, true, null, true);
                    spigot.sendMessage(root);
                    return;
                }
            }

            sendPlainFallback(sender, message);
        }
    }

    @Override
    public void sendLink(CommandSender sender, String label, String display, String url) {
        this.sendLink(sender, label, display, null, url);
    }

    @Override
    public void sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        if (sender != null) {
            String safeLabel = label == null ? "" : label;
            String safeDisplay = display == null ? "" : display;
            String safeSuffix = suffix == null ? "" : suffix;
            URI uri = ChatComponentParser.parseHttpUri(url);
            if (!(sender instanceof ConsoleCommandSender) && sender instanceof Player && uri != null) {
                org.bukkit.entity.Player.Spigot spigot = ((Player)sender).spigot();
                if (spigot == null) {
                    sendPlainFallback(sender, safeLabel + safeDisplay + safeSuffix);
                } else {
                    TextComponent root = new TextComponent();
                    LegacyStyle style = appendLegacyText(root, safeLabel, false, null, true);
                    if (!safeDisplay.isEmpty()) {
                        TextComponent displayContainer = new TextComponent();
                        style = appendLegacyText(displayContainer, safeDisplay, false, style, true);
                        ClickEvent clickEvent = new ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL, uri.toString());
                        if (displayContainer.getExtra() != null) {
                            for (BaseComponent part : displayContainer.getExtra()) {
                                part.setClickEvent(clickEvent);
                                root.addExtra(part);
                            }
                        }
                    }

                    if (!safeSuffix.isEmpty()) {
                        appendLegacyText(root, safeSuffix, false, style, true);
                    }

                    spigot.sendMessage(root);
                }
            } else {
                sendPlainFallback(sender, safeLabel + safeDisplay + safeSuffix);
            }
        }
    }

    private static void sendPlainFallback(CommandSender sender, String message) {
        if (sender instanceof ConsoleCommandSender) {
            message = Chat.downsampleDarkAqua(message);
        }

        sender.sendMessage(message);
    }

    private static BaseComponent[] buildHoverComponents(String text) {
        TextComponent hoverRoot = new TextComponent();
        appendLegacyText(hoverRoot, text, false, null, false);
        List<BaseComponent> extras = hoverRoot.getExtra();
        return extras == null ? new BaseComponent[0] : extras.toArray(new BaseComponent[0]);
    }

    @Override
    public boolean setVillagerReputations(Villager villager, List<?> reputations) {
        if (REPUTATION_TYPE == null) {
            return false;
        }

        try {
            Method setReputation = AdapterMethods.find(villager.getClass(), "setReputation", UUID.class, REPUTATION_TYPE, int.class);
            if (setReputation == null) {
                return false;
            }

            for (Object reputationObject : reputations) {
                VillagerReputationData data = VillagerReputationData.parse(reputationObject);
                if (data != null) {
                    for (Value value : data.values()) {
                        Object type = BukkitAdapter.getLegacyEnumValue(REPUTATION_TYPE, value.type());
                        if (type != null) {
                            setReputation.invoke(villager, data.uuid(), type, value.amount());
                        }
                    }
                }
            }

            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    @Override
    public Object getVillagerGossipDecayTime(Villager villager) {
        try {
            return AdapterMethods.invokeNoArguments(villager, "getGossipDecayTime");
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    @Override
    public void setVillagerGossipDecayTime(Villager villager, Object value) {
        if (value instanceof Number) {
            try {
                Method method = AdapterMethods.find(villager.getClass(), "setGossipDecayTime", long.class);
                if (method != null) {
                    method.invoke(villager, ((Number)value).longValue());
                }
            } catch (ReflectiveOperationException | LinkageError var4) {
            }
        }
    }

    private static LegacyStyle appendLegacyText(final TextComponent root, String text, boolean linkUrls, LegacyStyle initialStyle, boolean allowObfuscated) {
        return ChatComponentParser.appendLegacyText(text, linkUrls, initialStyle, allowObfuscated, new SegmentSink() {
            @Override
            public void appendText(String segment, LegacyStyle style) {
                root.addExtra(SpigotHandler.applyStyle(new TextComponent(segment), style));
            }

            @Override
            public void appendUrl(String displayText, String url, LegacyStyle style) {
                TextComponent linkComponent = SpigotHandler.applyStyle(new TextComponent(displayText), style);
                linkComponent.setClickEvent(new ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL, url));
                root.addExtra(linkComponent);
            }
        });
    }

    private static TextComponent applyStyle(TextComponent component, LegacyStyle style) {
        if (style != null && style != LegacyStyle.EMPTY) {
            if (style.hexColor() != null) {
                component.setColor(ChatColor.of("#" + style.hexColor()));
            } else if (style.legacyColorChar() != 0) {
                ChatColor color = ChatColor.getByChar(style.legacyColorChar());
                if (color != null) {
                    component.setColor(color);
                }
            }

            if (style.bold()) {
                component.setBold(Boolean.TRUE);
            }

            if (style.italic()) {
                component.setItalic(Boolean.TRUE);
            }

            if (style.underlined()) {
                component.setUnderlined(Boolean.TRUE);
            }

            if (style.strikethrough()) {
                component.setStrikethrough(Boolean.TRUE);
            }

            if (style.obfuscated()) {
                component.setObfuscated(Boolean.TRUE);
            }

            return component;
        } else {
            return component;
        }
    }
}
