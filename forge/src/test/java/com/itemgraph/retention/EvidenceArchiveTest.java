package com.itemgraph.retention;

import com.itemgraph.audit.AuditService;
import com.itemgraph.db.DatabaseCompaction;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import com.itemgraph.retention.EvidenceArchive.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Moves old evidence into a file and back on every backend, with stops at every step. */
class EvidenceArchiveTest {
    private static final long CUTOFF = 1_700_000_000_000L;
    private static final long OLD = Long.MIN_VALUE;
    private static final BooleanSupplier RUNNING = () -> true;
    /** Children before parents, so the list also works for deleting. */
    private static final List<String> TABLES = List.of("ig_edge_allocations", "ig_edge_evidence", "ig_inferred_edges",
            "ig_observation_group_members", "ig_observation_groups", "ig_observation_match_checks",
            "ig_observation_dispositions", "ig_audit_event_supersessions", "ig_audit_events", "ig_item_transformations",
            "ig_legacy_observation_evidence", "ig_observations", "ig_fingerprint_contents", "ig_fingerprint_components",
            "ig_item_fingerprints", "ig_nodes");

    enum Backend {
        SQLITE(null), MARIADB("ITEMGRAPH_TEST_MARIADB"), MYSQL("ITEMGRAPH_TEST_MYSQL");

        private final String variable;

        Backend(String variable) {
            this.variable = variable;
        }
    }

    @TempDir
    Path directory;
    private final DatabaseManager database = DatabaseManager.getInstance();
    private final EvidenceArchive archive = new EvidenceArchive(database);
    private Connection connection;

    private void open(Backend backend) throws Exception {
        if (backend == Backend.SQLITE) {
            database.initialize(directory.resolve("itemgraph.db"));
        } else {
            String url = System.getenv(backend.variable + "_URL");
            assumeTrue(url != null && !url.isBlank(), "No endpoint configured for " + backend);
            URI endpoint = URI.create(url.substring("jdbc:".length()));
            database.initialize(DatabaseSettings.mysqlMariaDb(endpoint.getHost(), endpoint.getPort(),
                    endpoint.getPath().replaceFirst("^/", ""), System.getenv(backend.variable + "_USER"),
                    System.getenv(backend.variable + "_PASSWORD"), 5_000, true,
                    backend == Backend.MYSQL ? "trust" : "disable"));
            com.itemgraph.config.ItemGraphSettings.start(new com.itemgraph.config.SettingsStore() {
                @Override
                public Object read(com.itemgraph.config.Setting setting) {
                    return setting.key().equals("retention.archive_folder") ? directory.resolve("archives").toString()
                            : setting.defaultValue();
                }

                @Override
                public void write(com.itemgraph.config.Setting setting, Object value) { }

                @Override
                public String fileOf(com.itemgraph.config.Setting setting) {
                    return "";
                }
            });
        }
        assertTrue(database.isInitialized(), database.getLastError());
        connection = database.getConnection();
        empty();
        fill();
        new EvidenceCleanup(database).loadHistory();
        archive.loadHistory();
    }

    @AfterEach
    void close() throws Exception {
        if (connection != null) {
            empty();
            new EvidenceCleanup(database).loadHistory();
            archive.loadHistory();
        }
        database.close();
        com.itemgraph.config.ItemGraphSettings.useDefaults();
    }

