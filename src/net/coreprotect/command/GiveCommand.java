package net.coreprotect.command;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.parser.GivableItemIdParser;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class GiveCommand {
    public static void runCommand(CommandSender sender, Command command, boolean permission, String[] args) {
        String fallback = command != null && command.getName() != null && !command.getName().trim().isEmpty() ? command.getName().trim() : "co";
        runCommand(sender, command, fallback, permission, args);
    }

    public static void runCommand(CommandSender sender, Command command, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(sender, command, label, permission, flagResult.args);
                }

                return;
            }

            args = flagResult.args;
        }

        String safeLabel = label != null && !label.trim().isEmpty()
            ? label.trim()
            : (command != null && command.getName() != null && !command.getName().trim().isEmpty() ? command.getName().trim() : "co");
        if (!permission) {
            Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
        } else {
            Long itemId = GivableItemIdParser.parseStrictGivableItemId(args);
            if (itemId == null) {
                Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " give <itemId>")).build());
            } else if (!(sender instanceof Player)) {
                Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)).build());
            } else {
                Player player = (Player)sender;
                if (isLivePlayer(player)) {
                    SenderConnection connection = Util.captureSenderConnection(player);
                    giveItem(player, itemId, false, true, true).whenComplete((result, error) -> {
                        if (error == null && result != null && connection.isConnected()) {
                            switch (result) {
                                case GIVEN:
                                default:
                                    break;
                                case INVENTORY_FULL:
                                    Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVENTORY_FULL)).build());
                                    break;
                                case INVALID_ITEM:
                                    Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVALID_ITEM_ID)).build());
                                    break;
                                case NO_PERMISSION:
                                    Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
                                    break;
                                case UNAVAILABLE:
                                    Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)).build());
                            }
                        }
                    });
                }
            }
        }
    }

    public static CompletableFuture<GiveCommand.GiveResult> giveItem(Player player, long itemId) {
        return giveItem(player, itemId, true, true, true);
    }

    private static CompletableFuture<GiveCommand.GiveResult> giveItem(
        Player player, long itemId, boolean checkPermissionInline, boolean checkPermissionDeferred, boolean enforceLivePlayer
    ) {
        if (player == null) {
            return CompletableFuture.completedFuture(GiveCommand.GiveResult.UNAVAILABLE);
        } else if (isOwningThread(player)) {
            return CompletableFuture.completedFuture(giveItemOnOwningThread(player, itemId, checkPermissionInline, enforceLivePlayer));
        } else if (enforceLivePlayer && !isLivePlayer(player)) {
            return CompletableFuture.completedFuture(GiveCommand.GiveResult.UNAVAILABLE);
        } else {
            SenderConnection connection = Util.captureSenderConnection(player);
            CoreProtect plugin = CoreProtect.getInstance();
            if (plugin != null && plugin.isEnabled()) {
                CompletableFuture<GiveCommand.GiveResult> future = new CompletableFuture<>();
                Scheduler.executeEntityTask(plugin, player, () -> {
                    try {
                        if (!connection.isConnected()) {
                            future.complete(GiveCommand.GiveResult.UNAVAILABLE);
                            return;
                        }

                        future.complete(giveItemOnOwningThread(player, itemId, checkPermissionDeferred, enforceLivePlayer));
                    } catch (Throwable failure) {
                        future.completeExceptionally(failure);
                        if (failure instanceof Error) {
                            throw (Error)failure;
                        }
                    }
                }, () -> future.complete(GiveCommand.GiveResult.UNAVAILABLE));
                return future;
            } else {
                return CompletableFuture.completedFuture(GiveCommand.GiveResult.UNAVAILABLE);
            }
        }
    }

    private static boolean isLivePlayer(Player player) {
        if (player == null) {
            return false;
        }

        Server server = Bukkit.getServer();
        if (server == null) {
            return true;
        }

        if (!player.isOnline()) {
            return false;
        }

        UUID uuid = player.getUniqueId();
        return uuid == null || server.getPlayer(uuid) == player;
    }

    private static boolean isOwningThread(Player player) {
        return ConfigHandler.isFolia
            ? PaperAdapter.ADAPTER == null || PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player)
            : Bukkit.getServer() == null || Bukkit.isPrimaryThread();
    }

    private static GiveCommand.GiveResult giveItemOnOwningThread(Player player, long itemId, boolean checkPermission, boolean enforceLivePlayer) {
        if (enforceLivePlayer && !isLivePlayer(player)) {
            return GiveCommand.GiveResult.UNAVAILABLE;
        }

        if (checkPermission && !player.hasPermission("coreprotect.give")) {
            return GiveCommand.GiveResult.NO_PERMISSION;
        }

        ItemStack item = itemId >= 0L && itemId <= 2147483647L ? ItemUtils.getGivableItem((int)itemId) : null;
        if (item == null) {
            return GiveCommand.GiveResult.INVALID_ITEM;
        }

        PlayerInventory inventory = player.getInventory();
        if (inventory == null) {
            return GiveCommand.GiveResult.UNAVAILABLE;
        }

        ItemStack[] storageContents = inventory.getStorageContents();
        if (storageContents != null && storageContents.length > 0) {
            ItemStack[] snapshot = ItemUtils.getContainerState(storageContents);
            long remaining = ItemUtils.insertIntoContainerSnapshot(snapshot, item, item.getAmount(), inventory.getMaxStackSize());
            if (remaining > 0L) {
                return GiveCommand.GiveResult.INVENTORY_FULL;
            }
        }

        Map<Integer, ItemStack> leftover = inventory.addItem(item);
        return leftover != null && !leftover.isEmpty() ? GiveCommand.GiveResult.INVENTORY_FULL : GiveCommand.GiveResult.GIVEN;
    }

    public enum GiveResult {
        GIVEN,
        INVENTORY_FULL,
        INVALID_ITEM,
        NO_PERMISSION,
        UNAVAILABLE;
    }
}
