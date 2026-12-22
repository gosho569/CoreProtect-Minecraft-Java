package net.coreprotect.utility;

import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class Util {
    public static final Pattern tagParser = Pattern.compile("<COMPONENT>(.+?)</COMPONENT>|(.+?)", 32);

    private Util() {
        throw new IllegalStateException("Utility class");
    }

    public static int clampCoordinate(long coordinate) {
        if (coordinate >= 2147483647L) {
            return Integer.MAX_VALUE;
        } else {
            return coordinate <= -2147483648L ? Integer.MIN_VALUE : (int)coordinate;
        }
    }

    public static Util.SenderConnection captureSenderConnection(CommandSender sender) {
        return Util.SenderConnection.capture(sender);
    }

    public static void sendBlockChange(Player player, Location location, BlockData blockData) {
        if (blockData != null) {
            player.sendBlockChange(location, blockData);
        }
    }

    public static final class SenderConnection {
        private final CommandSender sender;
        private final boolean playerSender;
        private final boolean wasOnline;
        private final Server server;
        private final UUID playerUuid;
        private final boolean registeredInServer;

        private SenderConnection(CommandSender sender, boolean playerSender, boolean wasOnline, Server server, UUID playerUuid, boolean registeredInServer) {
            this.sender = sender;
            this.playerSender = playerSender;
            this.wasOnline = wasOnline;
            this.server = server;
            this.playerUuid = playerUuid;
            this.registeredInServer = registeredInServer;
        }

        private static Util.SenderConnection capture(CommandSender sender) {
            if (sender == null) {
                return new Util.SenderConnection(null, false, false, null, null, false);
            }

            if (!(sender instanceof Player)) {
                return new Util.SenderConnection(sender, false, true, null, null, false);
            }

            Player player = (Player)sender;
            boolean online = player.isOnline();
            Server capturedServer = Bukkit.getServer();
            UUID uuid = player.getUniqueId();
            boolean registered = online && capturedServer != null && uuid != null && capturedServer.getPlayer(uuid) == player;
            return new Util.SenderConnection(sender, true, online, capturedServer, uuid, registered);
        }

        public boolean isConnected() {
            if (this.sender == null) {
                return false;
            }

            if (this.playerSender && this.wasOnline) {
                Player player = (Player)this.sender;
                if (!player.isOnline()) {
                    return false;
                }

                if (this.server != null) {
                    if (Bukkit.getServer() != this.server) {
                        return false;
                    }

                    if (this.playerUuid != null) {
                        Player current = this.server.getPlayer(this.playerUuid);
                        if (this.registeredInServer || current != null) {
                            return current == player;
                        }
                    }
                }

                return true;
            } else {
                return true;
            }
        }

        public boolean runIfConnected(Runnable action) {
            if (action != null && this.isConnected()) {
                action.run();
                return true;
            } else {
                return false;
            }
        }
    }
}
