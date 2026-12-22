package net.coreprotect.listener.player.inspector;

import java.util.List;
import java.util.UUID;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.EntityInteractionLookup;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.utility.LookupThrottle;
import org.bukkit.Location;
import org.bukkit.entity.Player;

public class EntityInteractionInspector extends BaseInspector {
    public void performLookup(Player player, UUID entityUuid, Location location) {
        int rows = InspectorUiSupport.inspectorRows(player, location);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        long requestSeq = InspectorUiSupport.acquireInspectRequestSeq(player);
        this.startInspection(player, () -> {
            String name = ConfigHandler.sessionIdentity(player);
            LookupThrottle.publish(name, () -> {
                if (ConfigHandler.inspectSessionStore().removeIfCurrent(inspectGeneration, name)) {
                    ConfigHandler.lookupEntityInteraction.remove(name);
                    ConfigHandler.lookupEntityContainer.remove(name);
                    if (!Integer.valueOf(5).equals(ConfigHandler.lookupType.get(name))) {
                        ConfigHandler.lookupType.remove(name);
                    }
                }
            });
            this.withStatement(player, (connection, statement) -> {
                Integer entitySpawnRowId = EntitySpawnStatement.findRowIdByUuid(connection, entityUuid);
                List<String> results = EntityInteractionLookup.performLookup(null, statement, player, 1, rows, entitySpawnRowId, location, inspectGeneration);
                InspectorUiSupport.deliverListResult(player, results, false, inspectGeneration, requestSeq);
            });
        });
    }
}
