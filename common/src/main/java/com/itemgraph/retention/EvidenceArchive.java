package com.itemgraph.retention;

import com.itemgraph.db.DatabaseDialect;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import com.itemgraph.db.migration.MigrationRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Moves old evidence out of the database into a file, and back.
 *
 * <p>Nothing leaves the database before its file is complete, on disk, and was read back. The state in
 * {@code ig_evidence_archives} says how far a move got, and {@link #resume} finishes it after a crash:
 * <pre>
 * WRITING    the file is not trusted yet; nothing was deleted      -> file removed, records stay
 * MOVING     the file is proven; records are being deleted         -> deleting goes on
 * ARCHIVED   the records are only in the file
 * RESTORING  records are being copied back                         -> copying goes on
 * RESTORED   the records are in the database again; the file stays
 * </pre>
 *
 * <p>Records come back with their old ids, so evidence ids and links in old reports stay valid.
 * Runs on the ingestion worker, never beside correlation, in small transactions like {@link EvidenceCleanup}.
 */
public final class EvidenceArchive {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvidenceArchive.class);
    private static final int BATCH = EvidenceCleanup.BATCH;
    private static final int IDS_PER_CHECK = 10_000;

    /**
     * How the rows of a table are recognized. {@code batchKey} finds rows quickly, {@code key} tells them
     * apart, and {@code changing} columns may differ from an earlier copy of the same row.
     */
    private record Table(String batchKey, List<String> key, Set<String> changing) { }

    private static final Map<String, Table> TABLES = Map.ofEntries(
            table("ig_nodes", "id", List.of("id"), "level_id", "x", "y", "z", "block_id", "custom_label"),
            table("ig_item_fingerprints", "id", List.of("id"), "component_index_state"),
            table("ig_fingerprint_components", "fingerprint_id", List.of("fingerprint_id", "component_id", "value_hash")),
            table("ig_fingerprint_contents", "fingerprint_id", List.of("fingerprint_id", "content_fingerprint_id"), "amount"),
            table("ig_observations", "id", List.of("id"), "correlated_at", "correlation_status"),
            table("ig_observation_match_checks", "observation_id", List.of("observation_id"), "checked_at_ms", "result"),
            table("ig_observation_dispositions", "observation_id", List.of("observation_id"),
                    "reason_code", "detail", "created_at_ms"),
            table("ig_observation_groups", "id", List.of("id"), "state", "match_basis", "explanation"),
            table("ig_observation_group_members", "observation_id", List.of("observation_id"), "group_id", "member_role"),
            table("ig_inferred_edges", "id", List.of("id"), "edge_state"),
            table("ig_edge_evidence", "edge_id", List.of("edge_id", "observation_id")),
            table("ig_edge_allocations", "edge_id", List.of("edge_id", "observation_id", "allocation_role")),
            table("ig_audit_events", "id", List.of("id")),
            table("ig_audit_event_supersessions", "superseded_event_id", List.of("superseded_event_id")),
            table("ig_item_transformations", "id", List.of("id")),
            table("ig_legacy_observation_evidence", "original_observation_id",
                    List.of("archive_migration_version", "original_observation_id")));

    private static volatile long archivedBeforeMs;
    private static volatile String activity = "";

    private final DatabaseManager database;

    public EvidenceArchive(DatabaseManager database) {
        this.database = database;
    }

    public enum State { WRITING, MOVING, ARCHIVED, RESTORING, RESTORED }

    /** One archive as the database knows it. */
    public record Entry(String name, State state, long fromMs, long cutoffMs, long createdAtMs, String requestedBy,
                        long records, long bytes, String sha256, Long restoredAtMs) { }

    /** {@code complete} is false when the server stopped first; the next start goes on. */
    public record Result(String name, long records, long bytes, boolean complete) { }

    /** What a restore would do. */
    public record Check(String name, long records, long missing, long cutoffMs) { }

    /** Records older than this are only in archive files; 0 when there is no such file. */
    public static long archivedBeforeMs() {
        return archivedBeforeMs;
    }

    /** What runs right now, for {@code /ig status full}; empty when nothing does. */
    public static String activity() {
        return activity;
    }

    /** The configured folder, or {@code archives} beside the SQLite file, so each singleplayer world has its own. */
    public Path folder() {
        String configured = com.itemgraph.config.ItemGraphSettings.text("retention.archive_folder");
        if (!configured.isBlank()) return DatabaseManager.resolvePath(configured).toAbsolutePath().normalize();
        DatabaseSettings settings = database.getSettings();
        Path beside = settings == null || settings.sqlitePath() == null
                ? DatabaseManager.resolvePath("itemgraph/itemgraph.db") : settings.sqlitePath();
        return beside.toAbsolutePath().normalize().resolveSibling("archives");
    }

    public void loadHistory() throws SQLException {
        archivedBeforeMs = list().stream()
                .filter(entry -> entry.state() == State.MOVING || entry.state() == State.ARCHIVED || entry.state() == State.RESTORING)
                .mapToLong(Entry::cutoffMs).max().orElse(0);
    }

    /** Newest first. */
    public List<Entry> list() throws SQLException {
        Connection connection = database.getConnection();
        synchronized (connection) {
            return list(connection);
        }
    }

    public static List<Entry> list(Connection connection) throws SQLException {
        List<Entry> entries = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                "SELECT * FROM ig_evidence_archives ORDER BY created_at_ms DESC, archive_name DESC")) {
            while (rows.next()) {
                long restored = rows.getLong("restored_at_ms");
                Long restoredAt = rows.wasNull() ? null : restored;
                entries.add(new Entry(rows.getString("archive_name"), State.valueOf(rows.getString("state")),
                        rows.getLong("from_ms"), rows.getLong("cutoff_ms"), rows.getLong("created_at_ms"),
                        rows.getString("requested_by"), rows.getLong("record_count"), rows.getLong("file_bytes"),
                        rows.getString("sha256"), restoredAt));
            }
        }
        return entries;
    }

    /** When the last archive was started; 0 when there is none. */
    public long lastStartedMs() throws SQLException {
        return list().stream().mapToLong(Entry::createdAtMs).max().orElse(0);
    }

    /** Automatic cleanups leave everything before this alone, because an admin restored it a short while ago. */
    public long heldBeforeMs(long nowMs, int holdDays) throws SQLException {
        long holdMs = java.util.concurrent.TimeUnit.DAYS.toMillis(holdDays);
        return list().stream()
                .filter(entry -> (entry.state() == State.RESTORED || entry.state() == State.RESTORING)
                        && entry.restoredAtMs() != null && nowMs - entry.restoredAtMs() < holdMs)
                .mapToLong(Entry::cutoffMs).max().orElse(Long.MIN_VALUE);
    }

    /** Deletes old records for good. Archive files stay as they are. */
    public EvidenceCleanup.Result delete(EvidenceCleanup cleanup, long fromMs, long cutoffMs, String requestedBy,
                                         BooleanSupplier keepGoing) throws SQLException {
        EvidenceCleanup.Result result = cleanup.delete(fromMs, cutoffMs, requestedBy, keepGoing);
        if (result.complete()) forgetRestored(fromMs, cutoffMs);
        return result;
    }

    /** A purge or a new archive took restored records away again; their old file still has them. */
    private void forgetRestored(long fromMs, long cutoffMs) throws SQLException {
        EvidenceCleanup.inTransaction(database, connection -> {
            try (PreparedStatement update = connection.prepareStatement("UPDATE ig_evidence_archives SET state = 'ARCHIVED'"
                    + " WHERE state = 'RESTORED' AND cutoff_ms > ? AND cutoff_ms <= ?")) {
                update.setLong(1, fromMs);
                update.setLong(2, cutoffMs);
                return update.executeUpdate();
            }
        });
        loadHistory();
    }

    // ------------------------------------------------------------------ archive

    /** Moves everything between the two times into a new file. A result without a name found nothing to move. */
    public Result archive(long fromMs, long cutoffMs, String requestedBy, BooleanSupplier keepGoing)
            throws SQLException, IOException {
        long now = System.currentTimeMillis();
        if (cutoffMs >= now) throw new IllegalArgumentException("archive cutoff must be in the past");
        Path folder = folder();
        Files.createDirectories(folder);
        String name = freeName(folder, cutoffMs);
        Entry entry = new Entry(name, State.WRITING, fromMs, cutoffMs, now, requestedBy, 0, 0, null, null);
        store(entry);
        activity = "writing " + name;
        try {
            Path part = part(name);
            long records;
            String hash;
            try (ArchiveFile.Writer file = new ArchiveFile.Writer(part, MigrationRunner.LATEST_VERSION, fromMs, cutoffMs, now);
                 Connection reader = database.openReadOnlyConnection()) {
                records = new Copier(reader, file, keepGoing).copy(fromMs, cutoffMs);
                if (records <= 0) {
                    file.close();
                    discard(name);
                    return new Result(null, 0, 0, records == 0);
                }
                hash = file.finish();
            }
            // Read it back from the disk before anything is deleted.
            ArchiveFile.Summary written = ArchiveFile.read(part, row -> { });
            if (!written.sha256().equals(hash)) throw new IOException("the archive file does not read back as written");
            Path target = file(name);
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(part, target);
            }
            forceFolder(folder);
            entry = new Entry(name, State.MOVING, fromMs, cutoffMs, now, requestedBy, records, Files.size(target), hash, null);
            store(entry);
        } catch (SQLException | IOException | RuntimeException failure) {
            try {
                discard(name);
            } catch (SQLException later) {
                failure.addSuppressed(later); // the next start removes it
            }
            throw failure;
        } finally {
            activity = "";
        }
        return moveOut(entry, keepGoing);
    }

    /** Deletes what the file holds. Safe to repeat. */
    private Result moveOut(Entry entry, BooleanSupplier keepGoing) throws SQLException, IOException {
        activity = "removing the records of " + entry.name() + " from the database";
        try {
            Map<String, IdSet> moved = new HashMap<>();
            ArchiveFile.Summary summary = ArchiveFile.read(file(entry.name()), row -> {
                Table table = TABLES.get(row.table());
                if (!row.copy() && table != null && isRecord(row.table())) {
                    moved.computeIfAbsent(row.table(), ignored -> new IdSet()).add((Long) row.value(table.batchKey()));
                }
            });
            if (!summary.sha256().equals(entry.sha256())) {
                throw new IOException("the archive " + entry.name() + " was changed after it was written");
            }
            archivedBeforeMs = Math.max(archivedBeforeMs, entry.cutoffMs());
            for (Map.Entry<String, IdSet> table : moved.entrySet()) {
                for (List<Long> ids : table.getValue().batches(BATCH)) {
                    if (!keepGoing.getAsBoolean()) {
                        return new Result(entry.name(), entry.records(), entry.bytes(), false);
                    }
                    EvidenceCleanup.inTransaction(database, connection -> remove(connection, table.getKey(), ids, entry));
                }
            }
            store(new Entry(entry.name(), State.ARCHIVED, entry.fromMs(), entry.cutoffMs(), entry.createdAtMs(),
                    entry.requestedBy(), entry.records(), entry.bytes(), entry.sha256(), null));
            forgetRestored(entry.fromMs(), entry.cutoffMs());
            LOGGER.info("ItemGraph archive {} requested by {} holds {} records older than {} ({} bytes).", entry.name(),
                    entry.requestedBy(), entry.records(), Instant.ofEpochMilli(entry.cutoffMs()), entry.bytes());
            return new Result(entry.name(), entry.records(), entry.bytes(), true);
        } finally {
            activity = "";
        }
    }

    private static int remove(Connection connection, String table, List<Long> ids, Entry entry) throws SQLException {
        return switch (table) {
            // A link that was found after the file was written still needs its evidence here.
            case "ig_observations" -> EvidenceCleanup.removeObservations(connection, EvidenceCleanup.queryIds(connection,
                    "SELECT o.id " + EvidenceCleanup.OLD_OBSERVATIONS + " AND o.id IN " + EvidenceCleanup.in(ids),
                    entry.fromMs(), entry.cutoffMs(), entry.cutoffMs(), entry.cutoffMs()));
            case "ig_audit_events" -> EvidenceCleanup.removeAuditEvents(connection, ids);
            case "ig_item_transformations" -> EvidenceCleanup.removeTransformations(connection, ids);
            case "ig_legacy_observation_evidence" ->
                    EvidenceCleanup.removeLegacyRows(connection, ids, entry.fromMs(), entry.cutoffMs());
            default -> throw new IllegalArgumentException(table);
        };
    }

    /** Copies rows into the file: first what other rows refer to, so a restore can go from top to bottom. */
    private static final class Copier {
        private final Connection connection;
        private final ArchiveFile.Writer file;
        private final BooleanSupplier keepGoing;
        private final Map<String, IdSet> written = new HashMap<>();

        Copier(Connection connection, ArchiveFile.Writer file, BooleanSupplier keepGoing) {
            this.connection = connection;
            this.file = file;
            this.keepGoing = keepGoing;
        }

        /** Returns the number of records, or -1 when the server stops. */
        long copy(long fromMs, long cutoffMs) throws SQLException, IOException {
            IdSet observations = ids("SELECT o.id " + EvidenceCleanup.OLD_OBSERVATIONS, fromMs, cutoffMs, cutoffMs, cutoffMs);
            long records = 0;
            for (List<Long> ids : observations.batches(BATCH)) {
                if (!keepGoing.getAsBoolean()) return -1;
                records += observations(ids, false);
            }
            for (List<Long> ids : observations.batches(BATCH)) {
                if (!keepGoing.getAsBoolean()) return -1;
                links(ids, observations);
            }
            for (String table : EvidenceCleanup.TIMED_TABLES) {
                String key = TABLES.get(table).batchKey();
                IdSet old = ids("SELECT DISTINCT " + key + " FROM " + table + " WHERE timestamp_ms >= ? AND timestamp_ms < ?",
                        fromMs, cutoffMs);
                for (List<Long> ids : old.batches(BATCH)) {
                    if (!keepGoing.getAsBoolean()) return -1;
                    List<ArchiveFile.Row> rows = rows(connection, table, key, ids);
                    if (table.equals("ig_legacy_observation_evidence")) {
                        rows.removeIf(row -> (Long) row.value("timestamp_ms") < fromMs || (Long) row.value("timestamp_ms") >= cutoffMs);
                    }
                    if (table.equals("ig_item_transformations")) {
                        nodes(rows, "player_node_id");
                        fingerprints(rows, "source_fingerprint_id", "result_fingerprint_id");
                    }
                    write(rows);
                    records += rows.size();
                    if (table.equals("ig_audit_events")) {
                        write(rows(connection, "ig_audit_event_supersessions", "superseded_event_id", ids));
                    }
                }
            }
            return keepGoing.getAsBoolean() ? records : -1;
        }

        private int observations(List<Long> ids, boolean copy) throws SQLException, IOException {
            List<ArchiveFile.Row> rows = rows(connection, "ig_observations", "id", ids);
            nodes(rows, "node_id", "target_node_id");
            fingerprints(rows, "fingerprint_id");
            for (ArchiveFile.Row row : rows) {
                file.row(new ArchiveFile.Row(row.table(), copy, row.columns(), row.values()));
            }
            if (copy) return 0;
            write(rows(connection, "ig_observation_match_checks", "observation_id", ids));
            write(rows(connection, "ig_observation_dispositions", "observation_id", ids));
            List<ArchiveFile.Row> members = rows(connection, "ig_observation_group_members", "observation_id", ids);
            write(rows(connection, "ig_observation_groups", "id", fresh("ig_observation_groups", members, "group_id")));
            write(members);
            return rows.size();
        }

        /** The links that go together with these observations, and the other observations they cite. */
        private void links(List<Long> ids, IdSet moved) throws SQLException, IOException {
            String list = EvidenceCleanup.in(ids);
            IdSet seen = written.computeIfAbsent("ig_inferred_edges", ignored -> new IdSet());
            List<Long> edges = EvidenceCleanup.queryIds(connection,
                    "SELECT edge_id FROM ig_edge_evidence WHERE observation_id IN " + list
                            + " UNION SELECT edge_id FROM ig_edge_allocations WHERE observation_id IN " + list)
                    .stream().filter(seen::add).toList();
            if (edges.isEmpty()) return;
            List<ArchiveFile.Row> evidence = rows(connection, "ig_edge_evidence", "edge_id", edges);
            List<ArchiveFile.Row> allocations = rows(connection, "ig_edge_allocations", "edge_id", edges);
            Set<Long> cited = new LinkedHashSet<>(values(evidence, "observation_id"));
            cited.addAll(values(allocations, "observation_id"));
            IdSet copied = written.computeIfAbsent("ig_observations", ignored -> new IdSet());
            List<Long> others = cited.stream().filter(id -> !moved.contains(id) && copied.add(id)).toList();
            if (!others.isEmpty()) observations(others, true);
            List<ArchiveFile.Row> links = rows(connection, "ig_inferred_edges", "id", edges);
            nodes(links, "from_node_id", "to_node_id");
            fingerprints(links, "fingerprint_id");
            write(links);
            write(evidence);
            write(allocations);
        }

        private void nodes(List<ArchiveFile.Row> rows, String... columns) throws SQLException, IOException {
            write(rows(connection, "ig_nodes", "id", fresh("ig_nodes", rows, columns)));
        }

        /** Items with their components and, all the way down, the items inside them. */
        private void fingerprints(List<ArchiveFile.Row> rows, String... columns) throws SQLException, IOException {
            List<Long> found = fresh("ig_item_fingerprints", rows, columns);
            List<Long> all = new ArrayList<>(found);
            List<ArchiveFile.Row> contents = new ArrayList<>();
            while (!found.isEmpty()) {
                List<ArchiveFile.Row> inside = rows(connection, "ig_fingerprint_contents", "fingerprint_id", found);
                contents.addAll(inside);
                found = fresh("ig_item_fingerprints", inside, "content_fingerprint_id");
                all.addAll(found);
            }
            write(rows(connection, "ig_item_fingerprints", "id", all));
            write(rows(connection, "ig_fingerprint_components", "fingerprint_id", all));
            write(contents);
        }

        /** The ids in these columns that the file does not have yet. */
        private List<Long> fresh(String table, List<ArchiveFile.Row> rows, String... columns) {
            IdSet seen = written.computeIfAbsent(table, ignored -> new IdSet());
            List<Long> ids = new ArrayList<>();
            for (String column : columns) {
                for (Long id : values(rows, column)) {
                    if (seen.add(id)) ids.add(id);
                }
            }
            return ids;
        }

        private static List<Long> values(List<ArchiveFile.Row> rows, String column) {
            return rows.stream().map(row -> (Long) row.value(column)).filter(java.util.Objects::nonNull).toList();
        }

        private void write(List<ArchiveFile.Row> rows) throws IOException {
            for (ArchiveFile.Row row : rows) file.row(row);
        }

        private IdSet ids(String sql, long... values) throws SQLException {
            IdSet ids = new IdSet();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setFetchSize(IDS_PER_CHECK);
                for (int i = 0; i < values.length; i++) statement.setLong(i + 1, values[i]);
                try (ResultSet rows = statement.executeQuery()) {
                    for (long n = 1; rows.next(); n++) {
                        ids.add(rows.getLong(1));
                        if (n % IDS_PER_CHECK == 0 && !keepGoing.getAsBoolean()) break;
                    }
                }
            }
            return ids;
        }
    }

    // ------------------------------------------------------------------ restore

    /** Reads the whole file and compares it with the database. Changes nothing. */
    public Check check(String name) throws SQLException, IOException {
        activity = "checking " + name;
        try {
            Entry entry = find(name);
            ArchiveFile.Summary summary = ArchiveFile.read(file(name), row -> { }); // proves the file before its rows are compared
            requireUnchanged(entry, summary);
            long[] counts = new long[2];
            eachBatch(name, (table, rows) -> {
                Connection connection = database.getConnection();
                synchronized (connection) {
                    List<ArchiveFile.Row> missing = missing(connection, table, rows);
                    if (isRecord(table)) {
                        counts[0] += rows.stream().filter(row -> !row.copy()).count();
                        counts[1] += missing.stream().filter(row -> !row.copy()).count();
                    }
                }
            });
            return new Check(name, counts[0], counts[1], summary.cutoffMs());
        } finally {
            activity = "";
        }
    }

    /** Copies the records of a file back into the database. Safe to repeat; the file stays. */
    public Result restore(String name, String requestedBy, BooleanSupplier keepGoing) throws SQLException, IOException {
        Check check = check(name); // refuses a damaged or foreign file before the first change
        Entry entry = find(name);
        if (entry != null && entry.state() == State.MOVING) {
            throw new IOException(name + " is still being moved out of the database");
        }
        long now = System.currentTimeMillis();
        ArchiveFile.Summary summary = ArchiveFile.read(file(name), row -> { });
        entry = new Entry(name, State.RESTORING, summary.fromMs(), summary.cutoffMs(),
                entry == null ? summary.createdAtMs() : entry.createdAtMs(),
                entry == null ? requestedBy : entry.requestedBy(), check.records(), Files.size(file(name)),
                summary.sha256(), now);
        store(entry);
        activity = "restoring " + name;
        try {
            long[] restored = new long[1];
            boolean[] stopped = new boolean[1];
            eachBatch(name, (table, rows) -> {
                if (stopped[0] || !keepGoing.getAsBoolean()) {
                    stopped[0] = true;
                    return;
                }
                EvidenceCleanup.inTransaction(database, connection -> {
                    List<ArchiveFile.Row> missing = missing(connection, table, rows);
                    insert(connection, table, missing);
                    if (isRecord(table)) restored[0] += missing.stream().filter(row -> !row.copy()).count();
                    return missing.size();
                });
            });
            if (stopped[0]) return new Result(name, restored[0], entry.bytes(), false);
            store(new Entry(name, State.RESTORED, entry.fromMs(), entry.cutoffMs(), entry.createdAtMs(),
                    entry.requestedBy(), entry.records(), entry.bytes(), entry.sha256(), now));
            loadHistory();
            LOGGER.info("ItemGraph restored {} records from archive {}, requested by {}.", restored[0], name, requestedBy);
            return new Result(name, restored[0], entry.bytes(), true);
        } finally {
            activity = "";
        }
    }

    @FunctionalInterface
    private interface RowBatch {
        void accept(String table, List<ArchiveFile.Row> rows) throws SQLException, IOException;
    }

    /** Hands over neighbouring rows of the same table together. */
    private ArchiveFile.Summary eachBatch(String name, RowBatch action) throws SQLException, IOException {
        List<ArchiveFile.Row> waiting = new ArrayList<>();
        ArchiveFile.Summary summary = ArchiveFile.read(file(name), row -> {
            if (!TABLES.containsKey(row.table())) {
                throw new IOException("the archive needs a newer ItemGraph: " + row.table() + " is unknown");
            }
            if (!waiting.isEmpty() && (waiting.size() >= BATCH || !waiting.get(0).table().equals(row.table()))) {
                action.accept(waiting.get(0).table(), waiting);
                waiting.clear();
            }
            waiting.add(row);
        });
        if (!waiting.isEmpty()) action.accept(waiting.get(0).table(), waiting);
        return summary;
    }

    /** The rows that the database lacks. A row with the same key but other content is a conflict. */
    private static List<ArchiveFile.Row> missing(Connection connection, String name, List<ArchiveFile.Row> rows)
            throws SQLException {
        Table table = TABLES.get(name);
        Map<List<Object>, ArchiveFile.Row> present = new HashMap<>();
        Set<Long> keys = rows.stream().map(row -> (Long) row.value(table.batchKey())).collect(Collectors.toSet());
        for (ArchiveFile.Row row : rows(connection, name, table.batchKey(), keys)) present.put(key(table, row), row);
        // One file can hold a row twice: as a copy beside a link and as a record of its own.
        Map<List<Object>, ArchiveFile.Row> missing = new LinkedHashMap<>();
        for (ArchiveFile.Row row : rows) {
            ArchiveFile.Row existing = present.get(key(table, row));
            if (existing == null) {
                missing.merge(key(table, row), row, (first, second) -> first.copy() ? second : first);
                continue;
            }
            for (int i = 0; i < row.columns().size(); i++) {
                String column = row.columns().get(i);
                if (!existing.columns().contains(column)) {
                    throw new ArchiveConflict("the archive needs a newer ItemGraph: " + name + "." + column + " is unknown");
                }
                if (!table.changing().contains(column) && !java.util.Objects.deepEquals(row.values().get(i), existing.value(column))) {
                    throw new ArchiveConflict("this database has another record as " + name + " " + key(table, row)
                            + "; the archive belongs to a different database");
                }
            }
        }
        return new ArrayList<>(missing.values());
    }

    /** The archive does not fit this database. Nothing of the current batch was changed. */
    public static final class ArchiveConflict extends SQLException {
        ArchiveConflict(String message) {
            super(message);
        }
    }

    private static List<Object> key(Table table, ArchiveFile.Row row) {
        return table.key().stream().map(row::value).toList();
    }

    private static void insert(Connection connection, String table, List<ArchiveFile.Row> rows) throws SQLException {
        if (rows.isEmpty()) return;
        List<String> columns = rows.get(0).columns();
        for (String column : columns) {
            // The names go into the statement, and the file may come from anywhere.
            if (!column.matches("[a-z][a-z0-9_]*")) throw new ArchiveConflict("the archive has an unknown column");
        }
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + table + " (" + String.join(", ", columns)
                + ") VALUES (" + String.join(", ", java.util.Collections.nCopies(columns.size(), "?")) + ")")) {
            for (ArchiveFile.Row row : rows) {
                for (int i = 0; i < columns.size(); i++) {
                    Object value = row.values().get(i);
                    if (value == null) {
                        insert.setNull(i + 1, java.sql.Types.NULL);
                    } else if (value instanceof byte[] bytes) {
                        insert.setBytes(i + 1, bytes);
                    } else if (value instanceof Long number) {
                        insert.setLong(i + 1, number);
                    } else if (value instanceof Double number) {
                        insert.setDouble(i + 1, number);
                    } else {
                        insert.setString(i + 1, (String) value);
                    }
                }
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static List<ArchiveFile.Row> rows(Connection connection, String table, String column, Collection<Long> ids)
            throws SQLException {
        List<ArchiveFile.Row> found = new ArrayList<>();
        List<Long> all = List.copyOf(ids);
        for (int start = 0; start < all.size(); start += BATCH) {
            List<Long> batch = all.subList(start, Math.min(all.size(), start + BATCH));
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                    "SELECT * FROM " + table + " WHERE " + column + " IN " + EvidenceCleanup.in(batch) + " ORDER BY " + column)) {
                ResultSetMetaData meta = rows.getMetaData();
                List<String> columns = new ArrayList<>();
                List<Integer> positions = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    String name = meta.getColumnName(i).toLowerCase(java.util.Locale.ROOT);
                    // MySQL and MariaDB calculate their ig_ columns themselves (V11, V18) and refuse a value.
                    if (name.startsWith("ig_")) continue;
                    columns.add(name);
                    positions.add(i);
                }
                columns = List.copyOf(columns);
                while (rows.next()) {
                    Object[] values = new Object[columns.size()];
                    for (int i = 0; i < values.length; i++) values[i] = plain(rows.getObject(positions.get(i)));
                    found.add(new ArchiveFile.Row(table, false, columns, Arrays.asList(values)));
                }
            }
        }
        return found;
    }

    /** The same value from SQLite, MySQL, MariaDB and an archive file. */
    private static Object plain(Object value) throws SQLException {
        if (value == null || value instanceof String || value instanceof byte[]) return value;
        if (value instanceof Float || value instanceof Double || value instanceof java.math.BigDecimal) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof Number number) return number.longValue();
        if (value instanceof Boolean flag) return flag ? 1L : 0L;
        if (value instanceof java.sql.Blob blob) return blob.getBytes(1, (int) blob.length());
        return value.toString();
    }

    // ------------------------------------------------------------------ after a crash

    /** Finishes what the last run could not. Each archive on its own, so a lost file does not block the others. */
    public void resume(BooleanSupplier keepGoing) throws SQLException {
        for (Entry entry : list()) {
            try {
                switch (entry.state()) {
                    case WRITING -> {
                        discard(entry.name());
                        LOGGER.warn("ItemGraph removed the unfinished archive {}. Its records are all still in the database.",
                                entry.name());
                    }
                    case MOVING -> moveOut(entry, keepGoing);
                    case RESTORING -> restore(entry.name(), entry.requestedBy(), keepGoing);
                    default -> { }
                }
            } catch (IOException | SQLException failure) {
                LOGGER.error("ItemGraph could not finish archive {} ({}). It is tried again at the next start.",
                        entry.name(), entry.state(), failure);
            }
        }
        loadHistory();
    }

    // ------------------------------------------------------------------ names, files, states

    /** Names of all archive files in the folder, also of files that were copied there by hand. */
    public List<String> fileNames() {
        if (!Files.isDirectory(folder())) return List.of();
        try (java.util.stream.Stream<Path> files = Files.list(folder())) {
            return files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(ArchiveFile.EXTENSION))
                    .map(file -> file.substring(0, file.length() - ArchiveFile.EXTENSION.length()))
                    .sorted(java.util.Comparator.reverseOrder()).toList();
        } catch (IOException unreadable) {
            LOGGER.warn("ItemGraph cannot read its archive folder", unreadable);
            return List.of();
        }
    }

    Path file(String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_-]{1,80}")) {
            throw new IOException("an archive name has only letters, digits, - and _");
        }
        return folder().resolve(name + ArchiveFile.EXTENSION);
    }

    private Path part(String name) throws IOException {
        return file(name).resolveSibling(name + ".part");
    }

    private String freeName(Path folder, long cutoffMs) throws SQLException, IOException {
        String base = "until-" + DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(cutoffMs).atOffset(ZoneOffset.UTC));
        Set<String> taken = list().stream().map(Entry::name).collect(Collectors.toSet());
        for (int number = 1; ; number++) {
            String name = base + "-" + number;
            if (!taken.contains(name) && Files.notExists(file(name)) && Files.notExists(part(name))) return name;
        }
    }

    /**
     * Forgets an archive whose records were never deleted. The state goes first: when a lost connection hides
     * that the archive already became MOVING, its file must stay.
     */
    private void discard(String name) throws SQLException {
        EvidenceCleanup.inTransaction(database, connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM ig_evidence_archives WHERE archive_name = ? AND state = 'WRITING'")) {
                delete.setString(1, name);
                return delete.executeUpdate();
            }
        });
        if (list().stream().anyMatch(entry -> entry.name().equals(name))) return;
        try {
            Files.deleteIfExists(part(name));
            Files.deleteIfExists(file(name));
        } catch (IOException left) {
            LOGGER.warn("ItemGraph could not remove the unused file of archive {}", name, left);
        }
    }

    /** Makes the new file name survive a power cut. Windows cannot open a folder like this and does not need it. */
    private static void forceFolder(Path folder) {
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(folder)) {
            channel.force(true);
        } catch (IOException unsupported) {
            LOGGER.debug("Cannot flush the folder {}", folder, unsupported);
        }
    }

    /** Null for a file that was put into the folder by hand. */
    private Entry find(String name) throws SQLException, IOException {
        Path file = file(name);
        if (!Files.isRegularFile(file)) throw new IOException("there is no archive file " + file.getFileName());
        return list().stream().filter(entry -> entry.name().equals(name)).findFirst().orElse(null);
    }

    private static void requireUnchanged(Entry entry, ArchiveFile.Summary summary) throws IOException {
        if (entry != null && entry.sha256() != null && !entry.sha256().equals(summary.sha256())) {
            throw new IOException("the archive " + entry.name() + " was changed after it was written");
        }
    }

    private void store(Entry entry) throws SQLException {
        EvidenceCleanup.inTransaction(database, connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM ig_evidence_archives WHERE archive_name = ?")) {
                delete.setString(1, entry.name());
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO ig_evidence_archives (archive_name, state,"
                    + " from_ms, cutoff_ms, created_at_ms, requested_by, record_count, file_bytes, sha256, restored_at_ms)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                insert.setString(1, entry.name());
                insert.setString(2, entry.state().name());
                insert.setLong(3, entry.fromMs());
                insert.setLong(4, entry.cutoffMs());
                insert.setLong(5, entry.createdAtMs());
                insert.setString(6, entry.requestedBy());
                insert.setLong(7, entry.records());
                insert.setLong(8, entry.bytes());
                insert.setString(9, entry.sha256());
                if (entry.restoredAtMs() == null) {
                    insert.setNull(10, java.sql.Types.BIGINT);
                } else {
                    insert.setLong(10, entry.restoredAtMs());
                }
                return insert.executeUpdate();
            }
        });
    }

    private static boolean isRecord(String table) {
        return table.equals("ig_observations") || EvidenceCleanup.TIMED_TABLES.contains(table);
    }

    private static Map.Entry<String, Table> table(String name, String batchKey, List<String> key, String... changing) {
        return Map.entry(name, new Table(batchKey, key, Set.of(changing)));
    }

    /** Millions of ids in little memory: one bit each, in blocks of a million. */
    private static final class IdSet {
        private static final int BLOCK = 1 << 20;
        private final TreeMap<Long, BitSet> blocks = new TreeMap<>();

        boolean add(long id) {
            BitSet block = blocks.computeIfAbsent(Math.floorDiv(id, (long) BLOCK), ignored -> new BitSet());
            int bit = Math.floorMod(id, BLOCK);
            boolean fresh = !block.get(bit);
            block.set(bit);
            return fresh;
        }

        boolean contains(long id) {
            BitSet block = blocks.get(Math.floorDiv(id, (long) BLOCK));
            return block != null && block.get(Math.floorMod(id, BLOCK));
        }

        /** Ids in ascending order, in lists of at most {@code size}. */
        Iterable<List<Long>> batches(int size) {
            return () -> new java.util.Iterator<>() {
                private final java.util.Iterator<Map.Entry<Long, BitSet>> rest = blocks.entrySet().iterator();
                private Map.Entry<Long, BitSet> block = rest.hasNext() ? rest.next() : null;
                private int bit;

                @Override
                public boolean hasNext() {
                    while (block != null && block.getValue().nextSetBit(bit) < 0) {
                        block = rest.hasNext() ? rest.next() : null;
                        bit = 0;
                    }
                    return block != null;
                }

                @Override
                public List<Long> next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    List<Long> ids = new ArrayList<>(size);
                    while (ids.size() < size && hasNext()) {
                        int found = block.getValue().nextSetBit(bit);
                        ids.add(block.getKey() * BLOCK + found);
                        bit = found + 1;
                    }
                    return ids;
                }
            };
        }
    }
}
