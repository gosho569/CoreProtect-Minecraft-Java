package net.coreprotect.listener.player.inspector;

import java.util.List;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.SignMessageLookup;
import org.bukkit.Location;
import org.bukkit.entity.Player;

public class SignInspector extends BaseInspector {
    public void performSignLookup(Player player, Location location) {
        int rows = InspectorUiSupport.inspectorRows(player, location);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        this.startInspection(player, () -> this.withStatement(player, (connection, statement) -> {
            List<String> results = SignMessageLookup.performLookup(null, statement, location, player, 1, rows, inspectGeneration);
            InspectorUiSupport.deliverListResult(player, results, true, inspectGeneration, requestSeq);
        }));
    }
}
