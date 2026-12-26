package com.itemgraph.ingest;

import com.itemgraph.db.DatabaseManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GriefLogger beside ItemGraph logs the same events; only what ItemGraph missed may be stored. */
class NativeCaptureCoverageTest {
    private static final String ALICE = "10920508-d5d8-3eed-93d2-92f193afe7d7";
    private static final String BOB = "f0b5d9d8-2cac-3599-aa08-a61237f4e827";
    private static final int ADD = 1, DROP = 2;
    private static final long NOW = System.currentTimeMillis();
    private static final long HOUR = 3_600_000L;

    @TempDir
    Path directory;

    private Path source;
    private final DatabaseManager database = DatabaseManager.getInstance();
    private long captureStart;

    @BeforeEach
    void createDatabases() throws Exception {
        source = directory.resolve("grieflogger.db");
        inSource("CREATE TABLE materials (id integer PRIMARY KEY, name text NOT NULL UNIQUE)",
                "CREATE TABLE users (id integer PRIMARY KEY, name text NOT NULL, uuid text DEFAULT NULL UNIQUE)",
                "CREATE TABLE levels (id integer PRIMARY KEY, name text NOT NULL UNIQUE)",
                "CREATE TABLE blocks (time integer, user integer, level integer, x integer, y integer, z integer,"
                        + " type integer, action integer)",
                "INSERT INTO users VALUES (1, 'Alice', '" + ALICE + "'), (2, 'Bob', '" + BOB + "')",
                "INSERT INTO levels VALUES (1, 'minecraft:overworld')",
                "INSERT INTO materials VALUES (1, 'emerald'), (2, 'dirt')");
        for (String table : List.of("items", "containers")) {
            inSource("CREATE TABLE " + table + " (time integer, user integer, level integer, x integer, y integer,"
                    + " z integer, type integer, data blob, amount integer, action integer)");
        }
        database.initialize(directory.resolve("itemgraph.db"));
    }

    @AfterEach
    void close() {
        database.close();
    }

    @Test
    void rowsFromTheRunningSessionAreLeftOutAndOlderOnesKept() throws Exception {
        captureStart = NOW - HOUR;
        logged("containers", NOW - 2 * HOUR, 1, 7, ADD);
        logged("containers", NOW - 60_000, 1, 10, ADD);
        logged("items", NOW, 1, 10, DROP);

        IngestionService service = service();
        assertEquals(1, ingest(service));
        assertEquals(List.of("ADD_ITEM 7"), griefLoggerCopies());
        assertEquals(2, service.getSkippedSourceRows());
        assertEquals(0, ingest(service), "skipped rows must not be read again");
    }

    @Test
    void griefLoggerStaysTheSourceWhileItemGraphRecordsNothing() throws Exception {
        captureStart = 0;
        logged("containers", NOW, 1, 10, ADD);

        assertEquals(1, ingest(service()));
    }

    @Test
    void rowsFromATimeWithoutItemGraphAreKept() throws Exception {
        captureStart = NOW - 10 * HOUR;
        ingest(service());
        audit("PLAYER_QUIT", NOW - 8 * HOUR);
        captureStart = NOW - HOUR;
        logged("containers", NOW - 9 * HOUR, 1, 1, ADD);
        logged("containers", NOW - 8 * HOUR + 40, 1, 2, ADD);
        logged("containers", NOW - 4 * HOUR, 1, 3, ADD);
        logged("containers", NOW - HOUR / 2, 1, 4, ADD);

        ingest(service());

        assertEquals(List.of("ADD_ITEM 3"), griefLoggerCopies());
    }

