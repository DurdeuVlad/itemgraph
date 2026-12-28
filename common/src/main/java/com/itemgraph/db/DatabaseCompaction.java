package com.itemgraph.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Gives the space of deleted records back to the disk. SQLite rewrites the whole file for that and lets nobody
 * write meanwhile, so it only runs while the server starts, before anything is recorded.
 * SQLite does it in one transaction: after a crash the old file is still complete.
 */
public final class DatabaseCompaction {
    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseCompaction.class);

    private DatabaseCompaction() { }

    /** Size of the file with its write-ahead log, and how much of it holds nothing. */
    public record Space(long fileBytes, long logBytes, long unusedBytes) {
        public int unusedPercent() {
            return fileBytes == 0 ? 0 : (int) (unusedBytes * 100 / fileBytes);
        }
    }

    /** Null for a network database, which manages its own space. */
    public static Space space(Connection connection, DatabaseSettings settings) throws SQLException {
        if (settings == null || settings.isNetworkBackend()) return null;
        long pageSize = pragma(connection, "page_size");
        Path log = Path.of(settings.sqlitePath() + "-wal");
        long logBytes = 0;
        try {
            if (Files.exists(log)) logBytes = Files.size(log);
        } catch (IOException unreadable) {
            LOGGER.debug("Cannot read the size of {}", log, unreadable);
        }
        return new Space(pragma(connection, "page_count") * pageSize, logBytes, pragma(connection, "freelist_count") * pageSize);
    }

    /** Notes the wish; the next server start carries it out. */
    public static void request(Connection connection, String requestedBy) throws SQLException {
        synchronized (connection) {
            if (isRequested(connection)) return;
            insert(connection, requestedBy);
        }
    }

    public static boolean isRequested(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                "SELECT 1 FROM ig_compactions WHERE completed_at_ms IS NULL LIMIT 1")) {
            return rows.next();
        }
    }

    /** Runs when asked for, or when at least {@code freePercent} of the file is unused; 0 only on request. */
    static void runIfDue(Connection connection, DatabaseSettings settings, int freePercent) {
        try {
            Space before = space(connection, settings);
            if (before == null) return;
            boolean requested = isRequested(connection);
            if (!requested && (freePercent <= 0 || before.unusedPercent() < freePercent)) return;
            long needed = 2 * (before.fileBytes() - before.unusedBytes());
            long available = Files.getFileStore(settings.sqlitePath().toAbsolutePath().getParent()).getUsableSpace();
            if (available < needed) {
                LOGGER.warn("ItemGraph did not compact its database: that needs {} MB of free disk space, and there are {} MB.",
                        megabytes(needed), megabytes(available));
                return;
            }
            LOGGER.info("ItemGraph compacts its database of {} MB, of which {} MB are unused. The server start waits for it.",
                    megabytes(before.fileBytes()), megabytes(before.unusedBytes()));
            if (!requested) insert(connection, "storage.compact_unused_percent=" + freePercent);
            long started = System.nanoTime();
            try (Statement statement = connection.createStatement()) {
                statement.execute("VACUUM");
                statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            Space after = space(connection, settings);
            try (PreparedStatement update = connection.prepareStatement("UPDATE ig_compactions"
                    + " SET completed_at_ms = ?, bytes_before = ?, bytes_after = ? WHERE completed_at_ms IS NULL")) {
                update.setLong(1, System.currentTimeMillis());
                update.setLong(2, before.fileBytes());
                update.setLong(3, after.fileBytes());
                update.executeUpdate();
            }
            LOGGER.info("ItemGraph compacted its database from {} to {} MB in {} ms.", megabytes(before.fileBytes()),
                    megabytes(after.fileBytes()), (System.nanoTime() - started) / 1_000_000);
        } catch (SQLException | IOException | RuntimeException failure) {
            // The file is as it was before; recording matters more than its size.
            LOGGER.error("ItemGraph could not compact its database. It is unchanged and stays in use.", failure);
        }
    }

    /** Empties the write-ahead log after large deletions. Harmless when a reader is busy. */
    public static void shrinkLog(Connection connection) throws SQLException {
        if (DatabaseDialect.fromConnection(connection) != DatabaseDialect.SQLITE) return;
        synchronized (connection) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
        }
    }

    private static void insert(Connection connection, String requestedBy) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO ig_compactions (requested_at_ms, requested_by) VALUES (?, ?)")) {
            insert.setLong(1, System.currentTimeMillis());
            insert.setString(2, requestedBy);
            insert.executeUpdate();
        }
    }

    private static long pragma(Connection connection, String name) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("PRAGMA " + name)) {
            return rows.next() ? rows.getLong(1) : 0;
        }
    }

    public static long megabytes(long bytes) {
        return Math.round(bytes / 1_048_576.0);
    }
}