    @ParameterizedTest
    @EnumSource(Backend.class)
    void everyRowComesBackExactlyAsItWas(Backend backend) throws Exception {
        open(backend);
        Map<String, List<String>> before = dump();
        List<String> violations = new AuditService().audit(connection).violationDetails();

        EvidenceArchive.Result moved = archive.archive(OLD, CUTOFF, "Admin", RUNNING);

        assertTrue(moved.complete());
        assertEquals(9, moved.records(), "4 observations, 2 audit events, 2 transformations, 1 legacy row");
        assertEquals(List.of("5", "6", "7", "8"), ids("ig_observations"), "a newer link and a transfer that ended later keep theirs");
        assertEquals(List.of("3"), ids("ig_inferred_edges"));
        assertEquals(List.of("3"), ids("ig_audit_events"));
        assertEquals(List.of("3"), ids("ig_item_transformations"));
        assertEquals(before.get("ig_item_fingerprints"), dump().get("ig_item_fingerprints"));
        assertEquals(CUTOFF, EvidenceArchive.archivedBeforeMs());
        assertEquals(State.ARCHIVED, only().state());
        assertEquals(new EvidenceArchive.Check(moved.name(), 9, 9, CUTOFF), archive.check(moved.name()));

        EvidenceArchive.Result back = archive.restore(moved.name(), "Admin", RUNNING);

        assertEquals(9, back.records());
        assertEquals(before, dump());
        assertEquals(0, EvidenceArchive.archivedBeforeMs());
        assertEquals(State.RESTORED, only().state());
        assertEquals(0, archive.restore(moved.name(), "Admin", RUNNING).records(), "twice changes nothing");
        assertEquals(before, dump());
        assertEquals(violations, new AuditService().audit(connection).violationDetails());
    }

    /** The file lists everything it needs, so it also restores into a database that lost all of it. */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void restoresIntoAnEmptyDatabase(Backend backend) throws Exception {
        open(backend);
        String name = archive.archive(OLD, CUTOFF, "Admin", RUNNING).name();
        empty();

        assertEquals(9, archive.restore(name, "Admin", RUNNING).records());

        assertEquals(List.of("1", "2", "3", "4", "8"), ids("ig_observations"), "8 is the copy that a moved link cites");
        assertEquals(List.of("1", "2", "3", "4"), ids("ig_item_fingerprints"), "with the items inside the box in the box");
        assertEquals(State.RESTORED, only().state());
    }

    /** Stops after every possible number of steps, as a server stop does, and goes on at the next start. */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void aStopAtAnyStepLosesNothing(Backend backend) throws Exception {
        open(backend);
        Map<String, List<String>> before = dump();
        boolean complete = false;
        for (int steps = 0; !complete; steps++) {
            assertTrue(steps < 200);
            EvidenceArchive.Result result = archive.archive(OLD, CUTOFF, "Admin", stopAfter(steps));
            complete = result.complete();
            new EvidenceArchive(database).resume(RUNNING);
            if (archive.list().isEmpty()) {
                assertEquals(before, dump(), "stopped while writing: nothing may be gone");
                assertEquals(List.of(), archive.fileNames());
                continue;
            }
            assertEquals(State.ARCHIVED, only().state());
            String name = only().name();
            boolean restored = false;
            for (int restoreSteps = 0; !restored; restoreSteps++) {
                assertTrue(restoreSteps < 200);
                restored = archive.restore(name, "Admin", stopAfter(restoreSteps)).complete();
                new EvidenceArchive(database).resume(RUNNING);
                assertEquals(before, dump());
                assertEquals(State.RESTORED, only().state());
                if (!restored) archive.delete(new EvidenceCleanup(database), OLD, CUTOFF, "test", RUNNING);
            }
            Files.delete(archive.file(name));
            execute("DELETE FROM ig_evidence_archives");
        }
    }

    /** The process can also die between two statements; the next start finds the state it left. */
    @Test
    void aCrashWhileWritingLeavesTheRecordsAndRemovesTheFile() throws Exception {
        open(Backend.SQLITE);
        Map<String, List<String>> before = dump();
        for (String left : List.of(".part", ".jsonl.gz")) {
            execute("INSERT INTO ig_evidence_archives (archive_name, state, from_ms, cutoff_ms, created_at_ms, requested_by,"
                    + " record_count, file_bytes) VALUES ('until-x', 'WRITING', 0, " + CUTOFF + ", 1, 'Admin', 0, 0)");
            Files.createDirectories(archive.folder());
            Files.writeString(archive.folder().resolve("until-x" + left), "half a file");
            archive.resume(RUNNING);
            assertEquals(List.of(), archive.list());
            try (var files = Files.list(archive.folder())) {
                assertEquals(0, files.count(), left);
            }
        }
        assertEquals(before, dump());
    }

