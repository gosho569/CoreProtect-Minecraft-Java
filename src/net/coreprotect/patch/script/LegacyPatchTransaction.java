package net.coreprotect.patch.script;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;

final class LegacyPatchTransaction {
    private static final String SAVEPOINT_NAME = "legacy_patch";

    private LegacyPatchTransaction() {
    }

    static void run(Statement statement, LegacyPatchTransaction.Work work) throws SQLException {
        run(statement, ConfigHandler.databaseType, work);
    }

    static void run(Statement statement, DatabaseType databaseType, LegacyPatchTransaction.Work work) throws SQLException {
        DatabaseType effectiveType = databaseType != null ? databaseType : DatabaseType.SQLITE;
        if (!effectiveType.isClickHouse()) {
            Connection connection = statement.getConnection();
            if (connection != null && !connection.getAutoCommit() && connection.getMetaData() != null) {
                if (effectiveType.isDuckDB()) {
                    work.run();
                    return;
                }

                runWithSavepoint(statement, work);
                return;
            }
        }

        Database.beginTransaction(statement, effectiveType);
        boolean readyToCommit = false;

        try {
            work.run();
            readyToCommit = true;
        } finally {
            if (!readyToCommit) {
                Database.rollbackTransaction(statement, effectiveType);
            }
        }

        Database.commitTransaction(statement, effectiveType);
    }

    private static void runWithSavepoint(Statement statement, LegacyPatchTransaction.Work work) throws SQLException {
        statement.execute("SAVEPOINT legacy_patch");

        try {
            work.run();
            statement.execute("RELEASE SAVEPOINT legacy_patch");
        } catch (Throwable failure) {
            try {
                statement.execute("ROLLBACK TO SAVEPOINT legacy_patch");
            } catch (Throwable rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }

            try {
                statement.execute("RELEASE SAVEPOINT legacy_patch");
            } catch (Throwable releaseFailure) {
                failure.addSuppressed(releaseFailure);
            }

            if (failure instanceof SQLException) {
                throw (SQLException)failure;
            } else if (failure instanceof RuntimeException) {
                throw (RuntimeException)failure;
            } else if (failure instanceof Error) {
                throw (Error)failure;
            } else {
                throw new SQLException("Legacy patch savepoint failed", failure);
            }
        }
    }

    @FunctionalInterface
    interface Work {
        void run() throws SQLException;
    }
}
