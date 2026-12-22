package net.coreprotect.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class UpdateCheckService {
    public static final String DEFAULT_UPDATE_URL = "https://update.coreprotect.net/version/";
    public static final String DEFAULT_EDGE_URL = "https://update.coreprotect.net/version-edge/";
    static final long REFRESH_INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(1L);
    private static final long ALERT_DELAY_MILLIS = TimeUnit.SECONDS.toMillis(5L);
    private static final Pattern VERSION_BASE_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)+$");
    static volatile String updateUrl = "https://update.coreprotect.net/version/";
    static volatile String updateEdgeUrl = "https://update.coreprotect.net/version-edge/";
    static volatile long alertDelayMillis = ALERT_DELAY_MILLIS;
    private static final AtomicBoolean enabled = new AtomicBoolean(false);
    private static final AtomicBoolean explicitlyDisabled = new AtomicBoolean(false);
    private static final AtomicLong EPOCH = new AtomicLong(0L);
    private static final AtomicReference<String> latestVersion = new AtomicReference<>();
    private static final AtomicReference<String> latestEdgeVersion = new AtomicReference<>();
    private static final AtomicLong lastCheckedAt = new AtomicLong(0L);
    private static final AtomicReference<UpdateCheckService.InFlightCheck> inFlight = new AtomicReference<>();
    private static final Set<CompletableFuture<Void>> scheduledTasks = ConcurrentHashMap.newKeySet();
    private static final Set<Object> alerted = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<Object, Long> pendingAlerts = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, UpdateCheckService.ScheduledAlert> scheduledAlertsByIdentity = new ConcurrentHashMap<>();
    private static volatile String currentVersion = "";

    private UpdateCheckService() {
        throw new IllegalStateException("Utility class");
    }

    public static void setEndpointsForTesting(String updateVersion, String updateEdgeVersion) {
        updateUrl = updateVersion == null ? "https://update.coreprotect.net/version/" : updateVersion;
        updateEdgeUrl = updateEdgeVersion == null ? "https://update.coreprotect.net/version-edge/" : updateEdgeVersion;
    }

    public static void resetEndpoints() {
        updateUrl = "https://update.coreprotect.net/version/";
        updateEdgeUrl = "https://update.coreprotect.net/version-edge/";
    }

    public static void configure(boolean checkUpdates, String version) {
        currentVersion = version == null ? "" : version.trim();
        if (!checkUpdates) {
            explicitlyDisabled.set(true);
            enabled.set(false);
            resetState();
        } else {
            explicitlyDisabled.set(false);
            boolean previous = enabled.get();
            EPOCH.incrementAndGet();
            if (!previous) {
                latestVersion.set(null);
                latestEdgeVersion.set(null);
                lastCheckedAt.set(0L);
            }

            cancelInFlight();
            cancelScheduledTasks();
            pendingAlerts.clear();
            enabled.set(true);
        }
    }

    public static void ensureConfigured(boolean checkUpdates, String version) {
        String normalized = version == null ? "" : version.trim();
        if (!checkUpdates) {
            configure(false, normalized);
        } else if (!enabled.get() || explicitlyDisabled.get() || !Objects.equals(currentVersion, normalized)) {
            configure(true, normalized);
        }
    }

    public static void reset() {
        explicitlyDisabled.set(true);
        enabled.set(false);
        resetState();
    }

    public static void resetForTesting() {
        reset();
        explicitlyDisabled.set(false);
        alertDelayMillis = ALERT_DELAY_MILLIS;
        resetEndpoints();
    }

    public static String latestVersion() {
        return latestVersion.get();
    }

    public static String latestEdgeVersion() {
        return latestEdgeVersion.get();
    }

    public static void runPeriodicCheck(boolean startup, BooleanSupplier aborted) {
        BooleanSupplier abortCheck = aborted != null ? aborted : () -> false;
        long capturedEpoch = EPOCH.get();
        if (!isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
            if (!currentVersion.isEmpty()) {
                CompletableFuture<Void> marker = new CompletableFuture<>();
                UpdateCheckService.InFlightCheck check = new UpdateCheckService.InFlightCheck(capturedEpoch, marker);
                boolean registered = false;
                UpdateCheckService.InFlightCheck existingCheck = null;

                while (!isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
                    UpdateCheckService.InFlightCheck existing = inFlight.get();
                    if (existing != null && existing.epoch == capturedEpoch && !existing.future.isDone()) {
                        existingCheck = existing;
                    } else {
                        if (!inFlight.compareAndSet(existing, check)) {
                            continue;
                        }

                        registered = true;
                    }

                    if (!registered) {
                        marker.complete(null);
                        if (!startup) {
                            if (existingCheck != null) {
                                while (!existingCheck.future.isDone() && !isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
                                    try {
                                        existingCheck.future.get(50L, TimeUnit.MILLISECONDS);
                                    } catch (TimeoutException var16) {
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                        break;
                                    } catch (Exception e) {
                                        break;
                                    }
                                }
                            }

                            return;
                        }
                    }

                    try {
                        performCheck(startup, capturedEpoch, abortCheck);
                    } finally {
                        marker.complete(null);
                        if (registered) {
                            inFlight.compareAndSet(check, null);
                        }
                    }

                    return;
                }

                marker.complete(null);
                return;
            }
        }
    }

    public static void refreshIfStale() {
        long capturedEpoch = EPOCH.get();
        if (enabled.get()) {
            if (isStale()) {
                requestAsyncCheck(capturedEpoch);
            }
        }
    }

    public static void clearConnection(Player player) {
        if (player != null) {
            UpdateCheckService.ConnectionKey key = new UpdateCheckService.ConnectionKey(player);
            alerted.remove(key);
            pendingAlerts.remove(key);
            UpdateCheckService.ScheduledAlert scheduled = scheduledAlertsByIdentity.remove(key);
            if (scheduled != null) {
                scheduled.cancel();
            }
        }
    }

    public static void clearAlerts() {
        alerted.clear();
        pendingAlerts.clear();
        List<UpdateCheckService.ScheduledAlert> snapshot = new ArrayList<>(scheduledAlertsByIdentity.values());
        scheduledAlertsByIdentity.clear();

        for (UpdateCheckService.ScheduledAlert alert : snapshot) {
            alert.cancel();
        }
    }

    public static void notifyOnCommand(CommandSender user, String knownLatest, String knownEdge, boolean communityEdition, Runnable onAlertRecorded) {
        notifyOnCommand(user, knownLatest, knownEdge, communityEdition, onAlertRecorded, null);
    }

    public static void notifyOnCommand(
        CommandSender user, String knownLatest, String knownEdge, boolean communityEdition, Runnable onAlertRecorded, Runnable onAlertCleared
    ) {
        if (user != null && user.isOp() && !explicitlyDisabled.get()) {
            long capturedEpoch = EPOCH.get();
            Object identity = alertIdentity(user);
            if (knownLatest == null && (knownEdge == null || communityEdition)) {
                if (enabled.get() && isStale()) {
                    while (capturedEpoch == EPOCH.get() && enabled.get()) {
                        Long existingEpoch = pendingAlerts.putIfAbsent(identity, capturedEpoch);
                        if (existingEpoch != null) {
                            if (existingEpoch >= capturedEpoch) {
                                return;
                            }

                            if (!pendingAlerts.replace(identity, existingEpoch, capturedEpoch)) {
                                continue;
                            }
                        }

                        if (capturedEpoch == EPOCH.get() && enabled.get()) {
                            requestAsyncCheck(capturedEpoch).whenComplete((ignored, error) -> {
                                if (pendingAlerts.remove(identity, capturedEpoch) && capturedEpoch == EPOCH.get()) {
                                    if (error == null && enabled.get() && !explicitlyDisabled.get()) {
                                        if (isSenderConnected(user)) {
                                            String latest = latestVersion.get();
                                            String edge = latestEdgeVersion.get();
                                            boolean isCe = VersionUtils.isCommunityEdition();
                                            if (latest != null || edge != null && !isCe) {
                                                if (alerted.add(identity)) {
                                                    if (onAlertRecorded != null) {
                                                        onAlertRecorded.run();
                                                    }

                                                    scheduleAlert(user, latest, edge, isCe, capturedEpoch, identity, onAlertCleared);
                                                }
                                            }
                                        }
                                    }
                                }
                            });
                            return;
                        }

                        pendingAlerts.remove(identity, capturedEpoch);
                        return;
                    }

                    return;
                }
            } else {
                if (alerted.add(identity)) {
                    if (onAlertRecorded != null) {
                        onAlertRecorded.run();
                    }

                    scheduleAlert(user, knownLatest, knownEdge, communityEdition, capturedEpoch, identity, onAlertCleared);
                }
            }
        }
    }

    public static String parseRemoteVersion(String response) {
        if (response == null) {
            return null;
        }

        String trimmed = response.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        if (trimmed.startsWith("v") || trimmed.startsWith("V")) {
            trimmed = trimmed.substring(1).trim();
        }

        int dashIndex = trimmed.indexOf(45);
        int plusIndex = trimmed.indexOf(43);
        int cutIndex = -1;
        if (dashIndex >= 0 && plusIndex >= 0) {
            cutIndex = Math.min(dashIndex, plusIndex);
        } else if (dashIndex >= 0) {
            cutIndex = dashIndex;
        } else if (plusIndex >= 0) {
            cutIndex = plusIndex;
        }

        if (cutIndex >= 0) {
            String suffix = trimmed.substring(cutIndex + 1);

            for (int i = 0; i < suffix.length(); i++) {
                char c = suffix.charAt(i);
                if (Character.isWhitespace(c) || c == '<' || c == '>') {
                    return null;
                }
            }

            trimmed = trimmed.substring(0, cutIndex).trim();
        }

        return !VERSION_BASE_PATTERN.matcher(trimmed).matches() ? null : trimmed;
    }

    private static boolean isStale() {
        long checkedAt = lastCheckedAt.get();
        return checkedAt == 0L || System.currentTimeMillis() - checkedAt >= REFRESH_INTERVAL_MILLIS;
    }

    private static CompletableFuture<Void> requestAsyncCheck(long capturedEpoch) {
        if (capturedEpoch == EPOCH.get() && enabled.get()) {
            String version = currentVersion;
            if (version.isEmpty()) {
                return CompletableFuture.completedFuture(null);
            }

            while (capturedEpoch == EPOCH.get() && enabled.get()) {
                UpdateCheckService.InFlightCheck existing = inFlight.get();
                if (existing != null && existing.epoch == capturedEpoch && !existing.future.isDone()) {
                    return existing.future;
                }

                CompletableFuture<Void> placeholder = new CompletableFuture<>();
                UpdateCheckService.InFlightCheck next = new UpdateCheckService.InFlightCheck(capturedEpoch, placeholder);
                if (inFlight.compareAndSet(existing, next)) {
                    if (capturedEpoch == EPOCH.get() && enabled.get()) {
                        CompletableFuture.runAsync(() -> {
                            try {
                                performCheck(false, capturedEpoch, () -> capturedEpoch != EPOCH.get() || !enabled.get());
                                placeholder.complete(null);
                            } catch (Throwable t) {
                                placeholder.completeExceptionally(t);
                            } finally {
                                inFlight.compareAndSet(next, null);
                            }
                        });
                        return placeholder;
                    }

                    inFlight.compareAndSet(next, null);
                    placeholder.cancel(false);
                    return placeholder;
                }
            }

            return CompletableFuture.completedFuture(null);
        } else {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static void performCheck(boolean startup, long capturedEpoch, BooleanSupplier abortCheck) {
        String version = currentVersion;
        if (!version.isEmpty() && !isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
            String userAgent = "CoreProtect/v" + version + " (by Intelli)";
            UpdateCheckService.FetchOutcome releaseOutcome = fetchChannelUpdate(updateUrl, userAgent, version, abortCheck);
            if (!isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
                UpdateCheckService.FetchOutcome edgeOutcome = fetchChannelUpdate(updateEdgeUrl, userAgent, version, abortCheck);
                if (!isAborted(abortCheck) && capturedEpoch == EPOCH.get() && enabled.get()) {
                    if (releaseOutcome.kind == UpdateCheckService.OutcomeKind.UPDATE_AVAILABLE) {
                        latestVersion.set(releaseOutcome.version);
                        if (startup) {
                            Chat.console("--------------------");
                            Chat.console(Phrase.build(Phrase.VERSION_NOTICE, releaseOutcome.version));
                            Chat.console(Phrase.build(Phrase.LINK_DOWNLOAD, "www.coreprotect.net/download/"));
                            Chat.console("--------------------");
                        }
                    } else if (releaseOutcome.kind == UpdateCheckService.OutcomeKind.UP_TO_DATE) {
                        latestVersion.set(null);
                    }

                    if (edgeOutcome.kind == UpdateCheckService.OutcomeKind.UPDATE_AVAILABLE) {
                        latestEdgeVersion.set(edgeOutcome.version);
                    } else if (edgeOutcome.kind == UpdateCheckService.OutcomeKind.UP_TO_DATE) {
                        latestEdgeVersion.set(null);
                    }

                    if (releaseOutcome.kind != UpdateCheckService.OutcomeKind.TRANSIENT_FAILURE
                        || edgeOutcome.kind != UpdateCheckService.OutcomeKind.TRANSIENT_FAILURE) {
                        lastCheckedAt.set(System.currentTimeMillis());
                    }
                }
            }
        }
    }

    private static UpdateCheckService.FetchOutcome fetchChannelUpdate(String endpointUrl, String userAgent, String version, BooleanSupplier abortCheck) {
        try {
            HttpRequestClient.HttpResult result = HttpRequestClient.execute(endpointUrl, "GET", userAgent, null, null, false, abortCheck);
            if (result.status() == 200) {
                String remoteVersion = parseRemoteVersion(result.body());
                if (remoteVersion != null) {
                    return VersionUtils.newVersion(version, remoteVersion)
                        ? UpdateCheckService.FetchOutcome.update(remoteVersion)
                        : UpdateCheckService.FetchOutcome.upToDate();
                }
            }
        } catch (Exception var6) {
        }

        return UpdateCheckService.FetchOutcome.transientFailure();
    }

    private static void scheduleAlert(
        CommandSender user, String knownLatest, String knownEdge, boolean communityEdition, long capturedEpoch, Object identity, Runnable onAlertCleared
    ) {
        if (capturedEpoch == EPOCH.get() && !explicitlyDisabled.get()) {
            AtomicBoolean delivered = new AtomicBoolean(false);
            UpdateCheckService.ScheduledAlert alert = new UpdateCheckService.ScheduledAlert(identity, capturedEpoch, delivered, onAlertCleared);
            UpdateCheckService.ScheduledAlert previous = scheduledAlertsByIdentity.put(identity, alert);
            if (previous != null) {
                previous.cancel();
            }

            Executor delayedExecutor = CompletableFuture.delayedExecutor(Math.max(0L, alertDelayMillis), TimeUnit.MILLISECONDS);
            CompletableFuture<Void> task = CompletableFuture.runAsync(
                () -> dispatchAlert(user, knownLatest, knownEdge, communityEdition, capturedEpoch, identity, alert), delayedExecutor
            );
            alert.future = task;
            scheduledTasks.add(task);
            task.whenComplete((ignored, error) -> {
                scheduledTasks.remove(task);
                scheduledAlertsByIdentity.remove(identity, alert);
                if (!delivered.get() && (capturedEpoch != EPOCH.get() || explicitlyDisabled.get() || alert.cancelled.get())) {
                    alert.notifyClearedOnce();
                }
            });
            if (capturedEpoch != EPOCH.get() || explicitlyDisabled.get() || alert.cancelled.get()) {
                scheduledTasks.remove(task);
                scheduledAlertsByIdentity.remove(identity, alert);
                alert.cancel();
                alert.notifyClearedOnce();
            }
        } else {
            clearAlertEntry(identity, onAlertCleared);
        }
    }

    private static void dispatchAlert(
        CommandSender user,
        String knownLatest,
        String knownEdge,
        boolean communityEdition,
        long capturedEpoch,
        Object identity,
        UpdateCheckService.ScheduledAlert alert
    ) {
        if (capturedEpoch == EPOCH.get() && !explicitlyDisabled.get() && !alert.cancelled.get() && isAlertActive(user, identity)) {
            Runnable sendTask = () -> sendAlert(user, knownLatest, knownEdge, communityEdition, capturedEpoch, identity, alert);
            CoreProtect plugin = CoreProtect.getInstance();
            if (plugin != null && safeIsPluginEnabled(plugin) && plugin.getServer() != null) {
                if (ConfigHandler.isFolia && user instanceof Player && PaperAdapter.ADAPTER != null) {
                    boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(plugin, (Player)user, sendTask, () -> alert.notifyClearedOnce(), 0L);
                    if (!scheduled) {
                        alert.notifyClearedOnce();
                    }

                    return;
                }

                if (ConfigHandler.isFolia || plugin.getServer().getScheduler() != null) {
                    Scheduler.scheduleSyncDelayedTask(plugin, sendTask, 0);
                    return;
                }
            }

            sendTask.run();
        } else {
            alert.notifyClearedOnce();
        }
    }

    private static void sendAlert(
        CommandSender user,
        String knownLatest,
        String knownEdge,
        boolean communityEdition,
        long capturedEpoch,
        Object identity,
        UpdateCheckService.ScheduledAlert alert
    ) {
        if (capturedEpoch == EPOCH.get() && !explicitlyDisabled.get() && !alert.cancelled.get() && isAlertActive(user, identity)) {
            if (knownLatest != null || knownEdge != null && !communityEdition) {
                alert.delivered.set(true);
                scheduledAlertsByIdentity.remove(identity, alert);

                try {
                    Chat.sendMessage(
                        user,
                        Color.WHITE
                            + "----- "
                            + Color.DARK_AQUA
                            + Phrase.build(Phrase.UPDATE_HEADER, "CoreProtect" + (communityEdition ? " Community Edition" : ""))
                            + Color.WHITE
                            + " -----"
                    );
                    if (knownLatest != null) {
                        Chat.sendMessage(user, Color.DARK_AQUA + Phrase.build(Phrase.UPDATE_NOTICE, Color.WHITE, "CoreProtect CE v" + knownLatest));
                        Chat.sendLink(
                            user, Color.DARK_AQUA, Phrase.LINK_DOWNLOAD, Color.WHITE, "www.coreprotect.net/download/", "https://www.coreprotect.net/download/"
                        );
                    } else {
                        Chat.sendMessage(user, Color.DARK_AQUA + Phrase.build(Phrase.UPDATE_NOTICE, Color.WHITE, "CoreProtect v" + knownEdge));
                        Chat.sendLink(
                            user, Color.DARK_AQUA, Phrase.LINK_DOWNLOAD, Color.WHITE, "www.coreprotect.net/latest/", "https://www.coreprotect.net/latest/"
                        );
                    }
                } catch (Exception e) {
                    ErrorReporter.report(e);
                }
            } else {
                alert.notifyClearedOnce();
            }
        } else {
            alert.notifyClearedOnce();
        }
    }

    private static boolean safeIsPluginEnabled(CoreProtect plugin) {
        try {
            return plugin.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isAlertActive(CommandSender user, Object identity) {
        return !alerted.contains(identity) ? false : isSenderConnected(user);
    }

    private static boolean isSenderConnected(CommandSender user) {
        return user instanceof Player ? ((Player)user).isOnline() : true;
    }

    private static void clearAlertEntry(Object identity, Runnable onAlertCleared) {
        alerted.remove(identity);
        if (onAlertCleared != null) {
            onAlertCleared.run();
        }
    }

    private static void resetState() {
        EPOCH.incrementAndGet();
        latestVersion.set(null);
        latestEdgeVersion.set(null);
        lastCheckedAt.set(0L);
        cancelInFlight();
        cancelScheduledTasks();
        clearAlerts();
    }

    private static void cancelInFlight() {
        UpdateCheckService.InFlightCheck stale = inFlight.getAndSet(null);
        if (stale != null && !stale.future.isDone()) {
            stale.future.cancel(true);
        }
    }

    private static void cancelScheduledTasks() {
        List<UpdateCheckService.ScheduledAlert> alerts = new ArrayList<>(scheduledAlertsByIdentity.values());
        scheduledAlertsByIdentity.clear();

        for (UpdateCheckService.ScheduledAlert alert : alerts) {
            alert.cancel();
        }

        for (CompletableFuture<Void> task : new ArrayList<>(scheduledTasks)) {
            task.cancel(false);
        }

        scheduledTasks.clear();
    }

    private static Object alertIdentity(CommandSender user) {
        if (user instanceof Player) {
            return new UpdateCheckService.ConnectionKey((Player)user);
        }

        String name = user.getName();
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    private static boolean isAborted(BooleanSupplier abortCheck) {
        return abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private static final class ConnectionKey {
        private final Player player;

        private ConnectionKey(Player player) {
            this.player = player;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            } else {
                return !(obj instanceof UpdateCheckService.ConnectionKey) ? false : this.player == ((UpdateCheckService.ConnectionKey)obj).player;
            }
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this.player);
        }
    }

    private static final class FetchOutcome {
        private final UpdateCheckService.OutcomeKind kind;
        private final String version;

        private FetchOutcome(UpdateCheckService.OutcomeKind kind, String version) {
            this.kind = kind;
            this.version = version;
        }

        private static UpdateCheckService.FetchOutcome update(String version) {
            return new UpdateCheckService.FetchOutcome(UpdateCheckService.OutcomeKind.UPDATE_AVAILABLE, version);
        }

        private static UpdateCheckService.FetchOutcome upToDate() {
            return new UpdateCheckService.FetchOutcome(UpdateCheckService.OutcomeKind.UP_TO_DATE, null);
        }

        private static UpdateCheckService.FetchOutcome transientFailure() {
            return new UpdateCheckService.FetchOutcome(UpdateCheckService.OutcomeKind.TRANSIENT_FAILURE, null);
        }
    }

    private static final class InFlightCheck {
        private final long epoch;
        private final CompletableFuture<Void> future;

        private InFlightCheck(long epoch, CompletableFuture<Void> future) {
            this.epoch = epoch;
            this.future = future;
        }
    }

    private enum OutcomeKind {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        TRANSIENT_FAILURE;
    }

    private static final class ScheduledAlert {
        private final Object identity;
        private final long epoch;
        private final AtomicBoolean delivered;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean cleared = new AtomicBoolean(false);
        private final Runnable onAlertCleared;
        private volatile CompletableFuture<Void> future;

        private ScheduledAlert(Object identity, long epoch, AtomicBoolean delivered, Runnable onAlertCleared) {
            this.identity = identity;
            this.epoch = epoch;
            this.delivered = delivered;
            this.onAlertCleared = onAlertCleared;
        }

        private void notifyClearedOnce() {
            if (this.cleared.compareAndSet(false, true)) {
                UpdateCheckService.clearAlertEntry(this.identity, this.onAlertCleared);
            }
        }

        private void cancel() {
            this.cancelled.set(true);
            if (!this.delivered.get()) {
                this.notifyClearedOnce();
            }

            CompletableFuture<Void> current = this.future;
            if (current != null) {
                current.cancel(false);
            }
        }
    }
}