    @Test
    void copiesFromOlderVersionsAreArchivedAndTheTrailIsRestored() throws Exception {
        long t = NOW - 5 * HOUR;
        inTarget("INSERT INTO ig_nodes (id, node_type, owner_uuid, level_id, x, y, z, custom_label) VALUES"
                        + " (1, 'PLAYER', '" + ALICE + "', 'minecraft:overworld', 0, 0, 0, 'Alice'),"
                        + " (2, 'PLAYER', '" + BOB + "', 'minecraft:overworld', 0, 0, 0, 'Bob'),"
                        + " (3, 'CONTAINER', NULL, 'minecraft:overworld', 1, 2, 3, NULL),"
                        + " (4, 'GROUND', NULL, 'minecraft:overworld', 5, 2, 3, NULL)",
                "INSERT INTO ig_item_fingerprints (id, item_id, fingerprint_hash) VALUES (1, 'minecraft:emerald', 'e')");
        // ItemGraph's own chest visit, drop and pickup, then GriefLogger's copies of all three, the
        // chest visit split into its stacks.
        stored(1, "ITEMGRAPH_INTERNAL", null, t, 1, 3, "ADD_ITEM", 5, "PENDING", null);
        inTarget("UPDATE ig_observations SET timestamp_end_ms = " + (t + 60_000) + " WHERE id = 1");
        stored(2, "ITEMGRAPH_INTERNAL", null, t + 70_000, 1, 4, "DROP_ITEM", 10, "CLOSED_UNRESOLVED", "'entity'");
        stored(3, "ITEMGRAPH_INTERNAL", null, t + 75_000, 4, 2, "PICKUP_ITEM", 10, "SOURCE_AMBIGUOUS", "'entity'");
        stored(4, "GRIEFLOGGER", IngestionService.CONTAINER_EVENT_ID_OFFSET + 1, t + 60_002, 1, 3, "ADD_ITEM", 3, "PENDING", null);
        stored(8, "GRIEFLOGGER", IngestionService.CONTAINER_EVENT_ID_OFFSET + 2, t + 60_002, 1, 3, "ADD_ITEM", 2, "PENDING", null);
        stored(5, "GRIEFLOGGER", 1L, t + 70_040, 1, 4, "DROP_ITEM", 10, "CLOSED_UNRESOLVED", null);
        stored(6, "GRIEFLOGGER", 2L, t + 75_050, 4, 2, "PICKUP_ITEM", 10, "SOURCE_AMBIGUOUS", null);
        // Nothing of ItemGraph's own matches this one.
        stored(7, "GRIEFLOGGER", 3L, t + 90_000, 1, 4, "DROP_ITEM", 3, "CLOSED_UNRESOLVED", null);
        inTarget("INSERT INTO ig_observation_groups VALUES (1, 'AMBIGUOUS', 'SIGNATURE_WITHOUT_SHARED_ENTITY_UUID', '', 0)",
                "INSERT INTO ig_observation_group_members (group_id, observation_id, member_role) VALUES (1, 3, 'CANDIDATE'), (1, 6, 'CANDIDATE')",
                "INSERT INTO ig_observation_match_checks VALUES (2, 0, 'NO_MATCH'), (3, 0, 'AMBIGUOUS'), (5, 0, 'NO_MATCH'), (6, 0, 'AMBIGUOUS')");
        captureStart = NOW;

        IngestionService service = service();
        ingest(service);
        assertTrue(service.runCorrelation().success());

        assertEquals(List.of("DROP_ITEM 3"), griefLoggerCopies());
        assertEquals(List.of("4", "5", "6", "8"), strings(
                "SELECT original_observation_id FROM ig_legacy_observation_evidence ORDER BY 1"));
        assertEquals(List.of("1->2 10"), strings("SELECT from_node_id || '->' || to_node_id || ' ' || amount"
                + " FROM ig_inferred_edges WHERE edge_state = 'ACTIVE'"));
    }

