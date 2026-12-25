package com.itemgraph.ingest;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.correlation.CorrelationEngine;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.graph.NodeManager;
import com.itemgraph.metrics.OperationalMetrics;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class IngestionServiceTest {

    @TempDir
    Path tempDir;

    private Path griefLoggerDbPath;
    private Path itemgraphDbPath;
    private DatabaseManager dbManager;
    private GriefLoggerAdapter adapter;
    private IngestionService ingestionService;

    @BeforeAll
    static void initMinecraftRegistries() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.Map.of());
        }
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable ignored) {
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        griefLoggerDbPath = tempDir.resolve("grieflogger.db");
        itemgraphDbPath = tempDir.resolve("itemgraph.db");

        // Set up GriefLogger DB
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE materials (id integer PRIMARY KEY, name text NOT NULL UNIQUE);");
            stmt.execute("CREATE TABLE users (id integer PRIMARY KEY, name text NOT NULL, uuid text DEFAULT NULL UNIQUE);");
            stmt.execute("CREATE TABLE levels (id integer PRIMARY KEY, name text NOT NULL UNIQUE);");
            stmt.execute("""
                CREATE TABLE items (
                    time integer NOT NULL,
                    user integer NOT NULL,
                    level integer NOT NULL,
                    x integer NOT NULL,
                    y integer NOT NULL,
                    z integer NOT NULL,
                    type integer NOT NULL,
                    data blob DEFAULT NULL,
                    amount integer NOT NULL,
                    action integer NOT NULL,
                    FOREIGN KEY(user) REFERENCES users(id),
                    FOREIGN KEY(level) REFERENCES levels(id),
                    FOREIGN KEY(type) REFERENCES materials(id)
                );
            """);
            stmt.execute("""
                CREATE TABLE containers (
                    time integer NOT NULL,
                    user integer NOT NULL,
                    level integer NOT NULL,
                    x integer NOT NULL,
                    y integer NOT NULL,
                    z integer NOT NULL,
                    type integer NOT NULL,
                    data blob DEFAULT NULL,
                    amount integer NOT NULL,
                    action integer NOT NULL,
                    FOREIGN KEY(user) REFERENCES users(id),
                    FOREIGN KEY(level) REFERENCES levels(id),
                    FOREIGN KEY(type) REFERENCES materials(id)
                );
            """);

            stmt.execute("INSERT INTO users (id, name, uuid) VALUES (1, 'zKampeR', 'f0b5d9d8-2cac-3599-aa08-a61237f4e827');");
            stmt.execute("INSERT INTO levels (id, name) VALUES (1, 'minecraft:overworld');");
            stmt.execute("INSERT INTO materials (id, name) VALUES (1, 'diamond_ore');");
            stmt.execute("INSERT INTO materials (id, name) VALUES (2, 'farmersdelight:smoked_ham');");

            // Seed item row (zKampeR diamond_ore drop)
            stmt.execute("INSERT INTO items (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789330407684, 1, 1, 1646, 78, -1475, 1, 1, 2);");
        }

        // Set up ItemGraph DB
        dbManager = DatabaseManager.getInstance();
        dbManager.initialize(itemgraphDbPath);

        adapter = new GriefLoggerAdapter(griefLoggerDbPath);
        ingestionService = new IngestionService(adapter, dbManager);
    }

    @AfterEach
    void tearDown() {
        if (ingestionService != null) {
            ingestionService.stop();
        }
        if (dbManager != null) {
            dbManager.close();
        }
    }

    @Test
    void stopWaitsForQueuedWorkerTaskBeforeReturning() throws Exception {
        ingestionService.start();
        java.lang.reflect.Field executorField = IngestionService.class.getDeclaredField("executor");
        executorField.setAccessible(true);
        ScheduledExecutorService worker = (ScheduledExecutorService) executorField.get(ingestionService);
        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);
        worker.execute(() -> {
            taskStarted.countDown();
            try {
                releaseTask.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(taskStarted.await(5, TimeUnit.SECONDS));

        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            Future<?> stopped = stopper.submit(ingestionService::stop);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!worker.isShutdown() && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertTrue(worker.isShutdown(), "stop should shut down admission to the worker");
            assertFalse(stopped.isDone(), "stop must wait while a worker task can still use the database");
            releaseTask.countDown();
            stopped.get(5, TimeUnit.SECONDS);
            assertTrue(worker.isTerminated());
        } finally {
            releaseTask.countDown();
            stopper.shutdownNow();
            assertTrue(stopper.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void testEndToEndIngestion() throws Exception {
        IngestionResult result = ingestionService.runIngestion();

        assertTrue(result.success());
        assertEquals(1, result.itemsIngested());
        assertEquals(0, result.containersIngested());
        assertNull(result.errorMessage());

        // Verify observation
        Connection conn = dbManager.getConnection();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM ig_observations")) {
            assertTrue(rs.next());
            assertEquals("GRIEFLOGGER", rs.getString("source_type"));
            assertEquals(1, rs.getLong("source_event_id"));
            assertEquals(1789330407684L, rs.getLong("timestamp_ms"));
            assertEquals("DROP_ITEM", rs.getString("action_type"));
            assertEquals(1, rs.getInt("amount"));
            assertFalse(rs.next());
        }

        // Verify player node
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM ig_nodes WHERE node_type = 'PLAYER'")) {
            assertTrue(rs.next());
            assertEquals("f0b5d9d8-2cac-3599-aa08-a61237f4e827", rs.getString("owner_uuid"));
            assertEquals("zKampeR", rs.getString("custom_label"));
            assertEquals("minecraft:overworld", rs.getString("level_id"));
            assertEquals(1646, rs.getDouble("x"));
            assertEquals(78, rs.getDouble("y"));
            assertEquals(-1475, rs.getDouble("z"));
        }

        // Verify fingerprint normalized to minecraft:diamond_ore, canonicalized
        // via ItemCanonicalizer (Phase 3) rather than Phase 2's bare-id hash
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM ig_item_fingerprints")) {
            assertTrue(rs.next());
            assertEquals("minecraft:diamond_ore", rs.getString("item_id"));
            var expected = com.itemgraph.canon.ItemCanonicalizer.canonicalize("minecraft:diamond_ore", null);
            assertEquals(expected.fingerprintHash(), rs.getString("fingerprint_hash"));
            assertNull(rs.getString("custom_name"));
            assertNull(rs.getString("component_summary"));
        }

        // Verify checkpoint
        SourceCheckpoint cp = ingestionService.getCheckpoint(conn, IngestionService.SOURCE_ITEMS);
        assertEquals(1, cp.lastSourceRowid());
        assertEquals(1789330407684L, cp.lastTimestamp());

        // Subsequent ingestion run should ingest 0 new rows
        IngestionResult secondResult = ingestionService.runIngestion();
        assertTrue(secondResult.success());
        assertEquals(0, secondResult.itemsIngested());
        assertEquals(1, ingestionService.getTotalObservationsCount());
    }

    @Test
    void nativeOnlyModeSkipsLegacySyncAndRejectsManualMigrationRequests() {
        IngestionService nativeOnly = new IngestionService(
                new GriefLoggerAdapter(griefLoggerDbPath, false), dbManager);
        try {
            nativeOnly.start();
            assertFalse(nativeOnly.requestIngestionAsync());
            assertFalse(nativeOnly.requestHistoricalImportAsync());
            nativeOnly.runIngestionSafely();
            assertNull(nativeOnly.getLastResult(),
                    "a scheduled native-only worker tick must skip the disabled source without reporting an error");
            assertTrue(nativeOnly.runCorrelation().success(),
                    "native correlation must remain available in native-only mode");
            IngestionResult skipped = nativeOnly.runIngestion();
            assertFalse(skipped.success());
            assertEquals("GriefLogger source integration is disabled by configuration", skipped.errorMessage());
            nativeOnly.stop();
            nativeOnly.start();
            assertNull(nativeOnly.getLastResult(),
                    "a new worker lifecycle must not expose the previous source sync result");
        } finally {
            nativeOnly.stop();
        }
    }

    @Test
    void testDeduplicationWhenCheckpointRewound() throws Exception {
        ingestionService.runIngestion();
        assertEquals(1, ingestionService.getTotalObservationsCount());

        // Rewind checkpoint to 0
        Connection conn = dbManager.getConnection();
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("UPDATE ig_source_checkpoints SET last_source_rowid = 0 WHERE source_name = '" + IngestionService.SOURCE_ITEMS + "'");
        }

        // Run ingestion again
        IngestionResult rerunResult = ingestionService.runIngestion();
        assertTrue(rerunResult.success());
        // Deduplication prevents double insert
        assertEquals(1, ingestionService.getTotalObservationsCount());
    }

    @Test
    void concurrentIngestionAndInternalPersistenceKeepTransactionsIsolated() throws Exception {
        // From before ItemGraph recorded anything, so every row is new evidence.
        long yesterday = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = conn.createStatement()) {
            for (int i = 0; i < 500; i++) {
                stmt.execute("INSERT INTO items (time, user, level, x, y, z, type, amount, action) VALUES ("
                        + (yesterday + i) + ", 1, 1, 1646, 78, -1475, 1, 1, 2)");
            }
        }

        InternalObservationService internal = InternalObservationService.getInstance();
        internal.clear();
        CanonicalItem item = new CanonicalItem("minecraft:diamond", "internal-diamond", null, null, null);
        for (int i = 0; i < 500; i++) {
            internal.submit(new InternalObservationService.InternalObservation(
                    System.currentTimeMillis() + i,
                    "EQUIP_ARMOR_STAND",
                    "internal-player",
                    "InternalPlayer",
                    "minecraft:overworld",
                    10, 64, 20,
                    "minecraft:overworld",
                    12.0, 64.0, 22.0,
                    "ARMOR_STAND",
                    item,
                    1,
                    null));
        }

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> internalStart = workers.submit(() -> {
                start.await();
                internal.start();
                return null;
            });
            Future<IngestionResult> ingestion = workers.submit(() -> {
                start.await();
                return ingestionService.runIngestion();
            });
            start.countDown();

            internalStart.get(5, TimeUnit.SECONDS);
            IngestionResult result = ingestion.get(30, TimeUnit.SECONDS);
            assertTrue(result.success(), result.errorMessage());
            internal.stop();

            assertEquals(500, internal.getTotalPersisted());
            assertEquals(0, internal.getTotalDropped());
            try (Statement stmt = dbManager.getConnection().createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT source_type, COUNT(*) AS amount FROM ig_observations GROUP BY source_type")) {
                int griefLoggerRows = 0;
                int internalRows = 0;
                while (rs.next()) {
                    if ("GRIEFLOGGER".equals(rs.getString("source_type"))) {
                        griefLoggerRows = rs.getInt("amount");
                    } else if ("ITEMGRAPH_INTERNAL".equals(rs.getString("source_type"))) {
                        internalRows = rs.getInt("amount");
                    }
                }
                assertEquals(501, griefLoggerRows);
                assertEquals(500, internalRows);
            }
        } finally {
            start.countDown();
            internal.stop();
            workers.shutdownNow();
        }
    }

    @Test
    void testContainersIngestion() throws Exception {
        // Insert a container row into mock GriefLogger
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO containers (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789331000000, 1, 1, 100, 64, -200, 2, 5, 0);"); // REMOVE_ITEM 5x farmersdelight:smoked_ham
        }

        IngestionResult result = ingestionService.runIngestion();
        assertTrue(result.success());
        assertEquals(1, result.itemsIngested());
        assertEquals(1, result.containersIngested());

        Connection conn = dbManager.getConnection();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM ig_observations WHERE action_type = 'REMOVE_ITEM'")) {
            assertTrue(rs.next());
            assertEquals("GRIEFLOGGER", rs.getString("source_type"));
            // Offset container event id
            assertEquals(10_000_000_001L, rs.getLong("source_event_id"));
            assertEquals(5, rs.getInt("amount"));
        }

        // Verify container node was created
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM ig_nodes WHERE node_type = 'CONTAINER'")) {
            assertTrue(rs.next());
            assertEquals("minecraft:overworld", rs.getString("level_id"));
            assertEquals(100, rs.getDouble("x"));
            assertEquals(64, rs.getDouble("y"));
            assertEquals(-200, rs.getDouble("z"));
        }
    }

    /**
     * Resolves the ig_nodes row id for a node type at a block position, so the tests
     * assert against real node identities rather than assumed autoincrement ids.
     */
    private long nodeIdAt(Connection conn, String nodeType, int x, int y, int z) throws Exception {
        try (java.sql.PreparedStatement pstmt = conn.prepareStatement(
                "SELECT id FROM ig_nodes WHERE node_type = ? AND level_id = 'minecraft:overworld' AND x = ? AND y = ? AND z = ?")) {
            pstmt.setString(1, nodeType);
            pstmt.setDouble(2, x);
            pstmt.setDouble(3, y);
            pstmt.setDouble(4, z);
            try (ResultSet rs = pstmt.executeQuery()) {
                assertTrue(rs.next(), nodeType + " node at " + x + "," + y + "," + z + " should exist");
                return rs.getLong("id");
            }
        }
    }

    private long playerNodeId(Connection conn) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT id FROM ig_nodes WHERE node_type = 'PLAYER'")) {
            assertTrue(rs.next(), "player node should exist");
            return rs.getLong("id");
        }
    }

    /**
     * Phase 4 direction convention: node_id = origin, target_node_id = destination.
     * A drop moves the item player -> ground; the pickup that recovers it moves the
     * item ground -> player, through the SAME ground node. That shared node is what
     * Phase 5 correlation joins on.
     */
    @Test
    void testDropAndPickupShareGroundNodeInOppositeDirections() throws Exception {
        // PICKUP_ITEM (action 3) of the same material at the same block the drop landed on
        try (Connection glConn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = glConn.createStatement()) {
            stmt.execute("INSERT INTO items (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789330500000, 1, 1, 1646, 78, -1475, 1, 1, 3);");
        }

        IngestionResult result = ingestionService.runIngestion();
        assertTrue(result.success());
        assertEquals(2, result.itemsIngested());

        Connection conn = dbManager.getConnection();
        long player = playerNodeId(conn);
        long ground = nodeIdAt(conn, "GROUND", 1646, 78, -1475);
        assertNotEquals(player, ground);

        // DROP_ITEM: player -> ground
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'DROP_ITEM'")) {
            assertTrue(rs.next());
            assertEquals(player, rs.getLong("node_id"), "DROP_ITEM origin must be the player");
            assertEquals(ground, rs.getLong("target_node_id"), "DROP_ITEM destination must be the ground");
            assertFalse(rs.next());
        }

        // PICKUP_ITEM: ground -> player
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'PICKUP_ITEM'")) {
            assertTrue(rs.next());
            assertEquals(ground, rs.getLong("node_id"), "PICKUP_ITEM origin must be the ground");
            assertEquals(player, rs.getLong("target_node_id"), "PICKUP_ITEM destination must be the player");
            assertFalse(rs.next());
        }

        // Exactly one ground node backs both halves of the drop/pickup pair.
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM ig_nodes WHERE node_type = 'GROUND'")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getLong(1));
        }
    }

    /**
     * Actions whose other endpoint is not evidenced by the items table must anchor to
     * the per-level UNKNOWN sentinel rather than a NULL, so "left the player, we don't
     * know where to" stays distinguishable from "no topological claim".
     */
    @Test
    void testUnresolvedEndpointsUseUnknownSentinel() throws Exception {
        try (Connection glConn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = glConn.createStatement()) {
            // CRAFT_ITEM (4): unknown -> player
            stmt.execute("INSERT INTO items (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789330600000, 1, 1, 10, 64, 10, 1, 1, 4);");
            // CONSUME_ITEM (6): player -> unknown
            stmt.execute("INSERT INTO items (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789330700000, 1, 1, 11, 64, 11, 2, 1, 6);");
        }

        assertTrue(ingestionService.runIngestion().success());

        Connection conn = dbManager.getConnection();
        long player = playerNodeId(conn);

        long unknown;
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT id FROM ig_nodes WHERE node_type = 'UNKNOWN'")) {
            assertTrue(rs.next(), "an UNKNOWN sentinel node should exist");
            unknown = rs.getLong("id");
            assertFalse(rs.next(), "there must be exactly one UNKNOWN node for this level");
        }

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'CRAFT_ITEM'")) {
            assertTrue(rs.next());
            assertEquals(unknown, rs.getLong("node_id"), "CRAFT_ITEM materials are an unresolved origin");
            assertEquals(player, rs.getLong("target_node_id"));
        }

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'CONSUME_ITEM'")) {
            assertTrue(rs.next());
            assertEquals(player, rs.getLong("node_id"));
            assertEquals(unknown, rs.getLong("target_node_id"), "CONSUME_ITEM has an unresolved destination");
        }
    }

    @Test
    void administrativeAndCreativeGroundCreationUseUnknownToGroundEndpoints() throws Exception {
        InternalObservationService internal = InternalObservationService.getInstance();
        internal.clear();
        CanonicalItem item = com.itemgraph.canon.ItemCanonicalizer.canonicalize("minecraft:diamond", null);
        String actorUuid = "00000000-0000-0000-0000-000000000033";
        long timestamp = System.currentTimeMillis();
        assertTrue(internal.submit(new InternalObservationService.InternalObservation(
                timestamp, "ADMIN_ITEM_CREATE", actorUuid, "Admin", "minecraft:overworld", 10, 64, 20,
                "minecraft:overworld", 10.0, 64.0, 20.0, "ADMIN_CREATE_GROUND",
                item, 2, "00000000-0000-0000-0000-000000000034")));
        assertTrue(internal.submit(new InternalObservationService.InternalObservation(
                timestamp + 1, "CREATIVE_ITEM_CREATE", actorUuid, "Creative", "minecraft:overworld", 10, 64, 20,
                "minecraft:overworld", 10.0, 64.0, 20.0, "CREATIVE_CREATE_GROUND",
                item, 1, "00000000-0000-0000-0000-000000000035")));

        internal.start();
        internal.stop();

        try (Statement stmt = dbManager.getConnection().createStatement();
             ResultSet rs = stmt.executeQuery("""
                     SELECT obs.action_type, origin.node_type AS origin_type,
                            destination.node_type AS destination_type,
                            destination.x, destination.y, destination.z
                     FROM ig_observations obs
                     JOIN ig_nodes origin ON origin.id = obs.node_id
                     JOIN ig_nodes destination ON destination.id = obs.target_node_id
                     WHERE obs.action_type IN ('ADMIN_ITEM_CREATE', 'CREATIVE_ITEM_CREATE')
                     ORDER BY obs.timestamp_ms
                     """)) {
            assertTrue(rs.next());
            assertEquals("ADMIN_ITEM_CREATE", rs.getString("action_type"));
            assertEquals("UNKNOWN", rs.getString("origin_type"));
            assertEquals("GROUND", rs.getString("destination_type"));
            assertEquals(10.0, rs.getDouble("x"));
            assertEquals(64.0, rs.getDouble("y"));
            assertEquals(20.0, rs.getDouble("z"));
            assertTrue(rs.next());
            assertEquals("CREATIVE_ITEM_CREATE", rs.getString("action_type"));
            assertEquals("UNKNOWN", rs.getString("origin_type"));
            assertEquals("GROUND", rs.getString("destination_type"));
            assertFalse(rs.next());
        } finally {
            internal.clear();
        }
    }

    /**
     * A withdrawal empties the container into the player: container -> player.
     * This direction was already correct before Phase 5 and must stay that way.
     */
    @Test
    void testContainerRemoveFlowsContainerToPlayer() throws Exception {
        try (Connection glConn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = glConn.createStatement()) {
            // action 0 = REMOVE_ITEM
            stmt.execute("INSERT INTO containers (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789331000000, 1, 1, 100, 64, -200, 2, 5, 0);");
        }

        assertTrue(ingestionService.runIngestion().success());

        Connection conn = dbManager.getConnection();
        long player = playerNodeId(conn);
        long container = nodeIdAt(conn, "CONTAINER", 100, 64, -200);

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT node_id, target_node_id FROM ig_observations WHERE source_event_id = 10000000001")) {
            assertTrue(rs.next());
            assertEquals(container, rs.getLong("node_id"), "REMOVE_ITEM origin must be the container");
            assertEquals(player, rs.getLong("target_node_id"), "REMOVE_ITEM destination must be the player");
        }
    }

    /**
     * Phase 5 regression: a deposit flows player -> container. Phases 2-4 wrote every
     * containers-table row as container -> player regardless of the action, which
     * pointed every deposit backwards (and reversed the MVP chain's last hop,
     * Player B -> Chest B).
     */
    @Test
    void testContainerAddFlowsPlayerToContainer() throws Exception {
        try (Connection glConn = DriverManager.getConnection("jdbc:sqlite:" + griefLoggerDbPath.toAbsolutePath());
             Statement stmt = glConn.createStatement()) {
            // action 1 = ADD_ITEM
            stmt.execute("INSERT INTO containers (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789331000000, 1, 1, 100, 64, -200, 2, 5, 1);");
            // action 9 = ADD_ITEM_ENDER, same deposit semantics
            stmt.execute("INSERT INTO containers (time, user, level, x, y, z, type, amount, action) " +
                    "VALUES (1789331100000, 1, 1, 101, 64, -200, 2, 1, 9);");
        }

        assertTrue(ingestionService.runIngestion().success());

        Connection conn = dbManager.getConnection();
        long player = playerNodeId(conn);
        long container = nodeIdAt(conn, "CONTAINER", 100, 64, -200);
        long enderContainer = nodeIdAt(conn, "CONTAINER", 101, 64, -200);

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'ADD_ITEM'")) {
            assertTrue(rs.next());
            assertEquals(player, rs.getLong("node_id"), "ADD_ITEM origin must be the depositing player");
            assertEquals(container, rs.getLong("target_node_id"), "ADD_ITEM destination must be the container");
            assertFalse(rs.next());
        }

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT node_id, target_node_id FROM ig_observations WHERE action_type = 'ADD_ITEM_ENDER'")) {
            assertTrue(rs.next());
            assertEquals(player, rs.getLong("node_id"), "ADD_ITEM_ENDER origin must be the depositing player");
            assertEquals(enderContainer, rs.getLong("target_node_id"), "ADD_ITEM_ENDER destination must be the ender chest");
        }
    }

    @Test
    void testGracefulFailureWhenGriefLoggerMissing() {
        Path missing = tempDir.resolve("nonexistent.db");
        GriefLoggerAdapter missingAdapter = new GriefLoggerAdapter(missing);
        IngestionService service = new IngestionService(missingAdapter, dbManager);

        IngestionResult result = service.runIngestion();
        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("not found"));
    }

    @Test
    void correlationMetricsRecordReturnedFailureAsFailure() {
        OperationalMetrics metrics = OperationalMetrics.getInstance();
        metrics.reset();
        dbManager.close();

        var result = ingestionService.runCorrelation();

        assertFalse(result.success());
        assertEquals(1, metrics.snapshot().correlation().count());
        assertEquals(1, metrics.snapshot().correlation().failed());
    }

    @Test
    void testStartClearsNodeCacheAfterDatabaseReinitialization() throws Exception {
        NodeManager nodeManager = new NodeManager();
        String playerUuid = "00000000-0000-0000-0000-000000000001";

        long firstDatabaseNode = nodeManager.getOrCreatePlayerNode(
                dbManager.getConnection(), playerUuid, "Alice", "minecraft:overworld", 0, 64, 0);

        dbManager.close();
        dbManager.initialize(tempDir.resolve("fresh-itemgraph.db"));

        IngestionService restartedService = new IngestionService(
                adapter, dbManager, nodeManager, new CorrelationEngine(dbManager));
        restartedService.start();
        try {
            long freshDatabaseNode = nodeManager.getOrCreatePlayerNode(
                    dbManager.getConnection(), playerUuid, "Alice", "minecraft:overworld", 0, 64, 0);

            assertEquals(firstDatabaseNode, freshDatabaseNode,
                    "SQLite may reuse the same numeric ID, but it must be resolved in the fresh database");
            try (Statement stmt = dbManager.getConnection().createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM ig_nodes WHERE id = " + freshDatabaseNode)) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1),
                        "the cached node ID must not be returned without being recreated in the fresh database");
            }
        } finally {
            restartedService.stop();
        }
    }

    @Test
    void historyImportWaitsUntilGriefLoggerHasCreatedItsTables() throws Exception {
        java.nio.file.Path firstStart = griefLoggerDbPath.resolveSibling("first-start.db");
        java.nio.file.Files.createFile(firstStart);
        IngestionService service = new IngestionService(new GriefLoggerAdapter(firstStart), dbManager);
        try {
            service.start();
            assertTrue(service.requestHistoricalImportAsync());
            // The single worker runs requests in order, so a result of the later one means that
            // the import request is done.
            assertTrue(service.requestIngestionAsync());
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
            while (service.getLastResult() == null && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertNotNull(service.getLastResult());
            assertNull(service.getLastHistoricalImport());

            java.nio.file.Files.copy(griefLoggerDbPath, firstStart,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            assertTrue(service.runIngestion().success());
            assertNotNull(service.getLastHistoricalImport());
            assertEquals("COMPLETE", service.getLastHistoricalImport().status());
        } finally {
            service.stop();
        }
    }
}
