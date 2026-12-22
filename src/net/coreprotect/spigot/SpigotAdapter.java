package net.coreprotect.spigot;

import java.util.List;
import java.util.regex.Matcher;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.MinecraftVersion;
import net.coreprotect.utility.Util;
import org.bukkit.ChatColor;
import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;

public class SpigotAdapter implements SpigotInterface {
    public static SpigotInterface ADAPTER;
    public static final int SPIGOT_UNAVAILABLE = 0;
    public static final int SPIGOT_V1_13 = 13;
    public static final int SPIGOT_V1_14 = 14;
    public static final int SPIGOT_V1_15 = 15;
    public static final int SPIGOT_V1_16 = 16;
    public static final int SPIGOT_V1_17 = 17;
    public static final int SPIGOT_V1_18 = 18;
    public static final int SPIGOT_V1_19 = 19;
    public static final int SPIGOT_V1_20 = 20;
    public static final int SPIGOT_V1_21 = 21;
    public static final int SPIGOT_V1_21_5 = 21005;
    public static final int SPIGOT_V1_21_11 = 21011;
    public static final int SPIGOT_V26_0 = 260000;
    public static final int SPIGOT_V26_1 = 260100;
    public static final int SPIGOT_V26_2 = 260200;
    public static final int SPIGOT_V26_3 = 260300;
    public static final int SPIGOT_V26_4 = 260400;

    public static void loadAdapter() {
        if (ConfigHandler.isSpigot && !MinecraftVersion.fromAdapterVersion(ConfigHandler.SERVER_VERSION).isUnknown()) {
            ADAPTER = new SpigotHandler();
        } else {
            Color.DARK_AQUA = ChatColor.DARK_AQUA.toString();
            ADAPTER = new SpigotAdapter();
        }
    }

    @Override
    public DyeColor getCushionColor(Entity entity) {
        return null;
    }

    @Override
    public void setCushionColor(Entity entity, DyeColor color) {
    }

    @Override
    public void addHoverComponent(Object message, String[] data) {
    }

    @Override
    public void setHoverEvent(Object message, String text) {
    }

    @Override
    public void sendComponent(CommandSender sender, String string, String bypass) {
        if (sender != null && string != null) {
            StringBuilder message = new StringBuilder();
            StringBuilder plainBuilder = new StringBuilder();
            Matcher matcher = Util.tagParser.matcher(string);

            while (matcher.find()) {
                String value = matcher.group(1);
                if (value != null) {
                    if (plainBuilder.length() > 0) {
                        message.append(Chat.unescapeComponentTags(plainBuilder.toString()));
                        plainBuilder.setLength(0);
                    }

                    String[] data = value.split("\\|", 3);
                    if (data.length < 3) {
                        message.append("<COMPONENT>").append(value).append("</COMPONENT>");
                    } else if (!data[0].equals("COMMAND") && !data[0].equals("POPUP")) {
                        message.append("<COMPONENT>").append(value).append("</COMPONENT>");
                    } else {
                        message.append(this.processComponent(data[2]));
                    }
                } else {
                    plainBuilder.append(matcher.group(2));
                }
            }

            if (plainBuilder.length() > 0) {
                message.append(Chat.unescapeComponentTags(plainBuilder.toString()));
            }

            if (bypass != null) {
                message.append(bypass);
            }

            Chat.sendMessage(sender, message.toString());
        }
    }

    @Override
    public void sendMessage(CommandSender sender, String message) {
        sender.sendMessage(message);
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
            String plain = safeLabel + safeDisplay + safeSuffix;
            if (sender instanceof ConsoleCommandSender) {
                plain = Chat.downsampleDarkAqua(plain);
            }

            sender.sendMessage(plain);
        }
    }

    @Override
    public boolean setVillagerReputations(Villager villager, List<?> reputations) {
        return false;
    }

    @Override
    public Object getVillagerGossipDecayTime(Villager villager) {
        return null;
    }

    @Override
    public void setVillagerGossipDecayTime(Villager villager, Object value) {
    }

    public String processComponent(String component) {
        return Chat.unescapeComponent(component);
    }
}
