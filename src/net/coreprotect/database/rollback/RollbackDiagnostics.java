package net.coreprotect.database.rollback;

import java.util.concurrent.atomic.AtomicBoolean;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;
import org.bukkit.Location;
import org.bukkit.World;

public final class RollbackDiagnostics {
    private final String actor;
    private final String operation;
    private final AtomicBoolean reported = new AtomicBoolean();

    public RollbackDiagnostics(String actor, int rollbackType, int preview) {
        this(actor, resolveOperation(rollbackType, preview));
    }

    public RollbackDiagnostics(String actor, String operation) {
        this.actor = actor != null && !actor.isEmpty() ? actor : "#server";
        this.operation = operation != null && !operation.isEmpty() ? operation : "rollback";
    }

    public boolean report(String reason, Throwable failure) {
        return this.report(reason, (String)null, failure);
    }

    public boolean report(String reason, String worldName, Throwable failure) {
        StringBuilder details = new StringBuilder("user: ").append(this.actor).append(", operation: ").append(this.operation);
        if (worldName != null && !worldName.isEmpty()) {
            details.append(", location: ").append(worldName);
        }

        return this.reportDetails(reason, details.toString(), failure);
    }

    public boolean report(String reason, Location location, Throwable failure) {
        return location == null
            ? this.report(reason, (String)null, failure)
            : this.report(reason, location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ(), failure);
    }

    public boolean report(String reason, World world, Integer x, Integer y, Integer z, Throwable failure) {
        StringBuilder details = new StringBuilder("user: ").append(this.actor).append(", operation: ").append(this.operation);
        if (world != null || x != null && y != null && z != null) {
            String worldName = world != null && world.getName() != null ? world.getName() : "unknown";
            details.append(", location: ").append(worldName);
            if (x != null && y != null && z != null) {
                details.append(' ').append(x).append(' ').append(y).append(' ').append(z);
            }
        }

        return this.reportDetails(reason, details.toString(), failure);
    }

    boolean reportDetails(String reason, String details, Throwable failure) {
        if (!this.reported.compareAndSet(false, true)) {
            return false;
        }

        String safeReason = reason != null && !reason.isEmpty() ? reason : "Rollback or restore failed";
        String safeDetails = details != null && !details.isEmpty() ? details : "user: " + this.actor + ", operation: " + this.operation;
        Chat.console("Rollback or restore failed: " + safeReason + " (" + safeDetails + ").");
        if (failure != null) {
            ErrorReporter.report(failure);
        }

        return true;
    }

    public boolean hasReported() {
        return this.reported.get();
    }

    public String actor() {
        return this.actor;
    }

    public String operation() {
        return this.operation;
    }

    private static String resolveOperation(int rollbackType, int preview) {
        if (preview == 2) {
            return "preview-cancel";
        } else if (preview > 0) {
            return "preview";
        } else {
            return rollbackType == 1 ? "restore" : "rollback";
        }
    }
}
