package com.itemgraph.ingest;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.migration.LegacyObservationArchive;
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
 * Repairs worlds in which ItemGraph 1.0.2 and older stored GriefLogger's copy of events it had
 * recorded itself. The copies move to the evidence archive, so nothing is lost, and the links they
 * spoiled are worked out again from ItemGraph's own records.
 *
 * <p>Runs on the ingestion worker in small transactions and continues where it stopped.
 */
final class GriefLoggerDuplicateCleanup {
    private static final Logger LOGGER = LoggerFactory.getLogger(GriefLoggerDuplicateCleanup.class);
    private static final int BATCH = 500;
    private static final int ARCHIVE_VERSION = 26;
    private static final String OBSERVATIONS_DONE = "grieflogger_duplicate_observations";
    private static final String LOOKUP_DONE = "grieflogger_duplicate_lookup";
    private static final String DROPS = "('DROP_ITEM', 'THROW_ITEM', 'SHOOT_ITEM', 'DEATH_DROP')";

    private final DatabaseManager database;
    private final NativeCaptureCoverage coverage;
    private final long groundWindowMs;

    GriefLoggerDuplicateCleanup(DatabaseManager database, NativeCaptureCoverage coverage, long groundWindowMs) {
        this.database = database;
        this.coverage = coverage;
        this.groundWindowMs = groundWindowMs;
    }

    void run(BooleanSupplier keepGoing) throws SQLException {
        int[] removed = new int[2];
        while (keepGoing.getAsBoolean() && inTransaction(connection -> cleanObservations(connection, removed))) {
            // next batch
        }
        String[] position = {"", ""};
        while (keepGoing.getAsBoolean() && inTransaction(connection -> cleanLookup(connection, position, removed))) {
            // next batch
        }
        if (removed[0] + removed[1] > 0) {
            LOGGER.info("ItemGraph removed second copies of its own records that came from GriefLogger: {} item movements"
                    + " (kept in the evidence archive) and {} lookup lines. Affected links are worked out again.",
                    removed[0], removed[1]);
        }
    }

