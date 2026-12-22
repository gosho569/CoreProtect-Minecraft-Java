package net.coreprotect.command.ui;

import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.entity.Player;

public final class UiNavigation {
    private static final AtomicBoolean BOOTSTRAPPED = new AtomicBoolean(false);
    private static volatile UiNavigation.MenuOpener menuOpener;
    private static volatile UiNavigation.LookupBuilderOpener lookupBuilderOpener;
    private static volatile UiNavigation.InspectUiOpener inspectUiOpener;
    private static volatile UiNavigation.RollbackBuilderOpener rollbackBuilderOpener;
    private static volatile UiNavigation.UndoConfirmationOpener undoConfirmationOpener;
    private static volatile UiNavigation.PurgeBuilderOpener purgeBuilderOpener;

    private UiNavigation() {
    }

    public static void ensureRegistered() {
        if (BOOTSTRAPPED.compareAndSet(false, true)) {
            for (UiNavigation.Registrar registrar : ServiceLoader.load(UiNavigation.Registrar.class, UiNavigation.class.getClassLoader())) {
                if (registrar != null) {
                    registrar.register();
                }
            }
        }
    }

    public static void registerMenuOpener(UiNavigation.MenuOpener opener) {
        menuOpener = opener;
    }

    public static void registerLookupBuilderOpener(UiNavigation.LookupBuilderOpener opener) {
        lookupBuilderOpener = opener;
    }

    public static void registerInspectUiOpener(UiNavigation.InspectUiOpener opener) {
        inspectUiOpener = opener;
    }

    public static void registerRollbackBuilderOpener(UiNavigation.RollbackBuilderOpener opener) {
        rollbackBuilderOpener = opener;
    }

    public static void registerUndoConfirmationOpener(UiNavigation.UndoConfirmationOpener opener) {
        undoConfirmationOpener = opener;
    }

    public static void registerPurgeBuilderOpener(UiNavigation.PurgeBuilderOpener opener) {
        purgeBuilderOpener = opener;
    }

    public static boolean openMenu(Player player, String label) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.MenuOpener opener = menuOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openLookupBuilder(Player player, String label) {
        return openLookupBuilder(player, label, null, null);
    }

    public static boolean openLookupBuilder(Player player, String label, UiFilterDraft draft) {
        return openLookupBuilder(player, label, draft, null);
    }

    public static boolean openLookupBuilder(Player player, String label, UiFilterDraft draft, String errorMessage) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.LookupBuilderOpener opener = lookupBuilderOpener;
        return opener != null && opener.open(player, label, draft, errorMessage);
    }

    public static boolean openInspectUi(Player player, String label) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.InspectUiOpener opener = inspectUiOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openRollbackBuilder(Player player, String label, boolean restore, UiFilterDraft draft) {
        return openRollbackBuilder(player, label, restore, draft, null);
    }

    public static boolean openRollbackBuilder(Player player, String label, boolean restore, UiFilterDraft draft, String errorMessage) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.RollbackBuilderOpener opener = rollbackBuilderOpener;
        return opener != null && opener.open(player, label, restore, draft, errorMessage);
    }

    public static boolean openUndoConfirmation(Player player, String label) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.UndoConfirmationOpener opener = undoConfirmationOpener;
        return opener != null && opener.open(player, label);
    }

    public static boolean openPurgeBuilder(Player player, String label) {
        return openPurgeBuilder(player, label, null);
    }

    public static boolean openPurgeBuilder(Player player, String label, String errorMessage) {
        if (player == null) {
            return false;
        }

        ensureRegistered();
        UiNavigation.PurgeBuilderOpener opener = purgeBuilderOpener;
        return opener != null && opener.open(player, label, errorMessage);
    }

    @FunctionalInterface
    public interface InspectUiOpener {
        boolean open(Player var1, String var2);
    }

    @FunctionalInterface
    public interface LookupBuilderOpener {
        boolean open(Player var1, String var2, UiFilterDraft var3, String var4);
    }

    @FunctionalInterface
    public interface MenuOpener {
        boolean open(Player var1, String var2);
    }

    @FunctionalInterface
    public interface PurgeBuilderOpener {
        boolean open(Player var1, String var2, String var3);
    }

    public interface Registrar {
        void register();
    }

    @FunctionalInterface
    public interface RollbackBuilderOpener {
        boolean open(Player var1, String var2, boolean var3, UiFilterDraft var4, String var5);
    }

    @FunctionalInterface
    public interface UndoConfirmationOpener {
        boolean open(Player var1, String var2);
    }
}
