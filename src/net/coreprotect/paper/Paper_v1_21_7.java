package net.coreprotect.paper;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogBase.Builder;
import io.papermc.paper.registry.data.dialog.DialogBase.DialogAfterAction;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiButton;
import net.coreprotect.command.ui.UiCallback;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiForm;
import net.coreprotect.command.ui.UiFormHandler;
import net.coreprotect.command.ui.UiInput;
import net.coreprotect.command.ui.UiResponse;
import net.coreprotect.command.ui.UiScreen;
import net.coreprotect.command.ui.UiContext.Scope;
import net.coreprotect.command.ui.UiInput.BooleanToggle;
import net.coreprotect.command.ui.UiInput.Option;
import net.coreprotect.command.ui.UiInput.SingleOption;
import net.coreprotect.command.ui.UiInput.Text;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.Util.SenderConnection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.ClickCallback.Options;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class Paper_v1_21_7 extends Paper_v1_20 {
    private static final int DIALOG_PROTOCOL_VERSION = 771;
    private static final int MIN_WIDTH = 1;
    private static final int MAX_WIDTH = 1024;
    private static final int DEFAULT_INPUT_WIDTH = 200;
    private volatile boolean supportsDialogApi = hasClass("io.papermc.paper.dialog.Dialog");

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, Paper_v1_21_7.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    @Override
    public boolean supportsCommandUi(CommandSender sender) {
        if (this.supportsDialogApi && sender instanceof Player) {
            Player player = (Player)sender;

            try {
                return !player.isOnline() ? false : player.getProtocolVersion() >= 771;
            } catch (LinkageError | UnsupportedOperationException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    @Override
    public boolean showUiScreen(Player player, UiScreen screen) {
        if (player != null && screen != null && this.supportsCommandUi(player)) {
            SenderConnection connection = Util.captureSenderConnection(player);
            if (!connection.isConnected()) {
                return false;
            }

            UiFlag capturedFlag = UiContext.current();

            try {
                List<DialogBody> bodies = PaperDialogLayout.toDialogBodies(screen.body(), player, connection, capturedFlag, 1, 1024);
                List<UiInput> screenInputs = screen.inputs();
                List<DialogInput> dialogInputs = toDialogInputs(screenInputs);
                int columns = Math.max(1, Math.min(4, screen.columns()));
                List<ActionButton> actions = new ArrayList<>(screen.buttons().size());

                for (UiButton button : screen.buttons()) {
                    ActionButton mapped = toActionButton(button, player, connection, capturedFlag, screenInputs, resolveActionButtonWidth(button, columns));
                    if (mapped != null) {
                        actions.add(mapped);
                    }
                }

                boolean closeOnAction = screen.closeOnAction();
                DialogAfterAction afterAction = closeOnAction ? DialogAfterAction.CLOSE : DialogAfterAction.NONE;
                UiButton exit = screen.exitButton();
                if (exit == null) {
                    exit = UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null);
                }

                ActionButton exitButton = exit.action() == null && !closeOnAction
                    ? this.toCloseActionButton(exit, player, connection, 150)
                    : toActionButton(exit, player, connection, capturedFlag, screenInputs, clampWidth(exit.width(), 150));
                Builder baseBuilder = DialogBase.builder(PaperComponentChat.toLegacyComponent(screen.title()))
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(afterAction)
                    .body(bodies);
                if (!dialogInputs.isEmpty()) {
                    baseBuilder.inputs(dialogInputs);
                }

                DialogBase base = baseBuilder.build();
                DialogType type = actions.isEmpty() ? DialogType.notice(exitButton) : DialogType.multiAction(actions, exitButton, columns);
                Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(type));
                player.showDialog(dialog);
                return true;
            } catch (LinkageError | UnsupportedOperationException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    @Override
    public boolean showUiForm(Player player, UiForm form) {
        if (player != null && form != null && this.supportsCommandUi(player)) {
            SenderConnection connection = Util.captureSenderConnection(player);
            if (!connection.isConnected()) {
                return false;
            }

            UiFlag capturedFlag = UiContext.current();

            try {
                List<DialogBody> bodies = PaperDialogLayout.toDialogBodies(form.intro(), player, connection, capturedFlag, 1, 1024);
                List<DialogInput> dialogInputs = toDialogInputs(form.inputs());
                String submitLabel = form.submitLabel() != null && !form.submitLabel().isEmpty() ? form.submitLabel() : Phrase.build(Phrase.UI_ACTION_SUBMIT);
                Component submitTooltip = form.submitTooltip() != null && !form.submitTooltip().isEmpty()
                    ? PaperComponentChat.toLegacyComponent(form.submitTooltip())
                    : null;
                UiFormHandler submitHandler = form.submitHandler();
                List<UiInput> formInputs = form.inputs();
                Options options = Options.builder().uses(1).lifetime(Duration.ofMinutes(5L)).build();
                DialogAction submitAction = DialogAction.customClick((view, audience) -> {
                    if (audience == player && connection.isConnected()) {
                        UiResponse response = extractResponse(view, formInputs);
                        Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                            if (connection.isConnected()) {
                                try (Scope ignoredx = UiContext.push(capturedFlag)) {
                                    submitHandler.onSubmit(player, response);
                                }
                            }
                        }, null);
                    }
                }, options);
                ActionButton submitButton = ActionButton.create(PaperComponentChat.toLegacyComponent(submitLabel), submitTooltip, 145, submitAction);
                UiButton cancel = form.cancelButton();
                if (cancel == null) {
                    cancel = UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, 150, null);
                }

                ActionButton cancelButton = toActionButton(cancel, player, connection, capturedFlag, formInputs, clampWidth(cancel.width(), 150));
                DialogBase base = DialogBase.builder(PaperComponentChat.toLegacyComponent(form.title()))
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(DialogAfterAction.CLOSE)
                    .body(bodies)
                    .inputs(dialogInputs)
                    .build();
                DialogType type = DialogType.confirmation(submitButton, cancelButton);
                Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(type));
                player.showDialog(dialog);
                return true;
            } catch (LinkageError | UnsupportedOperationException ignored) {
                return false;
            }
        } else {
            return false;
        }
    }

    @Override
    public void closeUi(Player player) {
        if (this.supportsDialogApi && player != null) {
            try {
                player.closeDialog();
            } catch (LinkageError | UnsupportedOperationException var3) {
            }
        }
    }

    private static List<DialogBody> toDialogBodies(List<UiBodyLine> lines, Player player, SenderConnection connection, UiFlag capturedFlag) {
        return PaperDialogLayout.toDialogBodies(lines, player, connection, capturedFlag, 1, 1024);
    }

    private static List<DialogInput> toDialogInputs(List<UiInput> inputs) {
        if (inputs != null && !inputs.isEmpty()) {
            List<DialogInput> dialogInputs = new ArrayList<>(inputs.size());

            for (UiInput input : inputs) {
                if (input instanceof Text) {
                    Text text = (Text)input;
                    io.papermc.paper.registry.data.dialog.input.TextDialogInput.Builder builder = DialogInput.text(
                            text.key(), PaperComponentChat.toLegacyComponent(text.label())
                        )
                        .width(clampWidth(text.width(), 200))
                        .labelVisible(true)
                        .maxLength(Math.max(1, text.maxLength()));
                    if (text.initial() != null) {
                        builder.initial(text.initial());
                    }

                    dialogInputs.add(builder.build());
                } else if (!(input instanceof SingleOption)) {
                    if (input instanceof BooleanToggle) {
                        BooleanToggle toggle = (BooleanToggle)input;
                        io.papermc.paper.registry.data.dialog.input.BooleanDialogInput.Builder builder = DialogInput.bool(
                                toggle.key(), PaperComponentChat.toLegacyComponent(toggle.label())
                            )
                            .initial(toggle.initial());
                        if (toggle.onTrue() != null && !toggle.onTrue().isEmpty()) {
                            builder.onTrue(toggle.onTrue());
                        }

                        if (toggle.onFalse() != null && !toggle.onFalse().isEmpty()) {
                            builder.onFalse(toggle.onFalse());
                        }

                        dialogInputs.add(builder.build());
                    }
                } else {
                    SingleOption single = (SingleOption)input;
                    List<Option> options = single.options();
                    if (!options.isEmpty()) {
                        int selectedIndex = 0;

                        for (int i = 0; i < options.size(); i++) {
                            if (options.get(i).initial()) {
                                selectedIndex = i;
                                break;
                            }
                        }

                        List<OptionEntry> entries = new ArrayList<>(options.size());

                        for (int i = 0; i < options.size(); i++) {
                            Option option = options.get(i);
                            entries.add(OptionEntry.create(option.id(), PaperComponentChat.toLegacyComponent(option.display()), i == selectedIndex));
                        }

                        io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.Builder builder = DialogInput.singleOption(
                                single.key(), PaperComponentChat.toLegacyComponent(single.label()), entries
                            )
                            .width(clampWidth(single.width(), 200))
                            .labelVisible(true);
                        dialogInputs.add(builder.build());
                    }
                }
            }

            return dialogInputs;
        } else {
            return Collections.emptyList();
        }
    }

    private ActionButton toCloseActionButton(UiButton button, Player player, SenderConnection connection, int defaultWidth) {
        Component label = PaperComponentChat.toLegacyComponent(button.label());
        Component tooltip = button.tooltip() != null && !button.tooltip().isEmpty() ? PaperComponentChat.toLegacyComponent(button.tooltip()) : null;
        int width = clampWidth(button.width(), defaultWidth);
        Options options = Options.builder().uses(-1).lifetime(Duration.ofMinutes(15L)).build();
        DialogAction closeAction = DialogAction.customClick((view, audience) -> {
            if (audience == player && connection.isConnected()) {
                Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                    if (connection.isConnected()) {
                        this.closeUi(player);
                    }
                }, null);
            }
        }, options);
        return ActionButton.create(label, tooltip, width, closeAction);
    }

    static int resolveActionButtonWidth(UiButton button, int columns) {
        int defaultWidth = columns >= 3 ? 104 : 145;
        if (button != null && button.width() > 0) {
            return columns >= 3 && button.width() == 145 ? 104 : clampWidth(button.width(), defaultWidth);
        } else {
            return defaultWidth;
        }
    }

    private static ActionButton toActionButton(
        UiButton button, Player player, SenderConnection connection, UiFlag capturedFlag, List<UiInput> formInputs, int resolvedWidth
    ) {
        if (button == null) {
            return null;
        }

        Component label = PaperComponentChat.toLegacyComponent(button.label());
        Component tooltip = button.tooltip() != null && !button.tooltip().isEmpty() ? PaperComponentChat.toLegacyComponent(button.tooltip()) : null;
        int width = clampWidth(resolvedWidth, 145);
        DialogAction dialogAction = toDialogAction(button.action(), player, connection, capturedFlag, formInputs);
        return ActionButton.create(label, tooltip, width, dialogAction);
    }

    private static DialogAction toDialogAction(UiAction action, Player player, SenderConnection connection, UiFlag capturedFlag, List<UiInput> formInputs) {
        if (action == null) {
            return null;
        }

        switch (action.type()) {
            case RUN_COMMAND:
                return action.value() != null ? DialogAction.staticAction(ClickEvent.runCommand(action.value())) : null;
            case SUGGEST_OR_COPY:
                return action.value() != null ? DialogAction.staticAction(ClickEvent.copyToClipboard(action.value())) : null;
            case OPEN_URL:
                URI uri = ChatComponentParser.parseHttpUri(action.value());
                return uri != null ? DialogAction.staticAction(ClickEvent.openUrl(uri.toString())) : null;
            case BOUND_CALLBACK:
                UiCallback callback = action.callback();
                if (callback == null) {
                    return null;
                }

                Options options = Options.builder().uses(1).lifetime(Duration.ofMinutes(5L)).build();
                return DialogAction.customClick((view, audience) -> {
                    if (audience == player && connection.isConnected()) {
                        UiResponse response = extractResponse(view, formInputs);
                        Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                            if (connection.isConnected()) {
                                try (Scope ignored = UiContext.push(capturedFlag)) {
                                    callback.accept(player, response);
                                }
                            }
                        }, null);
                    }
                }, options);
            default:
                return null;
        }
    }

    private static UiResponse extractResponse(DialogResponseView view, List<UiInput> inputs) {
        if (view != null && inputs != null && !inputs.isEmpty()) {
            Map<String, String> texts = new HashMap<>();
            Map<String, Boolean> booleans = new HashMap<>();

            for (UiInput input : inputs) {
                String key = input.key();
                if (input instanceof Text || input instanceof SingleOption) {
                    String value = view.getText(key);
                    if (value != null) {
                        texts.put(key, value);
                    }
                } else if (input instanceof BooleanToggle) {
                    Boolean value = view.getBoolean(key);
                    if (value != null) {
                        booleans.put(key, value);
                    }
                }
            }

            return new UiResponse(texts, booleans, Collections.emptyMap());
        } else {
            return UiResponse.EMPTY;
        }
    }

    private static int clampWidth(int requested, int defaultWidth) {
        int width = requested <= 0 ? defaultWidth : requested;
        return Math.max(1, Math.min(1024, width));
    }
}
