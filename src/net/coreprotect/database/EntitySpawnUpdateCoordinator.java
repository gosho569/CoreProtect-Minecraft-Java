package net.coreprotect.database;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.rollback.EntitySpawnRollbackHandler;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnData.Operation;
import net.coreprotect.utility.EntitySpawnSession;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Location;

public final class EntitySpawnUpdateCoordinator {
    private final Map<UUID, EntitySpawnUpdateCoordinator.LocationConfirmation> locationConfirmations = new LinkedHashMap<>();
    private final Map<UUID, Long> verificationConfirmations = new LinkedHashMap<>();
    private final Map<UUID, Long> missingRows = new LinkedHashMap<>();
    private final List<EntitySpawnData> lifecycleData = new ArrayList<>();
    private final Set<EntitySpawnData> appliedLifecycleData = new HashSet<>();
    private final Set<UUID> deferredLifecycleUuids = new HashSet<>();
    private final Map<Integer, EntitySpawnData> transitionData = new LinkedHashMap<>();
    private final Set<Integer> transitionRows = new HashSet<>();
    private final Set<Integer> permanentTransitionRows = new HashSet<>();
    private final Map<Integer, EntityContainerRollbackUpdate> combinedTransitionData = new LinkedHashMap<>();
    private final Set<Integer> combinedTransitionRows = new HashSet<>();
    private final Set<Integer> permanentCombinedTransitionRows = new HashSet<>();
    private final long trackingSession = EntitySpawnSession.current();

    public boolean begin(EntitySpawnData data) {
        Objects.requireNonNull(data, "data");
        if (isLifecycle(data)) {
            this.lifecycleData.add(data);
            if (this.dependsOnDeferredLifecycle(data)) {
                this.deferLifecycle(data);
                return false;
            }
        }

        if (isTransition(data)) {
            int trackingRowId = data.getTrackingRowId();
            this.transitionData.put(trackingRowId, data);
            this.transitionRows.remove(trackingRowId);
            this.permanentTransitionRows.remove(trackingRowId);
        }

        return true;
    }

    public void applied(EntitySpawnData data) {
        if (isLifecycle(data)) {
            this.appliedLifecycleData.add(data);
            if (data.getOperation() == Operation.REMOVED) {
                this.clearActiveConfirmations(data.getUuid());
            }
        }
    }

    public void failed(EntitySpawnData data) {
        if (isLifecycle(data) || introducesTrackedUuid(data)) {
            this.deferLifecycle(data);
        }
    }

    public boolean permanentTransitionFailed(EntitySpawnData data, Exception failure) {
        if (failure.getSuppressed().length == 0) {
            this.permanentTransitionRows.add(data.getTrackingRowId());
            return true;
        } else {
            this.failed(data);
            return false;
        }
    }

    public void beginCombined(EntityContainerRollbackUpdate update) {
        EntitySpawnData data = update.getTransition();
        int trackingRowId = data.getTrackingRowId();
        this.combinedTransitionData.put(trackingRowId, update);
        this.combinedTransitionRows.remove(trackingRowId);
        this.permanentCombinedTransitionRows.remove(trackingRowId);
    }

    public void combinedApplied(int trackingRowId) {
        this.transitionRows.remove(trackingRowId);
        this.combinedTransitionRows.add(trackingRowId);
    }

    public boolean permanentCombinedFailed(EntitySpawnData data, Exception failure) {
        this.transitionRows.remove(data.getTrackingRowId());
        if (failure.getSuppressed().length == 0) {
            this.permanentCombinedTransitionRows.add(data.getTrackingRowId());
            return true;
        } else {
            this.failed(data);
            return false;
        }
    }

    public void combinedFailed(EntitySpawnData data) {
        this.transitionRows.remove(data.getTrackingRowId());
        this.failed(data);
    }

    public void transitionApplied(int trackingRowId) {
        this.transitionRows.add(trackingRowId);
    }

