package com.itemgraph.db;

import com.itemgraph.db.migration.MigrationRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseManagerTest {

    @Test
    void databaseSettingsToStringRedactsPassword() {
        DatabaseSettings settings = DatabaseSettings.mysqlMariaDb(
                "db.example", 3306, "itemgraph", "itemgraph", "super-secret", 5_000, true);

        String rendered = settings.toString();

        assertTrue(rendered.contains("password=<redacted>"));
        assertFalse(rendered.contains("super-secret"));
    }

    @Test
    void loopbackHostDetectionOnlyTreatsLocalLiteralsAsLoopback() {
        assertTrue(DatabaseManager.isLoopbackHost("localhost"));
        assertTrue(DatabaseManager.isLoopbackHost("127.0.0.1"));
        assertTrue(DatabaseManager.isLoopbackHost("[::1]"));
        assertFalse(DatabaseManager.isLoopbackHost("db.example"));
        assertFalse(DatabaseManager.isLoopbackHost("0.0.0.0"));
    }

    @Test
    void failedNetworkDatabaseDiagnosticsDoNotExposeEndpointsOrCredentials() {
        DatabaseManager databaseManager = DatabaseManager.getInstance();
        databaseManager.initialize(DatabaseSettings.mysqlMariaDb(
                "jdbc:mariadb://user:host-secret@127.0.0.1", 1, "private_database", "private_user",
                "database-secret", 250, true));

        String error = databaseManager.getLastError();

        assertNotNull(error);
        assertTrue(error.startsWith("Database initialization error"), error);
        assertFalse(error.contains("host-secret"), "database diagnostics must redact the configured host");
        assertFalse(error.contains("database-secret"), "database diagnostics must redact the password");
        assertFalse(error.contains("private_database"), "database diagnostics must redact the database name");
        assertFalse(error.contains("private_user"), "database diagnostics must redact the username");
    }

    @Test
    void jdbcCloseThatIgnoresInterruptCannotHoldServerShutdown(@TempDir Path tempDir) throws Exception {
        DatabaseManager database = DatabaseManager.getInstance();
        database.initialize(tempDir.resolve("close-stall.db"));
        Connection original = database.getConnection();
        CountDownLatch closeStarted = new CountDownLatch(1);
        CountDownLatch releaseClose = new CountDownLatch(1);
        CountDownLatch closeFinished = new CountDownLatch(1);
        AtomicReference<Thread> closeWorker = new AtomicReference<>();
        Connection blockedClose = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        closeWorker.set(Thread.currentThread());
                        closeStarted.countDown();
                        boolean interrupted = false;
                        while (releaseClose.getCount() != 0) {
                            try {
                                releaseClose.await();
                            } catch (InterruptedException ignored) {
                                interrupted = true;
                            }
                        }
                        try {
                            return method.invoke(original, args);
                        } catch (InvocationTargetException invocationFailure) {
                            throw invocationFailure.getCause();
                        } finally {
                            closeFinished.countDown();
                            if (interrupted) Thread.currentThread().interrupt();
                        }
                    }
                    try {
                        return method.invoke(original, args);
                    } catch (InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                });
        java.lang.reflect.Field connectionField = DatabaseManager.class.getDeclaredField("connection");
        connectionField.setAccessible(true);
        connectionField.set(database, blockedClose);

        long began = System.nanoTime();
        try {
            database.close();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
            assertTrue(closeStarted.await(1, TimeUnit.SECONDS));
            assertTrue(elapsedMs < 1_500, "DatabaseManager.close must have a fixed upper bound");
            assertFalse(database.isInitialized(), "closed state must be visible before the driver close completes");
            assertTrue(closeWorker.get().isAlive(), "a stuck close runs only on its daemon cleanup worker");
        } finally {
            releaseClose.countDown();
            assertTrue(closeFinished.await(2, TimeUnit.SECONDS));
        }
    }

    @AfterEach
    void tearDown() {
        DatabaseManager.getInstance().close();
    }

    @Test
    void testDatabaseInitializationAndMigrations(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("sub/itemgraph.db");
        DatabaseManager dbManager = DatabaseManager.getInstance();

        assertFalse(dbManager.isInitialized());
        dbManager.initialize(dbPath);

        assertTrue(dbManager.isInitialized());
        assertTrue(dbManager.isConnected());
        assertEquals(MigrationRunner.LATEST_VERSION, dbManager.getCurrentSchemaVersion());
        assertTrue(Files.exists(dbPath));

        Connection conn = dbManager.getConnection();
        assertNotNull(conn);

        // Verify tables exist
        List<String> tables = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")) {
            while (rs.next()) {
                tables.add(rs.getString("name"));
            }
        }

        assertTrue(tables.contains("ig_schema_migrations"), "ig_schema_migrations table must exist");
        assertTrue(tables.contains("ig_source_checkpoints"), "ig_source_checkpoints table must exist");
        assertTrue(tables.contains("ig_nodes"), "ig_nodes table must exist");
        assertTrue(tables.contains("ig_item_fingerprints"), "ig_item_fingerprints table must exist");
        assertTrue(tables.contains("ig_observations"), "ig_observations table must exist");
        assertTrue(tables.contains("ig_inferred_edges"), "ig_inferred_edges table must exist");
        assertTrue(tables.contains("ig_edge_evidence"), "ig_edge_evidence table must exist");
        assertTrue(tables.contains("ig_edge_allocations"), "ig_edge_allocations table must exist");
        assertTrue(tables.contains("ig_observation_groups"), "ig_observation_groups table must exist");
        assertTrue(tables.contains("ig_observation_group_members"), "ig_observation_group_members table must exist");
        assertTrue(tables.contains("ig_observation_match_checks"), "ig_observation_match_checks table must exist");
        assertTrue(tables.contains("ig_api_sources"), "ig_api_sources table must exist");
        assertTrue(tables.contains("ig_fingerprint_components"),
                "component metadata index must remain ItemGraph-owned");

        List<String> nodeColumns = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(ig_nodes)")) {
            while (rs.next()) {
                nodeColumns.add(rs.getString("name"));
            }
        }
        assertTrue(nodeColumns.contains("external_key"), "ig_nodes.external_key must exist");

        List<String> fingerprintColumns = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(ig_item_fingerprints)")) {
            while (rs.next()) {
                fingerprintColumns.add(rs.getString("name"));
            }
        }
        assertTrue(fingerprintColumns.contains("component_index_state"),
                "legacy and partial component index state must be explicit");

        // Verify unique constraint on ig_observations(source_type, source_event_id)
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO ig_nodes (id, node_type, level_id) VALUES (1, 'PLAYER', 'minecraft:overworld')");
            stmt.execute("INSERT INTO ig_item_fingerprints (id, item_id, fingerprint_hash) VALUES (1, 'minecraft:diamond', 'hash123')");
            stmt.execute("INSERT INTO ig_observations (source_type, source_event_id, timestamp_ms, node_id, fingerprint_id, action_type, amount) " +
                    "VALUES ('GRIEFLOGGER', 100, 1000, 1, 1, 'DROP_ITEM', 1)");

            // Attempting duplicate insert should fail due to unique constraint
            assertThrows(SQLException.class, () -> {
                stmt.execute("INSERT INTO ig_observations (source_type, source_event_id, timestamp_ms, node_id, fingerprint_id, action_type, amount) " +
                        "VALUES ('GRIEFLOGGER', 100, 2000, 1, 1, 'DROP_ITEM', 1)");
            });

            // INSERT OR IGNORE should succeed without error
            int affected = stmt.executeUpdate("INSERT OR IGNORE INTO ig_observations (source_type, source_event_id, timestamp_ms, node_id, fingerprint_id, action_type, amount) " +
                    "VALUES ('GRIEFLOGGER', 100, 2000, 1, 1, 'DROP_ITEM', 1)");
            assertEquals(0, affected);
        }

        // V6/V7 adds the correlation bookkeeping columns the engine's incremental scan is
        // driven by; a fresh observation must start life unevaluated (NULL).
        List<String> observationColumns = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(ig_observations)")) {
            while (rs.next()) {
                observationColumns.add(rs.getString("name"));
            }
        }
        assertTrue(observationColumns.contains("correlated_at"), "ig_observations.correlated_at must exist");
        assertTrue(observationColumns.contains("correlation_status"), "ig_observations.correlation_status must exist");
        assertTrue(observationColumns.contains("timestamp_end_ms"), "ig_observations.timestamp_end_ms must exist for session intervals");

        List<String> edgeColumns = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(ig_inferred_edges)")) {
            while (rs.next()) {
                edgeColumns.add(rs.getString("name"));
            }
        }
        assertTrue(edgeColumns.contains("edge_state"), "ig_inferred_edges.edge_state must preserve superseded historical inferences");

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT correlated_at, correlation_status FROM ig_observations")) {
            assertTrue(rs.next());
            rs.getLong("correlated_at");
            assertTrue(rs.wasNull(), "a newly ingested observation must not be marked correlated");
            assertEquals("PENDING", rs.getString("correlation_status"));
        }

        // Verify re-initializing does not fail and migrations are idempotent
        dbManager.close();
        dbManager.initialize(dbPath);
        assertEquals(MigrationRunner.LATEST_VERSION, dbManager.getCurrentSchemaVersion());
    }

    /**
     * Phase 6 query commands read through their own connection rather than the shared
     * writer one, so a lookup running on the query worker cannot observe rows inside an
     * ingestion transaction that is about to roll back. The read-only intent is enforced
     * by SQLite ({@code PRAGMA query_only}), not merely documented — a query path that
     * could write would make "reads only" an unverified claim.
     */
    @Test
    void testReadOnlyConnectionSeesCommittedDataAndRefusesWrites(@TempDir Path tempDir) throws Exception {
        DatabaseManager dbManager = DatabaseManager.getInstance();

        // Before initialization there is nothing to read, and that must be an explicit
        // failure rather than a connection to an empty file created as a side effect.
        assertThrows(SQLException.class, dbManager::openReadOnlyConnection);

        dbManager.initialize(tempDir.resolve("itemgraph.db"));
        try (Statement stmt = dbManager.getConnection().createStatement()) {
            stmt.execute("INSERT INTO ig_nodes (id, node_type, level_id) VALUES (7, 'PLAYER', 'minecraft:overworld')");
        }

        try (Connection readConn = dbManager.openReadOnlyConnection()) {
            assertNotSame(dbManager.getConnection(), readConn, "queries must not borrow the writer connection");

            try (Statement stmt = readConn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT node_type FROM ig_nodes WHERE id = 7")) {
                assertTrue(rs.next(), "committed rows must be visible to the reader");
                assertEquals("PLAYER", rs.getString(1));
            }

            assertThrows(SQLException.class, () -> {
                try (Statement stmt = readConn.createStatement()) {
                    stmt.execute("INSERT INTO ig_nodes (id, node_type, level_id) VALUES (8, 'PLAYER', 'minecraft:overworld')");
                }
            }, "a query connection must not be able to write");
        }

        // Closing the reader must not disturb the shared writer connection.
        assertTrue(dbManager.isInitialized());
        try (Statement stmt = dbManager.getConnection().createStatement()) {
            stmt.execute("INSERT INTO ig_nodes (id, node_type, level_id) VALUES (9, 'PLAYER', 'minecraft:overworld')");
        }
    }

    @Test
    void optionalIndexPolicyCanBeToggledAcrossRestartsWithoutRemovingUniqueConstraints(@TempDir Path tempDir)
            throws Exception {
        DatabaseManager db = DatabaseManager.getInstance();
        Path path = tempDir.resolve("itemgraph.db");

        db.initialize(DatabaseSettings.sqlite(path, false));
        assertFalse(hasIndex(db.getConnection(), "ig_observations", "idx_obs_time_fp"));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_source_unique"));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_internal_dedup"));
        assertTrue(hasIndex(db.getConnection(), "ig_nodes", "idx_nodes_external_key"));
        assertTrue(hasIndex(db.getConnection(), "ig_audit_events", "idx_audit_events_source_unique"));

        db.close();
        db.initialize(DatabaseSettings.sqlite(path, true));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_time_fp"));
        assertTrue(hasIndex(db.getConnection(), "ig_grieflogger_lookup", "idx_gl_lookup_subject"));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_action_pending"));
        assertFalse(hasIndex(db.getConnection(), "ig_observations", "idx_obs_action_type"));
        assertFalse(hasIndex(db.getConnection(), "ig_observations", "idx_obs_correlation_pending"));

        db.close();
        db.initialize(DatabaseSettings.sqlite(path, false));
        assertFalse(hasIndex(db.getConnection(), "ig_observations", "idx_obs_time_fp"));
        assertFalse(hasIndex(db.getConnection(), "ig_grieflogger_lookup", "idx_gl_lookup_subject"));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_source_unique"));
        assertTrue(hasIndex(db.getConnection(), "ig_observations", "idx_obs_internal_dedup"));
        assertTrue(hasIndex(db.getConnection(), "ig_nodes", "idx_nodes_external_key"));
        assertTrue(hasIndex(db.getConnection(), "ig_audit_events", "idx_audit_events_source_unique"));
    }

    private static boolean hasIndex(Connection connection, String table, String expectedName) throws SQLException {
        for (String tableName : List.of(table, table.toUpperCase(java.util.Locale.ROOT))) {
            try (ResultSet indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null,
                    tableName, false, false)) {
                while (indexes.next()) {
                    if (expectedName.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) return true;
                }
            }
        }
        return false;
    }
}
