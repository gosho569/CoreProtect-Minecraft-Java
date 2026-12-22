package net.coreprotect.database.clickhouse;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

final class ClickHouseIdentityReservation {
    static final String BATCH_SEQUENCE = "batch_sequence";
    private static final String CLAIM_ORDER = "_block_number,block_start,toString(writer_id)";
    private static final long BLOCK_SIZE = 4096L;
    private static final long RESERVATION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(30L);
    private final ClickHouseJdbc jdbc;
    private final ClickHouseWriterRegistration writerRegistration;
    private final String table;
    private final UUID writerId;
    private final Map<String, ClickHouseIdentityReservation.Sequence> sequences = new ConcurrentHashMap<>();

    ClickHouseIdentityReservation(ClickHouseJdbc jdbc, String database, String prefix, UUID writerId) {
        this(jdbc, database, prefix, writerId, null, false);
    }

    ClickHouseIdentityReservation(ClickHouseJdbc jdbc, String database, String prefix, UUID writerId, ClickHouseWriterRegistration writerRegistration) {
        this(jdbc, database, prefix, writerId, Objects.requireNonNull(writerRegistration, "writerRegistration"), true);
    }

    private ClickHouseIdentityReservation(
        ClickHouseJdbc jdbc, String database, String prefix, UUID writerId, ClickHouseWriterRegistration writerRegistration, boolean unused
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.writerId = Objects.requireNonNull(writerId, "writerId");
        this.writerRegistration = writerRegistration;
        this.table = ClickHouseIdentifiers.qualified(database, prefix, "identity_reservation");
    }

    long next(String sequence) throws SQLException {
        return this.next(sequence, 0L);
    }

    long next(String sequence, long floor) throws SQLException {
        Objects.requireNonNull(sequence, "sequence");
        if (floor < 0L) {
            throw new IllegalArgumentException("ClickHouse identity floors cannot be negative");
        } else {
            return this.sequences.computeIfAbsent(sequence, x$0 -> new ClickHouseIdentityReservation.Sequence(x$0)).next(floor);
        }
    }

    void observe(String sequence, long id) {
        Objects.requireNonNull(sequence, "sequence");
        if (id < 0L) {
            throw new IllegalArgumentException("ClickHouse identities cannot be negative");
        }

        this.sequences.computeIfAbsent(sequence, x$0 -> new ClickHouseIdentityReservation.Sequence(x$0)).observe(id);
    }

    long canonicalId(String identity, ClickHouseIdentityReservation.CandidateAllocator allocator) throws SQLException {
        Objects.requireNonNull(allocator, "allocator");
        Long claimed = this.claimedId(identity);
        return claimed != null ? claimed : this.claimCanonicalId(identity, allocator.next());
    }

    long canonicalId(String identity, long candidate) throws SQLException {
        Long claimed = this.claimedId(identity);
        return claimed != null ? claimed : this.claimCanonicalId(identity, candidate);
    }

    private long claimCanonicalId(String identity, long candidate) throws SQLException {
        if (candidate < 1L) {
            throw new SQLException("ClickHouse canonical identity allocator returned an invalid ID: " + candidate);
        } else {
            long deadline = reservationDeadline();
            this.claimCanonical(identity, candidate, deadline);
            Long claimed = this.claimedId(identity, deadline);
            if (claimed == null) {
                throw new SQLException("ClickHouse canonical identity is not visible after being claimed");
            } else {
                return claimed;
            }
        }
    }

    Long claimedId(String identity) throws SQLException {
        return this.claimedId(identity, reservationDeadline());
    }

    boolean claimUserOwner(long rowId, UUID uuid) throws SQLException {
        String identity = "canonical:user:owner:" + rowId;
        long deadline = reservationDeadline();
        UUID owner = this.readOwner(identity, deadline);
        if (owner == null) {
            UUID legacyOwner = this.readLegacyUserOwner(rowId, deadline);
            this.claimCanonical(identity, rowId, legacyOwner == null ? uuid : legacyOwner, deadline);
            owner = this.readOwner(identity, deadline);
        }

        if (owner == null) {
            throw new SQLException("ClickHouse user identity owner is not visible after being claimed");
        } else {
            return uuid.equals(owner);
        }
    }

