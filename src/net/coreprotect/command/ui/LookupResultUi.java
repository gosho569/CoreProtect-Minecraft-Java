package net.coreprotect.command.ui;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import net.coreprotect.CoreProtect;
import net.coreprotect.command.GiveCommand;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.GiveCommand.GiveResult;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.InspectSessionStore.InspectSession;
import net.coreprotect.model.lookup.LookupSessionStore.Session;
import net.coreprotect.model.lookup.StandardLookupRequest.Origin;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.Util.SenderConnection;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class LookupResultUi {
    private static final String KEY_PAGE = "page";
    private static final String KEY_ROWS = "rows";
    private static final long ROLLBACK_TIME_BUFFER_SECONDS = 3600L;
    private static final long SECONDS_PER_DAY = 86400L;
    private static final Set<String> ROLLBACK_BUILDER_ACTIONS = Set.of(
        "", "block", "+block", "-block", "container", "+container", "-container", "inventory", "+inventory", "-inventory", "kill", "spawn", "sign"
    );

    private LookupResultUi() {
    }

    static long resolveTotalMatchingRows(StandardLookupRequest request, Session sessionEntry) {
        if (sessionEntry != null && sessionEntry.session() != null) {
            Long[] counts = sessionEntry.session().rowCounts();
            if (counts != null && counts.length != 0) {
                boolean summaryMode = request != null && request.outputMode == LookupOutputMode.SUMMARY;
                if (summaryMode && counts[0] != null && counts[0] >= 0L) {
                    return counts[0];
                } else if (counts.length > 4 && counts[4] != null && counts[4] >= 0L) {
                    return counts[4];
                } else {
                    return counts[0] != null && counts[0] >= 0L ? counts[0] : -1L;
                }
            } else {
                return -1L;
            }
        } else {
            return -1L;
        }
    }

    static UiBodyLine buildPaginationLine(int currentPage, int totalPages, ObjIntConsumer<Player> onSelectPage) {
        int safeTotal = Math.max(1, totalPages);
        int safePage = Math.max(1, Math.min(safeTotal, currentPage));
        List<UiInlineAction> spans = new ArrayList<>();
        if (safePage > 1 && onSelectPage != null) {
            int prevPage = safePage - 1;
            spans.add(UiInlineAction.of(Color.WHITE + "◀ ", pageTooltip(prevPage), UiAction.callback((p, r) -> onSelectPage.accept(p, prevPage))));
        }

        spans.add(UiInlineAction.text(Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_PAGE, Color.WHITE + safePage + "/" + safeTotal)));
        if (safePage < safeTotal && onSelectPage != null) {
            int nextPage = safePage + 1;
            spans.add(UiInlineAction.of(Color.WHITE + " ▶ ", pageTooltip(nextPage), UiAction.callback((p, r) -> onSelectPage.accept(p, nextPage))));
        } else if (safeTotal > 1) {
            spans.add(UiInlineAction.text(" "));
        }

        if (safeTotal > 1) {
            spans.add(UiInlineAction.text(Color.GREY + "("));
            if (safePage > 3) {
                spans.add(pageNumberSpan(1, safePage, onSelectPage));
                if (safePage > 4 && safeTotal > 7) {
                    spans.add(UiInlineAction.text(Color.GREY + " ... "));
                } else {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }
            }

            int displayStart = Math.max(1, safePage - 2);
            int displayEnd = (int)Math.min(safeTotal, safePage + 2L);
            if (safePage > 999 || safePage > 101 && safeTotal > 99999) {
                displayStart = displayStart + 1 < displayEnd ? displayStart + 1 : displayStart;
                displayEnd = displayEnd - 1 > displayStart ? displayEnd - 1 : displayEnd;
                if (displayStart > safeTotal - 3) {
                    displayStart = Math.max(1, safeTotal - 3);
                }
            } else {
                if (displayStart > safeTotal - 5) {
                    displayStart = Math.max(1, safeTotal - 5);
                }

                if (displayEnd < 6) {
                    displayEnd = Math.min(6, safeTotal);
                }
            }

            if (safePage > 99999) {
                displayStart = displayStart + 1 < displayEnd ? displayStart + 1 : displayStart;
                displayEnd = displayEnd - 1 >= displayStart ? displayEnd - 1 : displayEnd;
                if (safePage == safeTotal - 1) {
                    displayEnd = safeTotal - 1;
                }

                if (displayStart < displayEnd) {
                    displayStart = displayEnd;
                }
            }

            if (safePage > 3 && displayStart == 1) {
                displayStart = 2;
            }

            for (int displayPage = displayStart; displayPage <= displayEnd; displayPage++) {
                if (displayPage > displayStart) {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }

                spans.add(pageNumberSpan(displayPage, safePage, onSelectPage));
            }

            if (displayEnd < safeTotal) {
                if (displayEnd < safeTotal - 1) {
                    spans.add(UiInlineAction.text(Color.GREY + " ... "));
                } else {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }

                spans.add(pageNumberSpan(safeTotal, safePage, onSelectPage));
            }

            spans.add(UiInlineAction.text(Color.GREY + ")"));
        }

        return UiBodyLine.of("", null, spans);
    }

    private static UiInlineAction pageNumberSpan(int pageNumber, int currentPage, ObjIntConsumer<Player> onSelectPage) {
        String text = String.valueOf(pageNumber);
        return pageNumber != currentPage && onSelectPage != null
            ? UiInlineAction.of(Color.WHITE + text, pageTooltip(pageNumber), UiAction.callback((p, r) -> onSelectPage.accept(p, pageNumber)))
            : UiInlineAction.text(Color.WHITE + "§n" + text);
    }

    private static String pageTooltip(int targetPage) {
        return Color.GREY + Phrase.build(Phrase.LOOKUP_PAGE, String.valueOf(targetPage));
    }

    public static String formatResultsTitle(long totalMatchingRows, int currentPage, int totalPages) {
        String baseTitle = totalMatchingRows >= 0L
            ? Phrase.build(
                Phrase.UI_RESULTS_FOUND_TITLE, NumberFormat.getInstance().format(totalMatchingRows), totalMatchingRows == 1L ? "\u0000{1}" : "\u0000{2}"
            )
            : Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect");
        return totalPages > 1 ? baseTitle + " (" + Phrase.build(Phrase.LOOKUP_PAGE, currentPage + "/" + totalPages) + ")" : baseTitle;
    }

    public static String formatHeaderWithFilters(long totalMatchingRows, StandardLookupRequest request, UiFilterDraft sourceDraft) {
        String countStr = NumberFormat.getInstance().format(Math.max(0L, totalMatchingRows));
        String rowsFound = Color.DARK_AQUA
            + Phrase.build(Phrase.LOOKUP_ROWS_FOUND, Color.WHITE + countStr + Color.DARK_AQUA, totalMatchingRows == 1L ? "\u0000{1}" : "\u0000{2}");
        String chip = formatFilterChip(request, sourceDraft);
        return chip.isEmpty() ? rowsFound : rowsFound + Color.GREY + " · " + chip;
    }

    public static String formatFilterChip(StandardLookupRequest request, UiFilterDraft sourceDraft) {
        UiFilterDraft draft = buildEditDraft(request, sourceDraft);
        List<String> parts = new ArrayList<>();
        if (!draft.users().isEmpty()) {
            parts.add("u:" + Chat.escapeComponentTags(draft.users()));
        }

        if (!draft.time().isEmpty()) {
            parts.add("t:" + Chat.escapeComponentTags(draft.time()));
        }

        if (!draft.radius().isEmpty() && !"default".equalsIgnoreCase(draft.radius())) {
            parts.add("r:" + Chat.escapeComponentTags(draft.radius()));
        } else if (draft.nearMode()) {
            parts.add("r:5x5");
        }

        if (!draft.coordinates().isEmpty()) {
            parts.add("c:" + Chat.escapeComponentTags(draft.coordinates()));
        }

        if (!draft.action().isEmpty()) {
            parts.add("a:" + Chat.escapeComponentTags(draft.action()));
        }

        if (!draft.include().isEmpty()) {
            parts.add("i:" + Chat.escapeComponentTags(draft.include()));
        }

        if (!draft.exclude().isEmpty()) {
            parts.add("e:" + Chat.escapeComponentTags(draft.exclude()));
        }

        if (!draft.filter().isEmpty()) {
            parts.add("f:" + Chat.escapeComponentTags(draft.filter()));
        }

        if (!draft.rollbackState().isEmpty()) {
            parts.add(Chat.escapeComponentTags(draft.rollbackState()));
        }

        return String.join(" · ", parts);
    }

    public static void deliverToEntityThread(Player player, long requestSeq, UiFlag capturedFlag, Runnable uiTask, Runnable fallbackTask) {
        if (player != null && uiTask != null) {
            SenderConnection connection = Util.captureSenderConnection(player);
            CoreProtect plugin = CoreProtect.getInstance();
            if (plugin != null && plugin.isEnabled()) {
                Scheduler.executeEntityTask(plugin, player, () -> {
                    if (connection.isConnected()) {
                        if (!CoreProtectRuntime.hasBoundActiveRuntime() || CoreProtectRuntime.active().isReadyForCommand()) {
                            if (requestSeq <= 0L || UiTokenStore.isLatestRequest(player, requestSeq)) {
                                try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                                    uiTask.run();
                                }
                            }
                        }
                    }
                }, fallbackTask);
            }
        }
    }

    public static boolean showStandardResults(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        long requestSeq,
        String headerLine,
        int currentPage,
        int rowsPerPage,
        int totalPages,
        List<LookupResultUi.DetailRowSpec> rowSpecs,
        List<LookupResultUi.ChatLine> chatLines,
        UiFilterDraft sourceDraft
    ) {
        return renderStandardResults(
            player,
            label,
            request,
            sessionEntry,
            sessionGeneration,
            requestSeq,
            headerLine,
            currentPage,
            rowsPerPage,
            totalPages,
            rowSpecs,
            chatLines,
            sourceDraft,
            null
        );
    }

    private static boolean renderStandardResults(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        long requestSeq,
        String headerLine,
        int currentPage,
        int rowsPerPage,
        int totalPages,
        List<LookupResultUi.DetailRowSpec> rowSpecs,
        List<LookupResultUi.ChatLine> chatLines,
        UiFilterDraft sourceDraft,
        UiBodyLine statusBanner
    ) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = safeLabel(label);
            UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
            boolean canGive = player.hasPermission("coreprotect.give");
            Function<LookupResultUi.GiveItemSpec, UiInlineAction> giveActionFactory = spec -> {
                if (spec != null && canGive) {
                    String tooltip = Color.GREY + "/" + safeLabel + " give #" + spec.itemId();
                    return UiInlineAction.of(
                        " " + Color.GREY + "(↓)",
                        tooltip,
                        UiAction.callback(
                            (clicker, resp) -> {
                                if (UiTokenStore.isLatestRequest(clicker, requestSeq)) {
                                    SenderConnection connection = Util.captureSenderConnection(clicker);
                                    UiFlag callbackFlag = UiContext.current();
                                    GiveCommand.giveItem(clicker, spec.itemId())
                                        .whenComplete(
                                            (giveResult, error) -> {
                                                if (error == null && giveResult != null && connection.isConnected()) {
                                                    deliverToEntityThread(
                                                        clicker,
                                                        requestSeq,
                                                        callbackFlag,
                                                        () -> {
                                                            UiBodyLine banner = giveResultBanner(giveResult, spec.displayName());
                                                            renderStandardResults(
                                                                clicker,
                                                                safeLabel,
                                                                request,
                                                                sessionEntry,
                                                                sessionGeneration,
                                                                requestSeq,
                                                                headerLine,
                                                                currentPage,
                                                                rowsPerPage,
                                                                totalPages,
                                                                rowSpecs,
                                                                chatLines,
                                                                sourceDraft,
                                                                banner
                                                            );
                                                        },
                                                        null
                                                    );
                                                }
                                            }
                                        );
                                }
                            }
                        )
                    );
                } else {
                    return null;
                }
            };
            long totalMatchingRows = resolveTotalMatchingRows(request, sessionEntry);
            List<UiBodyLine> body = new ArrayList<>();
            if (statusBanner != null) {
                body.add(statusBanner);
            }

            if (headerLine != null && !headerLine.isEmpty()) {
                body.add(UiBodyLine.of(headerLine));
            }

            if (rowSpecs != null) {
                for (LookupResultUi.DetailRowSpec spec : rowSpecs) {
                    if (spec != null) {
                        body.add(spec.toBodyLine(giveActionFactory));
                    }
                }
            }

            body.add(
                buildPaginationLine(
                    currentPage,
                    totalPages,
                    (p, targetPage) -> resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, targetPage, rowsPerPage, null, editDraft)
                )
            );
            String title = formatResultsTitle(totalMatchingRows, currentPage, totalPages);
            UiScreen.Builder screen = UiScreen.builder(title).body(body).columns(2);
            screen.addButton(
                UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_PAGE_ROWS) + "…",
                    UiAction.callback(
                        (p, r) -> openStandardPageRowsForm(
                            p,
                            safeLabel,
                            request,
                            sessionEntry,
                            sessionGeneration,
                            currentPage,
                            rowsPerPage,
                            () -> renderStandardResults(
                                p,
                                safeLabel,
                                request,
                                sessionEntry,
                                sessionGeneration,
                                requestSeq,
                                headerLine,
                                currentPage,
                                rowsPerPage,
                                totalPages,
                                rowSpecs,
                                chatLines,
                                sourceDraft,
                                null
                            ),
                            editDraft,
                            null
                        )
                    )
                )
            );
            screen.addButton(
                UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS),
                    UiAction.callback(
                        (p, r) -> openEditFilters(
                            p,
                            safeLabel,
                            request,
                            sessionEntry,
                            sessionGeneration,
                            editDraft,
                            () -> renderStandardResults(
                                p,
                                safeLabel,
                                request,
                                sessionEntry,
                                sessionGeneration,
                                requestSeq,
                                headerLine,
                                currentPage,
                                rowsPerPage,
                                totalPages,
                                rowSpecs,
                                chatLines,
                                sourceDraft,
                                null
                            )
                        )
                    )
                )
            );
            if (isRollbackEligible(request)) {
                long oldestResultTime = resolveOldestResultTime(sessionEntry);
                if (player.hasPermission("coreprotect.rollback")) {
                    screen.addButton(
                        UiButton.of(
                            Phrase.build(Phrase.UI_ACTION_PREVIEW_ROLLBACK),
                            UiAction.callback(
                                (p, r) -> {
                                    if (!p.hasPermission("coreprotect.rollback")) {
                                        closeUiWithNoPermission(p);
                                    } else {
                                        UiFilterDraft rollbackDraft = rollbackDraftFor(request, editDraft, oldestResultTime);
                                        if (!RollbackBuilderUi.open(
                                            p,
                                            safeLabel,
                                            false,
                                            rollbackDraft,
                                            null,
                                            () -> renderStandardResults(
                                                p,
                                                safeLabel,
                                                request,
                                                sessionEntry,
                                                sessionGeneration,
                                                requestSeq,
                                                headerLine,
                                                currentPage,
                                                rowsPerPage,
                                                totalPages,
                                                rowSpecs,
                                                chatLines,
                                                sourceDraft,
                                                null
                                            )
                                        )) {
                                            closeUi(p);
                                        }
                                    }
                                }
                            )
                        )
                    );
                }

                if (player.hasPermission("coreprotect.restore")) {
                    screen.addButton(
                        UiButton.of(
                            Phrase.build(Phrase.UI_ACTION_PREVIEW_RESTORE),
                            UiAction.callback(
                                (p, r) -> {
                                    if (!p.hasPermission("coreprotect.restore")) {
                                        closeUiWithNoPermission(p);
                                    } else {
                                        UiFilterDraft rollbackDraft = rollbackDraftFor(request, editDraft, oldestResultTime);
                                        if (!RollbackBuilderUi.open(
                                            p,
                                            safeLabel,
                                            true,
                                            rollbackDraft,
                                            null,
                                            () -> renderStandardResults(
                                                p,
                                                safeLabel,
                                                request,
                                                sessionEntry,
                                                sessionGeneration,
                                                requestSeq,
                                                headerLine,
                                                currentPage,
                                                rowsPerPage,
                                                totalPages,
                                                rowSpecs,
                                                chatLines,
                                                sourceDraft,
                                                null
                                            )
                                        )) {
                                            closeUi(p);
                                        }
                                    }
                                }
                            )
                        )
                    );
                }
            }

            if (chatLines != null && !chatLines.isEmpty()) {
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PRINT_CHAT), UiAction.callback((p, r) -> {
                    for (LookupResultUi.ChatLine line : chatLines) {
                        line.send(p);
                    }

                    PaperAdapter.ADAPTER.closeUi(p);
                })));
            }

            screen.addButton(menuButton(safeLabel));
            screen.exitButton(closeButton());
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    public static boolean showCount(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        long requestSeq,
        long rows,
        UiFilterDraft sourceDraft
    ) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = safeLabel(label);
            UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
            String header = formatHeaderWithFilters(rows, request, sourceDraft);
            UiScreen.Builder screen = UiScreen.builder(formatResultsTitle(rows, 1, 1)).addBody(header).columns(2);
            if (rows > 0L) {
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_VIEW_ROWS),
                        UiAction.callback(
                            (p, r) -> resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, 1, 0, LookupOutputMode.DETAIL, editDraft)
                        )
                    )
                );
            }

            screen.addButton(
                UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS),
                    UiAction.callback(
                        (p, r) -> openEditFilters(
                            p,
                            safeLabel,
                            request,
                            sessionEntry,
                            sessionGeneration,
                            editDraft,
                            () -> showCount(p, safeLabel, request, sessionEntry, sessionGeneration, requestSeq, rows, sourceDraft)
                        )
                    )
                )
            );
            screen.addButton(menuButton(safeLabel));
            screen.exitButton(closeButton());
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    public static boolean showNoResults(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        boolean pageOverflow,
        UiFilterDraft sourceDraft
    ) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = safeLabel(label);
            UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
            String message = pageOverflow ? Phrase.build(Phrase.NO_RESULTS_PAGE, "\u0000{1}") : Phrase.build(Phrase.NO_RESULTS);
            String chip = formatFilterChip(request, sourceDraft);
            UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect")).addBody(UiBodyLine.of(Color.RED, message)).columns(2);
            if (!chip.isEmpty()) {
                screen.addBody(Color.GREY + chip);
            }

            if (pageOverflow && request != null) {
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.LOOKUP_PAGE, "1"),
                        UiAction.callback(
                            (p, r) -> resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, 1, request.pageSize, null, editDraft)
                        )
                    )
                );
            }

            screen.addButton(
                UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS),
                    UiAction.callback(
                        (p, r) -> openEditFilters(
                            p,
                            safeLabel,
                            request,
                            sessionEntry,
                            sessionGeneration,
                            editDraft,
                            () -> showNoResults(p, safeLabel, request, sessionEntry, sessionGeneration, pageOverflow, sourceDraft)
                        )
                    )
                )
            );
            screen.addButton(menuButton(safeLabel));
            screen.exitButton(closeButton());
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    public static boolean showErrorCard(Player player, String label, String errorMessage, UiFilterDraft fallbackDraft) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = safeLabel(label);
            String cleanError = LookupBuilderUi.stripCoreProtectPrefix(errorMessage);
            UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect"))
                .addBody(UiBodyLine.of(Color.RED, cleanError))
                .columns(2);
            if (fallbackDraft != null) {
                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS), UiAction.callback((p, r) -> LookupBuilderUi.open(p, safeLabel, fallbackDraft, null))
                    )
                );
            }

            screen.addButton(menuButton(safeLabel));
            screen.exitButton(closeButton());
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    public static boolean showInspectResults(
        Player player,
        String label,
        String title,
        List<UiBodyLine> rows,
        List<LookupResultUi.ChatLine> chatLines,
        int currentPage,
        int rowsPerPage,
        int totalPages,
        long inspectGeneration,
        boolean pageOverflow
    ) {
        InspectSession session = player != null ? ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player)) : null;
        return showInspectResults(player, label, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session);
    }

    public static boolean showInspectResults(
        Player player,
        String label,
        String title,
        List<UiBodyLine> rows,
        List<LookupResultUi.ChatLine> chatLines,
        int currentPage,
        int rowsPerPage,
        int totalPages,
        long inspectGeneration,
        boolean pageOverflow,
        InspectSession session
    ) {
        long totalRows = session != null && session.totalRows() >= 0L ? session.totalRows() : -1L;
        return showInspectResults(
            player, label, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows
        );
    }

    public static boolean showInspectResults(
        Player player,
        String label,
        String title,
        List<UiBodyLine> rows,
        List<LookupResultUi.ChatLine> chatLines,
        int currentPage,
        int rowsPerPage,
        int totalPages,
        long inspectGeneration,
        boolean pageOverflow,
        InspectSession session,
        long totalRows
    ) {
        if (player != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            String safeLabel = safeLabel(label);
            String effectiveTitle;
            if (!pageOverflow && totalRows >= 0L) {
                effectiveTitle = formatResultsTitle(totalRows, currentPage, totalPages);
            } else {
                effectiveTitle = title != null && !title.isEmpty() ? title : Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect");
                if (totalPages > 1) {
                    effectiveTitle = effectiveTitle + " (" + Phrase.build(Phrase.LOOKUP_PAGE, currentPage + "/" + totalPages) + ")";
                }
            }

            List<UiBodyLine> body = new ArrayList<>(rows == null ? 1 : rows.size() + 1);
            if (rows != null) {
                body.addAll(rows);
            }

            if (!pageOverflow && totalPages > 0) {
                body.add(
                    buildPaginationLine(currentPage, totalPages, (p, targetPage) -> resumeInspectPage(p, safeLabel, targetPage, rowsPerPage, inspectGeneration))
                );
            }

            UiScreen.Builder screen = UiScreen.builder(effectiveTitle).body(body).columns(2);
            if (pageOverflow) {
                if (currentPage > 1) {
                    screen.addButton(
                        UiButton.of(
                            "◀ " + Phrase.build(Phrase.UI_ACTION_PREVIOUS),
                            UiAction.callback((p, r) -> resumeInspectPage(p, safeLabel, currentPage - 1, rowsPerPage, inspectGeneration))
                        )
                    );
                }

                screen.addButton(
                    UiButton.of(
                        Phrase.build(Phrase.LOOKUP_PAGE, "1"), UiAction.callback((p, r) -> resumeInspectPage(p, safeLabel, 1, rowsPerPage, inspectGeneration))
                    )
                );
            }

            Runnable backToInspect = () -> showInspectResults(
                player, safeLabel, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows
            );
            screen.addButton(
                UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_PAGE_ROWS) + "…",
                    UiAction.callback(
                        (p, r) -> openInspectPageRowsForm(
                            p,
                            safeLabel,
                            currentPage,
                            rowsPerPage,
                            inspectGeneration,
                            () -> showInspectResults(
                                p, safeLabel, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows
                            ),
                            null
                        )
                    )
                )
            );
            if (session != null && session.type() == 1) {
                if (player.hasPermission("coreprotect.lookup") && player.hasPermission("coreprotect.lookup.container")) {
                    UiFilterDraft containerLookupDraft = UiFilterDraft.builder().users("#container").time("7d").build();
                    screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_LOOKUP_CONTAINER), UiAction.callback((p, r) -> {
                        if (p.hasPermission("coreprotect.lookup") && p.hasPermission("coreprotect.lookup.container")) {
                            if (!LookupBuilderUi.open(p, safeLabel, containerLookupDraft, null, backToInspect)) {
                                closeUi(p);
                            }
                        } else {
                            closeUiWithNoPermission(p);
                        }
                    })));
                }

                UiFilterDraft containerRollbackDraft = UiFilterDraft.builder().users("#container").time("1h").preview(true).build();
                if (player.hasPermission("coreprotect.rollback")) {
                    screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PREVIEW_ROLLBACK), UiAction.callback((p, r) -> {
                        if (!p.hasPermission("coreprotect.rollback")) {
                            closeUiWithNoPermission(p);
                        } else {
                            if (!RollbackBuilderUi.open(p, safeLabel, false, containerRollbackDraft, null, backToInspect)) {
                                closeUi(p);
                            }
                        }
                    })));
                }

                if (player.hasPermission("coreprotect.restore")) {
                    screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PREVIEW_RESTORE), UiAction.callback((p, r) -> {
                        if (!p.hasPermission("coreprotect.restore")) {
                            closeUiWithNoPermission(p);
                        } else {
                            if (!RollbackBuilderUi.open(p, safeLabel, true, containerRollbackDraft, null, backToInspect)) {
                                closeUi(p);
                            }
                        }
                    })));
                }
            }

            if (session != null && session.worldId() > 0 && player.hasPermission("coreprotect.lookup")) {
                String coordSpec = session.x() + "," + session.y() + "," + session.z();
                UiFilterDraft areaDraft = UiFilterDraft.builder().radius("5").coordinates(coordSpec).build();
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_LOOKUP_AREA), UiAction.callback((p, r) -> {
                    if (!p.hasPermission("coreprotect.lookup")) {
                        closeUiWithNoPermission(p);
                    } else {
                        if (!LookupBuilderUi.open(p, safeLabel, areaDraft, null, backToInspect)) {
                            closeUi(p);
                        }
                    }
                })));
            }

            if (chatLines != null && !chatLines.isEmpty()) {
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PRINT_CHAT), UiAction.callback((p, r) -> {
                    for (LookupResultUi.ChatLine line : chatLines) {
                        line.send(p);
                    }

                    PaperAdapter.ADAPTER.closeUi(p);
                })));
            }

            screen.addButton(menuButton(safeLabel));
            screen.exitButton(closeButton());
            return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
        } else {
            return false;
        }
    }

    private static void resumeStandardPage(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        int targetPage,
        int targetRows,
        LookupOutputMode overrideMode,
        UiFilterDraft editDraft
    ) {
        List<String> errors = new ArrayList<>();
        boolean started = LookupCommand.resumeStandardLookupFromUi(
            player, label, sessionEntry, sessionGeneration, targetPage, targetRows, overrideMode, editDraft, errors::add
        );
        if (!started && (errors.isEmpty() || !showErrorCard(player, label, String.join("\n", errors), null))) {
            closeUi(player);
        }
    }

    private static void resumeInspectPage(Player player, String label, int targetPage, int targetRows, long inspectGeneration) {
        List<String> errors = new ArrayList<>();
        boolean started = LookupCommand.resumeInspectSessionFromUi(player, label, targetPage, targetRows, inspectGeneration, errors::add);
        if (!started && (errors.isEmpty() || !showErrorCard(player, label, String.join("\n", errors), null))) {
            closeUi(player);
        }
    }

    private static void openEditFilters(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        UiFilterDraft editDraft,
        Runnable backToResults
    ) {
        String identity = ConfigHandler.sessionIdentity(player);
        Session currentStore = ConfigHandler.resolveLookupSession(identity);
        if (sessionEntry != null) {
            if (sessionGeneration >= 0L && ConfigHandler.lookupSessionStore().generation() != sessionGeneration
                || currentStore == null
                || currentStore != sessionEntry && currentStore.session() != sessionEntry.session()) {
                if (!showErrorCard(player, label, Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING), null)) {
                    closeUi(player);
                }

                return;
            }

            if (!LookupCommand.canResumeStandardLookup(player, currentStore.request())) {
                closeUiWithNoPermission(player);
                return;
            }
        } else if (request != null && !LookupCommand.canResumeStandardLookup(player, request)) {
            closeUiWithNoPermission(player);
            return;
        }

        if (!LookupBuilderUi.open(player, label, editDraft, null, backToResults)) {
            closeUi(player);
        }
    }

    private static void closeUi(Player player) {
        if (player != null && PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    private static void closeUiWithNoPermission(Player player) {
        closeUi(player);
        if (player != null) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        }
    }

    private static void openStandardPageRowsForm(
        Player player,
        String label,
        StandardLookupRequest request,
        Session sessionEntry,
        long sessionGeneration,
        int currentPage,
        int currentRows,
        Runnable cancelReopen,
        UiFilterDraft editDraft,
        String errorMessage
    ) {
        int fallbackRows = request != null
            ? LookupCommand.defaultStandardLookupRows(request.outputMode, request.filters != null ? request.filters.actions : null)
            : 4;
        int defaultRows = request != null && request.outputMode == LookupOutputMode.SUMMARY
            ? 8
            : Config.lookupRows(player != null ? player.getWorld() : null, fallbackRows);
        openPageRowsForm(
            player,
            currentPage,
            currentRows,
            defaultRows,
            cancelReopen,
            errorMessage,
            (targetPage, targetRows) -> {
                UiFilterDraft nextDraft = editDraft != null && targetRows > 0 && targetRows != currentRows
                    ? editDraft.toBuilder().rows(targetRows).build()
                    : editDraft;
                resumeStandardPage(player, label, request, sessionEntry, sessionGeneration, targetPage, targetRows, null, nextDraft);
            }
        );
    }

    private static void openInspectPageRowsForm(
        Player player, String label, int currentPage, int currentRows, long inspectGeneration, Runnable cancelReopen, String errorMessage
    ) {
        openPageRowsForm(
            player,
            currentPage,
            currentRows,
            InspectorUiSupport.inspectorRows(player != null ? player.getWorld() : null),
            cancelReopen,
            errorMessage,
            (targetPage, targetRows) -> resumeInspectPage(player, label, targetPage, targetRows, inspectGeneration)
        );
    }

    private static void openPageRowsForm(
        Player player, int currentPage, int currentRows, int defaultRows, Runnable cancelReopen, String errorMessage, LookupResultUi.PageRowsSubmit onSubmit
    ) {
        if (player != null && PaperAdapter.ADAPTER != null) {
            String pageInitial = Integer.toString(Math.max(1, currentPage));
            String rowsInitial = Integer.toString(Math.max(1, Math.min(15, currentRows > 0 ? currentRows : defaultRows)));
            UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS))
                .addInput(UiInput.text("page", Phrase.build(Phrase.UI_FIELD_PAGE), pageInitial, 140, 16))
                .addInput(UiInput.text("rows", Phrase.build(Phrase.UI_FIELD_ROWS), rowsInitial, 140, 8))
                .submitLabel(Phrase.build(Phrase.UI_ACTION_SUBMIT))
                .cancelButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
                    if (cancelReopen != null) {
                        cancelReopen.run();
                    } else {
                        PaperAdapter.ADAPTER.closeUi(p);
                    }
                })))
                .submitHandler((p, response) -> {
                    String rawPage = response.getText("page", "").trim();
                    String rawRows = response.getText("rows", "").trim();
                    int parsedPage = parsePositiveBoundedInt(rawPage, 1, Integer.MAX_VALUE);
                    int parsedRows = parsePositiveBoundedInt(rawRows, 1, 15);
                    if (parsedPage > 0 && parsedRows > 0) {
                        onSubmit.submit(parsedPage, parsedRows);
                    } else {
                        String badValue = parsedPage <= 0 ? rawPage : rawRows;
                        String err = Phrase.build(Phrase.INVALID_PARAMETER, badValue);
                        openPageRowsFormWithValues(p, rawPage, rawRows, cancelReopen, err, onSubmit);
                    }
                });
            if (errorMessage != null && !errorMessage.isEmpty()) {
                form.addIntro(UiBodyLine.of(Color.RED, LookupBuilderUi.stripCoreProtectPrefix(errorMessage)));
            }

            PaperAdapter.ADAPTER.showUiForm(player, form.build());
        }
    }

    private static void openPageRowsFormWithValues(
        Player player, String pageText, String rowsText, Runnable cancelReopen, String errorMessage, LookupResultUi.PageRowsSubmit onSubmit
    ) {
        if (player != null && PaperAdapter.ADAPTER != null) {
            UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS))
                .addIntro(UiBodyLine.of(Color.RED, LookupBuilderUi.stripCoreProtectPrefix(errorMessage)))
                .addInput(UiInput.text("page", Phrase.build(Phrase.UI_FIELD_PAGE), pageText, 140, 16))
                .addInput(UiInput.text("rows", Phrase.build(Phrase.UI_FIELD_ROWS), rowsText, 140, 8))
                .submitLabel(Phrase.build(Phrase.UI_ACTION_SUBMIT))
                .cancelButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
                    if (cancelReopen != null) {
                        cancelReopen.run();
                    } else {
                        PaperAdapter.ADAPTER.closeUi(p);
                    }
                })))
                .submitHandler((p, response) -> {
                    String rawPage = response.getText("page", "").trim();
                    String rawRows = response.getText("rows", "").trim();
                    int parsedPage = parsePositiveBoundedInt(rawPage, 1, Integer.MAX_VALUE);
                    int parsedRows = parsePositiveBoundedInt(rawRows, 1, 15);
                    if (parsedPage > 0 && parsedRows > 0) {
                        onSubmit.submit(parsedPage, parsedRows);
                    } else {
                        String badValue = parsedPage <= 0 ? rawPage : rawRows;
                        openPageRowsFormWithValues(p, rawPage, rawRows, cancelReopen, Phrase.build(Phrase.INVALID_PARAMETER, badValue), onSubmit);
                    }
                });
            PaperAdapter.ADAPTER.showUiForm(player, form.build());
        }
    }

    private static int parsePositiveBoundedInt(String raw, int min, int max) {
        if (raw != null && !raw.isEmpty() && raw.length() <= 10) {
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c < '0' || c > '9') {
                    return -1;
                }
            }

            try {
                long value = Long.parseLong(raw);
                return value >= min && value <= max ? (int)value : -1;
            } catch (NumberFormatException e) {
                return -1;
            }
        } else {
            return -1;
        }
    }

    private static UiBodyLine giveResultBanner(GiveResult result, String itemDisplayName) {
        switch (result) {
            case GIVEN:
                String safeName = itemDisplayName != null && !itemDisplayName.isEmpty() ? itemDisplayName : "item";
                return UiBodyLine.of(
                    Color.GREEN
                        + Chat.escapeComponentTags(Phrase.build(Phrase.UI_ACTION_GIVEN, Color.WHITE + Chat.escapeComponentTags(safeName) + Color.GREEN))
                );
            case INVENTORY_FULL:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.INVENTORY_FULL)));
            case INVALID_ITEM:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.INVALID_ITEM_ID)));
            case NO_PERMISSION:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.NO_PERMISSION)));
            case UNAVAILABLE:
            default:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)));
        }
    }

    private static UiFilterDraft buildEditDraft(StandardLookupRequest request, UiFilterDraft sourceDraft) {
        if (request != null) {
            UiFilterDraft reconstructed = LookupBuilderUi.draftFromRequest(request);
            UiFilterDraft.Builder merged = reconstructed.toBuilder();
            if (sourceDraft != null) {
                if (!sourceDraft.coordinates().isEmpty() && reconstructed.coordinates().isEmpty()) {
                    merged.coordinates(sourceDraft.coordinates());
                }

                if (!sourceDraft.time().isEmpty() && LookupCommand.explicitTimeFor(request) == null) {
                    merged.time(sourceDraft.time());
                }

                if (sourceDraft.rows() > 0 && reconstructed.rows() <= 0) {
                    merged.rows(sourceDraft.rows());
                }
            }

            return merged.build();
        } else {
            return sourceDraft != null ? sourceDraft : UiFilterDraft.EMPTY;
        }
    }

    public static boolean isRollbackEligible(StandardLookupRequest request) {
        if (request == null || request.origin == Origin.INSPECT) {
            return false;
        }

        if (request.filters != null && request.filters.users != null && request.filters.users.contains("#container")) {
            return false;
        }

        List<Integer> actions = request.filters != null ? request.filters.actions : Collections.emptyList();
        if (actions.isEmpty()) {
            return true;
        }

        for (Integer action : actions) {
            if (action != null && (action == 0 || action == 1 || action == 4 || action == 3 || action == 13 || action == 10)) {
                return true;
            }
        }

        return false;
    }

    static long resolveOldestResultTime(Session sessionEntry) {
        return sessionEntry != null && sessionEntry.session() != null ? Math.max(0L, sessionEntry.session().oldestResultTime()) : 0L;
    }

    public static String suggestedRollbackTime(long oldestResultTimeSeconds, long nowSeconds) {
        if (oldestResultTimeSeconds <= 0L) {
            return "";
        }

        long elapsedSeconds = Math.max(0L, nowSeconds - oldestResultTimeSeconds);
        long bufferedSeconds = elapsedSeconds + 3600L;
        long days = Math.max(1L, (bufferedSeconds + 86400L - 1L) / 86400L);
        return days + "d";
    }

    public static UiFilterDraft rollbackDraftFor(StandardLookupRequest request, UiFilterDraft editDraft) {
        return rollbackDraftFor(request, editDraft, 0L);
    }

    public static UiFilterDraft rollbackDraftFor(StandardLookupRequest request, UiFilterDraft editDraft, long oldestResultTimeSeconds) {
        UiFilterDraft base = editDraft != null ? editDraft : LookupBuilderUi.draftFromRequest(request);
        String action = base.action().trim().toLowerCase(Locale.ROOT);
        if (!ROLLBACK_BUILDER_ACTIONS.contains(action)) {
            action = "";
        }

        String time = base.time();
        if (time.isEmpty() && oldestResultTimeSeconds > 0L) {
            time = suggestedRollbackTime(oldestResultTimeSeconds, System.currentTimeMillis() / 1000L);
        }

        return base.toBuilder().time(time).action(action).filter("").viewMode("").rollbackState("").rows(0).preview(true).build();
    }

    private static UiButton menuButton(String label) {
        return UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((p, r) -> {
            if (!UiNavigation.openMenu(p, label) && PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(p);
            }
        }));
    }

    private static UiButton closeButton() {
        return UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, 150, null);
    }

    private static String safeLabel(String label) {
        return label != null && !label.trim().isEmpty() ? label.trim() : "co";
    }

    public static final class ChatLine {
        private final String message;
        private final String bypass;
        private final boolean component;

        private ChatLine(String message, String bypass, boolean component) {
            this.message = message == null ? "" : message;
            this.bypass = bypass;
            this.component = component;
        }

        public static LookupResultUi.ChatLine plain(String message) {
            return new LookupResultUi.ChatLine(message, null, false);
        }

        public static LookupResultUi.ChatLine component(String message) {
            return new LookupResultUi.ChatLine(message, null, true);
        }

        public static LookupResultUi.ChatLine component(String message, String bypass) {
            return new LookupResultUi.ChatLine(message, bypass, true);
        }

        public String message() {
            return this.message;
        }

        public String bypass() {
            return this.bypass;
        }

        public boolean isComponent() {
            return this.component;
        }

        public void send(CommandSender sender) {
            if (sender != null) {
                if (this.component) {
                    Chat.sendComponent(sender, this.message, this.bypass);
                } else {
                    Chat.sendMessage(sender, this.message);
                }
            }
        }
    }

    public static final class DetailRowSpec {
        private final String markup;
        private final String literalBypass;
        private final List<UiInlineAction> staticInlineActions;
        private final LookupResultUi.GiveItemSpec giveItemSpec;
        private final UiBodyLine subline;

        public DetailRowSpec(String markup, String literalBypass, List<UiInlineAction> staticInlineActions, LookupResultUi.GiveItemSpec giveItemSpec) {
            this(markup, literalBypass, staticInlineActions, giveItemSpec, null);
        }

        public DetailRowSpec(
            String markup, String literalBypass, List<UiInlineAction> staticInlineActions, LookupResultUi.GiveItemSpec giveItemSpec, UiBodyLine subline
        ) {
            this.markup = markup == null ? "" : markup;
            this.literalBypass = literalBypass;
            this.staticInlineActions = staticInlineActions != null && !staticInlineActions.isEmpty()
                ? List.copyOf(staticInlineActions)
                : Collections.emptyList();
            this.giveItemSpec = giveItemSpec;
            this.subline = subline;
        }

        public LookupResultUi.DetailRowSpec withSubline(UiBodyLine subline) {
            return new LookupResultUi.DetailRowSpec(this.markup, this.literalBypass, this.staticInlineActions, this.giveItemSpec, subline);
        }

        public UiBodyLine toBodyLine(Function<LookupResultUi.GiveItemSpec, UiInlineAction> giveActionFactory) {
            UiBodyLine base;
            if (this.giveItemSpec != null && giveActionFactory != null) {
                UiInlineAction giveAction = giveActionFactory.apply(this.giveItemSpec);
                if (giveAction == null) {
                    base = UiBodyLine.of(this.markup, this.literalBypass, this.staticInlineActions);
                } else {
                    List<UiInlineAction> combined = new ArrayList<>(this.staticInlineActions.size() + 1);
                    combined.addAll(this.staticInlineActions);
                    combined.add(giveAction);
                    base = UiBodyLine.of(this.markup, this.literalBypass, combined);
                }
            } else {
                base = UiBodyLine.of(this.markup, this.literalBypass, this.staticInlineActions);
            }

            return this.subline != null ? base.withSubline(this.subline) : base;
        }
    }

    public static final class GiveItemSpec {
        private final int itemId;
        private final String displayName;

        public GiveItemSpec(int itemId, String displayName) {
            this.itemId = itemId;
            this.displayName = displayName == null ? "" : displayName;
        }

        public int itemId() {
            return this.itemId;
        }

        public String displayName() {
            return this.displayName;
        }
    }

    @FunctionalInterface
    private interface PageRowsSubmit {
        void submit(int var1, int var2);
    }
}
