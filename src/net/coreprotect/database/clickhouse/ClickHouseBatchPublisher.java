package net.coreprotect.database.clickhouse;

import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLNonTransientException;
import java.util.Objects;
import java.util.Map.Entry;
import java.util.function.Supplier;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.shaded.clickhouse.client.api.ServerException;
import net.coreprotect.utility.Throwables;

final class ClickHouseBatchPublisher {
    private static final long MAX_INSERT_ROWS = 1000000L;
    static final int MAX_PUBLICATION_ATTEMPTS = 3;
    static final int MAX_RECONCILIATION_ATTEMPTS = 3;
    private static final long RETRY_DELAY_MILLIS = 100L;
    private static final int MEMORY_LIMIT_EXCEEDED = 241;
    private static final int NOT_ENOUGH_SPACE = 243;
    private static final int TOO_MANY_PARTS = 252;
    private static final int ACCESS_DENIED = 497;
    private final ClickHouseJdbc jdbc;
    private final ClickHouseNativeClient nativeClient;
    private final ClickHouseWriterRegistration writerRegistration;
    private final String eventTable;
    private final String receiptTable;

    ClickHouseBatchPublisher(
        ClickHouseJdbc jdbc, ClickHouseNativeClient nativeClient, ClickHouseWriterRegistration writerRegistration, String database, String prefix
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.nativeClient = Objects.requireNonNull(nativeClient, "nativeClient");
        this.writerRegistration = Objects.requireNonNull(writerRegistration, "writerRegistration");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        this.eventTable = ClickHouseIdentifiers.qualified(database, validatedPrefix, "event_data");
        this.receiptTable = ClickHouseIdentifiers.qualified(database, validatedPrefix, "publication_receipt");
    }

    ClickHouseBatchReceipt publish(ClickHouseWriteBatch batch) throws SQLException {
        Objects.requireNonNull(batch, "batch");
        ClickHouseBatchReceipt receipt = batch.seal();
        if (batch.isPublished()) {
            return receipt;
        }

        if (receipt.getRowCount() == 0) {
            batch.markPublished();
            return receipt;
        }

        if (receipt.getRowCount() > 1000000L) {
            throw new SQLDataException("ClickHouse batches cannot exceed 1000000 data rows");
        }

        for (Entry<Integer, Integer> partition : receipt.getPartitionRowCounts().entrySet()) {
            if (partition.getValue().intValue() >= 1000000L) {
                throw new SQLDataException("ClickHouse batch partition " + partition.getKey() + " cannot exceed 999999 data rows");
            }

            if (!batch.isPartitionPublished(partition.getKey())) {
                this.publishPartition(batch, receipt, partition.getKey(), partition.getValue());
            }
        }

        batch.markPublished();
        return receipt;
    }