    /** One batch; false when none is left. */
    private boolean cleanObservations(Connection connection, int[] removed) throws SQLException {
        long after = IngestionService.readCheckpoint(connection, OBSERVATIONS_DONE).lastSourceRowid();
        long last = after;
        List<Long> duplicates = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT o.id, o.source_event_id, o.timestamp_ms, o.action_type, o.amount, f.item_id,
                       COALESCE(origin.owner_uuid, dest.owner_uuid) AS player_uuid
                FROM ig_observations o
                JOIN ig_item_fingerprints f ON f.id = o.fingerprint_id
                LEFT JOIN ig_nodes origin ON origin.id = o.node_id
                LEFT JOIN ig_nodes dest ON dest.id = o.target_node_id
                WHERE o.id > ? AND o.source_type = 'GRIEFLOGGER'
                ORDER BY o.id ASC LIMIT ?
                """)) {
            statement.setLong(1, after);
            statement.setInt(2, BATCH);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    last = rows.getLong("id");
                    String table = rows.getLong("source_event_id") > IngestionService.CONTAINER_EVENT_ID_OFFSET
                            ? "containers" : "items";
                    if (coverage.alreadyRecorded(connection, new NativeCaptureCoverage.Event(table,
                            rows.getLong("timestamp_ms"), rows.getString("action_type"), rows.getString("player_uuid"),
                            rows.getString("item_id"), rows.getInt("amount")))) {
                        duplicates.add(last);
                    }
                }
            }
        }
        if (last == after) {
            return false;
        }
        if (!duplicates.isEmpty()) {
            remove(connection, duplicates);
            removed[0] += duplicates.size();
        }
        IngestionService.writeCheckpoint(connection, new SourceCheckpoint(OBSERVATIONS_DONE, last, 0, 0));
        return true;
    }

    private void remove(Connection connection, List<Long> duplicates) throws SQLException {
        String copies = in(duplicates);
        List<Long> edges = ids(connection, "SELECT edge_id FROM ig_edge_evidence WHERE observation_id IN " + copies
                + " UNION SELECT edge_id FROM ig_edge_allocations WHERE observation_id IN " + copies);
        List<Long> groups = ids(connection,
                "SELECT DISTINCT group_id FROM ig_observation_group_members WHERE observation_id IN " + copies);
        LegacyObservationArchive.preserve(connection, ARCHIVE_VERSION, copies);

        List<Long> released = new ArrayList<>();
        try (Statement statement = connection.createStatement()) {
            if (!edges.isEmpty()) {
                released.addAll(ids(connection, "SELECT DISTINCT observation_id FROM ig_edge_allocations WHERE edge_id IN "
                        + in(edges) + " AND observation_id NOT IN " + copies));
                statement.executeUpdate("DELETE FROM ig_edge_allocations WHERE edge_id IN " + in(edges));
                statement.executeUpdate("DELETE FROM ig_edge_evidence WHERE edge_id IN " + in(edges));
                statement.executeUpdate("DELETE FROM ig_inferred_edges WHERE id IN " + in(edges));
            }
            if (!groups.isEmpty()) {
                List<Long> members = ids(connection, "SELECT observation_id FROM ig_observation_group_members WHERE group_id IN "
                        + in(groups) + " AND observation_id NOT IN " + copies);
                statement.executeUpdate("DELETE FROM ig_observation_group_members WHERE group_id IN " + in(groups));
                statement.executeUpdate("DELETE FROM ig_observation_groups WHERE id IN " + in(groups));
                if (!members.isEmpty()) {
                    statement.executeUpdate("DELETE FROM ig_observation_match_checks WHERE observation_id IN " + in(members));
                }
                released.addAll(members);
            }
            for (String table : List.of("ig_observation_match_checks", "ig_observation_dispositions")) {
                statement.executeUpdate("DELETE FROM " + table + " WHERE observation_id IN " + copies);
            }
            statement.executeUpdate("DELETE FROM ig_observations WHERE id IN " + copies);
            if (!released.isEmpty()) {
                statement.executeUpdate("UPDATE ig_observations SET correlation_status = 'PENDING', correlated_at = NULL"
                        + " WHERE id IN " + in(released));
            }
        }
        reopenDropsFor(connection, released);
    }

    /** A drop whose pickup was held back has been closed without a link by now; let it look again. */
    private void reopenDropsFor(Connection connection, List<Long> released) throws SQLException {
        if (released.isEmpty()) {
            return;
        }
        List<Long> drops = ids(connection, "SELECT DISTINCT d.id FROM ig_observations p"
                + " JOIN ig_observations d ON d.fingerprint_id = p.fingerprint_id"
                + " AND d.timestamp_ms BETWEEN p.timestamp_ms - " + groundWindowMs + " AND p.timestamp_ms"
                + " WHERE p.id IN " + in(released) + " AND p.action_type = 'PICKUP_ITEM'"
                + " AND d.correlation_status = 'CLOSED_UNRESOLVED' AND d.action_type IN " + DROPS);
        if (!drops.isEmpty()) {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE ig_observations SET correlation_status = 'PENDING', correlated_at = NULL"
                        + " WHERE id IN " + in(drops));
            }
        }
    }

    /** The lookup only shows the newest import; its original rows stay in ig_grieflogger_rows. */
    private boolean cleanLookup(Connection connection, String[] position, int[] removed) throws SQLException {
        if (IngestionService.readCheckpoint(connection, LOOKUP_DONE).lastSourceRowid() != 0) {
            return false;
        }
        String source = null;
        try (Statement statement = connection.createStatement();
             ResultSet run = statement.executeQuery("SELECT source_sha256 FROM ig_grieflogger_import_runs"
                     + " WHERE status = 'COMPLETE' ORDER BY completed_at DESC, id DESC LIMIT 1")) {
            if (run.next()) source = run.getString(1);
        }
        List<String[]> duplicates = new ArrayList<>();
        int read = 0;
        if (source != null) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT table_name, source_key, timestamp_ms, action_type, player_uuid, subject_id, quantity
                    FROM ig_grieflogger_lookup
                    WHERE source_sha256 = ? AND (table_name > ? OR table_name = ? AND source_key > ?)
                    ORDER BY table_name ASC, source_key ASC LIMIT ?
                    """)) {
                statement.setString(1, source);
                statement.setString(2, position[0]);
                statement.setString(3, position[0]);
                statement.setString(4, position[1]);
                statement.setInt(5, BATCH);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        read++;
                        position[0] = rows.getString("table_name");
                        position[1] = rows.getString("source_key");
                        if (coverage.alreadyRecorded(connection, new NativeCaptureCoverage.Event(position[0],
                                rows.getLong("timestamp_ms"), rows.getString("action_type"),
                                rows.getString("player_uuid"), rows.getString("subject_id"), rows.getInt("quantity")))) {
                            duplicates.add(position.clone());
                        }
                    }
                }
            }
        }
        if (!duplicates.isEmpty()) {
            try (PreparedStatement statement = connection.prepareStatement("DELETE FROM ig_grieflogger_lookup"
                    + " WHERE source_sha256 = ? AND table_name = ? AND source_key = ?")) {
                for (String[] key : duplicates) {
                    statement.setString(1, source);
                    statement.setString(2, key[0]);
                    statement.setString(3, key[1]);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            removed[1] += duplicates.size();
        }
        if (read < BATCH) {
            IngestionService.writeCheckpoint(connection, new SourceCheckpoint(LOOKUP_DONE, 1, 0, 0));
            return false;
        }
        return true;
    }

    @FunctionalInterface
    private interface Batch {
        boolean run(Connection connection) throws SQLException;
    }

    private boolean inTransaction(Batch batch) throws SQLException {
        Connection connection = database.getConnection();
        synchronized (connection) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                boolean more = batch.run(connection);
                connection.commit();
                return more;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    private static String in(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }

    private static List<Long> ids(Connection connection, String sql) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) ids.add(rows.getLong(1));
        }
        return ids;
    }
}