    @Test
    void historyIsImportedOnceWithoutEventsItemGraphRecorded() throws Exception {
        captureStart = NOW - HOUR;
        inSource("INSERT INTO blocks VALUES (" + (NOW - 2 * HOUR) + ", 1, 1, 0, 0, 0, 2, 0)",
                "INSERT INTO blocks VALUES (" + (NOW - 1_000) + ", 1, 1, 0, 0, 0, 2, 0)");
        audit("BREAK_BLOCK", NOW - 1_000);
        IngestionService service = service();
        ingest(service);
        GriefLoggerHistoricalImporter importer = importer();

        assertTrue(importer.hasNewHistory());
        importer.importAll();
        assertEquals(List.of(Long.toString(NOW - 2 * HOUR)), strings("SELECT timestamp_ms FROM ig_grieflogger_lookup"));
        assertFalse(importer().hasNewHistory());

        audit("PLACE_BLOCK", NOW);
        inSource("INSERT INTO blocks VALUES (" + NOW + ", 1, 1, 0, 0, 0, 2, 1)");
        assertFalse(importer().hasNewHistory(), "ItemGraph recorded this block itself");

        inSource("INSERT INTO blocks VALUES (" + (NOW + 5_000) + ", 1, 1, 9, 0, 0, 2, 1)");
        assertTrue(importer().hasNewHistory(), "ItemGraph ran but did not record this block");
        assertEquals(1, importer().importAll().rowsImported(), "only the new row is stored");
        assertFalse(importer().hasNewHistory());
        assertEquals(0, importer().importAll().rowsImported());
        assertEquals(2, lookup().size(), "the lookup shows the rows of both imports");
    }

    @Test
    void anImportOfAnOlderVersionIsContinued() throws Exception {
        inSource("INSERT INTO blocks VALUES (" + (NOW - 2 * HOUR) + ", 1, 1, 0, 0, 0, 2, 0)");
        importer().importAll();
        inTarget("DELETE FROM ig_source_checkpoints WHERE source_name LIKE 'grieflogger_history%'");
        assertEquals(1, lookup().size());

        inSource("INSERT INTO blocks VALUES (" + (System.currentTimeMillis() + 1_000) + ", 1, 1, 0, 0, 0, 2, 1)");
        assertTrue(importer().hasNewHistory());
        assertEquals(1, importer().importAll().rowsImported());
        assertEquals(2, lookup().size());
    }

    @Test
    void anotherDatabaseAtTheSamePathIsImportedInFull() throws Exception {
        inSource("INSERT INTO blocks VALUES (" + (NOW - 2 * HOUR) + ", 1, 1, 0, 0, 0, 2, 0)");
        importer().importAll();
        inSource("DELETE FROM blocks",
                "INSERT INTO blocks VALUES (" + (NOW - 3 * HOUR) + ", 1, 1, 0, 0, 0, 2, 0), ("
                        + (NOW - 3 * HOUR + 5_000) + ", 1, 1, 0, 0, 0, 2, 1)");

        assertTrue(importer().hasNewHistory());
        importer().importAll();
        assertEquals(2, lookup().size(), "the replaced history is no longer shown");
    }

    @Test
    void aRowAlreadyKeptAsMovementIsNotShownAgainFromTheImport() throws Exception {
        captureStart = NOW - HOUR;
        logged("containers", NOW - 2 * HOUR, 1, 7, ADD);
        ingest(service());
        importer().importAll();

        assertEquals(1, lookup().size());
    }