    @Test
    void aFullDiskKeepsTheRecords() throws Exception {
        open(Backend.SQLITE);
        Map<String, List<String>> before = dump();
        Files.writeString(directory.resolve("archives"), "a file where the folder should be");
        assertThrows(IOException.class, () -> archive.archive(OLD, CUTOFF, "Admin", RUNNING));
        assertEquals(before, dump());
        assertEquals(List.of(), archive.list());
    }

    /** Deleting goes on only while the file proves that it holds the records. */
    @Test
    void aDamagedFileStopsDeletingAndRestoring() throws Exception {
        open(Backend.SQLITE);
        AtomicInteger steps = new AtomicInteger();
        String name = null;
        while (name == null) { // stop once the file is written, before all records are gone
            execute("DELETE FROM ig_evidence_archives");
            archive.archive(OLD, CUTOFF, "Admin", stopAfter(steps.getAndIncrement()));
            name = archive.list().isEmpty() ? null : only().name();
        }
        assertEquals(State.MOVING, only().state());
        Path file = archive.file(name);
        byte[] good = Files.readAllBytes(file);
        List<String> left = ids("ig_observations");
        for (byte[] bad : List.of(java.util.Arrays.copyOf(good, good.length / 2), new byte[0], flipped(good))) {
            Files.write(file, bad);
            archive.resume(RUNNING);
            assertEquals(State.MOVING, only().state());
            assertEquals(left, ids("ig_observations"));
        }
        Files.write(file, good);
        archive.resume(RUNNING);
        assertEquals(State.ARCHIVED, only().state());

        Files.write(file, flipped(good));
        Map<String, List<String>> before = dump();
        String archived = name;
        assertThrows(IOException.class, () -> archive.restore(archived, "Admin", RUNNING));
        assertEquals(before, dump());
        assertEquals(State.ARCHIVED, only().state());
    }

    /** Someone edits a record and also fixes the hash inside the file. */
    @Test
    void anEditedFileIsRecognized() throws Exception {
        open(Backend.SQLITE);
        String name = archive.archive(OLD, CUTOFF, "Admin", RUNNING).name();
        Path file = archive.file(name);
        List<ArchiveFile.Row> rows = new ArrayList<>();
        ArchiveFile.Summary summary = ArchiveFile.read(file, rows::add);
        Files.delete(file);
        try (ArchiveFile.Writer forged = new ArchiveFile.Writer(file, summary.schemaVersion(), summary.fromMs(),
                summary.cutoffMs(), summary.createdAtMs())) {
            for (ArchiveFile.Row row : rows) {
                if (row.table().equals("ig_observations")) row.values().set(row.columns().indexOf("amount"), 99L);
                forged.row(row);
            }
            forged.finish();
        }
        IOException refused = assertThrows(IOException.class, () -> archive.restore(name, "Admin", RUNNING));
        assertTrue(refused.getMessage().contains("was changed"), refused.getMessage());
        assertEquals(List.of("5", "6", "7", "8"), ids("ig_observations"));
    }

    @Test
    void anArchiveOfAnotherDatabaseIsRefusedBeforeTheFirstChange() throws Exception {
        open(Backend.SQLITE);
        String name = archive.archive(OLD, CUTOFF, "Admin", RUNNING).name();
        execute("DELETE FROM ig_evidence_archives");
        execute("UPDATE ig_item_fingerprints SET fingerprint_hash = 'other' WHERE id = 1");
        Map<String, List<String>> before = dump();
        assertThrows(EvidenceArchive.ArchiveConflict.class, () -> archive.restore(name, "Admin", RUNNING));
        assertEquals(before, dump());
        assertEquals(List.of(), archive.list());
        assertThrows(IOException.class, () -> archive.restore("../itemgraph", "Admin", RUNNING));
    }

