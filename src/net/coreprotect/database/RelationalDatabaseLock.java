package net.coreprotect.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Throwables;

public final class RelationalDatabaseLock implements AutoCloseable {
    public static final int INACTIVE = 0;
    public static final int ACTIVE = 1;
    public static final int MIGRATION_INCOMPLETE = 2;
    public static final long EXPIRY_SECONDS = 15L;
    public static final long REFRESH_SECONDS = 4L;
    private static final long STARTUP_WAIT_NANOS = TimeUnit.SECONDS.toNanos(16L);
    private static final long STARTUP_RETRY_NANOS = TimeUnit.SECONDS.toNanos(1L);
    private final RelationalDatabaseLock.ConnectionFactory factory;
    private final String updateSql;
    private final Runnable onLockLost;
    private final LongSupplier epochSeconds;
    private final ScheduledExecutorService heartbeat;
    private final boolean pooledConnection;
    private final BooleanSupplier connectionBusyCheck;
    private final BooleanSupplier sqliteBusyDeferral;
    private final Object pooledUpdateLock = new Object();
    private Connection connection;
    private volatile boolean owned;
    private volatile boolean closed;
    private volatile long ownedTime;
    private volatile int ownedStatus = 1;
    private volatile SQLException refreshFailure;
    private volatile int activeInProcessWork;
    private volatile boolean busyDeferred;
    private boolean lockLostNotified;