    @Test
    void griefLoggerDoesNotBringBackWhatTheSettingsLeaveOut() throws Exception {
        captureStart = 0;
        inSource("CREATE TABLE commands (time integer, user integer, level integer, x integer, y integer, z integer, command text)",
                "INSERT INTO commands VALUES (1000, 1, 1, 0, 0, 0, '/login secret'), (2000, 1, 1, 0, 0, 0, '/home')",
                "INSERT INTO blocks VALUES (3000, 1, 1, 0, 0, 0, 2, 0)");
        logged("containers", 4_000, 1, 1, ADD);
        logged("containers", 5_000, 2, 2, ADD);
        InternalObservationService.getInstance().configureRecording(com.itemgraph.recording.RecordingRules.of(java.util.Map.of(
                "record.blocks", false, "exclude.commands", List.of("login"), "exclude.players", List.of("Alice2", "bob"))));
        try {
            assertEquals(1, ingest(service()));
            assertEquals(List.of("ADD_ITEM 1"), griefLoggerCopies());
            importer().importAll();
            assertEquals(List.of("2000", "4000"), strings("SELECT timestamp_ms FROM ig_grieflogger_lookup ORDER BY 1"));
            assertFalse(importer().hasNewHistory());
        } finally {
            InternalObservationService.getInstance().configureRecording(com.itemgraph.recording.RecordingRules.EVERYTHING);
        }
    }

    private List<?> lookup() throws SQLException {
        try (Connection connection = database.openReadOnlyConnection()) {
            var filters = new com.itemgraph.query.AuditLookupFilters(List.of(), List.of(), List.of(), List.of(), 20.0,
                    com.itemgraph.query.QueryWindow.unbounded());
            return new com.itemgraph.query.UnifiedEvidenceQueryService().findFiltered(
                    connection, filters, "minecraft:overworld", 1, 2, 3, 20, 0);
        }
    }

    private IngestionService service() {
        IngestionService service = new IngestionService(new GriefLoggerAdapter(source), database);
        service.setCaptureStart(() -> captureStart);
        return service;
    }

    private GriefLoggerHistoricalImporter importer() throws SQLException {
        NativeCaptureCoverage coverage = new NativeCaptureCoverage();
        coverage.open(database.getConnection(), captureStart);
        return new GriefLoggerHistoricalImporter(new GriefLoggerAdapter(source), database, coverage);
    }

    private static int ingest(IngestionService service) {
        IngestionResult result = service.runIngestion();
        assertTrue(result.success(), String.valueOf(result));
        return result.itemsIngested() + result.containersIngested();
    }

    private void logged(String table, long time, int user, int amount, int action) throws SQLException {
        inSource("INSERT INTO " + table + " VALUES (" + time + ", " + user + ", 1, 1, 2, 3, 1, NULL, "
                + amount + ", " + action + ")");
    }

    private void stored(long id, String sourceType, Long sourceId, long time, long from, long to, String action,
                        int amount, String status, String entity) throws SQLException {
        inTarget("INSERT INTO ig_observations (id, source_type, source_event_id, timestamp_ms, node_id, target_node_id,"
                + " fingerprint_id, action_type, amount, correlation_status, correlated_at, item_entity_uuid) VALUES ("
                + id + ", '" + sourceType + "', " + sourceId + ", " + time + ", " + from + ", " + to + ", 1, '" + action
                + "', " + amount + ", '" + status + "', " + (status.equals("PENDING") ? "NULL" : "1") + ", " + entity + ")");
    }

    private void audit(String type, long time) throws SQLException {
        inTarget("INSERT INTO ig_audit_events (event_type, timestamp_ms, player_uuid) VALUES ('" + type + "', "
                + time + ", '" + ALICE + "')");
    }

    private List<String> griefLoggerCopies() throws SQLException {
        return strings("SELECT action_type || ' ' || amount FROM ig_observations WHERE source_type = 'GRIEFLOGGER' ORDER BY id");
    }

    private List<String> strings(String sql) throws SQLException {
        List<String> values = new ArrayList<>();
        try (Statement statement = database.getConnection().createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) values.add(rows.getString(1));
        }
        return values;
    }

    private void inTarget(String... statements) throws SQLException {
        try (Statement statement = database.getConnection().createStatement()) {
            for (String sql : statements) statement.execute(sql);
        }
    }

    private void inSource(String... statements) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + source);
             Statement statement = connection.createStatement()) {
            for (String sql : statements) statement.execute(sql);
        }
    }
}