    public void verificationFound(EntitySpawnData data) {
        UUID uuid = data.getUuid();
        this.missingRows.remove(uuid);
        this.verificationConfirmations.put(uuid, data.getVerificationEpoch());
    }

    public void verificationMissing(EntitySpawnData data) {
        this.entityMissing(data.getUuid(), data.getVerificationEpoch());
    }

    public void locationFound(EntitySpawnData data) {
        UUID uuid = data.getUuid();
        this.missingRows.remove(uuid);
        this.locationConfirmations.put(uuid, new EntitySpawnUpdateCoordinator.LocationConfirmation(data));
    }

    public void locationMissing(EntitySpawnData data) {
        this.entityMissing(data.getUuid(), data.getVerificationEpoch());
    }

    public void entityFound(UUID uuid) {
        this.missingRows.remove(uuid);
    }

    public void entityMissing(UUID uuid) {
        this.entityMissing(uuid, Long.MIN_VALUE);
    }

    private void entityMissing(UUID uuid, long epoch) {
        this.clearActiveConfirmations(uuid);
        this.missingRows.put(uuid, epoch);
    }

    private void clearActiveConfirmations(UUID uuid) {
        this.locationConfirmations.remove(uuid);
        this.verificationConfirmations.remove(uuid);
    }

    public void afterCommit(boolean committed) {
        List<EntitySpawnData> lifecycleRetries = new ArrayList<>();
        List<EntityContainerRollbackUpdate> combinedRetries = new ArrayList<>();
        Set<UUID> deferredUuids = new HashSet<>();

        for (EntitySpawnData data : this.lifecycleData) {
            if (!committed || !this.appliedLifecycleData.contains(data)) {
                lifecycleRetries.add(data);
                this.deferLifecycle(data);
                addDeferredUuid(data, deferredUuids);
            }
        }

        for (Entry<Integer, EntitySpawnData> transition : this.transitionData.entrySet()) {
            EntitySpawnData data = transition.getValue();
            if (!this.permanentTransitionRows.contains(transition.getKey())
                && introducesTrackedUuid(data)
                && (!committed || !this.transitionRows.contains(transition.getKey()))) {
                this.deferLifecycle(data);
                deferredUuids.add(data.getUuid());
            }
        }

        for (Entry<Integer, EntityContainerRollbackUpdate> transition : this.combinedTransitionData.entrySet()) {
            EntitySpawnData data = transition.getValue().getTransition();
            if (!this.permanentCombinedTransitionRows.contains(transition.getKey())
                && introducesTrackedUuid(data)
                && (!committed || !this.combinedTransitionRows.contains(transition.getKey()))) {
                this.deferLifecycle(data);
                deferredUuids.add(data.getUuid());
            }
        }

        try {
            if (committed) {
                this.confirmTracking(deferredUuids);
            }
        } finally {
            List<EntitySpawnData> retries = new ArrayList<>();
            List<EntitySpawnData> transitionRetries = new ArrayList<>();

            for (Entry<Integer, EntitySpawnData> transition : this.transitionData.entrySet()) {
                int trackingRowId = transition.getKey();
                EntitySpawnData data = transition.getValue();
                if (this.permanentTransitionRows.contains(trackingRowId)) {
                    this.clearTracking(data);
                    EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                } else if (committed && this.transitionRows.contains(trackingRowId)) {
                    EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                } else {
                    retries.add(data);
                    transitionRetries.add(data);
                }
            }

            Iterator var27 = this.combinedTransitionData.entrySet().iterator();

            while (true) {
                if (!var27.hasNext()) {
                    retries.addAll(lifecycleRetries);
                    EntitySpawnSession.applyCommit(this.trackingSession, () -> queueRetries(combinedRetries, retries, transitionRetries, this.trackingSession));
                    this.clearPending();
                } else {
                    Entry<Integer, EntityContainerRollbackUpdate> transition = (Entry<Integer, EntityContainerRollbackUpdate>)var27.next();
                    int trackingRowId = transition.getKey();
                    EntityContainerRollbackUpdate update = transition.getValue();
                    EntitySpawnData data = update.getTransition();
                    if (this.permanentCombinedTransitionRows.contains(trackingRowId)) {
                        this.clearTracking(data);
                        EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                    } else if (committed && this.combinedTransitionRows.contains(trackingRowId)) {
                        EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                    } else {
                        combinedRetries.add(update);
                    }
                }
            }
        }
    }