    /** Restored records are safe from the daily cleanup for a while, and leave again with the next archive. */
    @Test
    void restoredRecordsAreHeld() throws Exception {
        open(Backend.SQLITE);
        long now = System.currentTimeMillis();
        assertEquals(Long.MIN_VALUE, archive.heldBeforeMs(now, 14));
        String first = archive.archive(OLD, CUTOFF, "Admin", RUNNING).name();
        assertEquals(Long.MIN_VALUE, archive.heldBeforeMs(now, 14));
        archive.restore(first, "Admin", RUNNING);
        assertEquals(CUTOFF, archive.heldBeforeMs(System.currentTimeMillis(), 14));
        assertEquals(Long.MIN_VALUE, archive.heldBeforeMs(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(15), 14));

        new EvidenceCleanup(database).delete(CUTOFF, CUTOFF + 1, "daily", RUNNING);
        assertEquals(9, EvidenceCleanup.count(connection, CUTOFF), "the restored records stay");
        String second = archive.archive(OLD, CUTOFF, "Admin", RUNNING).name();
        assertFalse(first.equals(second));
        assertEquals(List.of(State.ARCHIVED, State.ARCHIVED), archive.list().stream().map(EvidenceArchive.Entry::state).toList());
        assertEquals(CUTOFF, EvidenceArchive.archivedBeforeMs());
    }

    @Test
    void nothingToArchiveLeavesNoFile() throws Exception {
        open(Backend.SQLITE);
        EvidenceArchive.Result result = archive.archive(OLD, 1, "Admin", RUNNING);
        assertNull(result.name());
        assertTrue(result.complete());
        assertEquals(List.of(), archive.fileNames());
        assertEquals(List.of(), archive.list());
    }

    @Test
    void compactionRunsOnceAtTheNextStart() throws Exception {
        open(Backend.SQLITE);
        connection.setAutoCommit(false);
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO ig_audit_events (event_type, timestamp_ms, detail) VALUES ('CHAT', 1, ?)")) {
            for (int i = 0; i < 20_000; i++) {
                insert.setString(1, "a longer line of chat, number " + i);
                insert.addBatch();
            }
            insert.executeBatch();
        }
        connection.commit();
        connection.setAutoCommit(true);
        execute("DELETE FROM ig_audit_events WHERE timestamp_ms = 1");
        Map<String, List<String>> before = dump();
        DatabaseCompaction.Space large = DatabaseCompaction.space(connection, database.getSettings());
        assertTrue(large.unusedPercent() > 50, large.toString());

        database.initialize(directory.resolve("itemgraph.db"));
        connection = database.getConnection();
        assertEquals(large.fileBytes(), DatabaseCompaction.space(connection, database.getSettings()).fileBytes(), "off by default");

