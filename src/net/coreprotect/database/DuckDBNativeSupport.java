package net.coreprotect.database;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import net.coreprotect.utility.Throwables;

public final class DuckDBNativeSupport {
    private static final String NATIVE_CLASS = "org.duckdb.DuckDBNative";

    private DuckDBNativeSupport() {
        throw new IllegalStateException("DuckDBNativeSupport class");
    }

    public static void verifyAvailable() throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");

        try (Connection connection = openDatabase(() -> DriverManager.getConnection("jdbc:duckdb:"))) {
            if (connection == null) {
                throw new IllegalStateException("DuckDB JDBC driver did not create an in-memory connection");
            }
        }
    }

    public static <T> T openDatabase(DuckDBNativeSupport.DatabaseOpener<T> opener) throws SQLException {
        Thread thread = Thread.currentThread();
        String originalName = thread.getName();
        thread.setName("CoreProtect-DuckDB");

        try {
            return opener.open();
        } finally {
            thread.setName(originalName);
        }
    }

    public static boolean isNativeUnavailable(Throwable failure) {
        return Throwables.anyMatch(
            failure,
            cause -> {
                if (cause instanceof UnsatisfiedLinkError) {
                    return true;
                } else {
                    String message = cause.getMessage();
                    if (cause instanceof FileNotFoundException && message != null && message.startsWith("DuckDB JNI library not found, path:")) {
                        return true;
                    } else if (cause instanceof IOException && isNativeLoadFramePresent(cause)) {
                        return true;
                    } else {
                        return !(cause instanceof IllegalStateException)
                                || message == null
                                || !message.startsWith("Unsupported OS:") && !message.startsWith("Unsupported system architecture:")
                            ? cause instanceof NoClassDefFoundError && message != null && message.contains("org.duckdb.DuckDBNative")
                            : true;
                    }
                }
            }
        );
    }

    private static boolean isNativeLoadFramePresent(Throwable failure) {
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().equals("org.duckdb.DuckDBNative")
                && (frame.getMethodName().equals("unpackAndLoad") || frame.getMethodName().equals("loadFromCurrentJarDir"))) {
                return true;
            }
        }

        return false;
    }

    @FunctionalInterface
    public interface DatabaseOpener<T> {
        T open() throws SQLException;
    }
}
