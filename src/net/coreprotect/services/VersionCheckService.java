package net.coreprotect.services;

import java.lang.Runtime.Version;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;
import org.bukkit.Bukkit;

public class VersionCheckService {
    private VersionCheckService() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean performVersionChecks() {
        try {
            String numericVersion = Bukkit.getServer().getBukkitVersion().split("-", 2)[0];
            String[] bukkitVersion = numericVersion.split("\\.");
            if (bukkitVersion.length >= 2 && bukkitVersion[0].matches("\\d+") && bukkitVersion[1].matches("\\d+")) {
                String currentVersion = bukkitVersion[0]
                    + "."
                    + bukkitVersion[1]
                    + (bukkitVersion.length > 2 && bukkitVersion[2].matches("\\d+") ? "." + bukkitVersion[2] : "");
                if (VersionUtils.newVersion(currentVersion, "1.16.5")) {
                    Chat.console(Phrase.build(Phrase.VERSION_REQUIRED, "Minecraft", "1.16.5"));
                    return false;
                } else if (VersionUtils.newVersion("26.4", currentVersion) && VersionUtils.isCommunityEdition()) {
                    Chat.console(Phrase.build(Phrase.VERSION_INCOMPATIBLE, "Minecraft", currentVersion));
                    return false;
                } else {
                    Version runtimeVersion = Runtime.version();
                    String currentJavaVersion = runtimeVersion.feature() + "." + runtimeVersion.interim();
                    if (VersionUtils.newVersion(currentJavaVersion, "11.0")) {
                        Chat.console(Phrase.build(Phrase.VERSION_REQUIRED, "Java", "11.0"));
                        return false;
                    } else {
                        String metadataError = BuildMetadata.validationError();
                        if (metadataError != null) {
                            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + metadataError);
                            return false;
                        } else if (VersionUtils.newVersion("25.0", VersionUtils.getPluginVersion()) && !VersionUtils.isBranch("dev")) {
                            Chat.console(Phrase.build(Phrase.VERSION_INCOMPATIBLE, "CoreProtect", "v" + VersionUtils.getPluginVersion()));
                            Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.INVALID_BRANCH_2));
                            return false;
                        } else if (ConfigHandler.EDITION_BRANCH.length() == 0) {
                            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.INVALID_BRANCH_1));
                            Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.INVALID_BRANCH_2));
                            Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.INVALID_BRANCH_3));
                            return false;
                        } else {
                            int major = Integer.parseInt(bukkitVersion[0]);
                            int minor = Integer.parseInt(bukkitVersion[1]);
                            int patch = bukkitVersion.length > 2 && bukkitVersion[2].matches("\\d+") ? Integer.parseInt(bukkitVersion[2]) : 0;
                            ConfigHandler.SERVER_VERSION = BukkitAdapter.getAdapterVersion(major, minor, patch);
                            return true;
                        }
                    }
                }
            } else {
                Chat.console(Phrase.build(Phrase.VERSION_INCOMPATIBLE, "Minecraft", numericVersion));
                return false;
            }
        } catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }
}