    private UUID readLegacyUserOwner(long rowId, long deadline) throws SQLException {
        String prefix = "canonical:user:uuid:";
        String sql = "SELECT sequence FROM " + this.table + " WHERE block_start=? AND startsWith(sequence,?) GROUP BY sequence LIMIT 2";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            setQueryTimeout(statement, deadline, prefix + rowId);
            statement.setLong(1, rowId);
            statement.setString(2, prefix);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                } else {
                    UUID owner = userOwner(resultSet.getString(1).substring(prefix.length()));
                    if (resultSet.next()) {
                        throw new SQLIntegrityConstraintViolationException("ClickHouse user identity " + rowId + " is already claimed by multiple UUIDs");
                    } else {
                        return owner;
                    }
                }
            }
        }
    }

    private UUID readOwner(String identity, long deadline) throws SQLException {
        String sql = "SELECT toString(writer_id) FROM " + this.table + " WHERE sequence=? ORDER BY _block_number,block_start,toString(writer_id) LIMIT 1";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            setQueryTimeout(statement, deadline, identity);
            statement.setString(1, identity);

            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? parseWriterId(identity, resultSet.getString(1)) : null;
            }
        }
    }

    private Long claimedId(String identity, long deadline) throws SQLException {
        if (identity != null && !identity.isEmpty()) {
            String sql = "SELECT block_start FROM " + this.table + " WHERE sequence=? ORDER BY _block_number,block_start,toString(writer_id) LIMIT 1";

            try (
                Connection connection = this.jdbc.openAuxiliaryConnection();
                PreparedStatement statement = connection.prepareStatement(sql);
            ) {
                setQueryTimeout(statement, deadline, identity);
                statement.setString(1, identity);

                try (ResultSet resultSet = statement.executeQuery()) {
                    return resultSet.next() ? resultSet.getLong(1) : null;
                }
            }
        } else {
            throw new IllegalArgumentException("ClickHouse canonical identities cannot be empty");
        }
    }

    private Long readTopBlockEnd(String sequence, long deadline) throws SQLException {
        String sql = "SELECT block_start FROM " + this.table + " WHERE sequence=? ORDER BY block_start DESC LIMIT 1";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            setQueryTimeout(statement, deadline, sequence);
            statement.setString(1, sequence);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                } else {
                    long blockStart = resultSet.getLong(1);
                    if (blockStart < 0L || blockStart > 9223372036854771711L) {
                        throw new SQLDataException("ClickHouse identity reservation for " + sequence + " exceeds the supported range");
                    } else {
                        return blockStart + 4096L;
                    }
                }
            }
        }
    }

    private UUID readBlockOwner(String sequence, long blockStart, long deadline) throws SQLException {
        String sql = "SELECT " + winner("toString(writer_id)") + " FROM " + this.table + " WHERE sequence=? AND block_start=? GROUP BY block_start";

        try (
            Connection connection = this.jdbc.openAuxiliaryConnection();
            PreparedStatement statement = connection.prepareStatement(sql);
        ) {
            setQueryTimeout(statement, deadline, sequence);
            statement.setString(1, sequence);
            statement.setLong(2, blockStart);

            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("ClickHouse identity block " + sequence + "@" + blockStart + " is not visible after being claimed");
                } else {
                    return parseWriterId(sequence, resultSet.getString(1));
                }
            }
        }
    }

    private void claimCanonical(String sequence, long blockStart, long deadline) throws SQLException {
        this.claimCanonical(sequence, blockStart, this.writerId, deadline);
    }

    private void claimCanonical(String sequence, long blockStart, UUID ownerId, long deadline) throws SQLException {
        String sql = "INSERT INTO " + this.table + " (sequence,block_start,writer_id) VALUES (?,?,?)";

        try (Connection connection = this.jdbc.openAuxiliaryConnection()) {
            if (this.writerRegistration != null) {
                this.writerRegistration.verifyWriteOwnership(connection);
            }

            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                setQueryTimeout(statement, deadline, sequence);
                statement.setString(1, sequence);
                statement.setLong(2, blockStart);
                statement.setObject(3, ownerId);
                statement.execute();
            }
        }
    }

    private static void setQueryTimeout(PreparedStatement statement, long deadline, String sequence) throws SQLException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) {
            throw new SQLException("Timed out reserving ClickHouse identity block " + sequence);
        }

        long seconds = Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(remaining));
        statement.setQueryTimeout((int)Math.min(seconds, 2147483647L));
    }

    private static long reservationDeadline() {
        return System.nanoTime() + RESERVATION_TIMEOUT_NANOS;
    }

    private static String winner(String column) {
        return "argMin(" + column + ",(_block_number,block_start,toString(writer_id)))";
    }

    static UUID userOwner(String identity) {
        try {
            return UUID.fromString(identity);
        } catch (IllegalArgumentException exception) {
            return UUID.nameUUIDFromBytes(("coreprotect:legacy-user:" + identity).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static UUID parseWriterId(String sequence, String value) throws SQLException {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new SQLDataException("ClickHouse identity reservation for " + sequence + " has an invalid writer ID", exception);
        }
    }

    @FunctionalInterface
    interface CandidateAllocator {
        long next() throws SQLException;
    }

    private final class Sequence {
        private final String name;
        private long next;
        private long end;

        private Sequence(String name) {
            this.name = name;
        }

        private synchronized long next(long floor) throws SQLException {
            this.observe(floor);
            if (this.next >= this.end) {
                this.reserve();
            }

            return this.next++;
        }

        private synchronized void observe(long id) {
            if (id >= this.next) {
                if (id == Long.MAX_VALUE) {
                    throw new IllegalStateException("ClickHouse " + this.name + " identity range is exhausted");
                }

                this.next = id + 1L;
            }
        }

        private void reserve() throws SQLException {
            long deadline = ClickHouseIdentityReservation.reservationDeadline();
            int contentions = 0;
            Long topEnd = ClickHouseIdentityReservation.this.readTopBlockEnd(this.name, deadline);

            while (true) {
                this.requireReservationActive(deadline);
                long blockStart = Math.max(topEnd == null ? 0L : topEnd, this.containingBlockStart(this.next - 1L));
                if (blockStart > 9223372036854771710L) {
                    throw new SQLException("ClickHouse " + this.name + " identity range is exhausted");
                }

                ClickHouseIdentityReservation.this.claimCanonical(this.name, blockStart, deadline);
                boolean owned = ClickHouseIdentityReservation.this.writerId
                    .equals(ClickHouseIdentityReservation.this.readBlockOwner(this.name, blockStart, deadline));
                this.requireReservationActive(deadline);
                if (owned) {
                    this.next = Math.max(this.next, blockStart + 1L);
                    this.end = blockStart + 4096L + 1L;
                    return;
                }

                this.waitBeforeRetry(deadline, contentions++);
                topEnd = ClickHouseIdentityReservation.this.readTopBlockEnd(this.name, deadline);
            }
        }

        private void waitBeforeRetry(long deadline, int contentions) throws SQLException {
            this.requireReservationActive(deadline);
            long remaining = deadline - System.nanoTime();
            long maximumDelay = 1L << Math.min(contentions, 3);
            long delay = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(ThreadLocalRandom.current().nextLong(1L, maximumDelay + 1L)));

            try {
                TimeUnit.NANOSECONDS.sleep(delay);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException("Interrupted while reserving ClickHouse identity block " + this.name, exception);
            }

            this.requireReservationActive(deadline);
        }

        private void requireReservationActive(long deadline) throws SQLException {
            if (Thread.currentThread().isInterrupted()) {
                throw new SQLException("Interrupted while reserving ClickHouse identity block " + this.name);
            }

            if (deadline - System.nanoTime() <= 0L) {
                throw new SQLException("Timed out reserving ClickHouse identity block " + this.name);
            }
        }

        private long containingBlockStart(long id) {
            return id - id % 4096L;
        }
    }
}
