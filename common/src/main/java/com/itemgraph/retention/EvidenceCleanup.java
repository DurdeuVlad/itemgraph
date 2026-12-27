package com.itemgraph.retention;

import com.itemgraph.db.DatabaseManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Deletes evidence older than a cutoff, only when an admin asked for it by setting or command.
 *
 * <p>Runs on the ingestion worker in small transactions and releases the connection between
 * them, so capture keeps writing. A record that supports a link reaching past the cutoff is
 * kept with that link. Item and location dictionaries and imported GriefLogger copies stay.
 */
public final class EvidenceCleanup {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvidenceCleanup.class);
    static final int BATCH = 500;

    /** True while an inferred edge that ends at or after the cutoff still cites the observation. */
    static final String OLD_OBSERVATIONS = """
            FROM ig_observations o
            WHERE o.timestamp_ms >= ? AND o.timestamp_ms < ? AND COALESCE(o.timestamp_end_ms, o.timestamp_ms) < ?
              AND NOT EXISTS (SELECT 1 FROM ig_edge_evidence ev
                              JOIN ig_inferred_edges e ON e.id = ev.edge_id
                              WHERE ev.observation_id = o.id AND e.time_end >= ?)
            """;
    /** Tables whose rows are old as soon as they happened before the cutoff. */
    static final List<String> TIMED_TABLES = List.of(
            "ig_audit_events", "ig_item_transformations", "ig_legacy_observation_evidence");

    private static volatile long deletedBeforeMs;

    private final DatabaseManager database;

    public EvidenceCleanup(DatabaseManager database) {
        this.database = database;
    }

    public record Result(long deleted, boolean complete) {}

    /** Records older than this were deleted at some point; 0 when no cleanup ever ran. */
    public static long deletedBeforeMs() {
        return deletedBeforeMs;
    }

    /** Loads the newest cutoff, so results can say what they no longer cover. */
    public void loadHistory() throws SQLException {
        Connection connection = database.getConnection();
        synchronized (connection) {
            deletedBeforeMs = queryLong(connection, "SELECT COALESCE(MAX(cutoff_ms), 0) FROM ig_retention_runs");
        }
    }

    /** When the last automatic or manual cleanup started; 0 when none ran. */
    public long lastStartedMs() throws SQLException {
        Connection connection = database.getConnection();
        synchronized (connection) {
            return queryLong(connection, "SELECT COALESCE(MAX(started_at_ms), 0) FROM ig_retention_runs");
        }
    }

    /** Counts what {@link #delete} would remove. */
    public static long count(Connection connection, long cutoffMs) throws SQLException {
        long total = queryLong(connection, "SELECT COUNT(*) " + OLD_OBSERVATIONS,
                Long.MIN_VALUE, cutoffMs, cutoffMs, cutoffMs);
        for (String table : TIMED_TABLES) {
            total += queryLong(connection, "SELECT COUNT(*) FROM " + table + " WHERE timestamp_ms < ?", cutoffMs);
        }
        return total;
    }

    /** Deletes everything older than {@code cutoffMs}; stops between batches when {@code keepGoing} is false. */
    public Result delete(long cutoffMs, String requestedBy, BooleanSupplier keepGoing) throws SQLException {
        return delete(Long.MIN_VALUE, cutoffMs, requestedBy, keepGoing);
    }

    /** Like above, but leaves everything before {@code fromMs} alone. */
    public Result delete(long fromMs, long cutoffMs, String requestedBy, BooleanSupplier keepGoing) throws SQLException {
        long startedAt = System.currentTimeMillis();
        if (cutoffMs >= startedAt) {
            throw new IllegalArgumentException("cleanup cutoff must be in the past");
        }
        inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO ig_retention_runs (started_at_ms, cutoff_ms, requested_by, deleted_records) VALUES (?, ?, ?, 0)")) {
                statement.setLong(1, startedAt);
                statement.setLong(2, cutoffMs);
                statement.setString(3, requestedBy);
                statement.executeUpdate();
            }
            return 0;
        });
        deletedBeforeMs = Math.max(deletedBeforeMs, cutoffMs);

        long deleted = 0;
        boolean complete = true;
        List<Batch> steps = new ArrayList<>();
        steps.add(connection -> deleteObservations(connection, fromMs, cutoffMs));
        steps.add(connection -> deleteAuditEvents(connection, fromMs, cutoffMs));
        steps.add(connection -> deleteTransformations(connection, fromMs, cutoffMs));
        steps.add(connection -> deleteLegacyArchive(connection, fromMs, cutoffMs));
        for (Batch step : steps) {
            int removed;
            do {
                if (!keepGoing.getAsBoolean()) {
                    complete = false;
                    break;
                }
                removed = inTransaction(step);
                deleted += removed;
            } while (removed > 0);
            if (!complete) break;
        }

        long total = deleted;
        boolean finished = complete;
        inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE ig_retention_runs SET deleted_records = ?, completed_at_ms = ? WHERE started_at_ms = ?")) {
                statement.setLong(1, total);
                if (finished) {
                    statement.setLong(2, System.currentTimeMillis());
                } else {
                    statement.setNull(2, java.sql.Types.BIGINT);
                }
                statement.setLong(3, startedAt);
                statement.executeUpdate();
            }
            return 0;
        });
        LOGGER.info("ItemGraph cleanup requested by {} deleted {} records older than {}{}.", requestedBy, total,
                java.time.Instant.ofEpochMilli(cutoffMs), finished ? "" : " before it was stopped");
        return new Result(total, finished);
    }

    private static int deleteObservations(Connection connection, long fromMs, long cutoffMs) throws SQLException {
        return removeObservations(connection, queryIds(connection, "SELECT o.id " + OLD_OBSERVATIONS + " LIMIT " + BATCH,
                fromMs, cutoffMs, cutoffMs, cutoffMs));
    }

    /** Removes these observations with everything that only exists because of them. */
    static int removeObservations(Connection connection, List<Long> ids) throws SQLException {
        if (ids.isEmpty()) return 0;
        String observations = in(ids);
        // Every edge still citing these rows ended before the cutoff, so it goes with them.
        List<Long> edges = queryIds(connection,
                "SELECT edge_id FROM ig_edge_evidence WHERE observation_id IN " + observations
                        + " UNION SELECT edge_id FROM ig_edge_allocations WHERE observation_id IN " + observations);
        List<Long> groups = queryIds(connection,
                "SELECT DISTINCT group_id FROM ig_observation_group_members WHERE observation_id IN " + observations);
        try (Statement statement = connection.createStatement()) {
            if (!edges.isEmpty()) {
                statement.executeUpdate("DELETE FROM ig_edge_allocations WHERE edge_id IN " + in(edges));
                statement.executeUpdate("DELETE FROM ig_edge_evidence WHERE edge_id IN " + in(edges));
                statement.executeUpdate("DELETE FROM ig_inferred_edges WHERE id IN " + in(edges));
            }
            for (String table : List.of("ig_observation_group_members", "ig_observation_match_checks",
                    "ig_observation_dispositions")) {
                statement.executeUpdate("DELETE FROM " + table + " WHERE observation_id IN " + observations);
            }
            if (!groups.isEmpty()) {
                statement.executeUpdate("DELETE FROM ig_observation_groups WHERE id IN " + in(groups)
                        + " AND NOT EXISTS (SELECT 1 FROM ig_observation_group_members m"
                        + " WHERE m.group_id = ig_observation_groups.id)");
            }
            return statement.executeUpdate("DELETE FROM ig_observations WHERE id IN " + observations);
        }
    }

    private static int deleteAuditEvents(Connection connection, long fromMs, long cutoffMs) throws SQLException {
        return removeAuditEvents(connection, queryIds(connection, "SELECT id FROM ig_audit_events"
                + " WHERE timestamp_ms >= ? AND timestamp_ms < ? LIMIT " + BATCH, fromMs, cutoffMs));
    }

    static int removeAuditEvents(Connection connection, List<Long> ids) throws SQLException {
        if (ids.isEmpty()) return 0;
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM ig_audit_event_supersessions WHERE superseded_event_id IN " + in(ids));
            return statement.executeUpdate("DELETE FROM ig_audit_events WHERE id IN " + in(ids));
        }
    }

    private static int deleteTransformations(Connection connection, long fromMs, long cutoffMs) throws SQLException {
        return removeTransformations(connection, queryIds(connection, "SELECT id FROM ig_item_transformations"
                + " WHERE timestamp_ms >= ? AND timestamp_ms < ? LIMIT " + BATCH, fromMs, cutoffMs));
    }

    static int removeTransformations(Connection connection, List<Long> ids) throws SQLException {
        if (ids.isEmpty()) return 0;
        try (Statement statement = connection.createStatement()) {
            return statement.executeUpdate("DELETE FROM ig_item_transformations WHERE id IN " + in(ids));
        }
    }

    private static int deleteLegacyArchive(Connection connection, long fromMs, long cutoffMs) throws SQLException {
        return removeLegacyRows(connection, queryIds(connection, "SELECT DISTINCT original_observation_id"
                + " FROM ig_legacy_observation_evidence WHERE timestamp_ms >= ? AND timestamp_ms < ? LIMIT " + BATCH,
                fromMs, cutoffMs), fromMs, cutoffMs);
    }

    static int removeLegacyRows(Connection connection, List<Long> ids, long fromMs, long cutoffMs) throws SQLException {
        if (ids.isEmpty()) return 0;
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM ig_legacy_observation_evidence"
                + " WHERE timestamp_ms >= ? AND timestamp_ms < ? AND original_observation_id IN " + in(ids))) {
            statement.setLong(1, fromMs);
            statement.setLong(2, cutoffMs);
            return statement.executeUpdate();
        }
    }

    @FunctionalInterface
    interface Batch {
        int run(Connection connection) throws SQLException;
    }

    private int inTransaction(Batch batch) throws SQLException {
        return inTransaction(database, batch);
    }

    static int inTransaction(DatabaseManager database, Batch batch) throws SQLException {
        Connection connection = database.getConnection();
        synchronized (connection) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                int changed = batch.run(connection);
                connection.commit();
                return changed;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    static String in(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }

    static List<Long> queryIds(Connection connection, String sql, long... values) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setLong(i + 1, values[i]);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) ids.add(rows.getLong(1));
            }
        }
        return ids;
    }

    static long queryLong(Connection connection, String sql, long... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setLong(i + 1, values[i]);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }
}
