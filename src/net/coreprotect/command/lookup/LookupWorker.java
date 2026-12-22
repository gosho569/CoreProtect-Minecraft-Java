package net.coreprotect.command.lookup;

import java.sql.Connection;
import java.sql.Statement;
import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.database.Database;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.LookupThrottle.Claim;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public abstract class LookupWorker implements Runnable {
    protected final CommandSender player;
    protected final UiFlag uiFlag;
    protected final boolean dialogMode;
    protected final long requestSeq;
    private final Claim claim;
    private final SenderConnection senderConnection;

    protected LookupWorker(CommandSender player) {
        this(player, UiContext.current());
    }

    protected LookupWorker(CommandSender player, UiFlag uiFlag) {
        this.player = player;
        this.claim = LookupThrottle.acquire(player, 50L);
        this.senderConnection = Util.captureSenderConnection(player);
        this.uiFlag = uiFlag == null ? UiFlag.DEFAULT : uiFlag;
        this.dialogMode = player instanceof Player && UiDeliveryMode.resolve(player, this.uiFlag, true) == UiDeliveryMode.DIALOG;
        this.requestSeq = this.dialogMode ? UiTokenStore.nextRequestSeq((Player)player) : 0L;
    }

    public final void start() {
        try {
            new Thread(this).start();
        } catch (RuntimeException | Error e) {
            if (this.claim != null) {
                this.claim.close();
            }

            throw e;
        }
    }

    @Override
    public final void run() {
        try (Scope ignored = UiContext.push(this.uiFlag)) {
            if (this.claim == null) {
                this.sendThrottled();
                return;
            }

            this.claim.runLookup(this::execute);
        }
    }

    private void execute() {
        if (this.senderConnection.isConnected()) {
            if (!CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
                this.sendBusy();
            } else {
                try {
                    try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(true))) {
                        if (connection != null) {
                            if (!this.senderConnection.isConnected()) {
                                return;
                            }

                            try (Statement statement = connection.createStatement()) {
                                this.query(statement);
                                return;
                            }
                        }

                        this.sendBusy();
                    }

                    return;
                } catch (Exception e) {
                    ErrorReporter.report(e);
                    if (this.dialogMode) {
                        this.sendBusy();
                    }
                }
            }
        }
    }

    protected final boolean isSenderConnected() {
        return this.senderConnection.isConnected();
    }

    protected final void deliverError(String message) {
        if (this.senderConnection.isConnected()) {
            if (this.dialogMode) {
                Player targetPlayer = (Player)this.player;
                String label = InspectorUiSupport.resolveLabel(targetPlayer);
                LookupResultUi.deliverToEntityThread(
                    targetPlayer, this.requestSeq, this.uiFlag, () -> LookupResultUi.showErrorCard(targetPlayer, label, message, null), null
                );
            } else {
                Chat.sendMessage(this.player, message);
            }
        }
    }

    private void sendBusy() {
        this.deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
    }

    private void sendThrottled() {
        this.deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
    }

    protected abstract void query(Statement var1);
}