    public void afterDiscard() {
        Set<Integer> trackingRows = new HashSet<>(this.transitionData.keySet());
        trackingRows.addAll(this.combinedTransitionData.keySet());
        Map<UUID, EntitySpawnData> identityVerifications = new LinkedHashMap<>();

        for (EntitySpawnData data : this.lifecycleData) {
            if (data.getOperation() == Operation.VERIFY) {
                identityVerifications.put(data.getUuid(), data);
            }
        }

        try {
            for (Integer trackingRowId : trackingRows) {
                EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
            }
        } finally {
            this.clearPending();
            this.deferredLifecycleUuids.clear();

            for (Entry<UUID, EntitySpawnData> verification : identityVerifications.entrySet()) {
                this.runTrackingConfirmation(
                    () -> {
                        EntitySpawnData data = verification.getValue();
                        UUID trackedUuid = EntitySpawnTracking.currentTrackingUuid(data.getUuid());
                        UUID targetUuid = trackedUuid != null ? trackedUuid : data.getUuid();
                        boolean bounded = ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
                        EntitySpawnData retry = bounded
                            ? data.retryVerification(targetUuid, data.getVerificationEpoch())
                            : data.relocateVerification(targetUuid);
                        if (retry == null) {
                            EntitySpawnTracking.abandonDatabaseIdentityVerification(verification.getKey(), data.getVerificationEpoch());
                            ErrorReporter.report(
                                new IllegalStateException("Dropped entity identity verification after three retries: " + verification.getKey())
                            );
                        } else if (bounded
                            ? !EntitySpawnTracking.retryPendingDatabaseIdentityVerification(verification.getKey(), data)
                            : !EntitySpawnTracking.retryPendingDatabaseIdentityVerification(verification.getKey())) {
                            Queue.queueEntitySpawnUpdateFirst(retry);
                        }
                    }
                );
            }
        }
    }

    public void afterRetain() {
        this.clearPending();
        this.deferredLifecycleUuids.clear();
    }

    public EntitySpawnUpdateCoordinator.Checkpoint checkpoint() {
        return new EntitySpawnUpdateCoordinator.Checkpoint(this);
    }

    public void restore(EntitySpawnUpdateCoordinator.Checkpoint checkpoint) {
        Objects.requireNonNull(checkpoint, "checkpoint");
        replace(this.locationConfirmations, checkpoint.locationConfirmations);
        replace(this.verificationConfirmations, checkpoint.verificationConfirmations);
        replace(this.missingRows, checkpoint.missingRows);
        replace(this.lifecycleData, checkpoint.lifecycleData);
        replace(this.appliedLifecycleData, checkpoint.appliedLifecycleData);
        replace(this.deferredLifecycleUuids, checkpoint.deferredLifecycleUuids);
        replace(this.transitionData, checkpoint.transitionData);
        replace(this.transitionRows, checkpoint.transitionRows);
        replace(this.permanentTransitionRows, checkpoint.permanentTransitionRows);
        replace(this.combinedTransitionData, checkpoint.combinedTransitionData);
        replace(this.combinedTransitionRows, checkpoint.combinedTransitionRows);
        replace(this.permanentCombinedTransitionRows, checkpoint.permanentCombinedTransitionRows);
    }

    public void clearDeferred() {
        this.deferredLifecycleUuids.clear();
    }

