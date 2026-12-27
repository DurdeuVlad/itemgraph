package com.itemgraph.query;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Lookups must find their rows through the documented indexes. The answers are compared with what was
 * inserted, and EXPLAIN shows for every statement that no large table is read from end to end.
 */
class LargeHistoryLookupTest {
    private static final String WORLD = "minecraft:overworld";
    private static final int QUIET = 40;
    private static final int BUSY = PlaceCandidates.MAX + 200;
    private static final int ELSEWHERE = 9_000;

    @TempDir
    Path directory;
    private final DatabaseManager database = DatabaseManager.getInstance();
    private final UnifiedEvidenceQueryService service = new UnifiedEvidenceQueryService();
    private Connection connection;
    private boolean sqlite;
    private final List<String> fullReads = new ArrayList<>();

    private void open(String backend) throws Exception {
        sqlite = backend.equals("SQLITE");
        if (sqlite) {
            database.initialize(directory.resolve("itemgraph.db"));
        } else {
            String variable = "ITEMGRAPH_TEST_" + backend;
            String url = System.getenv(variable + "_URL");
            assumeTrue(url != null && !url.isBlank(), "No endpoint configured for " + backend);
            URI endpoint = URI.create(url.substring("jdbc:".length()));
            database.initialize(DatabaseSettings.mysqlMariaDb(endpoint.getHost(), endpoint.getPort(),
                    endpoint.getPath().replaceFirst("^/", ""), System.getenv(variable + "_USER"),
                    System.getenv(variable + "_PASSWORD"), 5_000, true, backend.equals("MYSQL") ? "trust" : "disable"));
        }
        assertTrue(database.isInitialized(), database.getLastError());
        connection = database.getConnection();
        empty();
        fill();
    }