    private void publishPartition(ClickHouseWriteBatch batch, ClickHouseBatchReceipt receipt, int partitionId, int expectedRowCount) throws SQLException {
        String operation = "ClickHouse batch partition " + partitionId;
        SQLException failure = null;
        boolean checkAttempted = batch.isPartitionAttempted(partitionId);
        int attempt = 1;

        while (true) {
            requirePublicationAllowed("publishing " + operation, failure);
            this.writerRegistration.verifyWriteOwnership();
            if (checkAttempted) {
                ClickHouseBatchPublisher.ReceiptStatus status = readStatus(operation, () -> this.readReceiptStatus(batch.getIdentity(), partitionId));
                if (status.matches(receipt, expectedRowCount)) {
                    batch.markPartitionPublished(partitionId);
                    return;
                }

                if (!status.isEmpty()) {
                    throw conflict(receipt, partitionId);
                }

                if (!batch.isPartitionConfirmed(partitionId)) {
                    this.requireCommittedData(batch.getIdentity(), partitionId, expectedRowCount);
                    batch.markPartitionConfirmed(partitionId);
                }

                checkAttempted = false;
            }

            boolean firstDataAttempt = !batch.hasAttemptedPublication() && !batch.isPartitionConfirmed(partitionId);

            try {
                if (!batch.isPartitionConfirmed(partitionId)) {
                    InputStream rows = batch.openRows(partitionId);
                    batch.markPartitionAttempted(partitionId);
                    this.nativeClient.insert(this.eventTable, ClickHouseSchema.EVENT_COLUMNS, rows, batch.getIdentity(), "records_" + partitionId);
                    batch.markPartitionConfirmed(partitionId);
                }

                this.writeReceipt(batch.getIdentity(), partitionId, expectedRowCount);
                batch.markPartitionPublished(partitionId);
                return;
            } catch (ClickHouseWriterRegistration.OwnershipException | ClickHouseCatalogLock.OwnershipException exception) {
                throw exception;
            } catch (SQLException exception) {
                failure = exception;

                ClickHouseBatchPublisher.ReceiptStatus status;
                try {
                    status = readStatus(operation, () -> this.readReceiptStatus(batch.getIdentity(), partitionId));
                } catch (SQLException reconciliationFailure) {
                    if (reconciliationFailure != exception) {
                        reconciliationFailure.addSuppressed(exception);
                    }

                    throw reconciliationFailure;
                }

                if (status.matches(receipt, expectedRowCount)) {
                    batch.markPartitionPublished(partitionId);
                    return;
                }

                if (!status.isEmpty()) {
                    SQLException conflictFailure = conflict(receipt, partitionId);
                    conflictFailure.addSuppressed(exception);
                    throw conflictFailure;
                }

                if (attempt >= 3 || isPermanent(exception)) {
                    if (firstDataAttempt && isServerAccessDenied(exception)) {
                        batch.markPublicationDefinitelyRejected();
                    }

                    throw new SQLException(operation + " remained incomplete after " + attempt + " publication attempts", exception);
                }

                requirePublicationAllowed("republishing " + operation, exception);
                if (!batch.isPartitionConfirmed(partitionId)) {
                    try {
                        this.requireCommittedData(batch.getIdentity(), partitionId, expectedRowCount);
                    } catch (SQLException committedDataFailure) {
                        if (committedDataFailure != exception) {
                            committedDataFailure.addSuppressed(exception);
                        }

                        throw committedDataFailure;
                    }

                    batch.markPartitionConfirmed(partitionId);
                }

                pauseBeforeRetry(attempt, "republishing " + operation);
                attempt++;
            }
        }
    }

    static void publishWithRetry(
        String operation, ClickHouseBatchPublisher.Insert insert, ClickHouseBatchPublisher.ReceiptReader receipt, Supplier<SQLException> conflict
    ) throws SQLException {
        SQLException publicationFailure = null;
        int attempt = 1;

        while (true) {
            requirePublicationAllowed("publishing " + operation, publicationFailure);

            try {
                insert.execute();
                return;
            } catch (ClickHouseWriterRegistration.OwnershipException | ClickHouseCatalogLock.OwnershipException exception) {
                throw exception;
            } catch (SQLException exception) {
                publicationFailure = exception;

                ClickHouseBatchPublisher.Reconciliation status;
                try {
                    status = readStatus(operation, receipt::read);
                } catch (SQLException reconciliationFailure) {
                    if (reconciliationFailure != exception) {
                        reconciliationFailure.addSuppressed(exception);
                    }

                    throw reconciliationFailure;
                }

                if (status == ClickHouseBatchPublisher.Reconciliation.COMPLETE) {
                    return;
                }

                if (status == ClickHouseBatchPublisher.Reconciliation.CONFLICT) {
                    SQLException conflictFailure = conflict.get();
                    conflictFailure.addSuppressed(exception);
                    throw conflictFailure;
                }

                if (attempt >= 3 || isPermanent(exception)) {
                    String message = operation + " remained incomplete after " + attempt + " publication attempts";
                    if (attempt == 1 && isServerAccessDenied(exception)) {
                        throw new ClickHouseBatchPublisher.DefiniteRejectionException(message, exception);
                    }

                    throw new SQLException(message, exception);
                }

                requirePublicationAllowed("republishing " + operation, exception);
                pauseBeforeRetry(attempt, "republishing " + operation);
                attempt++;
            }
        }
    }