    public static boolean isLifecycle(EntitySpawnData data) {
        Operation operation = data.getOperation();
        return operation == Operation.VERIFY || operation == Operation.LOCATION || operation == Operation.REMOVED || operation == Operation.REVIVED;
    }

    private static boolean isTransition(EntitySpawnData data) {
        Operation operation = data.getOperation();
        return operation == Operation.ROLLBACK
            || operation == Operation.RESTORE
            || operation == Operation.KILL_ROLLBACK
            || operation == Operation.KILL_RESTORE
            || operation == Operation.COMPOSITE_ROLLBACK
            || operation == Operation.COMPOSITE_RESTORE
            || operation == Operation.CLAIM_RELEASE;
    }

    private static boolean introducesTrackedUuid(EntitySpawnData data) {
        return data.getOperation() == Operation.RESTORE || data.getOperation() == Operation.KILL_ROLLBACK;
    }

    private boolean dependsOnDeferredLifecycle(EntitySpawnData data) {
        return this.deferredLifecycleUuids.contains(data.getUuid())
            || data.getOperation() == Operation.REVIVED && data.getPreviousUuid() != null && this.deferredLifecycleUuids.contains(data.getPreviousUuid());
    }

    private void deferLifecycle(EntitySpawnData data) {
        addDeferredUuid(data, this.deferredLifecycleUuids);
    }

    private void confirmTracking(Set<UUID> deferredUuids) {
        for (EntitySpawnUpdateCoordinator.LocationConfirmation confirmation : this.locationConfirmations.values()) {
            if (!deferredUuids.contains(confirmation.uuid)) {
                this.runTrackingConfirmation(() -> EntitySpawnTracking.confirmDatabaseLocation(confirmation.uuid, confirmation.location, confirmation.epoch));
            }
        }

        for (Entry<UUID, Long> confirmation : this.verificationConfirmations.entrySet()) {
            if (!deferredUuids.contains(confirmation.getKey())) {
                this.runTrackingConfirmation(() -> EntitySpawnTracking.confirmDatabaseVerification(confirmation.getKey(), confirmation.getValue()));
            }
        }

        for (Entry<UUID, Long> missing : this.missingRows.entrySet()) {
            if (!deferredUuids.contains(missing.getKey())) {
                this.runTrackingConfirmation(() -> {
                    if (missing.getValue() == Long.MIN_VALUE) {
                        EntitySpawnTracking.confirmDatabaseIdentityMissing(missing.getKey());
                    } else {
                        EntitySpawnTracking.confirmDatabaseIdentityMissing(missing.getKey(), missing.getValue());
                    }
                });
            }
        }
    }

    private static void queueRetries(
        List<EntityContainerRollbackUpdate> combinedRetries, List<EntitySpawnData> retries, List<EntitySpawnData> transitionRetries, long trackingSession
    ) {
        try {
            Queue.queueEntityRetriesFirst(combinedRetries, retries);
        } catch (Exception var8) {
            Exception exception = var8;

            for (EntitySpawnData data : transitionRetries) {
                cleanupFailedRetry(data, exception, trackingSession);
            }

            for (EntityContainerRollbackUpdate update : combinedRetries) {
                cleanupFailedRetry(update.getTransition(), exception, trackingSession);
            }

            ErrorReporter.report(exception);
        }
    }

    private static void cleanupFailedRetry(EntitySpawnData data, Exception failure, long trackingSession) {
        try {
            EntitySpawnRollbackHandler.releaseTrackingRow(data.getTrackingRowId());
            if (data.getUuid() != null) {
                EntitySpawnSession.applyCommit(trackingSession, () -> EntitySpawnTracking.clearTracking(data.getUuid()));
            }
        } catch (Exception cleanupException) {
            failure.addSuppressed(cleanupException);
        }
    }