        DatabaseCompaction.request(connection, "Admin");
        DatabaseCompaction.request(connection, "Admin");
        database.initialize(directory.resolve("itemgraph.db"));
        connection = database.getConnection();
        DatabaseCompaction.Space small = DatabaseCompaction.space(connection, database.getSettings());
        assertTrue(small.fileBytes() < large.fileBytes() / 2 && small.unusedBytes() == 0, small.toString());
        assertFalse(DatabaseCompaction.isRequested(connection));
        assertEquals(before, dump());
    }

    @Test
    void valuesSurviveTheFile() throws Exception {
        Path file = directory.resolve("x.part");
        List<Object> values = java.util.Arrays.asList(null, Long.MIN_VALUE, Long.MAX_VALUE, 0.1, -1e300, 5.0,
                "a \"b\"\n\r\t\u2028 é 鑽石 😀", "", new byte[] {0, -1, 7}, new byte[0]);
        List<String> columns = values.stream().map(value -> "c").toList();
        try (ArchiveFile.Writer writer = new ArchiveFile.Writer(file, 29, 1, 2, 3)) {
            writer.row(new ArchiveFile.Row("t", true, columns, values));
            writer.finish();
        }
        List<ArchiveFile.Row> rows = new ArrayList<>();
        ArchiveFile.read(file, rows::add);
        assertTrue(rows.get(0).copy());
        assertArrayEquals(values.toArray(), rows.get(0).values().toArray());
    }

    private static byte[] flipped(byte[] bytes) {
        byte[] copy = bytes.clone();
        copy[copy.length / 2] ^= 0x55;
        return copy;
    }

    private static BooleanSupplier stopAfter(int steps) {
        AtomicInteger left = new AtomicInteger(steps);
        return () -> left.getAndDecrement() > 0;
    }

    private EvidenceArchive.Entry only() throws SQLException {
        List<EvidenceArchive.Entry> entries = archive.list();
        assertEquals(1, entries.size());
        return entries.get(0);
    }

    // ---- data: 1 to 4 are old, 5 supports a newer link, 6 and 7 are new, 8 began before the cutoff and ended after it

    private void fill() throws Exception {
        execute("INSERT INTO ig_nodes (id, node_type, owner_uuid, level_id, x, y, z, custom_label) VALUES"
                + " (1, 'CONTAINER', NULL, 'w', 1.5, 64, -3, NULL), (2, 'PLAYER', 'u-1', 'w', 0, 0, 0, 'Vlad'),"
                + " (3, 'GROUND', NULL, 'w', 2, 2, 2, '鑽石')");
        execute("INSERT INTO ig_item_fingerprints (id, item_id, fingerprint_hash, custom_name) VALUES (1, 'minecraft:stone', 'h1', NULL),"
                + " (2, 'minecraft:shulker_box', 'h2', 'Loot'), (3, 'minecraft:bundle', 'h3', NULL), (4, 'minecraft:diamond', 'h4', 'É')");
        execute("INSERT INTO ig_fingerprint_contents (fingerprint_id, content_fingerprint_id, amount) VALUES (2, 3, 1), (3, 4, 12)");
        execute("INSERT INTO ig_fingerprint_components (fingerprint_id, component_id, value_hash, canonical_value)"
                + " VALUES (2, 'minecraft:custom_name', '" + "a".repeat(64) + "', '\"Loot\"')");
        observation(1, CUTOFF - 9_000, null, 1, new byte[] {0, 1, -1});
        observation(2, CUTOFF - 8_000, null, 1, null);
        observation(3, CUTOFF - 7_000, null, 2, null);
        observation(4, CUTOFF - 1, null, 1, null);
        observation(5, CUTOFF - 500, null, 1, null);
        observation(6, CUTOFF + 500, null, 1, null);
        observation(7, CUTOFF, null, 1, null);
        observation(8, CUTOFF - 6_000, CUTOFF + 6_000, 1, null);
        edge(1, CUTOFF - 9_000, CUTOFF - 8_000, 1, 2);
        edge(2, CUTOFF - 7_000, CUTOFF - 6_000, 3, 8);
        edge(3, CUTOFF - 500, CUTOFF + 500, 5, 6);
        execute("INSERT INTO ig_observation_match_checks (observation_id, checked_at_ms, result) VALUES (1, 7, 'NO_MATCH'), (6, 7, 'NO_MATCH')");
        execute("INSERT INTO ig_observation_groups (id, state, match_basis, explanation, created_at_ms) VALUES"
                + " (1, 'CONFIRMED', 'b', 'both old', 5), (2, 'AMBIGUOUS', 'b', 'old and new', 5)");
        execute("INSERT INTO ig_observation_group_members (group_id, observation_id, member_role) VALUES (1, 2, 'CANONICAL'),"
                + " (1, 3, 'CORROBORATING'), (2, 4, 'CANDIDATE'), (2, 7, 'CANDIDATE')");
        execute("INSERT INTO ig_observation_dispositions (observation_id, reason_code, detail, created_at_ms) VALUES (4, 'R', 'd', 6)");
        execute("INSERT INTO ig_audit_events (id, event_type, timestamp_ms, x, detail, raw_data) VALUES (1, 'CHAT', 5, 0.1, 'hi\\n''you''', NULL),"
                + " (2, 'PLAYER_JOIN', " + (CUTOFF - 1) + ", NULL, NULL, x'00FF'), (3, 'PLAYER_JOIN', " + CUTOFF + ", NULL, NULL, NULL)");
        execute("INSERT INTO ig_audit_event_supersessions (superseded_event_id, superseding_event_id, reason_code, created_at_ms) VALUES (1, 3, 'R', 9)");
        execute("INSERT INTO ig_item_transformations (id, transformation_type, player_node_id, source_fingerprint_id, result_fingerprint_id,"
                + " quantity, timestamp_ms, details) VALUES (1, 'CRAFT', 2, 1, 2, 3, 4, '{}'), (2, 'CRAFT', 2, 1, 1, 3, 4, NULL),"
                + " (3, 'CRAFT', 2, 1, 1, 3, " + CUTOFF + ", NULL)");
        execute("INSERT INTO ig_legacy_observation_evidence (archive_migration_version, original_observation_id, source_type, timestamp_ms,"
                + " node_id, fingerprint_id, action_type, amount) VALUES (4, 1, 'GRIEFLOGGER', 5, 77, 78, 'ADD_ITEM', 1),"
                + " (5, 1, 'GRIEFLOGGER', " + CUTOFF + ", 77, 78, 'ADD_ITEM', 1)");
    }

    private void observation(long id, long timestampMs, Long endMs, long fingerprint, byte[] raw) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO ig_observations (id, source_type, timestamp_ms,"
                + " timestamp_end_ms, node_id, target_node_id, fingerprint_id, action_type, amount, item_entity_uuid, raw_data,"
                + " correlation_status, correlated_at, event_x) VALUES (?, 'ITEMGRAPH_INTERNAL', ?, ?, 1, 3, ?, 'DROP_ITEM', 4, ?, ?, 'FULLY_ALLOCATED', 11, -7.25)")) {
            insert.setLong(1, id);
            insert.setLong(2, timestampMs);
            insert.setObject(3, endMs);
            insert.setLong(4, fingerprint);
            insert.setString(5, "e" + id);
            insert.setBytes(6, raw);
            insert.executeUpdate();
        }
    }

    private void edge(long id, long start, long end, long from, long to) throws SQLException {
        execute("INSERT INTO ig_inferred_edges (id, from_node_id, to_node_id, fingerprint_id, amount, time_start, time_end, confidence, explanation, created_at)"
                + " VALUES (" + id + ", 1, 2, 1, 4, " + start + ", " + end + ", 0.9275, 'why', 1)");
        execute("INSERT INTO ig_edge_evidence (edge_id, observation_id) VALUES (" + id + ", " + from + "), (" + id + ", " + to + ")");
        execute("INSERT INTO ig_edge_allocations (edge_id, observation_id, allocation_role, amount) VALUES (" + id + ", " + from
                + ", 'SOURCE', 4), (" + id + ", " + to + ", 'DESTINATION', 4)");
    }

    private void empty() throws SQLException {
        for (String table : TABLES) execute("DELETE FROM " + table);
        execute("DELETE FROM ig_retention_runs");
        execute("DELETE FROM ig_evidence_archives");
    }

    private Map<String, List<String>> dump() throws SQLException {
        Map<String, List<String>> all = new TreeMap<>();
        for (String table : TABLES) {
            List<String> lines = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT * FROM " + table)) {
                while (rows.next()) {
                    StringBuilder line = new StringBuilder();
                    for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
                        Object value = rows.getObject(i);
                        line.append(value instanceof byte[] bytes ? HexFormat.of().formatHex(bytes) : value).append('|');
                    }
                    lines.add(line.toString());
                }
            }
            lines.sort(null);
            all.put(table, lines);
        }
        return all;
    }

    private List<String> ids(String table) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT id FROM " + table + " ORDER BY id")) {
            while (rows.next()) ids.add(rows.getString(1));
        }
        return ids;
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
