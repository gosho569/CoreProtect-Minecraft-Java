package net.coreprotect.command.lookup;

import java.sql.Statement;
import java.util.List;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.lookup.BlockLookup;
import net.coreprotect.database.lookup.InteractionLookup;
import net.coreprotect.database.lookup.SignMessageLookup;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class BlockLookupThread extends LookupWorker {
    private final Command command;
    private final Block block;
    private final BlockState blockState;
    private final int page;
    private final int limit;
    private final int type;
    private final Integer entitySpawnRowId;
    private final long inspectGeneration;

    public BlockLookupThread(CommandSender player, Command command, Block block, BlockState blockState, int page, int limit, int type, Integer entitySpawnRowId) {
        this(player, command, block, blockState, page, limit, type, entitySpawnRowId, ConfigHandler.inspectSessionStore().generation(), UiContext.current());
    }

    public BlockLookupThread(
        CommandSender player,
        Command command,
        Block block,
        BlockState blockState,
        int page,
        int limit,
        int type,
        Integer entitySpawnRowId,
        long inspectGeneration
    ) {
        this(player, command, block, blockState, page, limit, type, entitySpawnRowId, inspectGeneration, UiContext.current());
    }

    public BlockLookupThread(
        CommandSender player,
        Command command,
        Block block,
        BlockState blockState,
        int page,
        int limit,
        int type,
        Integer entitySpawnRowId,
        long inspectGeneration,
        UiFlag uiFlag
    ) {
        super(player, uiFlag);
        this.command = command;
        this.block = block;
        this.blockState = blockState;
        this.page = page;
        this.limit = limit;
        this.type = type;
        this.entitySpawnRowId = entitySpawnRowId;
        this.inspectGeneration = inspectGeneration;
    }

    @Override
    protected void query(Statement statement) {
        String cmdName = this.command != null ? this.command.getName() : null;

        try (Scope ignored = UiContext.push(this.uiFlag)) {
            if (this.type == 8) {
                List<String> results = SignMessageLookup.performLookup(
                    cmdName, statement, this.blockState.getLocation(), this.player, this.page, this.limit, this.inspectGeneration
                );
                if (this.isSenderConnected()) {
                    if (this.dialogMode) {
                        InspectorUiSupport.deliverThreadListResult(
                            (Player)this.player, cmdName, results, true, this.page, this.limit, this.inspectGeneration, this.requestSeq
                        );
                    } else {
                        InspectorUiSupport.sendChatListResult(this.player, results, true, cmdName);
                    }
                }
            } else {
                String result = this.type == 7
                    ? InteractionLookup.performLookup(cmdName, statement, this.block, this.player, 0, this.page, this.limit, this.inspectGeneration)
                    : BlockLookup.performLookup(
                        cmdName, statement, this.blockState, this.player, 0, this.page, this.limit, this.entitySpawnRowId, this.inspectGeneration
                    );
                if (this.isSenderConnected()) {
                    if (this.dialogMode) {
                        InspectorUiSupport.deliverThreadBlockResult(
                            (Player)this.player, cmdName, result, this.page, this.limit, this.inspectGeneration, this.requestSeq
                        );
                    } else {
                        InspectorUiSupport.sendChatBlockResult(this.player, result, cmdName);
                    }
                }
            }
        }
    }
}