    private static <T> T readStatus(String operation, ClickHouseBatchPublisher.StatusReader<T> receipt) throws SQLException {
        SQLException failure = null;
        int attempt = 1;

        while (true) {
            if (attempt > 1) {
                requirePublicationAllowed("reconciling " + operation, failure);
            } else if (Thread.currentThread().isInterrupted()) {
                throw interrupted("reconciling " + operation, failure);
            }

            try {
                return receipt.read();
            } catch (ClickHouseWriterRegistration.OwnershipException | ClickHouseCatalogLock.OwnershipException exception) {
                throw exception;
            } catch (SQLException exception) {
                failure = exception;
                if (attempt >= 3 || isPermanent(exception)) {
                    throw new SQLException(operation + " status remained unavailable after " + attempt + " attempts", exception);
                }

                requirePublicationAllowed("reconciling " + operation, exception);
                pauseBeforeRetry(attempt, "reconciling " + operation);
                attempt++;
            }
        }
    }

    private static void requirePublicationAllowed(String operation, SQLException failure) throws SQLException {
        if (Thread.currentThread().isInterrupted()) {
            throw interrupted(operation, failure);
        } else if (Consumer.isConsumerThread() && (Consumer.isDatabaseReloadPaused() || Consumer.isPersistenceHalted() || Consumer.isShutdownDrainStopped())) {
            throw new SQLException("ClickHouse consumer persistence stopped while " + operation, failure);
        }
    }

    private void requireCommittedData(ClickHouseBatchIdentity identity, int partitionId, int expectedRows) throws SQLException {
        String batchId = identity.getBatchId().toString();
        long sequence = identity.getBatchSequence();
        String markerPredicate = "family='_batch_receipt' AND lookup_kind=0 AND wid=? AND x=0 AND z=0 AND time=0 AND rowid=? AND amount=? AND batch_id=toUUID(?)";
        String sql = "SELECT count(),uniqExact(batch_ordinal),countIf("
            + markerPredicate
            + "),countIf(NOT (("
            + markerPredicate
            + ") OR (lookup_kind=0 AND family!='_batch_receipt' AND batch_id=toUUID(?)) OR (lookup_kind IN(1,2) AND family IN('block','container','entity_container','item','entity_interaction') AND batch_id=toUUID(?)))) FROM "
            + this.eventTable
            + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) AND batch_sequence=? AND _partition_id=?";

        try (
            Connection connection = this.jdbc.openConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            statement.setInt(1, partitionId);
            statement.setLong(2, sequence);
            statement.setInt(3, expectedRows);
            statement.setString(4, batchId);
            statement.setInt(5, partitionId);
            statement.setLong(6, sequence);
            statement.setInt(7, expectedRows);
            statement.setString(8, batchId);
            statement.setString(9, batchId);
            statement.setString(10, batchId);
            statement.setString(11, identity.getDatasetId().toString());
            statement.setString(12, identity.getProducerId().toString());
            statement.setLong(13, sequence);
            statement.setString(14, Integer.toString(partitionId));

            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("ClickHouse did not return partition reconciliation data");
                }

                long totalRows = result.getLong(1);
                if (totalRows == 0L) {
                    throw new SQLException(
                        "ClickHouse batch partition has no surviving commit evidence; refusing to replay an ambiguous insert for sequence " + sequence
                    );
                }