    @AfterEach
    void close() throws Exception {
        if (connection != null) empty();
        database.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SQLITE", "MARIADB", "MYSQL"})
    void lookupsAtAPlaceUseIndexes(String backend) throws Exception {
        open(backend);
        Connection watched = watched();

        // 40 deposits and 40 broken blocks at the quiet chest, newest first
        assertEquals(newest("observation#", 1, QUIET, 15), ids(near(watched, "action.add_item radius.3", 100, 0)));
        assertEquals(newest("observation#", 1, QUIET, 15), ids(near(watched, "action.add_item radius.3 time.9999d", 100, 0)));
        assertEquals(newest("observation#", 1, 10, 10), ids(near(watched, "action.add_item radius.3", 100, 30)));
        assertEquals(newest("audit#", 1, QUIET, 15), ids(near(watched, "action.break_block radius.3", 100, 0)));
        assertEquals(List.of(), near(watched, "radius.3", 5_000, 0));
        assertEquals(List.of(), near(watched, "action.add_item radius.3 user.Nobody", 100, 0));
        assertEquals(newest("observation#", 1, QUIET, 15),
                ids(near(watched, "action.add_item radius.3 include.stone", 100, 0)));

        List<UnifiedEvidenceDetail> block = service.findExact(watched, WORLD,
                List.of(new AuditEventQueryService.ExactPosition(100, 64, 100)), 100, 0);
        assertEquals(2 * QUIET, block.size());

        // The link has the place of its drop, also when only a radius around the ground spot is asked for.
        assertEquals(List.of("edge#1"), ids(near(watched, "state.inferred radius.3", 300, 0)));
        assertEquals(List.of("edge#1"), ids(service.findExact(watched, WORLD,
                List.of(new AuditEventQueryService.ExactPosition(300, 64, 300)), 100, 0)).stream()
                .filter(id -> id.startsWith("edge#")).toList());
        // An event with a place of its own is found there, not at its player.
        assertEquals(List.of("observation#" + (QUIET + BUSY + ELSEWHERE + 1)),
                ids(near(watched, "action.admin_item_create radius.3", 700, 0)));

        assertEquals(5, new AuditEventQueryService().find(watched, "BREAK_BLOCK", null, QueryWindow.unbounded(), 5).size());
        assertEquals(15, new AuditEventQueryService().find(watched, "BREAK_BLOCK", null, QueryWindow.unbounded(),
                WORLD, 100.0, 64.0, 100.0, 3.0, 15).size());
        TraceQueryService traces = new TraceQueryService();
        assertEquals(15, traces.traceContainerPage(watched, WORLD, 100, 64, 100, 15, QueryWindow.unbounded(), null).hops().size());
        assertTrue(new EventQueryService().findObservation(watched, 7).isPresent());
        assertTrue(new ExplainQueryService().findEdge(watched, 1).isPresent());

        assertEquals(List.of(), fullReads, "statements that read a whole table");
    }

    /** Too many records for a list of ids: the lookup reads the history newest first instead. */
    @ParameterizedTest
    @ValueSource(strings = {"SQLITE", "MARIADB", "MYSQL"})
    void aBusyPlaceStillAnswersCompletely(String backend) throws Exception {
        open(backend);
        assertEquals(newest("observation#", QUIET + 1, QUIET + BUSY, 15), ids(near(connection, "action.add_item radius.3", 200, 0)));
        assertEquals(newest("observation#", QUIET + 1, QUIET + 7, 7),
                ids(near(connection, "action.add_item radius.3", 200, BUSY - 7)));
    }

    private List<UnifiedEvidenceDetail> near(Connection watched, String filters, double at, int offset) throws SQLException {
        return service.findFiltered(watched, AuditLookupFilters.parse(filters, System.currentTimeMillis()), WORLD,
                at, 64, at, 15, offset);
    }

    private static List<String> ids(List<UnifiedEvidenceDetail> rows) {
        return rows.stream().map(UnifiedEvidenceDetail::evidenceId).toList();
    }

    private static List<String> newest(String prefix, long first, long last, int count) {
        return LongStream.rangeClosed(first, last).map(id -> last + first - id).limit(count).mapToObj(id -> prefix + id).toList();
    }

    // Quiet chest at 100, busy chest at 200, a drop at 300, everything else at 9000 and further.
    private void fill() throws SQLException {
        connection.setAutoCommit(false);
        long now = System.currentTimeMillis() - 100_000_000L;
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO ig_nodes (id, node_type, owner_uuid, level_id, x, y, z, custom_label) VALUES"
                    + " (1, 'PLAYER', 'u-1', 'minecraft:overworld', 0, 0, 0, 'Alex'), (2, 'CONTAINER', NULL, 'minecraft:overworld', 100, 64, 100, NULL),"
                    + " (3, 'CONTAINER', NULL, 'minecraft:overworld', 200, 64, 200, NULL), (4, 'GROUND', NULL, 'minecraft:overworld', 300, 64, 300, NULL)");
            statement.execute("INSERT INTO ig_item_fingerprints (id, item_id, fingerprint_hash) VALUES (1, 'minecraft:stone', 'h1')");
        }
        try (PreparedStatement node = connection.prepareStatement(
                "INSERT INTO ig_nodes (id, node_type, level_id, x, y, z) VALUES (?, 'CONTAINER', 'minecraft:overworld', ?, 64, 9000)")) {
            for (int i = 0; i < 900; i++) {
                node.setLong(1, 100 + i);
                node.setDouble(2, 9_000 + 5 * i);
                node.addBatch();
            }
            node.executeBatch();
        }
        try (PreparedStatement row = connection.prepareStatement("INSERT INTO ig_observations (id, source_type, timestamp_ms, node_id,"
                + " target_node_id, fingerprint_id, action_type, amount, event_level_id, event_x, event_y, event_z)"
                + " VALUES (?, 'ITEMGRAPH_INTERNAL', ?, 1, ?, 1, ?, 1, ?, ?, ?, ?)");
             PreparedStatement event = connection.prepareStatement("INSERT INTO ig_audit_events (id, event_type, timestamp_ms, player_name,"
                     + " level_id, x, y, z) VALUES (?, 'BREAK_BLOCK', ?, 'Alex', 'minecraft:overworld', ?, 64, ?)")) {
            int id = 0;
            for (int i = 0; i < QUIET + BUSY + ELSEWHERE; i++) {
                id++;
                long target = i < QUIET ? 2 : i < QUIET + BUSY ? 3 : 100 + i % 900;
                observation(row, id, now + id, target, "ADD_ITEM", null);
                double at = i < QUIET ? 100 : i < QUIET + BUSY ? 200 : 9_000 + i;
                event.setLong(1, id);
                event.setLong(2, now + id);
                event.setDouble(3, at);
                event.setDouble(4, at);
                event.addBatch();
            }
            observation(row, id + 1, now + id + 1, 1, "ADMIN_ITEM_CREATE", 700.0);
            observation(row, id + 2, now + id + 2, 4, "DROP_ITEM", null);
            row.executeBatch();
            event.executeBatch();
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO ig_inferred_edges (id, from_node_id, to_node_id, fingerprint_id, amount, time_start, time_end,"
                        + " confidence, explanation, created_at) VALUES (1, 1, 1, 1, 1, " + now + ", " + now + ", 0.9, 'why', 1)");
                statement.execute("INSERT INTO ig_edge_evidence (edge_id, observation_id) VALUES (1, " + (id + 2) + ")");
                statement.execute("INSERT INTO ig_edge_allocations (edge_id, observation_id, allocation_role, amount) VALUES (1, "
                        + (id + 2) + ", 'SOURCE', 1)");
            }
        }
        connection.commit();
        connection.setAutoCommit(true);
        if (!sqlite) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ANALYZE TABLE ig_observations, ig_audit_events, ig_nodes");
            }
        }
    }

    private static void observation(PreparedStatement row, long id, long time, long target, String action, Double at) throws SQLException {
        row.setLong(1, id);
        row.setLong(2, time);
        row.setLong(3, target);
        row.setString(4, action);
        row.setString(5, at == null ? null : WORLD);
        row.setObject(6, at);
        row.setObject(7, at == null ? null : 64.0);
        row.setObject(8, at);
        row.addBatch();
    }

    private void empty() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // Other test classes leave rows behind in the shared network databases.
            for (String table : List.of("ig_edge_allocations", "ig_edge_evidence", "ig_inferred_edges",
                    "ig_observation_group_members", "ig_observation_groups", "ig_observation_match_checks",
                    "ig_observation_dispositions", "ig_audit_event_supersessions", "ig_audit_events",
                    "ig_item_transformations", "ig_legacy_observation_evidence", "ig_observations",
                    "ig_fingerprint_contents", "ig_fingerprint_components", "ig_item_fingerprints", "ig_nodes")) {
                statement.execute("DELETE FROM " + table);
            }
        }
    }

    /** Runs EXPLAIN with the same values before each query. */
    private Connection watched() {
        return proxy(Connection.class, connection, (method, arguments, real) -> {
            Object result = method.invoke(real, arguments);
            if (!method.getName().equals("prepareStatement")) return result;
            String sql = (String) arguments[0];
            List<Runnable> values = new ArrayList<>();
            PreparedStatement[] explain = new PreparedStatement[1];
            return proxy(PreparedStatement.class, result, (call, given, statement) -> {
                if (call.getName().startsWith("set") && given != null && given.length > 1) {
                    values.add(() -> {
                        try {
                            call.invoke(explain[0], given);
                        } catch (ReflectiveOperationException impossible) {
                            throw new IllegalStateException(impossible);
                        }
                    });
                } else if (call.getName().equals("executeQuery")) {
                    try (PreparedStatement plan = connection.prepareStatement((sqlite ? "EXPLAIN QUERY PLAN " : "EXPLAIN ") + sql)) {
                        explain[0] = plan;
                        values.forEach(Runnable::run);
                        try (ResultSet steps = plan.executeQuery()) {
                            while (steps.next()) check(steps, sql);
                        }
                    }
                }
                return call.invoke(statement, given);
            });
        });
    }

    private void check(ResultSet step, String sql) throws SQLException {
        if (sqlite) {
            String detail = step.getString("detail");
            if (detail.matches("SCAN (o|a|ig_observations|ig_audit_events)\\b.*")) fullReads.add(detail + ": " + sql);
        } else if (("ALL".equals(step.getString("type")) || "index".equals(step.getString("type")))
                && List.of("o", "a", "ig_observations", "ig_audit_events").contains(String.valueOf(step.getString("table")))) {
            fullReads.add(step.getString("table") + " " + step.getString("type") + " " + step.getString("key") + ": " + sql);
        }
    }

    @FunctionalInterface
    private interface Call {
        Object run(java.lang.reflect.Method method, Object[] arguments, Object real) throws ReflectiveOperationException, SQLException;
    }

    private static <T> T proxy(Class<T> type, Object real, Call call) {
        return type.cast(Proxy.newProxyInstance(LargeHistoryLookupTest.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> {
                    try {
                        return call.run(method, arguments, real);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                }));
    }
}
