package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.ChestTransactionLookup;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.model.lookup.InspectSessionStore.InspectSession;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class ChestTransactionLookupThread extends LookupWorker {
    private final Command command;
    private final Location location;
    private final int page;
    private final int limit;
    private final Integer entitySpawnRowId;
    private final long inspectGeneration;

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit) {
        this(player, command, location, page, limit, ConfigHandler.inspectSessionStore().generation(), UiContext.current());
    }

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit, long inspectGeneration) {
        this(player, command, location, page, limit, inspectGeneration, UiContext.current());
    }

    public ChestTransactionLookupThread(CommandSender player, Command command, Location location, int page, int limit, long inspectGeneration, UiFlag uiFlag) {
        super(player, uiFlag);
        this.command = command;
        this.location = location;
        this.page = page;
        this.limit = limit;
        this.inspectGeneration = inspectGeneration;
        String identity = ConfigHandler.sessionIdentity(player);
        InspectSession inspectSession = ConfigHandler.resolveInspectSession(identity);
        Integer storeEntityId = inspectSession != null && inspectSession.type() == 1 ? inspectSession.entitySpawnRowId() : null;
        this.entitySpawnRowId = storeEntityId != null ? storeEntityId : ConfigHandler.lookupEntityContainer.get(identity);
    }

    @Override
    protected void query(Statement statement) {
        String cmdName = this.command != null ? this.command.getName() : null;

        try (Scope ignored = UiContext.push(this.uiFlag)) {
            List<String> results = ChestTransactionLookup.performLookup(
                cmdName, statement, this.location, this.player, this.page, this.limit, false, this.entitySpawnRowId, this.inspectGeneration
            );
            if (this.isSenderConnected()) {
                if (this.dialogMode) {
                    InspectorUiSupport.deliverThreadListResult(
                        (Player)this.player, cmdName, results, false, this.page, this.limit, this.inspectGeneration, this.requestSeq
                    );
                } else {
                    InspectorUiSupport.sendChatListResult(this.player, results, false, cmdName);
                }
            }
        }
    }
}
