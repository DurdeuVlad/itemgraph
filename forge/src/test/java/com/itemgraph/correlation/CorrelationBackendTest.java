package com.itemgraph.correlation;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Linking and its transaction on every backend. The network databases need the ITEMGRAPH_TEST_ variables. */
class CorrelationBackendTest {
    enum Backend {
        SQLITE(null), MARIADB("ITEMGRAPH_TEST_MARIADB"), MYSQL("ITEMGRAPH_TEST_MYSQL");

        private final String variable;

        Backend(String variable) {
            this.variable = variable;
        }
    }

    /** Names the rows of this run, because the network databases outlive it. */
    private final String run = "link-" + UUID.randomUUID();
    @TempDir
    Path directory;
    private final DatabaseManager database = DatabaseManager.getInstance();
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
        }
        assertTrue(database.isInitialized(), database.getLastError());
        connection = database.getConnection();
    }

    @AfterEach
    void close() throws Exception {
        if (connection != null) {
            String mine = "(SELECT id FROM ig_observations WHERE event_level_id = '" + run + "')";
            String edges = "(SELECT id FROM ig_inferred_edges WHERE fingerprint_id IN"
                    + " (SELECT id FROM ig_item_fingerprints WHERE fingerprint_hash = '" + run + "'))";
            for (String table : List.of("ig_edge_allocations WHERE edge_id IN " + edges,
                    "ig_edge_evidence WHERE edge_id IN " + edges,
                    "ig_observation_match_checks WHERE observation_id IN " + mine,
                    "ig_observations WHERE event_level_id = '" + run + "'",
                    "ig_item_fingerprints WHERE fingerprint_hash = '" + run + "'",
                    "ig_nodes WHERE custom_label = '" + run + "'")) {
                if (table.startsWith("ig_item_fingerprints")) {
                    execute("DELETE FROM ig_inferred_edges WHERE fingerprint_id IN"
                            + " (SELECT id FROM ig_item_fingerprints WHERE fingerprint_hash = '" + run + "')");
                }
                execute("DELETE FROM " + table);
            }
        }
        database.close();
    }

    @ParameterizedTest
    @EnumSource(Backend.class)
    void splitsADropOverTwoPickups(Backend backend) throws Exception {
        open(backend);
        long dropper = node("PLAYER"), first = node("PLAYER"), second = node("PLAYER"), ground = node("GROUND");
        long item = insert("INSERT INTO ig_item_fingerprints (item_id, fingerprint_hash) VALUES (?, ?)", "minecraft:stone", run);
        long at = System.currentTimeMillis() - 600_000;
        observation(at, dropper, ground, item, "DROP_ITEM", 10);
        observation(at + 1_000, ground, first, item, "PICKUP_ITEM", 4);
        observation(at + 2_000, ground, second, item, "PICKUP_ITEM", 6);

        CorrelationResult result = new CorrelationEngine(database, 300).runCorrelation();

        assertTrue(result.success(), result.errorMessage());
        assertTrue(connection.getAutoCommit());
        assertEquals("2/10", text("SELECT COUNT(*), SUM(amount) FROM ig_inferred_edges WHERE fingerprint_id = " + item));
        assertEquals("3/3", text("SELECT COUNT(*), COUNT(correlated_at) FROM ig_observations"
                + " WHERE correlation_status = 'FULLY_ALLOCATED' AND fingerprint_id = " + item));
    }

    @ParameterizedTest
    @EnumSource(Backend.class)
    void aFailedStepUndoesOnlyItself(Backend backend) throws Exception {
        open(backend);
        SQLException failure = assertThrows(SQLException.class, () -> {
            try (PassTransaction ignored = PassTransaction.begin(connection)) {
                node("PLAYER");
                PassTransaction.step(connection, () -> node("PLAYER"));
                PassTransaction.step(connection, () -> {
                    node("GROUND");
                    throw new SQLException("refused");
                });
            }
        });
        assertEquals("refused", failure.getMessage());
        assertTrue(connection.getAutoCommit());
        assertEquals("2/PLAYER", text("SELECT COUNT(*), MAX(node_type) FROM ig_nodes WHERE custom_label = '" + run + "'"));
    }

    /** A long pass on a slow database must not keep new observations waiting until its end. */
    @ParameterizedTest
    @EnumSource(Backend.class)
    void aWriterGetsInDuringALongPass(Backend backend) throws Exception {
        open(backend);
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicInteger seen = new AtomicInteger(-1);
        Thread writer = new Thread(() -> {
            waiting.countDown();
            synchronized (connection) {
                try {
                    seen.set(connection.getAutoCommit() ? 1 : 0);
                    node("PLAYER");
                } catch (SQLException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        });
        synchronized (connection) {
            try (PassTransaction transaction = PassTransaction.begin(connection)) {
                writer.start();
                assertTrue(waiting.await(10, TimeUnit.SECONDS));
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (seen.get() < 0 && System.nanoTime() < end) {
                    Thread.sleep(5);
                    transaction.letOthersWrite();
                }
                assertEquals(1, seen.get(), "the writer got in and found the connection as it normally is");
                PassTransaction.step(connection, () -> node("PLAYER"));
            }
        }
        writer.join(10_000);
        assertEquals("2/PLAYER", text("SELECT COUNT(*), MAX(node_type) FROM ig_nodes WHERE custom_label = '" + run + "'"));
    }

    private long node(String type) throws SQLException {
        return insert("INSERT INTO ig_nodes (node_type, level_id, custom_label) VALUES (?, 'minecraft:overworld', ?)", type, run);
    }

    private void observation(long at, long from, long to, long item, String action, int amount) throws SQLException {
        insert("INSERT INTO ig_observations (source_type, event_level_id, timestamp_ms, node_id, target_node_id, fingerprint_id,"
                + " action_type, amount) VALUES ('TEST', ?, ?, ?, ?, ?, ?, ?)", run, at, from, to, item, action, amount);
    }

    private long insert(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private void execute(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private String text(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1) + "/" + rows.getString(2);
        }
    }
}