                long uniqueOrdinals = result.getLong(2);
                long matchingMarkers = result.getLong(3);
                long unexpectedRows = result.getLong(4);
                long nonMarkerRows = totalRows - matchingMarkers;
                if (matchingMarkers != 1L || uniqueOrdinals != totalRows || unexpectedRows != 0L || nonMarkerRows > expectedRows) {
                    throw new SQLException("ClickHouse batch partition contains partial or conflicting data for sequence " + sequence);
                }
            }
        }
    }

    private void writeReceipt(ClickHouseBatchIdentity identity, int partitionId, int rowCount) throws SQLException {
        String sql = "INSERT INTO " + this.receiptTable + " (dataset_id,producer_id,batch_sequence,batch_id,partition_id,row_count) VALUES (?,?,?,?,?,?)";

        try (Connection connection = this.jdbc.openConnection()) {
            this.writerRegistration.verifyWriteOwnership(connection);

            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, identity.getDatasetId());
                statement.setObject(2, identity.getProducerId());
                statement.setLong(3, identity.getBatchSequence());
                statement.setObject(4, identity.getBatchId());
                statement.setInt(5, partitionId);
                statement.setInt(6, rowCount);
                statement.executeUpdate();
            }
        }
    }

    private ClickHouseBatchPublisher.ReceiptStatus readReceiptStatus(ClickHouseBatchIdentity identity, int partitionId) throws SQLException {
        String sql = "SELECT toString(batch_id),row_count FROM "
            + this.receiptTable
            + " WHERE dataset_id=? AND producer_id=? AND batch_sequence=? AND partition_id=? GROUP BY batch_id,row_count LIMIT 2";

        try (
            Connection connection = this.jdbc.openConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            statement.setObject(1, identity.getDatasetId());
            statement.setObject(2, identity.getProducerId());
            statement.setLong(3, identity.getBatchSequence());
            statement.setInt(4, partitionId);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return ClickHouseBatchPublisher.ReceiptStatus.EMPTY;
                }

                ClickHouseBatchPublisher.ReceiptStatus status = new ClickHouseBatchPublisher.ReceiptStatus(resultSet.getString(1), resultSet.getInt(2), false);
                return resultSet.next() ? ClickHouseBatchPublisher.ReceiptStatus.CONFLICTING : status;
            }
        }
    }

    private static SQLException conflict(ClickHouseBatchReceipt receipt, int partitionId) {
        return new SQLException("ClickHouse batch receipt is conflicting for batch sequence " + receipt.getBatchSequence() + " partition " + partitionId);
    }

    private static SQLException interrupted(String operation, SQLException failure) {
        InterruptedException interruption = new InterruptedException("Interrupted while " + operation);
        SQLException exception = new SQLException(interruption.getMessage(), interruption);
        if (failure != null) {
            exception.addSuppressed(failure);
        }

        return exception;
    }

    private static void pauseBeforeRetry(int attempt, String operation) throws SQLException {
        try {
            Thread.sleep(100L * attempt);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while " + operation, exception);
        }
    }

    private static boolean isPermanent(SQLException failure) {
        return Throwables.anyMatch(
            failure,
            cause -> {
                if (cause instanceof SQLNonTransientException && !(cause instanceof SQLNonTransientConnectionException)) {
                    return true;
                }

                if (cause instanceof SQLException) {
                    String state = ((SQLException)cause).getSQLState();
                    if (state != null && (state.startsWith("22") || state.startsWith("23") || state.startsWith("28") || state.startsWith("42"))) {
                        return true;
                    }
                }

                int code = cause instanceof ServerException
                    ? ((ServerException)cause).getCode()
                    : (cause instanceof SQLException ? ((SQLException)cause).getErrorCode() : 0);
                return code == 241 || code == 243 || code == 252 || code == 497;
            }
        );
    }

    private static boolean isServerAccessDenied(SQLException failure) {
        return Throwables.anyMatch(failure, cause -> cause instanceof ServerException && ((ServerException)cause).getCode() == 497);
    }

    private static final class DefiniteRejectionException extends SQLException {
        private static final long serialVersionUID = 1L;

        private DefiniteRejectionException(String message, SQLException cause) {
            super(message, cause);
        }
    }

    @FunctionalInterface
    interface Insert {
        void execute() throws SQLException;
    }

    @FunctionalInterface
    interface ReceiptReader {
        ClickHouseBatchPublisher.Reconciliation read() throws SQLException;
    }

    private static final class ReceiptStatus {
        private static final ClickHouseBatchPublisher.ReceiptStatus EMPTY = new ClickHouseBatchPublisher.ReceiptStatus(null, -1, false);
        private static final ClickHouseBatchPublisher.ReceiptStatus CONFLICTING = new ClickHouseBatchPublisher.ReceiptStatus(null, -1, true);
        private final String batchId;
        private final int rowCount;
        private final boolean conflicting;

        private ReceiptStatus(String batchId, int rowCount, boolean conflicting) {
            this.batchId = batchId;
            this.rowCount = rowCount;
            this.conflicting = conflicting;
        }

        private boolean isEmpty() {
            return this == EMPTY;
        }

        private boolean matches(ClickHouseBatchReceipt receipt, int expectedRowCount) {
            return !this.conflicting && this.rowCount == expectedRowCount && receipt.getBatchId().toString().equals(this.batchId);
        }
    }

    enum Reconciliation {
        COMPLETE,
        RETRY,
        CONFLICT;
    }

    @FunctionalInterface
    private interface StatusReader<T> {
        T read() throws SQLException;
    }
}
