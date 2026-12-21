package com.itemgraph.retention;

import com.itemgraph.config.ItemGraphOperationalSettings;
import com.itemgraph.db.DatabaseManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceCleanupTest {
    private static final long CUTOFF = 1_000_000L;

    @TempDir
    Path directory;
    private DatabaseManager database;
    private Connection connection;
    private EvidenceCleanup cleanup;

    @BeforeEach
    void open() throws Exception {
        database = DatabaseManager.getInstance();
        database.initialize(directory.resolve("itemgraph.db"));
        connection = database.getConnection();
        cleanup = new EvidenceCleanup(database);
        execute("INSERT INTO ig_nodes (id, node_type, level_id, x, y, z) VALUES (1, 'CONTAINER', 'w', 1, 1, 1), (2, 'CONTAINER', 'w', 2, 2, 2)");
        execute("INSERT INTO ig_item_fingerprints (id, item_id, fingerprint_hash) VALUES (1, 'minecraft:stone', 'h')");
    }

    @AfterEach
    void close() throws Exception {
        execute("DELETE FROM ig_retention_runs");
        cleanup.loadHistory();
        database.close();
    }

    @Test
    void deletesOldRecordsWithTheirLinksAndKeepsNewOnes() throws Exception {
        observation(1, CUTOFF - 5_000);
        observation(2, CUTOFF - 4_000);
        observation(3, CUTOFF);
        edge(1, CUTOFF - 5_000, CUTOFF - 4_000, 1, 2);
        execute("INSERT INTO ig_observation_match_checks (observation_id, checked_at_ms, result) VALUES (1, 1, 'NO_MATCH'), (2, 1, 'NO_MATCH')");
        execute("INSERT INTO ig_audit_events (id, event_type, timestamp_ms) VALUES (1, 'PLAYER_JOIN', 5), (2, 'PLAYER_JOIN', " + CUTOFF + ")");

        assertEquals(3, EvidenceCleanup.count(connection, CUTOFF));
        EvidenceCleanup.Result result = cleanup.delete(CUTOFF, "test", () -> true);

        assertEquals(3, result.deleted());
        assertTrue(result.complete());
        assertEquals(1, count("ig_observations"));
        assertEquals(0, count("ig_inferred_edges"));
        assertEquals(0, count("ig_edge_evidence"));
        assertEquals(1, count("ig_audit_events"));
        assertEquals(CUTOFF, EvidenceCleanup.deletedBeforeMs());
        assertEquals(1, count("ig_retention_runs WHERE deleted_records = 3 AND completed_at_ms IS NOT NULL"));
    }

    /** A kept link must never lose the evidence that explains it. */
    @Test
    void keepsAnOldRecordThatSupportsANewerLink() throws Exception {
        observation(1, CUTOFF - 1_000);
        observation(2, CUTOFF + 1_000);
        edge(1, CUTOFF - 1_000, CUTOFF + 1_000, 1, 2);

        assertEquals(0, cleanup.delete(CUTOFF, "test", () -> true).deleted());
        assertEquals(2, count("ig_observations"));
        assertEquals(2, count("ig_edge_evidence"));
    }

    @Test
    void worksThroughMoreThanOneBatch() throws Exception {
        connection.setAutoCommit(false);
        for (int i = 1; i <= EvidenceCleanup.BATCH * 2 + 1; i++) observation(i, i);
        connection.commit();
        connection.setAutoCommit(true);
        assertEquals(EvidenceCleanup.BATCH * 2 + 1, cleanup.delete(CUTOFF, "test", () -> true).deleted());
        assertEquals(0, count("ig_observations"));
    }

    @Test
    void stopsWhenTheServerStopsAndSaysSo() throws Exception {
        observation(1, 1);
        assertFalse(cleanup.delete(CUTOFF, "test", () -> false).complete());
        assertEquals(1, count("ig_observations"));
        assertEquals(1, count("ig_retention_runs WHERE completed_at_ms IS NULL"));
    }

    @Test
    void refusesAFutureCutoff() {
        assertThrows(IllegalArgumentException.class,
                () -> cleanup.delete(System.currentTimeMillis() + 60_000, "test", () -> true));
    }

    @Test
    void settingKeepsEverythingUnlessGivenDays() {
        assertEquals(0, settings("indefinite").retentionDays());
        assertEquals(90, settings(" 90 ").retentionDays());
        for (String invalid : new String[] {"", "0", "6", "-30", "90d", "36501", "forever"}) {
            assertThrows(IllegalArgumentException.class, () -> settings(invalid), invalid);
        }
    }

    private static ItemGraphOperationalSettings settings(String retention) {
        return new ItemGraphOperationalSettings(10, true, 250, 20, 100, 30_000, true, retention);
    }

    private void observation(long id, long timestampMs) throws SQLException {
        execute("INSERT INTO ig_observations (id, source_type, timestamp_ms, node_id, target_node_id, fingerprint_id, action_type, amount, item_entity_uuid)"
                + " VALUES (" + id + ", 'ITEMGRAPH_INTERNAL', " + timestampMs + ", 1, 2, 1, 'DROP_ITEM', 1, 'e" + id + "')");
    }

    private void edge(long id, long start, long end, long from, long to) throws SQLException {
        execute("INSERT INTO ig_inferred_edges (id, from_node_id, to_node_id, fingerprint_id, amount, time_start, time_end, confidence, explanation, created_at)"
                + " VALUES (" + id + ", 1, 2, 1, 1, " + start + ", " + end + ", 0.9, 'x', 1)");
        execute("INSERT INTO ig_edge_evidence (edge_id, observation_id) VALUES (" + id + ", " + from + "), (" + id + ", " + to + ")");
        execute("INSERT INTO ig_edge_allocations (edge_id, observation_id, allocation_role, amount) VALUES (" + id + ", " + from
                + ", 'SOURCE', 1), (" + id + ", " + to + ", 'DESTINATION', 1)");
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private int count(String from) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + from)) {
            rows.next();
            return rows.getInt(1);
        }
    }
}