    private RelationalDatabaseLock(
        RelationalDatabaseLock.ConnectionFactory factory,
        Connection connection,
        String updateSql,
        long ownedTime,
        Runnable onLockLost,
        LongSupplier epochSeconds,
        long refreshMillis,
        boolean pooledConnection,
        BooleanSupplier connectionBusyCheck,
        BooleanSupplier sqliteBusyDeferral
    ) {
        this.factory = factory;
        this.connection = connection;
        this.updateSql = updateSql;
        this.ownedTime = ownedTime;
        this.owned = true;
        this.onLockLost = onLockLost;
        this.epochSeconds = epochSeconds;
        this.pooledConnection = pooledConnection;
        this.connectionBusyCheck = connectionBusyCheck;
        this.sqliteBusyDeferral = sqliteBusyDeferral;
        this.heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "CoreProtect-Database-Lease");
            thread.setDaemon(true);
            return thread;
        });
        if (refreshMillis > 0L) {
            this.heartbeat.scheduleWithFixedDelay(this::heartbeat, refreshMillis, refreshMillis, TimeUnit.MILLISECONDS);
        }
    }

    public static RelationalDatabaseLock claim(
        RelationalDatabaseLock.ConnectionFactory factory, String prefix, boolean enabled, Long retainedTime, boolean wait, Runnable onLockLost
    ) throws SQLException {
        return claim(factory, prefix, enabled, retainedTime, wait, onLockLost, false, null, null);
    }

    static RelationalDatabaseLock claim(
        RelationalDatabaseLock.ConnectionFactory factory,
        String prefix,
        boolean enabled,
        Long retainedTime,
        boolean wait,
        Runnable onLockLost,
        boolean pooledConnection,
        BooleanSupplier connectionBusyCheck,
        BooleanSupplier sqliteBusyDeferral
    ) throws SQLException {
        return claim(
            factory,
            prefix,
            enabled,
            retainedTime,
            wait,
            onLockLost,
            () -> System.currentTimeMillis() / 1000L,
            STARTUP_WAIT_NANOS,
            STARTUP_RETRY_NANOS,
            4000L,
            pooledConnection,
            connectionBusyCheck,
            sqliteBusyDeferral
        );
    }

    static RelationalDatabaseLock claim(
        RelationalDatabaseLock.ConnectionFactory factory,
        String prefix,
        boolean enabled,
        Long retainedTime,
        boolean wait,
        Runnable onLockLost,
        LongSupplier epochSeconds,
        long waitNanos,
        long retryNanos,
        long refreshMillis
    ) throws SQLException {
        return claim(factory, prefix, enabled, retainedTime, wait, onLockLost, epochSeconds, waitNanos, retryNanos, refreshMillis, false, null, null);
    }

    static RelationalDatabaseLock claim(
        RelationalDatabaseLock.ConnectionFactory factory,
        String prefix,
        boolean enabled,
        Long retainedTime,
        boolean wait,
        Runnable onLockLost,
        LongSupplier epochSeconds,
        long waitNanos,
        long retryNanos,
        long refreshMillis,
        boolean pooledConnection,
        BooleanSupplier connectionBusyCheck,
        BooleanSupplier sqliteBusyDeferral
    ) throws SQLException {
        Connection initialConnection = factory.open();
        if (initialConnection == null) {
            return null;
        }

        String table = (prefix == null ? "" : prefix) + "database_lock";
        String updateSql = "UPDATE " + table + " SET status=?,time=? WHERE rowid=1";
        if (!enabled) {
            try {
                Integer status = readStatus(initialConnection, table);
                if (status != null && status == 2) {
                    throw new RelationalDatabaseLock.DatabaseMigrationIncompleteException();
                } else {
                    return null;
                }
            } finally {
                closeQuietly(initialConnection, null);
            }
        } else {
            boolean acquired = false;

            try {
                String claimSql = updateSql + " AND (status=? OR (status=? AND " + (retainedTime == null ? "time<?" : "(time<? OR time=?)") + "))";
                long deadline = System.nanoTime() + Math.max(0L, waitNanos);
                boolean reportedWait = false;

                while (true) {
                    long now = epochSeconds.getAsLong();

                    boolean claimed;
                    try (PreparedStatement statement = initialConnection.prepareStatement(claimSql)) {
                        statement.setInt(1, 1);
                        statement.setLong(2, now);
                        statement.setInt(3, 0);
                        statement.setInt(4, 1);
                        statement.setLong(5, now - 15L);
                        if (retainedTime != null) {
                            statement.setLong(6, retainedTime);
                        }

                        claimed = statement.executeUpdate() == 1;
                    }

                    if (claimed) {
                        Process.lastLockUpdate = (int)now;
                        if (pooledConnection) {
                            closeQuietly(initialConnection, null);
                            acquired = true;
                        }

                        RelationalDatabaseLock lock = new RelationalDatabaseLock(
                            factory,
                            pooledConnection ? null : initialConnection,
                            updateSql,
                            now,
                            onLockLost,
                            epochSeconds,
                            refreshMillis,
                            pooledConnection,
                            connectionBusyCheck,
                            sqliteBusyDeferral
                        );
                        acquired = true;
                        return lock;
                    }

                    Integer status = readStatus(initialConnection, table);
                    if (status != null && status == 2) {
                        throw new RelationalDatabaseLock.DatabaseMigrationIncompleteException();
                    }

                    if (status == null) {
                        throw new RelationalDatabaseLock.DatabaseLockMissingRowException("The selected CoreProtect database is missing its database lock row.");
                    }

                    if (status != 1 && status != 0) {
                        throw new SQLException("The selected CoreProtect database has an invalid database lock row.");
                    }

                    long remaining = deadline - System.nanoTime();
                    if (!wait || remaining <= 0L) {
                        if (wait) {
                            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_2));
                            Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_3));
                            Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_4));
                        }

                        throw new RelationalDatabaseLock.DatabaseLockClaimException(
                            status,
                            status == 1
                                ? "The selected CoreProtect database is locked by another instance."
                                : "Unable to acquire the CoreProtect database lock"
                        );
                    }

                    if (!reportedWait) {
                        Chat.sendConsoleMessage("[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_1));
                        reportedWait = true;
                    }

                    long sleepNanos = retryNanos > 0L ? Math.min(remaining, retryNanos) : remaining;

                    try {
                        TimeUnit.NANOSECONDS.sleep(sleepNanos);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("Interrupted while waiting for the CoreProtect database lock", exception);
                    }
                }
            } finally {
                if (!acquired) {
                    closeQuietly(initialConnection, null);
                }
            }
        }
    }

    public boolean isPooledConnection() {
        return this.pooledConnection;
    }

    public boolean isOwned() {
        return !this.closed
            && this.owned
            && (this.activeInProcessWork > 0 || this.busyDeferred || this.isConnectionBusyLocked() || this.epochSeconds.getAsLong() - this.ownedTime <= 15L);
    }

    public long ownedTime() {
        return this.ownedTime;
    }

    public void requireCurrent() {
        if (!this.isOwned()) {
            throw new RelationalDatabaseLock.DatabaseLockOwnershipException(this.refreshFailure);
        }
    }

    public RelationalDatabaseLock.LeaseScope beginInProcessWork() {
        RelationalDatabaseLock.LeaseScope scope = this.tryBeginInProcessWork();
        if (scope != null) {
            return scope;
        }

        boolean notifyLost;
        SQLException failureCause;
        synchronized (this) {
            notifyLost = this.markLostLocked();
            failureCause = this.refreshFailure;
        }

        this.notifyLockLost(notifyLost);
        throw ownershipLostException(failureCause);
    }

    RelationalDatabaseLock.LeaseScope tryBeginInProcessWork() {
        synchronized (this) {
            long now = this.epochSeconds.getAsLong();
            if (!this.closed && this.owned && (this.activeInProcessWork != 0 || this.busyDeferred || this.isConnectionBusyLocked() || !this.isExpired(now))) {
                this.activeInProcessWork++;
                return new RelationalDatabaseLock.LeaseScope();
            } else {
                return null;
            }
        }
    }

    public long prepareCommitRenewal(Connection target) throws SQLException {
        if (target == null) {
            throw new IllegalArgumentException("Commit connection cannot be null");
        }

        boolean notifyLost = false;
        SQLException failureCause = null;
        synchronized (this) {
            long now = this.epochSeconds.getAsLong();
            if (!this.closed && this.owned && (this.activeInProcessWork != 0 || this.busyDeferred || this.isConnectionBusyLocked() || !this.isExpired(now))) {
                int updated = this.executeOwnedUpdate(target, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
                if (updated == 1) {
                    return now;
                }

                notifyLost = this.markLostLocked();
            } else {
                notifyLost = this.markLostLocked();
                failureCause = this.refreshFailure;
            }
        }

        this.notifyLockLost(notifyLost);
        throw ownershipLostException(failureCause);
    }

    public void completeCommitRenewal(long renewedTime) {
        synchronized (this) {
            if (!this.closed && this.owned && renewedTime >= this.ownedTime) {
                this.ownedTime = renewedTime;
                this.refreshFailure = null;
                this.busyDeferred = false;
                Process.lastLockUpdate = (int)renewedTime;
            }
        }
    }

    public void renewOnConnection(Connection target) {
        if (target == null) {
            this.revalidate();
        } else {
            boolean notifyLost = false;
            boolean failed = false;
            SQLException failureCause = null;
            synchronized (this) {
                long now = this.epochSeconds.getAsLong();
                if (!this.closed && this.owned && (this.activeInProcessWork != 0 || this.busyDeferred || this.isConnectionBusyLocked() || !this.isExpired(now))
                    )
                 {
                    try {
                        int updated = this.executeOwnedUpdate(target, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
                        if (updated == 1) {
                            this.ownedTime = now;
                            this.refreshFailure = null;
                            this.busyDeferred = false;
                            Process.lastLockUpdate = (int)now;
                        } else {
                            notifyLost = this.markLostLocked();
                            failed = true;
                            failureCause = this.refreshFailure;
                        }
                    } catch (SQLException exception) {
                        this.refreshFailure = exception;
                        failureCause = exception;
                        if (Process.isSqliteBusy(exception) && this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean()) {
                            this.busyDeferred = true;
                        } else {
                            failed = true;
                            if (this.isExpired(this.epochSeconds.getAsLong())) {
                                this.busyDeferred = false;
                                notifyLost = this.markLostLocked();
                            }
                        }
                    }
                } else {
                    notifyLost = this.markLostLocked();
                    failed = true;
                    failureCause = this.refreshFailure;
                }
            }

            this.notifyLockLost(notifyLost);
            if (failed) {
                throw ownershipLostException(failureCause);
            }
        }
    }

    public void revalidate() {
        if (this.pooledConnection) {
            this.revalidatePooled();
        } else {
            boolean notifyLost = false;
            boolean failed = false;
            SQLException failureCause = null;
            synchronized (this) {
                long now = this.epochSeconds.getAsLong();
                if (!this.closed && this.owned && (this.busyDeferred || !this.isExpired(now))) {
                    try {
                        int updated = this.executeRevalidateUpdateWithRetry(now);
                        if (updated == 1) {
                            long renewedTime = this.epochSeconds.getAsLong();
                            this.ownedTime = now;
                            this.refreshFailure = null;
                            this.busyDeferred = false;
                            Process.lastLockUpdate = (int)now;
                            if (this.isExpired(renewedTime)) {
                                notifyLost = this.markLostLocked();
                                failed = true;
                            }
                        } else {
                            notifyLost = this.markLostLocked();
                            failed = true;
                            failureCause = this.refreshFailure;
                        }
                    } catch (SQLException exception) {
                        this.refreshFailure = exception;
                        failureCause = exception;
                        if (Process.isSqliteBusy(exception) && this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean()) {
                            this.busyDeferred = true;
                        } else {
                            failed = true;
                            if (this.isExpired(this.epochSeconds.getAsLong())) {
                                this.busyDeferred = false;
                                notifyLost = this.markLostLocked();
                            }
                        }
                    }
                } else {
                    notifyLost = this.markLostLocked();
                    failed = true;
                    failureCause = this.refreshFailure;
                }
            }

            this.notifyLockLost(notifyLost);
            if (failed) {
                throw ownershipLostException(failureCause);
            }
        }
    }

    public <T> T runSqliteSchemaChange(Connection schemaConnection, RelationalDatabaseLock.SchemaChangeWork<T> work) throws SQLException {
        Objects.requireNonNull(work, "work");
        if (schemaConnection == null) {
            throw new IllegalArgumentException("SQLite schema connection cannot be null");
        }

        if (schemaConnection.isReadOnly()) {
            throw new IllegalArgumentException("SQLite schema connection cannot be read-only");
        }

        if (!schemaConnection.getAutoCommit()) {
            throw new IllegalStateException("SQLite schema changes must own their transaction");
        }

        boolean notifyLost = false;

        Object var15;
        try {
            synchronized (this) {
                long now = this.epochSeconds.getAsLong();
                if (this.closed || !this.owned || this.isExpired(now)) {
                    notifyLost = this.markLostLocked();
                    throw ownershipLostException(this.refreshFailure);
                }

                long expectedTime = this.ownedTime;
                int expectedStatus = this.ownedStatus;
                boolean restoreAutoCommit = false;
                Throwable primaryFailure = null;

                try {
                    schemaConnection.setAutoCommit(false);
                    restoreAutoCommit = true;
                    if (this.isExpired(this.epochSeconds.getAsLong())
                        || this.executeOwnedUpdate(schemaConnection, expectedStatus, expectedTime, expectedStatus, expectedTime) != 1
                        || this.isExpired(this.epochSeconds.getAsLong())) {
                        notifyLost = this.markLostLocked();
                        throw ownershipLostException(this.refreshFailure);
                    }

                    T result = work.execute(schemaConnection);
                    long renewedTime = this.epochSeconds.getAsLong();
                    if (this.executeOwnedUpdate(schemaConnection, expectedStatus, renewedTime, expectedStatus, expectedTime) != 1) {
                        notifyLost = this.markLostLocked();
                        throw ownershipLostException(null);
                    }

                    schemaConnection.commit();
                    this.ownedTime = renewedTime;
                    this.refreshFailure = null;
                    Process.lastLockUpdate = (int)renewedTime;
                    var15 = result;
                } catch (Throwable failure) {
                    primaryFailure = failure;

                    try {
                        schemaConnection.rollback();
                    } catch (Throwable rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }

                    if (failure instanceof SQLException) {
                        throw (SQLException)failure;
                    }

                    if (failure instanceof RuntimeException) {
                        throw (RuntimeException)failure;
                    }

                    if (failure instanceof Error) {
                        throw (Error)failure;
                    }

                    throw new SQLException("SQLite schema change failed", failure);
                } finally {
                    if (restoreAutoCommit) {
                        try {
                            schemaConnection.setAutoCommit(true);
                        } catch (Throwable restoreFailure) {
                            if (primaryFailure == null) {
                                if (restoreFailure instanceof SQLException) {
                                    throw (SQLException)restoreFailure;
                                }

                                if (restoreFailure instanceof RuntimeException) {
                                    throw (RuntimeException)restoreFailure;
                                }

                                if (restoreFailure instanceof Error) {
                                    throw (Error)restoreFailure;
                                }

                                throw new SQLException("Unable to restore auto-commit after SQLite schema change", restoreFailure);
                            }

                            primaryFailure.addSuppressed(restoreFailure);
                        }
                    }
                }
            }
        } finally {
            this.notifyLockLost(notifyLost);
        }

        return (T)var15;
    }

    private int executeRevalidateUpdateWithRetry(long now) throws SQLException {
        if (this.connection == null) {
            this.openLeaseConnection();
        }

        try {
            return this.executeOwnedUpdate(this.connection, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
        } catch (SQLException exception) {
            if (!isConnectionError(exception)) {
                throw exception;
            }

            Connection broken = this.connection;
            this.connection = null;
            closeQuietly(broken, exception);
            if (this.factory == null) {
                throw exception;
            }

            try {
                this.openLeaseConnection();
                return this.executeOwnedUpdate(this.connection, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
            } catch (SQLException retryException) {
                retryException.addSuppressed(exception);
                if (isConnectionError(retryException)) {
                    Connection retryBroken = this.connection;
                    this.connection = null;
                    closeQuietly(retryBroken, retryException);
                }

                throw retryException;
            }
        }
    }

    private void openLeaseConnection() throws SQLException {
        if (this.factory == null) {
            throw new SQLException("Unable to reopen the CoreProtect database lock connection");
        }

        this.connection = this.factory.open();
        if (this.connection == null) {
            throw new SQLException("Unable to reopen the CoreProtect database lock connection");
        }
    }

    private void endInProcessWork(Connection idleConnection) {
        boolean notifyLost = false;
        boolean needsPooledRenew = false;
        long pooledNow = 0L;
        int pooledStatus = 0;
        long pooledExpectedTime = 0L;
        synchronized (this) {
            this.activeInProcessWork = Math.max(0, this.activeInProcessWork - 1);
            if (this.activeInProcessWork > 0 || this.closed || !this.owned) {
                return;
            }

            long now = this.epochSeconds.getAsLong();
            if (!this.busyDeferred && !this.isExpired(now)) {
                return;
            }

            if (isUsableIdleConnection(idleConnection)) {
                try {
                    int updated = this.executeOwnedUpdate(idleConnection, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
                    if (updated == 1) {
                        this.ownedTime = now;
                        this.refreshFailure = null;
                        this.busyDeferred = false;
                        Process.lastLockUpdate = (int)now;
                    } else {
                        notifyLost = this.markLostLocked();
                    }
                } catch (SQLException exception) {
                    this.refreshFailure = exception;
                    if (Process.isSqliteBusy(exception) && this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean()) {
                        this.busyDeferred = true;
                    } else if (this.pooledConnection && this.isConnectionBusyLocked()) {
                        this.busyDeferred = true;
                    } else if (this.isExpired(this.epochSeconds.getAsLong()) && !this.isConnectionBusyLocked()) {
                        this.busyDeferred = false;
                        notifyLost = this.markLostLocked();
                    }
                }
            } else if (!this.pooledConnection) {
                try {
                    int updated = this.executeRevalidateUpdateWithRetry(now);
                    if (updated == 1) {
                        this.ownedTime = now;
                        this.refreshFailure = null;
                        this.busyDeferred = false;
                        Process.lastLockUpdate = (int)now;
                    } else {
                        notifyLost = this.markLostLocked();
                    }
                } catch (SQLException exception) {
                    this.refreshFailure = exception;
                    if (Process.isSqliteBusy(exception) && this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean()) {
                        this.busyDeferred = true;
                    } else if (this.isExpired(this.epochSeconds.getAsLong())) {
                        this.busyDeferred = false;
                        notifyLost = this.markLostLocked();
                    }
                }
            } else if (!this.isConnectionBusyLocked()) {
                needsPooledRenew = true;
                pooledNow = now;
                pooledStatus = this.ownedStatus;
                pooledExpectedTime = this.ownedTime;
            } else {
                this.busyDeferred = true;
            }
        }

        if (needsPooledRenew) {
            RelationalDatabaseLock.PooledUpdateOutcome outcome = this.executePooledUpdateOutsideMonitor(pooledNow, pooledStatus, pooledExpectedTime, false);
            notifyLost = outcome.notifyLost;
        }

        this.notifyLockLost(notifyLost);
    }

    private void revalidatePooled() {
        int expectedStatus = 0;
        long expectedTime = 0L;
        boolean notifyLost = false;
        SQLException failureCause = null;
        boolean failedPreCheck = false;
        long now;
        synchronized (this) {
            now = this.epochSeconds.getAsLong();
            if (!this.closed && this.owned && (this.busyDeferred || this.isConnectionBusyLocked() || !this.isExpired(now))) {
                expectedStatus = this.ownedStatus;
                expectedTime = this.ownedTime;
            } else {
                notifyLost = this.markLostLocked();
                failureCause = this.refreshFailure;
                failedPreCheck = true;
            }
        }

        if (failedPreCheck) {
            this.notifyLockLost(notifyLost);
            throw ownershipLostException(failureCause);
        }

        RelationalDatabaseLock.PooledUpdateOutcome outcome = this.executePooledUpdateOutsideMonitor(now, expectedStatus, expectedTime, true);
        this.notifyLockLost(outcome.notifyLost);
        if (outcome.failed) {
            throw ownershipLostException(outcome.failureCause);
        }
    }

    private RelationalDatabaseLock.PooledUpdateOutcome executePooledUpdateOutsideMonitor(
        long now, int expectedStatus, long expectedTime, boolean failOnException
    ) {
        synchronized (this.pooledUpdateLock) {
            synchronized (this) {
                if (this.closed || !this.owned) {
                    return new RelationalDatabaseLock.PooledUpdateOutcome(false, failOnException, this.refreshFailure);
                }

                long currentNow = this.epochSeconds.getAsLong();
                if (this.ownedTime != expectedTime) {
                    if (!this.busyDeferred && !this.isExpired(currentNow)) {
                        return new RelationalDatabaseLock.PooledUpdateOutcome(false, false, null);
                    }

                    expectedTime = this.ownedTime;
                    expectedStatus = this.ownedStatus;
                }

                now = Math.max(now, currentNow);
            }

            int updated = 0;
            SQLException failure = null;
            Connection temp = null;

            RelationalDatabaseLock.PooledUpdateOutcome busyNow;
            try {
                try {
                    temp = this.factory != null ? this.factory.open() : null;
                    if (temp == null) {
                        throw new SQLException("Unable to open pooled database lock connection");
                    }

                    now = Math.max(now, this.epochSeconds.getAsLong());
                    updated = this.executeOwnedUpdate(temp, expectedStatus, now, expectedStatus, expectedTime);
                } catch (SQLException exception) {
                    failure = exception;
                }

                synchronized (this) {
                    if (!this.owned) {
                        return new RelationalDatabaseLock.PooledUpdateOutcome(false, failOnException, this.refreshFailure);
                    }

                    if (this.ownedTime != expectedTime) {
                        return new RelationalDatabaseLock.PooledUpdateOutcome(false, false, null);
                    }

                    if (updated != 1) {
                        if (this.closed) {
                            return new RelationalDatabaseLock.PooledUpdateOutcome(false, failOnException, this.refreshFailure);
                        }

                        if (this.activeInProcessWork > 0) {
                            return new RelationalDatabaseLock.PooledUpdateOutcome(false, false, null);
                        }

                        if (failure == null) {
                            return new RelationalDatabaseLock.PooledUpdateOutcome(this.markLostLocked(), true, this.refreshFailure);
                        }

                        this.refreshFailure = failure;
                        boolean busyNowx = this.isConnectionBusyLocked();
                        boolean expiredNow = this.isExpired(this.epochSeconds.getAsLong());
                        if (!expiredNow || busyNowx) {
                            if (busyNowx) {
                                this.busyDeferred = true;
                            }

                            return new RelationalDatabaseLock.PooledUpdateOutcome(false, failOnException, failure);
                        }

                        this.busyDeferred = false;
                        return new RelationalDatabaseLock.PooledUpdateOutcome(this.markLostLocked(), failOnException, failure);
                    }

                    this.ownedTime = now;
                    this.refreshFailure = null;
                    this.busyDeferred = false;
                    Process.lastLockUpdate = (int)now;
                    if (this.closed || this.activeInProcessWork > 0) {
                        return new RelationalDatabaseLock.PooledUpdateOutcome(false, false, null);
                    }

                    if (!failOnException || !this.isExpired(this.epochSeconds.getAsLong())) {
                        return new RelationalDatabaseLock.PooledUpdateOutcome(false, false, null);
                    }

                    busyNow = new RelationalDatabaseLock.PooledUpdateOutcome(this.markLostLocked(), true, null);
                }
            } finally {
                closeQuietly(temp, null);
            }

            return busyNow;
        }
    }

    private boolean isConnectionBusyLocked() {
        return this.connectionBusyCheck != null && this.connectionBusyCheck.getAsBoolean();
    }

    private static boolean isUsableIdleConnection(Connection idleConnection) {
        if (idleConnection == null) {
            return false;
        }

        try {
            return !idleConnection.isClosed() && idleConnection.getAutoCommit();
        } catch (SQLException ignored) {
            return false;
        }
    }

    private boolean isExpired(long now) {
        return now - this.ownedTime > 15L;
    }

    private boolean markLostLocked() {
        if (this.closed) {
            return false;
        } else {
            this.owned = false;
            this.heartbeat.shutdown();
            if (!this.lockLostNotified) {
                this.lockLostNotified = true;
                return true;
            } else {
                return false;
            }
        }
    }

    private void notifyLockLost(boolean notifyLost) {
        if (notifyLost && this.onLockLost != null) {
            this.onLockLost.run();
        }
    }

    private static RelationalDatabaseLock.DatabaseLockOwnershipException ownershipLostException(SQLException cause) {
        return cause != null
            ? new RelationalDatabaseLock.DatabaseLockOwnershipException(cause)
            : new RelationalDatabaseLock.DatabaseLockOwnershipException("The CoreProtect database lock lease is no longer owned");
    }

    void heartbeat() {
        if (this.pooledConnection) {
            boolean notifyLost = false;
            long now;
            int expectedStatus;
            long expectedTime;
            synchronized (this) {
                if (this.closed || !this.owned || this.activeInProcessWork > 0) {
                    return;
                }

                if (this.isConnectionBusyLocked()) {
                    this.busyDeferred = true;
                    return;
                }

                now = this.epochSeconds.getAsLong();
                if (!this.busyDeferred && this.isExpired(now)) {
                    notifyLost = this.markLostLocked();
                    expectedStatus = 0;
                    expectedTime = 0L;
                } else {
                    expectedStatus = this.ownedStatus;
                    expectedTime = this.ownedTime;
                }
            }

            if (notifyLost) {
                this.notifyLockLost(true);
            } else {
                RelationalDatabaseLock.PooledUpdateOutcome outcome = this.executePooledUpdateOutsideMonitor(now, expectedStatus, expectedTime, false);
                this.notifyLockLost(outcome.notifyLost);
            }
        } else {
            boolean notifyLost = false;
            synchronized (this) {
                if (this.closed || !this.owned || this.activeInProcessWork > 0) {
                    return;
                }

                boolean sqliteBusyActive = this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean();
                if (this.busyDeferred && sqliteBusyActive) {
                    return;
                }

                long now = this.epochSeconds.getAsLong();
                if (!this.busyDeferred && !sqliteBusyActive && this.isExpired(now)) {
                    notifyLost = this.markLostLocked();
                } else {
                    try {
                        if (this.connection == null) {
                            this.connection = this.factory.open();
                            if (this.connection == null) {
                                throw new SQLException("Unable to reopen the CoreProtect database lock connection");
                            }
                        }

                        int updated = this.executeOwnedUpdate(this.connection, this.ownedStatus, now, this.ownedStatus, this.ownedTime);
                        if (updated == 1) {
                            this.ownedTime = now;
                            this.refreshFailure = null;
                            this.busyDeferred = false;
                            Process.lastLockUpdate = (int)now;
                        } else {
                            notifyLost = this.markLostLocked();
                        }
                    } catch (SQLException exception) {
                        this.refreshFailure = exception;
                        if (isConnectionError(exception)) {
                            Connection broken = this.connection;
                            this.connection = null;
                            closeQuietly(broken, exception);
                        }

                        if (Process.isSqliteBusy(exception) && this.sqliteBusyDeferral != null && this.sqliteBusyDeferral.getAsBoolean()) {
                            this.busyDeferred = true;
                        } else if (this.epochSeconds.getAsLong() - this.ownedTime > 15L) {
                            this.busyDeferred = false;
                            notifyLost = this.markLostLocked();
                        }
                    }
                }
            }

            this.notifyLockLost(notifyLost);
        }
    }

    public void close(boolean releaseOwnership) throws SQLException {
        Connection connectionToClose;
        boolean shouldRelease;
        long expectedTime;
        int expectedStatus;
        synchronized (this) {
            if (this.closed) {
                return;
            }

            shouldRelease = releaseOwnership && this.ownedStatus == 1 && (this.pooledConnection ? this.owned : this.isOwned());
            expectedTime = this.ownedTime;
            expectedStatus = this.ownedStatus;
            this.closed = true;
            this.lockLostNotified = true;
            if (!this.pooledConnection || !shouldRelease) {
                this.owned = false;
            }

            this.heartbeat.shutdown();
            connectionToClose = this.connection;
            this.connection = null;
        }

        if (this.pooledConnection) {
            closeQuietly(connectionToClose, null);
            if (shouldRelease) {
                synchronized (this.pooledUpdateLock) {
                    synchronized (this) {
                        expectedStatus = this.ownedStatus;
                        expectedTime = this.ownedTime;
                        this.owned = false;
                    }

                    Connection closeable = this.factory != null ? this.factory.open() : null;
                    if (closeable != null) {
                        try (Connection target = closeable) {
                            this.executeOwnedUpdate(target, 0, this.epochSeconds.getAsLong(), expectedStatus, expectedTime);
                        }
                    }
                }
            }
        } else {
            Connection target = connectionToClose != null ? connectionToClose : (shouldRelease ? this.factory.open() : null);
            if (target != null) {
                try (Connection closeable = target) {
                    if (shouldRelease) {
                        this.executeOwnedUpdate(closeable, 0, this.epochSeconds.getAsLong(), expectedStatus, expectedTime);
                    }
                }
            }
        }
    }

    @Override
    public void close() throws SQLException {
        this.close(true);
    }

    private int executeOwnedUpdate(Connection target, int nextStatus, long nextTime, int expectedStatus, long expectedTime) throws SQLException {
        try (PreparedStatement statement = target.prepareStatement(this.updateSql + " AND status=? AND time=?")) {
            statement.setInt(1, nextStatus);
            statement.setLong(2, nextTime);
            statement.setInt(3, expectedStatus);
            statement.setLong(4, expectedTime);
            return statement.executeUpdate();
        }
    }

    private static Integer readStatus(Connection connection, String table) throws SQLException {
        try (
            PreparedStatement statement = connection.prepareStatement("SELECT status FROM " + table + " WHERE rowid=1");
            ResultSet resultSet = statement.executeQuery();
        ) {
            if (resultSet.next()) {
                int value = resultSet.getInt(1);
                return resultSet.wasNull() ? null : value;
            } else {
                return null;
            }
        }
    }

    private static boolean isConnectionError(SQLException root) {
        return Throwables.anyMatch(root, current -> {
            if (!(current instanceof SQLException)) {
                return false;
            }

            String state = ((SQLException)current).getSQLState();
            return state != null && state.startsWith("08");
        });
    }

    private static void closeQuietly(Connection connection, Throwable primaryFailure) {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(closeFailure);
                }
            }
        }
    }

    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    public static final class DatabaseLockClaimException extends SQLException {
        private static final long serialVersionUID = 1L;
        private final int currentStatus;

        public DatabaseLockClaimException(int currentStatus, String message) {
            super(message);
            this.currentStatus = currentStatus;
        }

        public int getCurrentStatus() {
            return this.currentStatus;
        }
    }

    public static final class DatabaseLockMissingRowException extends SQLException {
        private static final long serialVersionUID = 1L;

        public DatabaseLockMissingRowException(String message) {
            super(message);
        }
    }

    public static final class DatabaseLockOwnershipException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        public DatabaseLockOwnershipException(String message) {
            super(message);
        }

        public DatabaseLockOwnershipException(Throwable cause) {
            super("The CoreProtect database lock lease is no longer owned", cause);
        }
    }

    public static final class DatabaseMigrationIncompleteException extends SQLException {
        private static final long serialVersionUID = 1L;

        public DatabaseMigrationIncompleteException() {
            super("The selected CoreProtect database contains an incomplete CoreProtect migration and cannot be activated.");
        }

        public DatabaseMigrationIncompleteException(String message) {
            super(message);
        }
    }

    public final class LeaseScope implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean(false);

        @Override
        public void close() {
            this.close(null);
        }

        public void close(Connection idleConnection) {
            if (this.released.compareAndSet(false, true)) {
                RelationalDatabaseLock.this.endInProcessWork(idleConnection);
            }
        }
    }

    private static final class PooledUpdateOutcome {
        private final boolean notifyLost;
        private final boolean failed;
        private final SQLException failureCause;

        private PooledUpdateOutcome(boolean notifyLost, boolean failed, SQLException failureCause) {
            this.notifyLost = notifyLost;
            this.failed = failed;
            this.failureCause = failureCause;
        }
    }

    @FunctionalInterface
    public interface SchemaChangeWork<T> {
        T execute(Connection var1) throws SQLException;
    }
}