    private void clearTracking(EntitySpawnData data) {
        if (data.getUuid() != null) {
            this.runTrackingConfirmation(() -> EntitySpawnTracking.clearTracking(data.getUuid()));
        }
    }

    private void clearPending() {
        this.locationConfirmations.clear();
        this.verificationConfirmations.clear();
        this.missingRows.clear();
        this.lifecycleData.clear();
        this.appliedLifecycleData.clear();
        this.transitionData.clear();
        this.transitionRows.clear();
        this.permanentTransitionRows.clear();
        this.combinedTransitionData.clear();
        this.combinedTransitionRows.clear();
        this.permanentCombinedTransitionRows.clear();
    }

    private static void addDeferredUuid(EntitySpawnData data, Set<UUID> uuids) {
        if (data.getUuid() != null) {
            uuids.add(data.getUuid());
        }

        if (data.getOperation() == Operation.REVIVED && data.getPreviousUuid() != null) {
            uuids.add(data.getPreviousUuid());
        }
    }

    private void runTrackingConfirmation(Runnable confirmation) {
        EntitySpawnSession.applyCommit(this.trackingSession, () -> {
            try {
                confirmation.run();
            } catch (Exception exception) {
                ErrorReporter.report(exception);
            }
        });
    }

    private static <K, V> void replace(Map<K, V> target, Map<K, V> source) {
        target.clear();
        target.putAll(source);
    }

    private static <E> void replace(Set<E> target, Set<E> source) {
        target.clear();
        target.addAll(source);
    }

    private static <E> void replace(List<E> target, List<E> source) {
        target.clear();
        target.addAll(source);
    }

    public static final class Checkpoint {
        private final Map<UUID, EntitySpawnUpdateCoordinator.LocationConfirmation> locationConfirmations;
        private final Map<UUID, Long> verificationConfirmations;
        private final Map<UUID, Long> missingRows;
        private final List<EntitySpawnData> lifecycleData;
        private final Set<EntitySpawnData> appliedLifecycleData;
        private final Set<UUID> deferredLifecycleUuids;
        private final Map<Integer, EntitySpawnData> transitionData;
        private final Set<Integer> transitionRows;
        private final Set<Integer> permanentTransitionRows;
        private final Map<Integer, EntityContainerRollbackUpdate> combinedTransitionData;
        private final Set<Integer> combinedTransitionRows;
        private final Set<Integer> permanentCombinedTransitionRows;

        private Checkpoint(EntitySpawnUpdateCoordinator coordinator) {
            this.locationConfirmations = new LinkedHashMap<>(coordinator.locationConfirmations);
            this.verificationConfirmations = new LinkedHashMap<>(coordinator.verificationConfirmations);
            this.missingRows = new LinkedHashMap<>(coordinator.missingRows);
            this.lifecycleData = new ArrayList<>(coordinator.lifecycleData);
            this.appliedLifecycleData = new HashSet<>(coordinator.appliedLifecycleData);
            this.deferredLifecycleUuids = new HashSet<>(coordinator.deferredLifecycleUuids);
            this.transitionData = new LinkedHashMap<>(coordinator.transitionData);
            this.transitionRows = new HashSet<>(coordinator.transitionRows);
            this.permanentTransitionRows = new HashSet<>(coordinator.permanentTransitionRows);
            this.combinedTransitionData = new LinkedHashMap<>(coordinator.combinedTransitionData);
            this.combinedTransitionRows = new HashSet<>(coordinator.combinedTransitionRows);
            this.permanentCombinedTransitionRows = new HashSet<>(coordinator.permanentCombinedTransitionRows);
        }
    }

    private static final class LocationConfirmation {
        private final UUID uuid;
        private final Location location;
        private final long epoch;

        private LocationConfirmation(EntitySpawnData data) {
            this.uuid = data.getUuid();
            this.location = data.getLocation();
            this.epoch = data.getVerificationEpoch();
        }
    }
}
