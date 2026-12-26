package com.itemgraph.config;

import com.itemgraph.query.QueryLimits;
import com.itemgraph.ingest.InternalObservationService;

/** Validated operator controls shared by the NeoForge and Fabric adapters. */
public record ItemGraphOperationalSettings(
        int maxPageSize,
        boolean serverSideOnly,
        int queuePollIntervalMs,
        int queueFrequencyTicks,
        int maxBatchSize,
        int databaseHeartbeatIntervalMs,
        boolean captureEnabled,
        String rawEvidenceRetention,
        int mergeAutomationSeconds,
        boolean ambientEvents) {

    public static final int DEFAULT_MAX_PAGE_SIZE = 100;
    public static final int DEFAULT_QUEUE_POLL_INTERVAL_MS = 250;
    public static final int DEFAULT_QUEUE_FREQUENCY_TICKS = 20;
    public static final int DEFAULT_MAX_BATCH_SIZE = 100;
    public static final int DEFAULT_MERGE_AUTOMATION_SECONDS = 60;
    public static final String KEEP_FOREVER = "indefinite";
    public static final int MIN_RETENTION_DAYS = 7;
    public static final int MAX_RETENTION_DAYS = 36_500;
    public static final int DEFAULT_DATABASE_HEARTBEAT_INTERVAL_MS = 30_000;

    public ItemGraphOperationalSettings {
        if (maxPageSize < 1 || maxPageSize > 100) {
            throw new IllegalArgumentException("query.max_page_size must be in [1,100]");
        }
        if (!serverSideOnly) {
            throw new IllegalArgumentException("operations.server_side_only=false is unsupported; ItemGraph is server-side only");
        }
        if (queuePollIntervalMs < 10 || queuePollIntervalMs > 5_000) {
            throw new IllegalArgumentException("ingestion.poll_interval_ms must be in [10,5000]");
        }
        if (queueFrequencyTicks < 1 || queueFrequencyTicks > 100) {
            throw new IllegalArgumentException("ingestion.queue_frequency_ticks must be in [1,100]");
        }
        if (maxBatchSize < 1 || maxBatchSize > 1_000) {
            throw new IllegalArgumentException("ingestion.max_batch_size must be in [1,1000]");
        }
        if (databaseHeartbeatIntervalMs < 1_000 || databaseHeartbeatIntervalMs > 3_600_000) {
            throw new IllegalArgumentException("operations.database_heartbeat_interval_ms must be in [1000,3600000]");
        }
        if (mergeAutomationSeconds < 0 || mergeAutomationSeconds > 3_600) {
            throw new IllegalArgumentException("capture.merge_automation_seconds must be in [0,3600]");
        }
        rawEvidenceRetention = validateRetention(rawEvidenceRetention);
    }

    /** Returns the cleaned value of {@code retention.raw_evidence}. */
    static String validateRetention(String value) {
        String cleaned = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
        if (!cleaned.equals(KEEP_FOREVER) && !isRetentionDays(cleaned)) {
            throw new IllegalArgumentException("retention.raw_evidence must be 'indefinite' or a number of days in ["
                    + MIN_RETENTION_DAYS + "," + MAX_RETENTION_DAYS + "]");
        }
        return cleaned;
    }

    private static boolean isRetentionDays(String value) {
        if (!value.matches("[0-9]{1,5}")) return false;
        int days = Integer.parseInt(value);
        return days >= MIN_RETENTION_DAYS && days <= MAX_RETENTION_DAYS;
    }

    /** Days after which evidence is deleted; 0 keeps everything. */
    public int retentionDays() {
        return rawEvidenceRetention.equals(KEEP_FOREVER) ? 0 : Integer.parseInt(rawEvidenceRetention);
    }

    public ItemGraphOperationalSettings(int maxPageSize, boolean serverSideOnly,
                                        int queuePollIntervalMs, int queueFrequencyTicks, int maxBatchSize,
                                        int databaseHeartbeatIntervalMs, boolean captureEnabled,
                                        String rawEvidenceRetention) {
        this(maxPageSize, serverSideOnly, queuePollIntervalMs, queueFrequencyTicks, maxBatchSize,
                databaseHeartbeatIntervalMs, captureEnabled, rawEvidenceRetention,
                DEFAULT_MERGE_AUTOMATION_SECONDS, false);
    }

    /** Compatibility constructor for callers which use the published default cadence. */
    public ItemGraphOperationalSettings(int maxPageSize, boolean serverSideOnly,
                                        int queuePollIntervalMs, int maxBatchSize,
                                        int databaseHeartbeatIntervalMs, boolean captureEnabled,
                                        String rawEvidenceRetention) {
        this(maxPageSize, serverSideOnly, queuePollIntervalMs, DEFAULT_QUEUE_FREQUENCY_TICKS,
                maxBatchSize, databaseHeartbeatIntervalMs, captureEnabled, rawEvidenceRetention);
    }

    /** Applies load-time query bounds before command registration. */
    public void apply() {
        InternalObservationService.getInstance().configureOperations(
                queuePollIntervalMs, queueFrequencyTicks, maxBatchSize,
                databaseHeartbeatIntervalMs, captureEnabled);
        InternalObservationService.getInstance().configureTransferMerging(mergeAutomationSeconds);
        InternalObservationService.getInstance().configureAmbientEvents(ambientEvents);
        com.itemgraph.ingest.IngestionService.getInstance().configureRetention(retentionDays());
        QueryLimits.configureMaxPageSize(maxPageSize);
    }
}
