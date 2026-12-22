package net.coreprotect.spigot;

import java.util.List;
import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;

public interface SpigotInterface {
    DyeColor getCushionColor(Entity var1);

    void setCushionColor(Entity var1, DyeColor var2);

    void addHoverComponent(Object var1, String[] var2);

    void setHoverEvent(Object var1, String var2);

    void sendComponent(CommandSender var1, String var2, String var3);

    void sendMessage(CommandSender var1, String var2);

    void sendLink(CommandSender var1, String var2, String var3, String var4);

    void sendLink(CommandSender var1, String var2, String var3, String var4, String var5);

    boolean setVillagerReputations(Villager var1, List<?> var2);

    Object getVillagerGossipDecayTime(Villager var1);

    void setVillagerGossipDecayTime(Villager var1, Object var2);
}
