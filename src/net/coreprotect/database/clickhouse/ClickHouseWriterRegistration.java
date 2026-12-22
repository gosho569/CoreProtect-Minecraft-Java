package net.coreprotect.database.clickhouse;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseWriterRegistration implements AutoCloseable {
    private static final String WRITER_FILE = ".clickhouse-writer";
    private final Path writerFile;
    private FileChannel writerChannel;
    private FileLock writerLock;
    private boolean acquired;
    private boolean closed;
    private volatile ClickHouseWriterRegistration.CatalogAccess catalog;
    private volatile boolean catalogOwnershipLost;
    private volatile boolean localOwnershipLost;

    ClickHouseWriterRegistration(Path controlDirectory) {
        this.writerFile = Objects.requireNonNull(controlDirectory, "controlDirectory").resolve(".clickhouse-writer");
    }

    synchronized void acquire() throws SQLException {
        this.ensureOpen();
        if (this.writerLock == null || !this.writerLock.isValid()) {
            try {
                Files.createDirectories(this.writerFile.toAbsolutePath().getParent());
                FileChannel channel = FileChannel.open(this.writerFile, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);

                try {
                    FileLock lock = tryLock(channel);
                    this.writerChannel = channel;
                    this.writerLock = lock;
                    this.acquired = true;
                } catch (IOException | SQLException | RuntimeException | Error failure) {
                    try {
                        channel.close();
                    } catch (IOException closeFailure) {
                        failure.addSuppressed(closeFailure);
                    }

                    throw failure;
                }
            } catch (IOException exception) {
                throw new SQLException("Failed to open the local ClickHouse writer registration", exception);
            }
        }
    }

    private static FileLock tryLock(FileChannel channel) throws IOException, SQLException {
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException exception) {
            throw new SQLException("This CoreProtect installation already has an active ClickHouse writer", exception);
        }

        if (lock == null) {
            throw new SQLException("This CoreProtect installation already has an active ClickHouse writer");
        } else {
            return lock;
        }
    }

    synchronized UUID schemaOwner() throws SQLException {
        UUID stored = this.lookupGateOwner();

        try {
            Object fileKey = Files.readAttributes(this.writerFile, BasicFileAttributes.class).fileKey();
            String identity = stored + "\n" + this.writerFile.toRealPath() + "\n" + fileKey;
            return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new SQLException("Unable to read ClickHouse schema owner identity", exception);
        }
    }

    synchronized UUID lookupGateOwner() throws SQLException {
        this.ensureOwned();

        try {
            if (this.writerChannel.size() == 0L) {
                ByteBuffer value = StandardCharsets.US_ASCII.encode(UUID.randomUUID().toString());
                this.writerChannel.position(0L);

                while (value.hasRemaining()) {
                    this.writerChannel.write(value);
                }

                this.writerChannel.force(true);
            }

            if (this.writerChannel.size() != 36L) {
                throw new SQLException("Invalid ClickHouse schema owner identity in " + this.writerFile);
            }

            ByteBuffer value = ByteBuffer.allocate(36);
            this.writerChannel.position(0L);

            while (value.hasRemaining() && this.writerChannel.read(value) >= 0) {
            }

            value.flip();
            return UUID.fromString(StandardCharsets.US_ASCII.decode(value).toString());
        } catch (IOException | IllegalArgumentException exception) {
            throw new SQLException("Unable to read ClickHouse writer identity", exception);
        }
    }

    void verifyOwned() throws SQLException {
        this.verifyWriteOwnership();
    }

    synchronized void ensureOwned() throws SQLException {
        this.ensureOpen();
        if (this.writerLock == null || !this.writerLock.isValid()) {
            if (this.acquired) {
                this.localOwnershipLost = true;
            }

            throw new ClickHouseWriterRegistration.OwnershipException("ClickHouse writer registration is not owned by this CoreProtect installation");
        }
    }

    void bindCatalog(ClickHouseJdbc jdbc, String database, String prefix, ClickHouseCatalogLock exclusiveLock) {
        this.catalog = new ClickHouseWriterRegistration.CatalogAccess(
            Objects.requireNonNull(jdbc, "jdbc"), Objects.requireNonNull(database, "database"), ClickHouseIdentifiers.requirePrefix(prefix), exclusiveLock
        );
    }

    public boolean hasExclusiveCatalogLock() {
        ClickHouseWriterRegistration.CatalogAccess access = this.catalog;
        return access != null && access.exclusiveLock != null;
    }

    public boolean catalogOwnershipLost() {
        return this.catalogOwnershipLost;
    }

    public synchronized boolean ownershipLost() {
        if (!this.catalogOwnershipLost && !this.localOwnershipLost) {
            if (!this.acquired || this.closed || this.writerLock != null && this.writerLock.isValid()) {
                return false;
            }

            this.localOwnershipLost = true;
            return true;
        } else {
            return true;
        }
    }

    public void verifyWriteOwnership() throws SQLException {
        this.ensureOwned();
        ClickHouseWriterRegistration.CatalogAccess access = this.catalog;
        if (access != null) {
            this.requireCatalogOwnership();

            try (Connection connection = access.jdbc.openAuxiliaryConnection()) {
                this.verifyCatalog(connection, access);
            }
        }
    }

    public void verifyWriteOwnership(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        this.ensureOwned();
        ClickHouseWriterRegistration.CatalogAccess access = this.catalog;
        if (access != null) {
            this.requireCatalogOwnership();
            this.verifyCatalog(connection, access);
        }
    }

    private void requireCatalogOwnership() throws ClickHouseCatalogLock.OwnershipException {
        if (this.catalogOwnershipLost) {
            throw new ClickHouseCatalogLock.OwnershipException("CoreProtect lost ClickHouse write ownership.");
        }
    }

    private void verifyCatalog(Connection connection, ClickHouseWriterRegistration.CatalogAccess access) throws SQLException {
        try {
            if (access.exclusiveLock == null) {
                ClickHouseCatalogLock.requireSharedAccess(connection, access.database, access.prefix);
            } else {
                access.exclusiveLock.verify(connection);
            }
        } catch (ClickHouseCatalogLock.OwnershipException exception) {
            this.catalogOwnershipLost = true;
            throw exception;
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        if (!this.closed) {
            IOException failure = null;

            try {
                if (this.writerLock != null) {
                    this.writerLock.release();
                }
            } catch (IOException exception) {
                failure = exception;
            }

            try {
                if (this.writerChannel != null) {
                    this.writerChannel.close();
                }
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            } finally {
                this.writerLock = null;
                this.writerChannel = null;
                this.closed = true;
            }

            if (failure != null) {
                throw new SQLException("Failed to close the local ClickHouse writer registration", failure);
            }
        }
    }

    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("ClickHouse writer registration is closed");
        }
    }

    private static final class CatalogAccess {
        private final ClickHouseJdbc jdbc;
        private final String database;
        private final String prefix;
        private final ClickHouseCatalogLock exclusiveLock;

        private CatalogAccess(ClickHouseJdbc jdbc, String database, String prefix, ClickHouseCatalogLock exclusiveLock) {
            this.jdbc = jdbc;
            this.database = database;
            this.prefix = prefix;
            this.exclusiveLock = exclusiveLock;
        }
    }

    static final class OwnershipException extends SQLException {
        private static final long serialVersionUID = 1L;

        private OwnershipException(String message) {
            super(message);
        }
    }
}
