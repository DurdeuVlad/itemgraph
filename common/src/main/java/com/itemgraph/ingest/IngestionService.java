package com.itemgraph.ingest;

import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.correlation.CorrelationEngine;
import com.itemgraph.correlation.CorrelationResult;
import com.itemgraph.retention.EvidenceArchive;
import com.itemgraph.retention.EvidenceCleanup;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.graph.NodeManager;
import com.itemgraph.metrics.OperationalMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

public class IngestionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(IngestionService.class);
    private static final IngestionService INSTANCE = new IngestionService();

    public static final String SOURCE_ITEMS = "grieflogger_items";
    public static final String SOURCE_CONTAINERS = "grieflogger_containers";
    public static final String SOURCE_TYPE_GRIEFLOGGER = "GRIEFLOGGER";
    public static final long CONTAINER_EVENT_ID_OFFSET = 10_000_000_000L;
    private static final int BATCH_SIZE = 500;

    private volatile GriefLoggerAdapter adapter;
    private final DatabaseManager dbManager;
    private final NodeManager nodeManager;
    private final CorrelationEngine correlationEngine;
    private static final long CLEANUP_INTERVAL_MS = TimeUnit.DAYS.toMillis(1);
    private final EvidenceCleanup cleanup;
    private final EvidenceArchive archive;
    private volatile boolean archivesResumed;
    private final AtomicBoolean cleanupQueued = new AtomicBoolean();
    private volatile int retentionDays;

    private final Map<String, Long> fingerprintCache = new ConcurrentHashMap<>();

    private volatile ScheduledExecutorService executor;
    private final Object lifecycleLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean manualIngestionQueued = new AtomicBoolean(false);
    private final AtomicBoolean historicalImportQueued = new AtomicBoolean(false);
    private volatile boolean historicalImportWaiting;
    private final NativeCaptureCoverage coverage = new NativeCaptureCoverage();
    private volatile java.util.function.LongSupplier captureStart =
            InternalObservationService.getInstance()::captureStartedMs;
    private volatile long skippedSourceRows;

    private volatile IngestionResult lastResult = null;
    private static final int CONTENTS_BATCH = 100;
    /** Highest fingerprint whose contents were filled in since the start; -1 when done. */
    private volatile long contentsFilledInUpTo;
    private volatile GriefLoggerHistoricalImporter.ImportReport lastHistoricalImport = null;
    private volatile long lastRunTimestamp = 0;

    /**
     * Tracks whether the "GL database unavailable" message has been logged already.
     * Suppresses repeated WARN log spam (every 60s) when GriefLogger is absent.
     * Reset to false if the DB becomes available again so re-appearance is also logged.
     */
    private volatile boolean glUnavailableLoggedOnce = false;

    public IngestionService() {
        this(new GriefLoggerAdapter(), DatabaseManager.getInstance());
    }

    public IngestionService(GriefLoggerAdapter adapter, DatabaseManager dbManager) {
        this(adapter, dbManager, new NodeManager());
    }

    public IngestionService(GriefLoggerAdapter adapter, DatabaseManager dbManager, NodeManager nodeManager) {
        this(adapter, dbManager, nodeManager, new CorrelationEngine(dbManager));
    }

    public IngestionService(GriefLoggerAdapter adapter, DatabaseManager dbManager, NodeManager nodeManager,
                            CorrelationEngine correlationEngine) {
        this.adapter = adapter;
        this.dbManager = dbManager;
        this.nodeManager = nodeManager;
        this.correlationEngine = correlationEngine;
        this.cleanup = new EvidenceCleanup(dbManager);
        this.archive = new EvidenceArchive(dbManager);
    }

    /** Replaces the running capture as the source of the session start. */
    void setCaptureStart(java.util.function.LongSupplier captureStart) {
        this.captureStart = captureStart;
    }

    /** GriefLogger rows left out since the server started, because ItemGraph recorded the same events. */
    public long getSkippedSourceRows() {
        return skippedSourceRows;
    }

    public static IngestionService getInstance() {
        return INSTANCE;
    }

    public NodeManager getNodeManager() {
        return nodeManager;
    }

    public GriefLoggerAdapter getAdapter() {
        return adapter;
    }

    /** Loader adapters install the external evidence database location before start(). */
    public synchronized void setAdapter(GriefLoggerAdapter adapter) {
        if (running.get()) {
            throw new IllegalStateException("Cannot replace the GriefLogger adapter while ingestion is running");
        }
        this.adapter = java.util.Objects.requireNonNull(adapter, "adapter");
    }

    public IngestionResult getLastResult() {
        return lastResult;
    }

    public long getLastRunTimestamp() {
        return lastRunTimestamp;
    }

    /**
     * Starts the background ingestion executor. Runs off the server tick thread.
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (running.get()) {
                return;
            }
            if (executor != null && !executor.isTerminated()) {
                LOGGER.error("Cannot restart ItemGraph ingestion: the previous worker is still using the database after its bounded shutdown wait");
                return;
            }
            executor = null;

            // The ItemGraph database can be reopened for a new server lifecycle while this
            // singleton remains alive (for example, an integrated-server restart). Node IDs
            // are only valid for the database that populated them, so never carry the
            // read-through identity cache into a newly initialized database.
            nodeManager.clearCaches();

            executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ItemGraph-Ingestion-Worker");
                    t.setDaemon(true);
                    return t;
                }
            });

            manualIngestionQueued.set(false);
            historicalImportQueued.set(false);
            lastResult = null;
            historicalImportWaiting = false;
            skippedSourceRows = 0;
            coverage.reset();
            contentsFilledInUpTo = 0;
            archivesResumed = false;
            running.set(true);
            try {
                cleanup.loadHistory();
                archive.loadHistory();
            } catch (Exception e) {
                LOGGER.warn("ItemGraph could not read its cleanup history", e);
            }
            // First, so that no import runs before it is known what ItemGraph recorded itself.
            executor.execute(this::openCoverageSafely);
            storeRecordingRulesAsync(com.itemgraph.recording.RecordingHistory.CONFIG_FILE);
            // Schedule every 60 seconds, with an initial delay of 5 seconds
            executor.scheduleWithFixedDelay(this::runIngestionSafely, 5, 60, TimeUnit.SECONDS);
            LOGGER.info("ItemGraph worker started (native correlation every 60s, GriefLogger read-only sync {}, ground bridge window {}s).",
                    adapter.isIntegrationEnabled() ? "enabled" : "disabled",
                    correlationEngine.getWindowSeconds());
        }
    }

    /**
     * Stops the background ingestion executor cleanly.
     */
    public void stop() {
        synchronized (lifecycleLock) {
            running.set(false);
            ScheduledExecutorService stopping = executor;
            if (stopping == null) {
                manualIngestionQueued.set(false);
                historicalImportQueued.set(false);
                nodeManager.clearCaches();
                return;
            }
            LOGGER.info("Stopping ItemGraph ingestion service...");
            boolean terminated = WorkerShutdown.stop(stopping,
                    WorkerShutdown.GRACEFUL_WAIT_MS, WorkerShutdown.INTERRUPTED_WAIT_MS);
            manualIngestionQueued.set(false);
            historicalImportQueued.set(false);
            cleanupQueued.set(false);
            if (terminated) {
                executor = null;
                nodeManager.clearCaches();
                LOGGER.info("ItemGraph ingestion service stopped.");
            } else {
                LOGGER.error("ItemGraph ingestion worker did not terminate within {} ms; its database work may be incomplete. The worker remains tracked, and ItemGraph will not start a second ingestion worker until it exits.",
                        WorkerShutdown.GRACEFUL_WAIT_MS + WorkerShutdown.INTERRUPTED_WAIT_MS);
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * One scheduled tick of the worker: ingest, then correlate.
     *
     * <p>Correlation runs on this same single-threaded executor, immediately after the
     * ingestion cycle it depends on, so newly ingested observations are correlated
     * without waiting a full cycle and correlation can never overlap ingestion on the
     * shared database connection.
     */
    void runIngestionSafely() {
        resumeArchivesSafely();
        openCoverageSafely();
        if (adapter.isIntegrationEnabled()) {
            try {
                runIngestion();
            } catch (Throwable t) {
                LOGGER.error("Unexpected error in ItemGraph scheduled ingestion cycle", t);
            }
        }
        runCorrelationSafely();
        fillInItemContentsSafely();
        runScheduledCleanupSafely();
    }

    /** Once per start: boxes and bundles recorded before contents were remembered become searchable by them. */
    private void fillInItemContentsSafely() {
        if (contentsFilledInUpTo < 0 || !dbManager.isInitialized()) return;
        try {
            while (contentsFilledInUpTo >= 0 && running.get()) {
                Connection conn = dbManager.getConnection();
                synchronized (conn) {
                    boolean autoCommit = conn.getAutoCommit();
                    conn.setAutoCommit(false);
                    try {
                        contentsFilledInUpTo = com.itemgraph.canon.FingerprintContents.backfill(
                                conn, contentsFilledInUpTo, CONTENTS_BATCH);
                        conn.commit();
                    } catch (SQLException | RuntimeException failure) {
                        conn.rollback();
                        throw failure;
                    } finally {
                        conn.setAutoCommit(autoCommit);
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.error("ItemGraph could not read the contents of earlier recorded boxes; it is retried on the next cycle", t);
        }
    }

    /** Once per start and before correlation, which must not see half of a restored archive. */
    private void resumeArchivesSafely() {
        if (archivesResumed || !dbManager.isInitialized()) return;
        try {
            archive.resume(running::get);
            archivesResumed = true;
        } catch (Throwable t) {
            LOGGER.error("ItemGraph could not look for unfinished archives; it is retried on the next cycle", t);
        }
    }

    private void openCoverageSafely() {
        try {
            openCoverage();
        } catch (Throwable t) {
            LOGGER.error("ItemGraph could not store the start of this recording session; it is retried on the next cycle", t);
        }
    }

    /** Notes since when ItemGraph records, and removes GriefLogger copies of its own records once. */
    private synchronized void openCoverage() throws SQLException {
        if (dbManager.isInitialized() && coverage.open(dbManager.getConnection(), captureStart.getAsLong())) {
            new GriefLoggerDuplicateCleanup(dbManager, coverage, correlationEngine.getWindowSeconds() * 1000L)
                    .run(() -> !Thread.currentThread().isInterrupted() && (executor == null || running.get()));
        }
    }

    private void runCorrelationSafely() {
        try {
            runCorrelation(running::get);
        } catch (Throwable t) {
            LOGGER.error("Unexpected error in ItemGraph scheduled correlation pass", t);
        }
    }

    /**
     * Runs one correlation pass. The scheduled and manual worker tasks share one executor;
     * the connection monitor also protects direct callers from overlapping ingestion writes.
     */
    public CorrelationResult runCorrelation() {
        return runCorrelation(() -> true);
    }

    /** The worker's own passes end early when the server stops. */
    private synchronized CorrelationResult runCorrelation(BooleanSupplier keepGoing) {
        long started = System.nanoTime();
        boolean succeeded = false;
        try {
            CorrelationResult result = correlationEngine.runCorrelation(keepGoing);
            succeeded = result.success();
            return result;
        } finally {
            OperationalMetrics.getInstance().recordCorrelation(System.nanoTime() - started, succeeded);
        }
    }

    /** Sets after how many days evidence is deleted; 0, the default, keeps everything. */
    public void configureRetention(int days) {
        retentionDays = days;
    }

    public int retentionDays() {
        return retentionDays;
    }

    private void runScheduledCleanupSafely() {
        int days = retentionDays;
        if (days <= 0 || !running.get()) return;
        try {
            long now = System.currentTimeMillis();
            if (now - Math.max(cleanup.lastStartedMs(), archive.lastStartedMs()) < CLEANUP_INTERVAL_MS) return;
            long cutoffMs = now - TimeUnit.DAYS.toMillis(days);
            long fromMs = archive.heldBeforeMs(now, ItemGraphSettings.number("retention.restored_hold_days"));
            if (fromMs >= cutoffMs) return;
            String reason = "retention.raw_evidence=" + days;
            if (ItemGraphSettings.text("retention.old_records").equals("archive")) {
                archive.archive(fromMs, cutoffMs, reason, running::get);
            } else {
                archive.delete(cleanup, fromMs, cutoffMs, reason, running::get);
            }
            com.itemgraph.db.DatabaseCompaction.shrinkLog(dbManager.getConnection());
        } catch (Throwable t) {
            LOGGER.error("Scheduled ItemGraph cleanup failed; it is retried on the next cycle", t);
        }
    }

    /** Work on old evidence that an admin asked for. */
    @FunctionalInterface
    public interface RetentionJob<T> {
        T run(EvidenceArchive archive, EvidenceCleanup cleanup, java.util.function.BooleanSupplier keepGoing) throws Exception;
    }

    /**
     * Queues one admin-requested job. {@code whenDone} runs on the worker thread and gets the result or the
     * failure. Returns false when ItemGraph is stopped or another job is waiting or running.
     */
    public <T> boolean requestRetentionJob(String description, RetentionJob<T> job,
                                           java.util.function.BiConsumer<T, Throwable> whenDone) {
        ScheduledExecutorService current = executor;
        if (!running.get() || current == null || !cleanupQueued.compareAndSet(false, true)) {
            return false;
        }
        try {
            current.execute(() -> {
                T result = null;
                Throwable failure = null;
                try {
                    resumeArchivesSafely();
                    result = job.run(archive, cleanup, running::get);
                    com.itemgraph.db.DatabaseCompaction.shrinkLog(dbManager.getConnection());
                } catch (Throwable t) {
                    LOGGER.error("ItemGraph {} failed", description, t);
                    failure = t;
                } finally {
                    cleanupQueued.set(false);
                    whenDone.accept(result, failure);
                }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            cleanupQueued.set(false);
            return false;
        }
    }

    public EvidenceArchive archive() {
        return archive;
    }

    /**
     * Notes on the worker which events are left out from now on. When ItemGraph is stopped, the next start
     * notes them.
     */
    public void storeRecordingRulesAsync(String changedBy) {
        ScheduledExecutorService current = executor;
        if (!running.get() || current == null) return;
        long now = System.currentTimeMillis();
        String rules = InternalObservationService.getInstance().recordingRules().describe();
        try {
            current.execute(() -> {
                try {
                    com.itemgraph.recording.RecordingHistory.store(dbManager.getConnection(), now, changedBy, rules);
                } catch (Throwable t) {
                    LOGGER.error("ItemGraph could not note the change of its recording settings; the next server start does it", t);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            LOGGER.debug("ItemGraph stops; the next start notes the recording settings");
        }
    }

    /** Queues a standalone correlation pass on the ingestion worker. No-op when stopped. */
    public boolean requestCorrelationAsync() {
        ScheduledExecutorService current = executor;
        if (!running.get() || current == null) {
            return false;
        }
        try {
            current.execute(this::runCorrelationSafely);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            return false;
        }
    }

    /** Queues one manual ingest-and-correlate pass; false means the worker is stopped or already has a manual request queued. */
    public boolean requestIngestionAsync() {
        ScheduledExecutorService current = executor;
        if (!adapter.isIntegrationEnabled() || !running.get() || current == null
                || !manualIngestionQueued.compareAndSet(false, true)) {
            return false;
        }
        try {
            current.execute(() -> {
                try {
                    runIngestionSafely();
                } finally {
                    manualIngestionQueued.set(false);
                }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            manualIngestionQueued.set(false);
            return false;
        }
    }

    /** Queues one complete read-only import of the eleven GriefLogger source tables. */
    public boolean requestHistoricalImportAsync() {
        return requestHistoricalImportAsync(false);
    }

    /** Like {@link #requestHistoricalImportAsync()}, but only if GriefLogger holds events that are not stored yet. */
    public boolean requestNewHistoryImportAsync() {
        return requestHistoricalImportAsync(true);
    }

    private boolean requestHistoricalImportAsync(boolean onlyIfNew) {
        ScheduledExecutorService current = executor;
        if (!adapter.isIntegrationEnabled() || !running.get() || current == null
                || !historicalImportQueued.compareAndSet(false, true)) {
            return false;
        }
        try {
            current.execute(() -> {
                try {
                    importHistoryWhenReady(onlyIfNew);
                } finally {
                    historicalImportQueued.set(false);
                }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            historicalImportQueued.set(false);
            return false;
        }
    }

    /**
     * On its first start GriefLogger 1.2 creates its tables only after ItemGraph asks for the import.
     * The request then waits for the first ingestion cycle that finds those tables.
     */
    private void importHistoryWhenReady(boolean onlyIfNew) {
        if (adapter.isDatabaseAvailable() && !adapter.isSupportedSchemaAvailable()) {
            historicalImportWaiting = true;
            LOGGER.info("GriefLogger has not created its tables yet in {}; the history import waits for them.",
                    adapter.getDatabasePath());
            return;
        }
        historicalImportWaiting = false;
        try {
            if (onlyIfNew && !hasNewHistory()) {
                LOGGER.info("GriefLogger holds no history that ItemGraph does not have yet; nothing to import.");
                return;
            }
            lastHistoricalImport = runHistoricalImport();
        } catch (Throwable t) {
            LOGGER.error("Historical GriefLogger import failed", t);
        }
    }

    public GriefLoggerHistoricalImporter.ImportReport getLastHistoricalImport() {
        return lastHistoricalImport;
    }

    private synchronized boolean hasNewHistory() throws SQLException {
        openCoverage();
        return new GriefLoggerHistoricalImporter(adapter, dbManager, coverage).hasNewHistory();
    }

    /** Runs the historical import on the caller's worker thread; never call from a tick handler. */
    public synchronized GriefLoggerHistoricalImporter.ImportReport runHistoricalImport()
            throws java.io.IOException, SQLException {
        if (!adapter.isIntegrationEnabled()) {
            throw new java.io.IOException("GriefLogger source integration is disabled; enable it in ItemGraph config first");
        }
        openCoverage();
        return new GriefLoggerHistoricalImporter(adapter, dbManager, coverage).importAll();
    }

    public CorrelationEngine getCorrelationEngine() {
        return correlationEngine;
    }

    /**
     * Executes one complete ingestion cycle across both items and containers tables.
     * Synchronized to prevent overlapping runs between the timer and manual /ig ingest now.
     */
    public synchronized IngestionResult runIngestion() {
        long startTime = System.currentTimeMillis();
        lastRunTimestamp = startTime;

        if (!adapter.isIntegrationEnabled()) {
            lastResult = new IngestionResult(false, 0, 0, 0,
                    "GriefLogger source integration is disabled by configuration");
            return lastResult;
        }

        if (!dbManager.isInitialized()) {
            String error = "ItemGraph database is not initialized";
            LOGGER.warn("Skipping ingestion cycle: {}", error);
            lastResult = new IngestionResult(false, 0, 0, 0, error);
            return lastResult;
        }

        if (!adapter.isSupportedSchemaAvailable()) {
            if (!glUnavailableLoggedOnce) {
                LOGGER.info("GriefLogger database or supported schema not available at {} — ingestion skipped. " +
                        "ItemGraph will rely on its own NeoForge event listeners for coverage.",
                        adapter.getDatabasePath());
                glUnavailableLoggedOnce = true;
            }
            lastResult = new IngestionResult(false, 0, 0, 0,
                    "GriefLogger database not found or supported schema missing at " + adapter.getDatabasePath());
            return lastResult;
        }
        // GL DB is available (again) — reset so re-disappearance is also logged
        glUnavailableLoggedOnce = false;
        if (historicalImportWaiting) {
            importHistoryWhenReady(false);
        }

        int totalItems = 0;
        int totalContainers = 0;

        try {
            openCoverage();
            Connection igConn = dbManager.getConnection();

            // Ingest items table
            totalItems = ingestTable(igConn, "items", SOURCE_ITEMS, false);

            // Ingest containers table
            totalContainers = ingestTable(igConn, "containers", SOURCE_CONTAINERS, true);

            long duration = System.currentTimeMillis() - startTime;
            lastResult = new IngestionResult(true, totalItems, totalContainers, duration, null);
            if (totalItems > 0 || totalContainers > 0) {
                LOGGER.info("ItemGraph ingestion cycle completed in {}ms: {} items, {} containers ingested.",
                        duration, totalItems, totalContainers);
            }
            return lastResult;
        } catch (Exception e) {
            long duration = System.currentTimeMillis() - startTime;
            String msg = "Ingestion cycle failed: " + e.getMessage();
            LOGGER.error("Error during ItemGraph ingestion cycle", e);
            lastResult = new IngestionResult(false, totalItems, totalContainers, duration, msg);
            return lastResult;
        }
    }

    private int ingestTable(Connection igConn, String tableName, String checkpointSource, boolean isContainerTable) throws SQLException {
        SourceCheckpoint checkpoint = getCheckpoint(igConn, checkpointSource);
        long afterRowId = checkpoint.lastSourceRowid();
        int ingestedCount = 0;

        while (true) {
            List<GriefLoggerRawEvent> events;
            try {
                events = adapter.fetchEvents(tableName, afterRowId, BATCH_SIZE);
            } catch (SQLException e) {
                LOGGER.warn("Could not fetch events from GriefLogger table '{}' (after rowid {}): {}",
                        tableName, afterRowId, e.getMessage());
                break;
            }

            if (events == null || events.isEmpty()) {
                break;
            }

            GriefLoggerBatch batch = persistGriefLoggerBatch(
                    igConn, tableName, checkpointSource, isContainerTable, events,
                    afterRowId, checkpoint.lastTimestamp());
            ingestedCount += batch.ingestedCount();
            afterRowId = batch.lastRowId();
            checkpoint = new SourceCheckpoint(checkpointSource, afterRowId, batch.lastTimestamp(), checkpoint.updatedAt());

            if (events.size() < BATCH_SIZE) {
                break;
            }
        }

        return ingestedCount;
    }

    private record GriefLoggerBatch(int ingestedCount, long lastRowId, long lastTimestamp) {}

    private GriefLoggerBatch persistGriefLoggerBatch(
            Connection igConn, String tableName, String checkpointSource, boolean isContainerTable,
            List<GriefLoggerRawEvent> events, long afterRowId, long lastTimestamp) throws SQLException {
        synchronized (igConn) {
            boolean origAutoCommit = igConn.getAutoCommit();
            int ingestedCount = 0;
            long maxRowId = afterRowId;
            long maxTimestamp = lastTimestamp;
            try {
                igConn.setAutoCommit(false);
                String insertObsSql = """
                    INSERT OR IGNORE INTO ig_observations (
                        source_type, source_event_id, timestamp_ms, node_id, target_node_id,
                        fingerprint_id, action_type, amount, raw_data, item_entity_uuid,
                        event_level_id, event_x, event_y, event_z
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;

                try (PreparedStatement pstmt = igConn.prepareStatement(insertObsSql)) {
                    for (GriefLoggerRawEvent event : events) {
                        try {
                            NativeCaptureCoverage.Event described = describe(tableName, event);
                            boolean leftOut = described.leftOutBy(InternalObservationService.getInstance().recordingRules());
                            if (leftOut || coverage.alreadyRecorded(igConn, described)) {
                                if (!leftOut) skippedSourceRows++;
                                maxRowId = Math.max(maxRowId, event.rowid());
                                maxTimestamp = Math.max(maxTimestamp, event.timestampMs());
                                continue;
                            }
                            long sourceEventId = isContainerTable ? (CONTAINER_EVENT_ID_OFFSET + event.rowid()) : event.rowid();
                            long fingerprintId = getOrCreateFingerprint(igConn, event.materialName(), event.rawData());
                            String actionType = ItemActionMapping.getActionName(event.actionId());
                            FlowEndpoints endpoints = isContainerTable
                                    ? resolveContainerEndpoints(igConn, event, actionType)
                                    : resolveItemEndpoints(igConn, event, actionType);

                            // The container or ground endpoint already holds the place.
                            boolean placed = isContainerTable
                                    || List.of("DROP_ITEM", "THROW_ITEM", "SHOOT_ITEM", "PICKUP_ITEM").contains(actionType);

                            pstmt.setString(1, SOURCE_TYPE_GRIEFLOGGER);
                            pstmt.setLong(2, sourceEventId);
                            pstmt.setLong(3, event.timestampMs());
                            pstmt.setLong(4, endpoints.nodeId());
                            if (endpoints.targetNodeId() != null) {
                                pstmt.setLong(5, endpoints.targetNodeId());
                            } else {
                                pstmt.setNull(5, Types.INTEGER);
                            }
                            pstmt.setLong(6, fingerprintId);
                            pstmt.setString(7, actionType);
                            pstmt.setInt(8, event.amount());
                            if (event.rawData() != null) {
                                pstmt.setBytes(9, event.rawData());
                            } else {
                                pstmt.setNull(9, Types.BLOB);
                            }

                            java.util.UUID entityUuid = null;
                            if (!isContainerTable && ("DROP_ITEM".equals(actionType) || "PICKUP_ITEM".equals(actionType))) {
                                entityUuid = com.itemgraph.tracker.ItemEntityTracker.getInstance().findMatchingDropEntity(
                                        event.levelName(), (int) Math.floor(event.x()), (int) Math.floor(event.y()), (int) Math.floor(event.z()),
                                        event.materialName(), event.timestampMs());
                            }
                            NodeManager.bindEventPlace(pstmt, 11, !placed, event.levelName(),
                                    event.x(), event.y(), event.z());
                            if (entityUuid != null) {
                                pstmt.setString(10, entityUuid.toString());
                            } else {
                                pstmt.setNull(10, Types.VARCHAR);
                            }

                            pstmt.executeUpdate();
                            ingestedCount++;
                            maxRowId = Math.max(maxRowId, event.rowid());
                            maxTimestamp = Math.max(maxTimestamp, event.timestampMs());
                        } catch (Exception rowEx) {
                            LOGGER.warn("Skipping malformed GriefLogger row {} in table '{}': {}", event.rowid(), tableName, rowEx.getMessage());
                        }
                    }
                }

                updateCheckpoint(igConn, checkpointSource, maxRowId, maxTimestamp);
                igConn.commit();
            } catch (SQLException e) {
                igConn.rollback();
                LOGGER.error("Failed to persist batch for GriefLogger table '{}' at rowid {}. Rolled back.", tableName, afterRowId, e);
                throw e;
            } finally {
                igConn.setAutoCommit(origAutoCommit);
            }
            return new GriefLoggerBatch(ingestedCount, maxRowId, maxTimestamp);
        }
    }

    private static NativeCaptureCoverage.Event describe(String tableName, GriefLoggerRawEvent event) {
        return new NativeCaptureCoverage.Event(tableName, event.timestampMs(),
                ItemActionMapping.getActionName(event.actionId()), event.userUuid(), event.materialName(), event.amount(),
                event.userName(), event.levelName(), null);
    }

    /** Resolved (origin, destination) node pair for a single observation. */
    private record FlowEndpoints(long nodeId, Long targetNodeId) {
    }

    /**
     * Direction convention for ig_observations (Phase 4).
     *
     * <p><b>node_id = ORIGIN (where the item came FROM), target_node_id = DESTINATION
     * (where the item went TO).</b> Every observation is read as a directed
     * {@code node_id -> target_node_id} flow of one fingerprint at one timestamp.
     *
     * <p>This is a modeling decision, not something GriefLogger states. GriefLogger's
     * items table is player-centric: every row records an action a player performed,
     * with the player as the only named party. Phases 2-3 mirrored that literally
     * (node_id = the acting player, target_node_id = NULL for every action), which
     * loses direction entirely — a DROP_ITEM and the PICKUP_ITEM that later recovers
     * the same stack shared no node, so correlation had nothing to join on. Naming the
     * implied second endpoint is what makes the MVP chain
     * (chest -> player -> ground -> player -> chest) traversable.
     *
     * <p>Per-action mapping, derived from ItemActionMapping's ADD/REMOVE semantics:
     * <ul>
     *   <li>DROP_ITEM, THROW_ITEM, SHOOT_ITEM: player -> GROUND. The item leaves the
     *       player into the world at the logged coordinates, where a later PICKUP_ITEM
     *       at the same block can pick it back up.</li>
     *   <li>PICKUP_ITEM: GROUND -> player. The mirror image of a drop, and the join
     *       that closes the drop/pickup pair.</li>
     *   <li>ADD_ITEM, ADD_ITEM_ENDER: UNKNOWN -> player. The item entered the player's
     *       (or their ender chest's) inventory, but the items table alone names no
     *       physical source, so the origin is explicitly unresolved rather than guessed.
     *       The containers table supplies the real source for container-sourced adds;
     *       Phase 5 correlation is what links the two.</li>
     *   <li>CRAFT_ITEM: UNKNOWN -> player. Only the crafted output is this event's
     *       concern; the consumed materials are a transformation (Phase 9), not a
     *       transfer from a known node.</li>
     *   <li>REMOVE_ITEM, REMOVE_ITEM_ENDER, BREAK_ITEM, CONSUME_ITEM: player -> UNKNOWN.
     *       The item left the player's inventory or ceased to exist, with no further
     *       evidence in this table about where it went.</li>
     *   <li>Any unrecognized action id: player -> NULL. No direction is claimed at all,
     *       because we cannot honestly infer one.</li>
     * </ul>
     *
     * <p>UNKNOWN is a real, queryable sentinel node per level, not a NULL. That keeps
     * "we know the item left the player but not to where" distinct from "this row makes
     * no topological claim", which the forensic-integrity rules require.
     */
    private FlowEndpoints resolveItemEndpoints(Connection conn, GriefLoggerRawEvent event, String actionType) throws SQLException {
        long player = nodeManager.getOrCreatePlayerNode(
                conn, event.userUuid(), event.userName(), event.levelName(), event.x(), event.y(), event.z());

        return switch (actionType) {
            // Item leaves the player into the world at the logged position.
            case "DROP_ITEM", "THROW_ITEM", "SHOOT_ITEM" -> new FlowEndpoints(
                    player,
                    nodeManager.getOrCreateGroundNode(conn, event.levelName(), event.x(), event.y(), event.z()));

            // Item enters the player from the world at the logged position.
            case "PICKUP_ITEM" -> new FlowEndpoints(
                    nodeManager.getOrCreateGroundNode(conn, event.levelName(), event.x(), event.y(), event.z()),
                    player);

            // Item enters the player from a source this table does not name.
            case "ADD_ITEM", "ADD_ITEM_ENDER", "CRAFT_ITEM" -> new FlowEndpoints(
                    nodeManager.getOrCreateUnknownNode(conn, event.levelName()),
                    player);

            // Item leaves the player with no further evidence of a destination.
            case "REMOVE_ITEM", "REMOVE_ITEM_ENDER", "BREAK_ITEM", "CONSUME_ITEM" -> new FlowEndpoints(
                    player,
                    nodeManager.getOrCreateUnknownNode(conn, event.levelName()));

            // Unrecognized action id (e.g. a GriefLogger version added a new action):
            // record the observation anchored to the player but claim no direction.
            default -> {
                LOGGER.debug("No direction mapping for item action '{}' (GriefLogger rowid {}); recording without a target node.",
                        actionType, event.rowid());
                yield new FlowEndpoints(player, null);
            }
        };
    }

    /**
     * Direction resolution for the GriefLogger <b>containers</b> table (Phase 5).
     *
     * <p>Same convention as {@link #resolveItemEndpoints}: {@code node_id} = ORIGIN,
     * {@code target_node_id} = DESTINATION. Phases 2-4 wrote every containers-table row
     * as {@code container -> player} regardless of the action, which is correct for a
     * withdrawal and backwards for a deposit: when a player puts an item into a chest
     * the item flows {@code player -> container}. That error made a deposit and a
     * withdrawal indistinguishable in the graph and pointed the MVP chain's last hop
     * (Player B -> Chest B) the wrong way.
     *
     * <p>Per-action mapping, derived from ItemActionMapping's ADD/REMOVE semantics as
     * they apply to the container, which is the subject of a containers-table row:
     * <ul>
     *   <li>ADD_ITEM, ADD_ITEM_ENDER: the container GAINED the item, so the player is
     *       the origin and the container the destination.</li>
     *   <li>REMOVE_ITEM, REMOVE_ITEM_ENDER: the container LOST the item, so the
     *       container is the origin and the player the destination.</li>
     *   <li>Any other action id: kept at the pre-Phase-5 {@code container -> player}
     *       default. This is an UNVERIFIED default — GriefLogger's
     *       {@code ContainerTransactionManager} is only known to emit ADD/REMOVE pairs
     *       on menu close (Phase 0 recon recorded 0 container rows on staging, so no
     *       other action id has ever been observed here), and guessing a direction for
     *       an action we have never seen would be inference dressed up as evidence.</li>
     * </ul>
     *
     * <p>If GriefLogger named no user for the row, no player endpoint exists at all and
     * the observation is anchored to the container with a NULL target: no direction is
     * claimed, rather than a direction being invented.
     */
    private FlowEndpoints resolveContainerEndpoints(Connection conn, GriefLoggerRawEvent event, String actionType) throws SQLException {
        long container = nodeManager.getOrCreateContainerNode(
                conn, event.levelName(), event.x(), event.y(), event.z());

        if (event.userUuid() == null && event.userName() == null) {
            LOGGER.debug("Container action '{}' (GriefLogger rowid {}) names no user; recording without a target node.",
                    actionType, event.rowid());
            return new FlowEndpoints(container, null);
        }

        long player = nodeManager.getOrCreatePlayerNode(
                conn, event.userUuid(), event.userName(), event.levelName(), event.x(), event.y(), event.z());

        return switch (actionType) {
            // Deposit: the item left the player and entered the container.
            case "ADD_ITEM", "ADD_ITEM_ENDER" -> new FlowEndpoints(player, container);

            // Withdrawal: the item left the container and entered the player.
            case "REMOVE_ITEM", "REMOVE_ITEM_ENDER" -> new FlowEndpoints(container, player);

            // Unverified default: no other action id has been observed on this table.
            default -> {
                LOGGER.debug("No verified direction mapping for container action '{}' (GriefLogger rowid {}); using the container -> player default.",
                        actionType, event.rowid());
                yield new FlowEndpoints(container, player);
            }
        };
    }

    public SourceCheckpoint getCheckpoint(Connection conn, String sourceName) throws SQLException {
        return readCheckpoint(conn, sourceName);
    }

    static SourceCheckpoint readCheckpoint(Connection conn, String sourceName) throws SQLException {
        String sql = "SELECT last_source_rowid, last_timestamp, updated_at FROM ig_source_checkpoints WHERE source_name = ?";
        synchronized (conn) {
            try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
                pstmt.setString(1, sourceName);
                try (ResultSet rs = pstmt.executeQuery()) {
                    if (rs.next()) {
                        return new SourceCheckpoint(
                                sourceName,
                                rs.getLong("last_source_rowid"),
                                rs.getLong("last_timestamp"),
                                rs.getLong("updated_at")
                        );
                    }
                }
            }
        }
        return new SourceCheckpoint(sourceName, 0, 0, 0);
    }

    private void updateCheckpoint(Connection conn, String sourceName, long lastRowId, long lastTimestamp) throws SQLException {
        writeCheckpoint(conn, new SourceCheckpoint(sourceName, lastRowId, lastTimestamp, 0));
    }

    static void writeCheckpoint(Connection conn, SourceCheckpoint checkpoint) throws SQLException {
        String sql = """
            INSERT INTO ig_source_checkpoints (source_name, last_source_rowid, last_timestamp, updated_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(source_name) DO UPDATE SET
                last_source_rowid = excluded.last_source_rowid,
                last_timestamp = excluded.last_timestamp,
                updated_at = excluded.updated_at
        """;
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, checkpoint.sourceName());
            pstmt.setLong(2, checkpoint.lastSourceRowid());
            pstmt.setLong(3, checkpoint.lastTimestamp());
            pstmt.setLong(4, System.currentTimeMillis());
            pstmt.executeUpdate();
        }
    }

    public long getOrCreateFingerprint(Connection conn, String materialName, byte[] rawData) throws SQLException {
        com.itemgraph.canon.CanonicalItem canonical = com.itemgraph.canon.ItemCanonicalizer.canonicalize(materialName, rawData);
        String itemId = canonical.itemId();
        String hash = canonical.fingerprintHash();

        Long cached = fingerprintCache.get(hash);
        if (cached != null) {
            com.itemgraph.canon.FingerprintComponentIndex.persist(conn, cached, canonical);
            return cached;
        }

        String selectSql = "SELECT id FROM ig_item_fingerprints WHERE fingerprint_hash = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(selectSql)) {
            pstmt.setString(1, hash);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    long id = rs.getLong("id");
                    fingerprintCache.put(hash, id);
                    com.itemgraph.canon.FingerprintComponentIndex.persist(conn, id, canonical);
                    return id;
                }
            }
        }

        String insertSql = "INSERT OR IGNORE INTO ig_item_fingerprints "
                + "(item_id, fingerprint_hash, custom_name, rarity, component_summary, component_index_state) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        try (PreparedStatement pstmt = conn.prepareStatement(insertSql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, itemId);
            pstmt.setString(2, hash);
            pstmt.setString(3, canonical.customName());
            pstmt.setString(4, canonical.rarity());
            pstmt.setString(5, canonical.componentSummary());
            pstmt.setString(6, canonical.componentIndexState());
            pstmt.executeUpdate();
            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                if (keys.next()) {
                    long id = keys.getLong(1);
                    fingerprintCache.put(hash, id);
                    com.itemgraph.canon.FingerprintComponentIndex.persist(conn, id, canonical);
                    return id;
                }
            }
        }

        // If insert was ignored (race condition or existing), query again
        try (PreparedStatement pstmt = conn.prepareStatement(selectSql)) {
            pstmt.setString(1, hash);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    long id = rs.getLong("id");
                    fingerprintCache.put(hash, id);
                    com.itemgraph.canon.FingerprintComponentIndex.persist(conn, id, canonical);
                    return id;
                }
            }
        }

        throw new SQLException("Failed to resolve or create fingerprint for " + itemId);
    }

    /**
     * Delegates to {@link NodeManager}. Kept on IngestionService so existing callers
     * and tests keep working; all node identity logic now lives in the graph package.
     */
    public long getOrCreatePlayerNode(Connection conn, String uuid, String name, String level, double x, double y, double z) throws SQLException {
        return nodeManager.getOrCreatePlayerNode(conn, uuid, name, level, x, y, z);
    }

    /** Delegates to {@link NodeManager}. */
    public long getOrCreateContainerNode(Connection conn, String level, double x, double y, double z) throws SQLException {
        return nodeManager.getOrCreateContainerNode(conn, level, x, y, z);
    }

    public long getTotalObservationsCount() {
        if (!dbManager.isInitialized()) return 0;
        try (Connection conn = dbManager.openReadOnlyConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM ig_observations")) {
            if (rs.next()) {
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            LOGGER.error("Failed to query total observations count", e);
        }
        return 0;
    }

}
