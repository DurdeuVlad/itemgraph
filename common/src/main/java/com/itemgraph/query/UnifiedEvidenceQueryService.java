package com.itemgraph.query;

import com.itemgraph.audit.EventTaxonomy;
import com.itemgraph.ingest.IngestionService;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.nio.charset.StandardCharsets;

/**
 * Bounded, read-only lookup across native audit events, item observations, and
 * transformations.
 *
 * <p>Each source is fetched only far enough to satisfy the requested global page. The rows
 * are then merged by timestamp on the query worker. This avoids an unbounded server-thread
 * scan while still making page offsets global across the independently keyed tables.
 * Historical GriefLogger rows are read from ItemGraph's normalized projection; the source
 * database is never opened by a lookup.
 */
public final class UnifiedEvidenceQueryService {

    private static final Comparator<UnifiedEvidenceDetail> EVIDENCE_ORDER =
            Comparator.comparingLong(UnifiedEvidenceDetail::timestampMs).reversed()
                    .thenComparing(UnifiedEvidenceDetail::source)
                    .thenComparing(UnifiedEvidenceQueryService::compareEvidenceIds);

    /** Canonical values accepted by the GriefLogger-style filtered lookup. */
    public static final List<String> ACTION_TYPES = java.util.stream.Stream
            .concat(java.util.stream.Stream.of("all"), EventTaxonomy.unifiedLookupActions().stream())
            .toList();

    private static final String OBSERVATION_ACTION = "CASE WHEN UPPER(o.action_type) = 'CRAFT_ITEM' THEN 'CRAFT' ELSE UPPER(o.action_type) END";
    private static final String TRANSFORMATION_ACTION = "UPPER(t.transformation_type)";
    private static final String OBSERVATION_LEVEL = EventPlace.sql("level_id", "o", "origin", "dest");
    private static final String OBSERVATION_X = EventPlace.sql("x", "o", "origin", "dest");
    private static final String OBSERVATION_Y = EventPlace.sql("y", "o", "origin", "dest");
    private static final String OBSERVATION_Z = EventPlace.sql("z", "o", "origin", "dest");
    private static final String TRANSFORMATION_LEVEL = EventPlace.sql("level_id", "t", "p");
    private static final String TRANSFORMATION_X = EventPlace.sql("x", "t", "p");
    private static final String TRANSFORMATION_Y = EventPlace.sql("y", "t", "p");
    private static final String TRANSFORMATION_Z = EventPlace.sql("z", "t", "p");
    private static final String EDGE_LEVEL = EventPlace.sql("level_id", null, "ground", "origin");
    private static final String EDGE_X = EventPlace.sql("x", null, "ground", "origin");
    private static final String EDGE_Y = EventPlace.sql("y", null, "ground", "origin");
    private static final String EDGE_Z = EventPlace.sql("z", null, "ground", "origin");

    public List<UnifiedEvidenceDetail> findFiltered(Connection conn, AuditLookupFilters filters,
                                                     String levelId, double centerX, double centerY,
                                                     double centerZ, int requestedLimit,
                                                     int requestedOffset) throws SQLException {
        if (filters == null) {
            throw new IllegalArgumentException("filters are required");
        }
        if (levelId == null || levelId.isBlank()) {
            throw new IllegalArgumentException("dimension is required for a radius lookup");
        }
        int limit = QueryLimits.clampLimit(requestedLimit);
        int offset = QueryLimits.clampOffset(requestedOffset);
        int sourceLimit = Math.min(QueryLimits.MAX_OFFSET + QueryLimits.MAX_LIMIT, offset + limit);

        List<UnifiedEvidenceDetail> all = new ArrayList<>();
        all.addAll(findAudit(conn, filters, levelId, centerX, centerY, centerZ, sourceLimit, null, false));
        PlaceCandidates place = PlaceCandidates.near(conn, levelId, centerX, centerY, centerZ,
                filters.radiusBlocks());
        all.addAll(findObservations(conn, filters, levelId, centerX, centerY, centerZ, sourceLimit, null, place));
        all.addAll(findTransformations(conn, filters, levelId, centerX, centerY, centerZ, sourceLimit, null));
        all.addAll(findInferredEdges(conn, filters, levelId, centerX, centerY, centerZ, sourceLimit, null, place));
        all.addAll(findHistoricalGriefLogger(conn, filters, levelId, centerX, centerY, centerZ,
                sourceLimit, null, false));

        all.sort(EVIDENCE_ORDER);
        if (offset >= all.size()) {
            return List.of();
        }
        int end = Math.min(all.size(), offset + limit);
        return withCandidateEvidence(conn, all.subList(offset, end));
    }

    /**
     * Returns one globally ordered page of all evidence at a bounded set of exact
     * physical positions. Used by the block inspector so container deltas and
     * block interactions share one page without radius bleed or per-table duplicates.
     */
    public List<UnifiedEvidenceDetail> findExact(Connection conn, String levelId,
                                                 List<AuditEventQueryService.ExactPosition> positions,
                                                 int requestedLimit, int requestedOffset) throws SQLException {
        if (levelId == null || levelId.isBlank()) {
            throw new IllegalArgumentException("dimension is required for an exact lookup");
        }
        if (positions == null || positions.isEmpty()) {
            throw new IllegalArgumentException("at least one exact position is required");
        }
        List<AuditEventQueryService.ExactPosition> uniquePositions = positions.stream().distinct().toList();
        if (uniquePositions.size() > 8) {
            throw new IllegalArgumentException("at most eight exact positions are supported");
        }
        int limit = QueryLimits.clampLimit(requestedLimit);
        int offset = QueryLimits.clampOffset(requestedOffset);
        int sourceLimit = Math.min(QueryLimits.MAX_OFFSET + QueryLimits.MAX_LIMIT, offset + limit);
        AuditLookupFilters allActions = new AuditLookupFilters(
                List.of(), List.of(), List.of(), List.of(), 1.0, QueryWindow.unbounded());
        List<UnifiedEvidenceDetail> all = new ArrayList<>();
        all.addAll(findAudit(conn, allActions, levelId, 0, 0, 0, sourceLimit, uniquePositions, true));
        PlaceCandidates place = PlaceCandidates.at(conn, levelId, uniquePositions);
        all.addAll(findObservations(conn, allActions, levelId, 0, 0, 0, sourceLimit, uniquePositions, place));
        all.addAll(findTransformations(conn, allActions, levelId, 0, 0, 0, sourceLimit, uniquePositions));
        all.addAll(findInferredEdges(conn, allActions, levelId, 0, 0, 0, sourceLimit, uniquePositions, place));
        all.addAll(findHistoricalGriefLogger(conn, allActions, levelId, 0, 0, 0,
                sourceLimit, uniquePositions, true));
        all.sort(EVIDENCE_ORDER);
        if (offset >= all.size()) {
            return List.of();
        }
        return withCandidateEvidence(conn, all.subList(offset, Math.min(all.size(), offset + limit)));
    }

    /**
     * Returns raw imported rows for an explicit source/table/key provenance lookup.
     * Reference and identity tables intentionally do not enter the radius timeline:
     * they have no event location and must only be opened by an exact provenance request.
     */
    public List<UnifiedEvidenceDetail> findHistoricalProvenance(Connection conn,
                                                                  String sourceSha256,
                                                                  String tableName,
                                                                  String sourceKey,
                                                                  int requestedLimit,
                                                                  int requestedOffset) throws SQLException {
        if (sourceSha256 == null || sourceSha256.isBlank()
                || tableName == null || tableName.isBlank()
                || sourceKey == null || sourceKey.isBlank()) {
            throw new IllegalArgumentException("source hash, table, and source key are required");
        }
        int limit = QueryLimits.clampLimit(requestedLimit);
        int offset = QueryLimits.clampOffset(requestedOffset);
        String sql = """
                SELECT source_sha256, table_name, source_key, source_rowid, payload_json,
                       payload_blob, action_id, imported_at, unresolved_reason
                FROM ig_grieflogger_rows
                WHERE source_sha256 = ? AND table_name = ? AND source_key = ?
                ORDER BY row_ordinal ASC
                LIMIT ? OFFSET ?
                """;
        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, sourceSha256);
            statement.setString(2, tableName);
            statement.setString(3, sourceKey);
            statement.setInt(4, limit);
            statement.setInt(5, offset);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String unresolved = rs.getString("unresolved_reason");
                    byte[] rawBytes = rs.getBytes("payload_blob");
                    String detail = "source=GRIEFLOGGER table=" + rs.getString("table_name")
                            + " key=" + rs.getString("source_key")
                            + " payload=" + rs.getString("payload_json")
                            + (rawBytes == null ? "" : " rawByteSha256=" + sha256(rawBytes))
                            + (unresolved == null ? "" : " unresolved=" + unresolved);
                    rows.add(new UnifiedEvidenceDetail(
                            "GRIEFLOGGER", "provenance#" + rs.getString("table_name")
                                    + "#" + rs.getString("source_key"),
                            rs.getLong("imported_at"), null, null, null, null, null,
                            "HISTORICAL_PROVENANCE", 0, null, detail,
                            unresolved == null ? "PROVENANCE_ONLY" : "UNRESOLVED"));
                }
            }
        }
        return List.copyOf(rows);
    }

    private List<UnifiedEvidenceDetail> findHistoricalGriefLogger(Connection conn,
                                                                    AuditLookupFilters filters,
                                                                    String levelId, double centerX,
                                                                    double centerY, double centerZ,
                                                                    int limit,
                                                                    List<AuditEventQueryService.ExactPosition> exactPositions,
                                                                    boolean activeInspectorHistory) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT g.source_sha256, g.raw_byte_hash, g.table_name, g.source_key, g.source_rowid, g.timestamp_ms,
                       g.level_name, g.x, g.y, g.z, g.player_name, g.player_uuid, g.action_type, g.quantity,
                       g.subject_id, g.detail,
                       CASE WHEN s.source_sha256 IS NOT NULL THEN 'UNRESOLVED'
                            ELSE COALESCE(g.evidence_class, 'OBSERVED') END AS result_evidence_class,
                       s.superseding_event_id, s.reason_code
                FROM ig_grieflogger_lookup g
                LEFT JOIN ig_grieflogger_row_supersessions s
                  ON s.source_sha256 = g.source_sha256
                 AND s.table_name = g.table_name
                 AND s.source_key_prefix = SUBSTR(g.source_key, 1, 191)
                 AND HEX(s.source_key) = HEX(g.source_key)
                WHERE (NOT EXISTS (SELECT 1 FROM ig_grieflogger_import_runs WHERE status = 'COMPLETE')
                       -- The run that stored the whole history, and those that added to it since.
                       OR g.source_sha256 IN (
                           SELECT source_sha256 FROM ig_grieflogger_import_runs
                           WHERE status = 'COMPLETE' AND id >= COALESCE(
                               (SELECT last_source_rowid FROM ig_source_checkpoints
                                WHERE source_name = 'grieflogger_history_snapshot_run'),
                               (SELECT id FROM ig_grieflogger_import_runs WHERE status = 'COMPLETE'
                                ORDER BY completed_at DESC, id DESC LIMIT 1))))
                  -- The live sync stores the same item and container rows as observations.
                  AND NOT EXISTS (
                      SELECT 1 FROM ig_observations o
                      WHERE o.source_type = 'GRIEFLOGGER'
                        AND o.source_event_id = CASE g.table_name WHEN 'items' THEN g.source_rowid
                                                WHEN 'containers' THEN g.source_rowid + %d END
                        AND o.timestamp_ms = g.timestamp_ms)
                """.formatted(IngestionService.CONTAINER_EVENT_ID_OFFSET));
        if (activeInspectorHistory) {
            sql.append(" AND s.source_sha256 IS NULL");
        }
        List<Object> args = new ArrayList<>();
        appendActionFilter(sql, args, "UPPER(g.action_type)", filters.eventTypes(), true);
        appendChatAndCommandExclusion(sql, args, "UPPER(g.action_type)", filters);
        appendEvidenceClassFilter(sql, args,
                "CASE WHEN s.source_sha256 IS NOT NULL THEN 'UNRESOLVED' ELSE COALESCE(g.evidence_class, 'OBSERVED') END",
                filters.evidenceClasses());
        appendUserFilter(sql, args, List.of("g.player_name"), List.of("g.player_uuid"), filters.playerNames());
        appendWindow(sql, args, filters.window(), "g.timestamp_ms");
        appendEvidenceLocation(sql, args, "g.level_name", "g.x", "g.y", "g.z", levelId,
                centerX, centerY, centerZ, filters.radiusBlocks(), exactPositions);
        appendSubjectFilter(sql, args, "g.subject_id", filters.includeSubjects(), false);
        appendSubjectFilter(sql, args, "g.subject_id", filters.excludeSubjects(), true);
        appendItemIdPredicates(sql, args, filters.itemPredicates(), "g.subject_id");
        // HEX gives SQLite and MySQL/MariaDB the same bytewise ordering even when
        // their default text collations differ for case, accents, or Unicode.
        sql.append(" ORDER BY g.timestamp_ms DESC, HEX(g.table_name), HEX(g.source_key) LIMIT ?");
        args.add(limit);

        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            bind(statement, args);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String table = rs.getString("table_name");
                    String sourceKey = rs.getString("source_key");
                    String detail = rs.getString("detail");
                    Long supersedingEvent = nullableLong(rs, "superseding_event_id");
                    if (supersedingEvent != null) {
                        String reason = "superseded_by=audit#" + supersedingEvent
                                + " reason=" + rs.getString("reason_code");
                        detail = detail == null || detail.isBlank() ? reason : detail + " " + reason;
                    }
                    rows.add(new UnifiedEvidenceDetail(
                            "GRIEFLOGGER",
                            "historical#" + table + "#" + sourceKey,
                            rs.getLong("timestamp_ms"),
                            rs.getString("level_name"),
                            nullableDouble(rs, "x"), nullableDouble(rs, "y"), nullableDouble(rs, "z"),
                            firstNonBlank(rs.getString("player_name"), rs.getString("player_uuid")),
                            rs.getString("action_type"), rs.getInt("quantity"),
                            rs.getString("subject_id"), detail,
                            valueOr(rs.getString("result_evidence_class"), "OBSERVED"), table, sourceKey,
                            rs.getString("source_sha256"), rs.getString("raw_byte_hash"),
                            supersedingEvent == null ? null : "EVIDENCE_SUPERSEDED", List.of(),
                            supersedingEvent == null ? rs.getInt("quantity") : 0, null, false));
                }
            }
        } catch (SQLException failure) {
            // Databases created before migration 16 remain readable while the
            // migration is pending; their native sources still produce results.
            if (failure.getMessage() != null && failure.getMessage().contains("no such table")) {
                return List.of();
            }
            throw failure;
        }
        return rows;
    }

    private List<UnifiedEvidenceDetail> findAudit(Connection conn, AuditLookupFilters filters,
                                                   String levelId, double centerX, double centerY,
                                                   double centerZ, int limit,
                                                   List<AuditEventQueryService.ExactPosition> exactPositions,
                                                   boolean activeInspectorHistory) throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT a.id, a.event_type, a.timestamp_ms, a.player_uuid, a.player_name,
                       a.level_id, a.x, a.y, a.z, a.subject_id, a.detail, a.source_type, a.raw_data,
                       s.superseding_event_id, s.reason_code
                FROM ig_audit_events a
                LEFT JOIN ig_audit_event_supersessions s ON s.superseded_event_id = a.id
                WHERE 1 = 1
                  -- New projectile rows also have a quantity observation. Keep
                  -- only the new audit compatibility projection out of the
                  -- unified timeline when the durable observation with the
                  -- same event id and raw identity exists. If persistence lost the
                  -- observation, retain the audit row as the only evidence.
                  AND NOT (UPPER(a.event_type) IN ('THROW_ITEM', 'SHOOT_ITEM')
                           AND a.source_type = 'ITEMGRAPH_INTERNAL'
                           AND COALESCE(a.detail, '') LIKE '%quantity=%'
                           AND EXISTS (
                               SELECT 1
                               FROM ig_observations o
                               WHERE o.source_type = 'ITEMGRAPH_INTERNAL'
                                 AND o.source_event_id = a.source_event_id
                                 AND UPPER(o.action_type) = UPPER(a.event_type)
                                 AND o.raw_data IS NOT NULL
                                 AND o.raw_data = a.raw_data
                           ))
                """);
        if (activeInspectorHistory) {
            sql.append(" AND s.superseded_event_id IS NULL");
        }
        List<Object> args = new ArrayList<>();
        appendActionFilter(sql, args, "UPPER(event_type)", filters.eventTypes(), false);
        appendChatAndCommandExclusion(sql, args, "UPPER(event_type)", filters);
        appendEvidenceClassFilter(sql, args,
                "CASE WHEN s.superseding_event_id IS NOT NULL THEN 'UNRESOLVED' ELSE "
                        + taxonomyEvidenceClassSql(EventTaxonomy.Surface.AUDIT_EVENT, "event_type") + " END",
                filters.evidenceClasses());
        appendUserFilter(sql, args, List.of("player_name"), List.of("player_uuid"), filters.playerNames());
        appendWindow(sql, args, filters.window(), "timestamp_ms");
        appendEvidenceLocation(sql, args, "level_id", "x", "y", "z", levelId, centerX, centerY, centerZ,
                filters.radiusBlocks(), exactPositions);
        appendSubjectFilter(sql, args, "subject_id", filters.includeSubjects(), false);
        appendSubjectFilter(sql, args, "subject_id", filters.excludeSubjects(), true);
        appendItemIdPredicates(sql, args, filters.itemPredicates(), "subject_id");
        sql.append(" ORDER BY timestamp_ms DESC, COALESCE(source_type, 'AUDIT') ASC, id DESC LIMIT ?");
        args.add(limit);

        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            bind(statement, args);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String detail = rs.getString("detail");
                    byte[] rawData = rs.getBytes("raw_data");
                    Long supersedingEvent = nullableLong(rs, "superseding_event_id");
                    if (supersedingEvent != null) {
                        String reason = "superseded_by=audit#" + supersedingEvent
                                + " reason=" + rs.getString("reason_code");
                        detail = detail == null || detail.isBlank() ? reason : detail + " " + reason;
                    }
                    detail = ContainerBreakEvidenceLinks.appendAuditDetail(
                            rs.getString("event_type"), detail, rs.getBytes("raw_data"));
                    detail = AdminMutationEvidenceLinks.appendAuditDetail(
                            rs.getString("event_type"), detail, rs.getBytes("raw_data"));
                    rows.add(new UnifiedEvidenceDetail(
                            valueOr(rs.getString("source_type"), "AUDIT"),
                            "audit#" + rs.getLong("id"),
                            rs.getLong("timestamp_ms"),
                            rs.getString("level_id"),
                            nullableDouble(rs, "x"), nullableDouble(rs, "y"), nullableDouble(rs, "z"),
                            firstNonBlank(rs.getString("player_name"), rs.getString("player_uuid")),
                            rs.getString("event_type"), 0, rs.getString("subject_id"), detail,
                            supersedingEvent != null ? "UNRESOLVED"
                                    : EventTaxonomy.find(rs.getString("event_type"), EventTaxonomy.Surface.AUDIT_EVENT)
                                    .map(definition -> definition.evidenceClass().name())
                                    .orElse(EventTaxonomy.UNCLASSIFIED_EVIDENCE), null, null, null,
                            rawData == null ? null : sha256(rawData),
                            supersedingEvent == null ? null : "EVIDENCE_SUPERSEDED", List.of(), 0, null, false));
                }
            }
        }
        return rows;
    }

    private List<UnifiedEvidenceDetail> findObservations(Connection conn, AuditLookupFilters filters,
                                                          String levelId, double centerX,
                                                          double centerY, double centerZ, int limit,
                                                          List<AuditEventQueryService.ExactPosition> exactPositions,
                                                            PlaceCandidates place)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT o.id, o.source_type, o.source_event_id, o.timestamp_ms, o.raw_data,
                       o.action_type, o.amount, o.node_id AS raw_origin_id, o.target_node_id AS raw_dest_id,
                       origin.node_type AS origin_type, dest.node_type AS dest_type,
                       og.id AS source_group_id, og.state AS source_group_state,
                       disposition.reason_code AS disposition_reason,
                       %s AS level_id, %s AS x, %s AS y, %s AS z, %s AS place_known,
                       origin.level_id AS origin_level_id, origin.x AS origin_x,
                       origin.y AS origin_y, origin.z AS origin_z,
                       dest.level_id AS dest_level_id, dest.x AS dest_x,
                       dest.y AS dest_y, dest.z AS dest_z,
                       CASE WHEN origin.node_type = 'PLAYER' THEN origin.custom_label
                            WHEN dest.node_type = 'PLAYER' THEN dest.custom_label
                            ELSE COALESCE(origin.custom_label, dest.custom_label) END AS player_name,
                       CASE WHEN origin.node_type = 'PLAYER' THEN origin.owner_uuid
                            WHEN dest.node_type = 'PLAYER' THEN dest.owner_uuid
                            ELSE COALESCE(origin.owner_uuid, dest.owner_uuid) END AS player_uuid,
                       f.id AS fingerprint_row_id, f.item_id, f.component_summary,
                       f.component_index_state, %s,
                       origin.custom_label AS origin_label,
                       dest.custom_label AS dest_label
                FROM ig_observations o
                LEFT JOIN ig_nodes origin ON origin.id = o.node_id
                LEFT JOIN ig_nodes dest ON dest.id = o.target_node_id
                LEFT JOIN ig_item_fingerprints f ON f.id = o.fingerprint_id
                LEFT JOIN ig_observation_group_members ogm ON ogm.observation_id = o.id
                LEFT JOIN ig_observation_groups og ON og.id = ogm.group_id
                LEFT JOIN ig_observation_dispositions disposition ON disposition.observation_id = o.id
                WHERE 1 = 1
                """.formatted(OBSERVATION_LEVEL, OBSERVATION_X, OBSERVATION_Y, OBSERVATION_Z,
                EventPlace.knownSql("o", "origin", "dest"), HOLDER_ID));
        List<Object> args = new ArrayList<>();
        appendActionFilter(sql, args, OBSERVATION_ACTION, filters.eventTypes(), true);
        appendEvidenceClassFilter(sql, args,
                "CASE WHEN disposition.reason_code IS NOT NULL THEN 'UNRESOLVED' "
                        + "WHEN o.node_id IS NULL OR o.target_node_id IS NULL "
                        + "OR origin.node_type IS NULL OR dest.node_type IS NULL "
                        + "OR origin.node_type = 'UNKNOWN' OR dest.node_type = 'UNKNOWN' THEN 'UNRESOLVED' "
                        + "WHEN f.id IS NULL THEN 'UNRESOLVED' "
                        + "WHEN f.component_summary LIKE '%component_decode=UNRESOLVED%' THEN 'UNRESOLVED' "
                        + "WHEN og.state = 'AMBIGUOUS' THEN 'AMBIGUOUS' "
                        + "ELSE 'OBSERVED' END", filters.evidenceClasses());
        appendUserFilter(sql, args,
                List.of("origin.custom_label", "dest.custom_label"),
                List.of("origin.owner_uuid", "dest.owner_uuid"), filters.playerNames());
        appendWindow(sql, args, filters.window(), "o.timestamp_ms");
        if (exactPositions == null) {
            appendEvidenceLocation(sql, args, OBSERVATION_LEVEL, OBSERVATION_X, OBSERVATION_Y,
                    OBSERVATION_Z, levelId, centerX, centerY, centerZ,
                    filters.radiusBlocks(), null);
        } else {
            appendObservationExactLocation(sql, args, levelId, exactPositions);
        }
        appendSubjectFilter(sql, args, "f.item_id", filters.excludeSubjects(), true);
        ItemMetadataSql.appendItemOrContents(sql, args, filters.itemPredicates(), filters.includeSubjects());
        place.filterObservations(sql, "o.id");
        sql.append(" ORDER BY o.timestamp_ms DESC, "
                + "CASE WHEN UPPER(o.source_type) = 'GRIEFLOGGER' THEN 'GRIEFLOGGER' ELSE 'OBSERVATION' END ASC, "
                + "o.id DESC LIMIT ?");
        args.add(limit);

        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            bind(statement, args);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String sourceType = valueOr(rs.getString("source_type"), "UNKNOWN");
                    String source = "GRIEFLOGGER".equalsIgnoreCase(sourceType)
                            ? "GRIEFLOGGER" : "OBSERVATION";
                    Long sourceEventId = nullableLong(rs, "source_event_id");
                    byte[] rawData = rs.getBytes("raw_data");
                    String detail = "source=" + sourceType
                            + (sourceEventId == null ? "" : " sourceEvent#" + sourceEventId)
                            + " origin=" + valueOr(rs.getString("origin_label"), "(unlabeled)")
                            + " destination=" + valueOr(rs.getString("dest_label"), "(unlabeled)");
                    detail = ContainerBreakEvidenceLinks.appendObservationDetail(detail, rawData);
                    detail = AdminMutationEvidenceLinks.appendObservationDetail(
                            rs.getString("action_type"), detail, rawData);
                    String dispositionReason = rs.getString("disposition_reason");
                    String groupState = rs.getString("source_group_state");
                    boolean missingEndpoint = rs.getObject("raw_origin_id") == null
                            || rs.getObject("raw_dest_id") == null
                            || rs.getString("origin_type") == null || rs.getString("dest_type") == null
                            || "UNKNOWN".equals(rs.getString("origin_type"))
                            || "UNKNOWN".equals(rs.getString("dest_type"));
                    String componentSummary = rs.getString("component_summary");
                    String componentIndexState = rs.getString("component_index_state");
                    boolean metadataFilterUnresolved = filters.requiresComponentIndex()
                            && !"COMPLETE".equals(componentIndexState);
                    if (metadataFilterUnresolved) {
                        detail += " component_filter=UNRESOLVED index="
                                + valueOr(componentIndexState, "LEGACY_UNKNOWN");
                    }
                    boolean componentDecodeFailed = componentSummary != null
                            && componentSummary.contains("component_decode=UNRESOLVED");
                    boolean missingFingerprint = rs.getObject("fingerprint_row_id") == null;
                    String evidenceClass = dispositionReason != null ? "UNRESOLVED"
                            : missingEndpoint || missingFingerprint || componentDecodeFailed ? "UNRESOLVED" : "OBSERVED";
                    String reasonCode = dispositionReason != null ? dispositionReason
                            : componentDecodeFailed ? "COMPONENT_DECODE_FAILED"
                            : missingFingerprint ? "ITEM_FINGERPRINT_UNRESOLVED"
                            : missingEndpoint ? "UNKNOWN_ENDPOINT"
                            : metadataFilterUnresolved ? "COMPONENT_FILTER_UNRESOLVED"
                            : "AMBIGUOUS".equals(groupState) ? "SOURCE_EQUIVALENCE_AMBIGUOUS" : null;
                    if ("OBSERVED".equals(evidenceClass) && "AMBIGUOUS".equals(groupState)) {
                        evidenceClass = "AMBIGUOUS";
                    }
                    detail += holding(conn, rs);
                    Long sourceGroupId = nullableLong(rs, "source_group_id");
                    String rowLevel = rs.getString("level_id");
                    Double rowX = knownPlace(rs, "x");
                    Double rowY = knownPlace(rs, "y");
                    Double rowZ = knownPlace(rs, "z");
                    if (exactPositions != null && !matchesAny(exactPositions,
                            levelId, rs.getString("origin_level_id"), nullableDouble(rs, "origin_x"),
                            nullableDouble(rs, "origin_y"), nullableDouble(rs, "origin_z"))) {
                        rowLevel = rs.getString("dest_level_id");
                        rowX = nullableDouble(rs, "dest_x");
                        rowY = nullableDouble(rs, "dest_y");
                        rowZ = nullableDouble(rs, "dest_z");
                    }
                    rows.add(new UnifiedEvidenceDetail(
                            source, "observation#" + rs.getLong("id"), rs.getLong("timestamp_ms"),
                            rowLevel, rowX, rowY, rowZ, firstNonBlank(rs.getString("player_name"),
                                    rs.getString("player_uuid")),
                            rs.getString("action_type"), rs.getInt("amount"), rs.getString("item_id"),
                            detail, evidenceClass, null, null, null,
                            rawData == null ? null : sha256(rawData), reasonCode, List.of(),
                            "OBSERVED".equals(evidenceClass) ? rs.getInt("amount") : 0,
                            sourceGroupId, false));
                }
            }
        }
        return rows;
    }

    private List<UnifiedEvidenceDetail> findTransformations(Connection conn, AuditLookupFilters filters,
                                                              String levelId, double centerX,
                                                              double centerY, double centerZ, int limit,
                                                              List<AuditEventQueryService.ExactPosition> exactPositions)
            throws SQLException {
        StringBuilder sql = new StringBuilder("""
                SELECT t.id, t.transformation_type, t.quantity, t.timestamp_ms, t.details,
                       t.ingest_event_uuid,
                       p.id AS player_node_id, p.node_type AS player_node_type,
                       %s AS level_id, %s AS x, %s AS y, %s AS z, %s AS place_known,
                       p.custom_label AS player_name,
                       p.owner_uuid AS player_uuid,
                       source_fp.item_id AS source_item, result_fp.item_id AS result_item,
                       source_fp.component_index_state AS source_component_index_state,
                       result_fp.component_index_state AS result_component_index_state
                FROM ig_item_transformations t
                LEFT JOIN ig_nodes p ON p.id = t.player_node_id
                LEFT JOIN ig_item_fingerprints source_fp ON source_fp.id = t.source_fingerprint_id
                LEFT JOIN ig_item_fingerprints result_fp ON result_fp.id = t.result_fingerprint_id
                WHERE 1 = 1
                """.formatted(TRANSFORMATION_LEVEL, TRANSFORMATION_X, TRANSFORMATION_Y, TRANSFORMATION_Z,
                EventPlace.knownSql("t", "p")));
        List<Object> args = new ArrayList<>();
        appendActionFilter(sql, args, TRANSFORMATION_ACTION, filters.eventTypes(), true);
        appendEvidenceClassFilter(sql, args,
                "CASE WHEN " + untraceableTransformationSql("t.transformation_type") + " THEN 'UNRESOLVED' "
                        + "WHEN source_fp.item_id IS NULL OR result_fp.item_id IS NULL "
                        + "THEN 'UNRESOLVED' "
                        + "WHEN p.id IS NULL OR p.node_type = 'UNKNOWN' "
                        + "THEN 'UNRESOLVED' ELSE 'OBSERVED' END", filters.evidenceClasses());
        appendUserFilter(sql, args, List.of("p.custom_label"), List.of("p.owner_uuid"), filters.playerNames());
        appendWindow(sql, args, filters.window(), "t.timestamp_ms");
        appendEvidenceLocation(sql, args, TRANSFORMATION_LEVEL, TRANSFORMATION_X,
                TRANSFORMATION_Y, TRANSFORMATION_Z, levelId,
                centerX, centerY, centerZ, filters.radiusBlocks(), exactPositions);
        appendTransformationSubjectFilter(sql, args, filters.includeSubjects(), false);
        appendTransformationSubjectFilter(sql, args, filters.excludeSubjects(), true);
        ItemMetadataSql.appendEither(sql, args, filters.itemPredicates(),
                "source_fp.id", "source_fp.item_id", "source_fp.fingerprint_hash",
                "result_fp.id", "result_fp.item_id", "result_fp.fingerprint_hash");
        sql.append(" ORDER BY t.timestamp_ms DESC, t.id DESC LIMIT ?");
        args.add(limit);

        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            bind(statement, args);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String sourceItem = rs.getString("source_item");
                    String resultItem = rs.getString("result_item");
                    boolean metadataFilterUnresolved = filters.requiresComponentIndex()
                            && (!"COMPLETE".equals(rs.getString("source_component_index_state"))
                            || !"COMPLETE".equals(rs.getString("result_component_index_state")));
                    String action = rs.getString("transformation_type");
                    EventTaxonomy.Definition definition = EventTaxonomy
                            .find(action, EventTaxonomy.Surface.TRANSFORMATION).orElse(null);
                    boolean unsupportedType = !EventTaxonomy.isTraceableTransformation(action);
                    boolean missingFingerprint = sourceItem == null || resultItem == null;
                    boolean unknownEndpoint = rs.getObject("player_node_id") == null
                            || "UNKNOWN".equals(rs.getString("player_node_type"));
                    boolean unresolved = unsupportedType || missingFingerprint || unknownEndpoint;
                    String detail = "source=" + valueOr(sourceItem, "(missing)")
                            + " result=" + valueOr(resultItem, "(missing)");
                    String reasonCode;
                    if (unsupportedType) {
                        reasonCode = definition == null ? "UNCLASSIFIED_TRANSFORMATION_TYPE"
                                : firstNonBlank(definition.fabric().reasonCode(),
                                firstNonBlank(definition.neoForge().reasonCode(),
                                        "TRANSFORMATION_CAUSE_UNSUPPORTED"));
                        detail += " legacy_details=OMITTED evidence=UNRESOLVED reason=" + reasonCode
                                + " quantity=UNKNOWN";
                    } else {
                        reasonCode = missingFingerprint ? "ITEM_FINGERPRINT_UNRESOLVED"
                                : unknownEndpoint ? "UNKNOWN_ENDPOINT"
                                : metadataFilterUnresolved ? "COMPONENT_FILTER_UNRESOLVED" : null;
                        detail = valueOr(rs.getString("details"), "") + " " + detail;
                    }
                    if (metadataFilterUnresolved) {
                        detail += " component_filter=UNRESOLVED";
                    }
                    String eventUuid = rs.getString("ingest_event_uuid");
                    if (AdminMutationEvidenceLinks.isCanonicalUuid(eventUuid)) {
                        detail += " evidence_event_id=" + eventUuid;
                    }
                    rows.add(new UnifiedEvidenceDetail(
                            "TRANSFORMATION", "transformation#" + rs.getLong("id"),
                            rs.getLong("timestamp_ms"), rs.getString("level_id"),
                            knownPlace(rs, "x"), knownPlace(rs, "y"), knownPlace(rs, "z"),
                            firstNonBlank(rs.getString("player_name"), rs.getString("player_uuid")),
                            action, unsupportedType ? null : Integer.valueOf(rs.getInt("quantity")),
                            unsupportedType ? "historical result (unverified)=" + valueOr(resultItem, "(missing)")
                                    : valueOr(sourceItem, "(missing)") + " -> " + valueOr(resultItem, "(missing)"),
                            detail, unresolved ? EventTaxonomy.EvidenceClass.UNRESOLVED.name()
                                    : definition.evidenceClass().name(), null, null, null, null,
                            reasonCode, List.of(), unresolved ? 0 : rs.getInt("quantity"), null, false));
                }
            }
        }
        return rows;
    }

    /** Taxonomy ids are compile-time constants, so they are safe to inline. */
    private static String untraceableTransformationSql(String column) {
        List<String> traceable = EventTaxonomy.traceableTransformationTypes();
        return traceable.isEmpty() ? "1 = 1"
                : "UPPER(" + column + ") NOT IN ('" + String.join("','", traceable) + "')";
    }

    private List<UnifiedEvidenceDetail> findInferredEdges(Connection conn, AuditLookupFilters filters,
                                                            String levelId, double centerX,
                                                            double centerY, double centerZ, int limit,
                                                            List<AuditEventQueryService.ExactPosition> exactPositions,
                                                            PlaceCandidates place)
            throws SQLException {
        if (!filters.eventTypes().isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("""
                SELECT e.id, e.amount, e.time_start, e.time_end, e.confidence, e.explanation,
                       e.competing_observation_ids, e.competing_candidates_truncated,
                       %s AS level_id, %s AS x, %s AS y, %s AS z, %s AS place_known,
                       origin.custom_label AS origin_label,
                       origin.owner_uuid AS origin_uuid,
                       destination.custom_label AS destination_label,
                       destination.owner_uuid AS destination_uuid,
                       f.item_id, f.component_index_state, %s
                FROM ig_inferred_edges e
                LEFT JOIN ig_nodes origin ON origin.id = e.from_node_id
                LEFT JOIN ig_nodes destination ON destination.id = e.to_node_id
                LEFT JOIN ig_nodes ground ON ground.id = (
                    SELECT MIN(dropped.target_node_id) FROM ig_edge_allocations a
                    JOIN ig_observations dropped ON dropped.id = a.observation_id
                    WHERE a.edge_id = e.id AND a.allocation_role = 'SOURCE')
                LEFT JOIN ig_item_fingerprints f ON f.id = e.fingerprint_id
                WHERE e.edge_state = 'ACTIVE'
                """.formatted(EDGE_LEVEL, EDGE_X, EDGE_Y, EDGE_Z,
                EventPlace.knownSql(null, "ground", "origin"), HOLDER_ID));
        List<Object> args = new ArrayList<>();
        appendEvidenceClassFilter(sql, args, "'INFERRED'", filters.evidenceClasses());
        appendUserFilter(sql, args, List.of("origin.custom_label", "destination.custom_label"),
                List.of("origin.owner_uuid", "destination.owner_uuid"), filters.playerNames());
        if (filters.window().sinceMs() != null) {
            sql.append(" AND e.time_end >= ?");
            args.add(filters.window().sinceMs());
        }
        if (filters.window().untilMs() != null) {
            sql.append(" AND e.time_start <= ?");
            args.add(filters.window().untilMs());
        }
        appendEvidenceLocation(sql, args, EDGE_LEVEL, EDGE_X, EDGE_Y, EDGE_Z,
                levelId, centerX, centerY, centerZ, filters.radiusBlocks(), exactPositions);
        appendSubjectFilter(sql, args, "f.item_id", filters.excludeSubjects(), true);
        ItemMetadataSql.appendItemOrContents(sql, args, filters.itemPredicates(), filters.includeSubjects());
        place.filterLinks(sql, "e.id");
        sql.append(" ORDER BY e.time_start DESC, e.id DESC LIMIT ?");
        args.add(limit);

        List<UnifiedEvidenceDetail> rows = new ArrayList<>();
        try (PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            bind(statement, args);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String storedCandidates = rs.getString("competing_observation_ids");
                    List<String> candidates = EdgeExplanation.parseCompetingCandidateIds(storedCandidates);
                    String explanation = rs.getString("explanation");
                    String detail = "confidence=" + QueryFormatter.formatConfidence(rs.getDouble("confidence"))
                            + (explanation == null || explanation.isBlank() ? "" : " " + explanation)
                            + (filters.requiresComponentIndex()
                            && !"COMPLETE".equals(rs.getString("component_index_state"))
                                    ? " component_filter=UNRESOLVED" : "")
                            + holding(conn, rs);
                    rows.add(new UnifiedEvidenceDetail(
                            "INFERRED", "edge#" + rs.getLong("id"), rs.getLong("time_start"),
                            rs.getString("level_id"), knownPlace(rs, "x"),
                            knownPlace(rs, "y"), knownPlace(rs, "z"),
                            firstNonBlank(rs.getString("origin_label"), rs.getString("origin_uuid"),
                                    rs.getString("destination_label"), rs.getString("destination_uuid")),
                            "GROUND_BRIDGE", rs.getInt("amount"), rs.getString("item_id"), detail,
                            "INFERRED", null, null, null, null,
                            storedCandidates == null ? "CORRELATION_CANDIDATES_UNAVAILABLE"
                                    : candidates.isEmpty()
                                    ? (filters.requiresComponentIndex()
                                    && !"COMPLETE".equals(rs.getString("component_index_state"))
                                            ? "COMPONENT_FILTER_UNRESOLVED" : null)
                                    : "CORRELATION_COMPETING_CANDIDATES",
                            candidates, rs.getInt("amount"), null,
                            rs.getInt("competing_candidates_truncated") != 0));
                }
            }
        }
        return rows;
    }

    /** The fingerprint id of a row's item when it carries items inside, else null. */
    private static final String HOLDER_ID = "CASE WHEN EXISTS (SELECT 1"
            + " FROM ig_fingerprint_contents held WHERE held.fingerprint_id = f.id) THEN f.id END AS holder_id";

    /** What the item of this row carries inside, always the last part of the detail. */
    private static String holding(Connection conn, ResultSet rs) throws SQLException {
        Long holder = nullableLong(rs, "holder_id");
        return holder == null ? "" : " holding=[" + ItemContentQueries.describe(conn, List.of(holder)).get(holder) + "]";
    }

    private static void appendActionFilter(StringBuilder sql, List<Object> args, String expression,
                                           List<String> actions, boolean craftItemAlias) {
        if (actions.isEmpty()) {
            return;
        }
        sql.append(" AND (");
        for (int i = 0; i < actions.size(); i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            String action = actions.get(i).toUpperCase(Locale.ROOT);
            if (craftItemAlias && "CRAFT".equals(action)) {
                sql.append(expression).append(" IN (?, ?)");
                args.add("CRAFT");
                args.add("CRAFT_ITEM");
            } else {
                sql.append(expression).append(" = ?");
                args.add(action);
            }
        }
        sql.append(")");
    }

    private static void appendChatAndCommandExclusion(StringBuilder sql, List<Object> args, String expression,
                                                      AuditLookupFilters filters) {
        if (!filters.withoutChatAndCommands()) return;
        sql.append(" AND ").append(expression).append(" NOT IN (?, ?, ?)");
        args.addAll(AuditLookupFilters.CHAT_AND_COMMANDS);
    }

    private static void appendItemIdPredicates(StringBuilder sql, List<Object> args,
                                               List<ItemMetadataPredicate> predicates,
                                               String itemIdExpression) {
        for (ItemMetadataPredicate predicate : predicates) {
            if (predicate.kind() == ItemMetadataPredicate.Kind.ITEM_ID) {
                sql.append(" AND ").append(itemIdExpression).append(" = ?");
                args.add(predicate.value());
            } else {
                // Historical projections contain no fingerprint/component link. An exact
                // metadata match cannot be reconstructed from their display text or payload.
                sql.append(" AND 1 = 0");
            }
        }
    }

    private static List<UnifiedEvidenceDetail> withCandidateEvidence(Connection conn,
                                                                      List<UnifiedEvidenceDetail> rows)
            throws SQLException {
        List<Long> groupIds = rows.stream()
                .filter(row -> "AMBIGUOUS".equals(row.evidenceClass()) && row.sourceGroupId() != null)
                .map(UnifiedEvidenceDetail::sourceGroupId)
                .distinct()
                .toList();
        var candidates = ObservationQueries.candidateEvidenceForGroups(conn, groupIds);
        return rows.stream().map(row -> row.withCandidateEvidence(candidates.get(row.sourceGroupId()))).toList();
    }

    private static void appendEvidenceClassFilter(StringBuilder sql, List<Object> args,
                                                  String expression, List<String> evidenceClasses) {
        if (evidenceClasses.isEmpty()) {
            return;
        }
        sql.append(" AND ").append(expression).append(" IN (");
        appendPlaceholders(sql, evidenceClasses.size());
        sql.append(')');
        args.addAll(evidenceClasses);
    }

    private static void appendTaxonomyEvidenceClassFilter(StringBuilder sql, List<Object> args,
                                                          List<String> evidenceClasses,
                                                          EventTaxonomy.Surface surface) {
        if (evidenceClasses.isEmpty()) {
            return;
        }
        List<String> eventTypes = EventTaxonomy.definitions().stream()
                .filter(definition -> definition.surface() == surface
                        && evidenceClasses.contains(definition.evidenceClass().name()))
                .map(EventTaxonomy.Definition::id)
                .toList();
        appendActionFilter(sql, args, "UPPER(event_type)", eventTypes, false);
        if (eventTypes.isEmpty()) {
            sql.append(" AND 1 = 0");
        }
    }

    private static String taxonomyEvidenceClassSql(EventTaxonomy.Surface surface, String column) {
        StringBuilder expression = new StringBuilder("CASE ");
        for (EventTaxonomy.EvidenceClass evidenceClass : EventTaxonomy.EvidenceClass.values()) {
            List<String> ids = EventTaxonomy.definitions().stream()
                    .filter(definition -> definition.surface() == surface
                            && definition.evidenceClass() == evidenceClass)
                    .map(EventTaxonomy.Definition::id)
                    .toList();
            if (!ids.isEmpty()) {
                expression.append("WHEN UPPER(").append(column).append(") IN (")
                        .append(ids.stream().map(id -> "'" + id + "'")
                                .collect(java.util.stream.Collectors.joining(",")))
                        .append(") THEN '").append(evidenceClass.name()).append("' ");
            }
        }
        return expression.append("ELSE '").append(EventTaxonomy.UNCLASSIFIED_EVIDENCE).append("' END")
                .toString();
    }

    private static void appendUserFilter(StringBuilder sql, List<Object> args,
                                         List<String> nameExpressions,
                                         List<String> uuidExpressions, List<String> users) {
        if (users.isEmpty()) {
            return;
        }
        if (nameExpressions.size() != uuidExpressions.size()) {
            throw new IllegalArgumentException("user name and UUID expressions must be paired");
        }
        sql.append(" AND (");
        for (int i = 0; i < nameExpressions.size(); i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append("(LOWER(").append(nameExpressions.get(i)).append(") IN (");
            appendPlaceholders(sql, users.size());
            sql.append(") OR LOWER(").append(uuidExpressions.get(i)).append(") IN (");
            appendPlaceholders(sql, users.size());
            sql.append(") OR LOWER(").append(uuidExpressions.get(i)).append(") IN (")
                    .append("SELECT LOWER(player_uuid) FROM ig_player_name_history ")
                    .append("WHERE normalized_name IN (");
            appendPlaceholders(sql, users.size());
            sql.append(")))");
            users.forEach(user -> args.add(user.toLowerCase(Locale.ROOT)));
            users.forEach(user -> args.add(user.toLowerCase(Locale.ROOT)));
            users.forEach(user -> args.add(user.toLowerCase(Locale.ROOT)));
        }
        sql.append(")");
    }

    private static void appendWindow(StringBuilder sql, List<Object> args, QueryWindow window,
                                     String timestampExpression) {
        if (window != null && window.sinceMs() != null) {
            sql.append(" AND ").append(timestampExpression).append(" >= ?");
            args.add(window.sinceMs());
        }
        if (window != null && window.untilMs() != null) {
            sql.append(" AND ").append(timestampExpression).append(" <= ?");
            args.add(window.untilMs());
        }
    }

    private static void appendEvidenceLocation(StringBuilder sql, List<Object> args, String levelExpression,
                                               String xExpression, String yExpression, String zExpression,
                                               String levelId, double centerX, double centerY, double centerZ,
                                               double radius,
                                               List<AuditEventQueryService.ExactPosition> exactPositions) {
        sql.append(" AND ").append(levelExpression).append(" = ?");
        args.add(levelId);
        if (exactPositions != null) {
            sql.append(" AND (");
            for (int i = 0; i < exactPositions.size(); i++) {
                if (i > 0) {
                    sql.append(" OR ");
                }
                sql.append("(").append(xExpression).append(" = ? AND ")
                        .append(yExpression).append(" = ? AND ")
                        .append(zExpression).append(" = ?)");
                AuditEventQueryService.ExactPosition position = exactPositions.get(i);
                args.add(position.x());
                args.add(position.y());
                args.add(position.z());
            }
            sql.append(")");
            return;
        }
        // BETWEEN, not ABS(x - ?): only a plain column range can use idx_audit_events_location_time.
        sql.append(" AND ").append(xExpression).append(" BETWEEN ? AND ?")
                .append(" AND ").append(yExpression).append(" BETWEEN ? AND ?")
                .append(" AND ").append(zExpression).append(" BETWEEN ? AND ?");
        args.addAll(List.of(centerX - radius, centerX + radius, centerY - radius, centerY + radius,
                centerZ - radius, centerZ + radius));
    }

    private static void appendObservationExactLocation(StringBuilder sql, List<Object> args,
                                                        String levelId,
                                                        List<AuditEventQueryService.ExactPosition> positions) {
        sql.append(" AND ((origin.level_id = ? AND (");
        args.add(levelId);
        appendPositionAlternatives(sql, args, "origin", positions);
        sql.append(")) OR (dest.level_id = ? AND (");
        args.add(levelId);
        appendPositionAlternatives(sql, args, "dest", positions);
        sql.append(")))");
    }

    private static void appendPositionAlternatives(StringBuilder sql, List<Object> args, String endpoint,
                                                   List<AuditEventQueryService.ExactPosition> positions) {
        for (int i = 0; i < positions.size(); i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append("(").append(endpoint).append(".x = ? AND ")
                    .append(endpoint).append(".y = ? AND ")
                    .append(endpoint).append(".z = ?)");
            AuditEventQueryService.ExactPosition position = positions.get(i);
            args.add(position.x());
            args.add(position.y());
            args.add(position.z());
        }
    }

    private static boolean matchesAny(List<AuditEventQueryService.ExactPosition> positions,
                                      String targetLevelId, String levelId, Double x, Double y, Double z) {
        if (!java.util.Objects.equals(targetLevelId, levelId) || x == null || y == null || z == null) {
            return false;
        }
        return positions.stream().anyMatch(position -> position.x() == x
                && position.y() == y && position.z() == z);
    }

    private static void appendSubjectFilter(StringBuilder sql, List<Object> args, String expression,
                                             List<String> subjects, boolean exclude) {
        if (subjects.isEmpty()) {
            return;
        }
        if (exclude) {
            sql.append(" AND (").append(expression).append(" IS NULL OR LOWER(")
                    .append(expression).append(") NOT IN (");
        } else {
            sql.append(" AND LOWER(").append(expression).append(") IN (");
        }
        appendPlaceholders(sql, subjects.size());
        sql.append(exclude ? "))" : ")");
        subjects.forEach(subject -> args.add(subject.toLowerCase(Locale.ROOT)));
    }

    private static void appendTransformationSubjectFilter(StringBuilder sql, List<Object> args,
                                                           List<String> subjects, boolean exclude) {
        if (subjects.isEmpty()) {
            return;
        }
        sql.append(" AND (");
        sql.append(exclude ? "(source_fp.item_id IS NULL OR LOWER(source_fp.item_id) NOT IN ("
                : "LOWER(source_fp.item_id) IN (");
        appendPlaceholders(sql, subjects.size());
        sql.append(exclude ? ")) AND " : ") OR ");
        sql.append(exclude ? "(result_fp.item_id IS NULL OR LOWER(result_fp.item_id) NOT IN ("
                : "LOWER(result_fp.item_id) IN (");
        appendPlaceholders(sql, subjects.size());
        sql.append(exclude ? "))" : ")");
        subjects.forEach(subject -> args.add(subject.toLowerCase(Locale.ROOT)));
        subjects.forEach(subject -> args.add(subject.toLowerCase(Locale.ROOT)));
        sql.append(")");
    }

    private static void appendPlaceholders(StringBuilder sql, int count) {
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append('?');
        }
    }

    private static void bind(PreparedStatement statement, List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) {
            Object value = args.get(i);
            if (value instanceof Long number) {
                statement.setLong(i + 1, number);
            } else if (value instanceof Double number) {
                statement.setDouble(i + 1, number);
            } else if (value instanceof Integer number) {
                statement.setInt(i + 1, number);
            } else {
                statement.setString(i + 1, String.valueOf(value));
            }
        }
    }

    /** Null when only a player's first-seen position is stored, see {@link EventPlace}. */
    private static Double knownPlace(ResultSet rs, String column) throws SQLException {
        return rs.getInt("place_known") == 0 ? null : nullableDouble(rs, column);
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String firstNonBlank(String first, String... remaining) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        for (String candidate : remaining) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    private static int compareEvidenceIds(UnifiedEvidenceDetail left, UnifiedEvidenceDetail right) {
        boolean leftHistorical = left.orderingTableName() != null && left.orderingSourceKey() != null;
        boolean rightHistorical = right.orderingTableName() != null && right.orderingSourceKey() != null;
        Long leftId = numericEvidenceId(left.evidenceId());
        Long rightId = numericEvidenceId(right.evidenceId());
        if (leftId != null && rightId != null) {
            return Long.compare(rightId, leftId);
        }
        if (leftId != null) {
            return -1;
        }
        if (rightId != null) {
            return 1;
        }
        if (leftHistorical && rightHistorical) {
            int tableComparison = compareUtf8(left.orderingTableName(), right.orderingTableName());
            return tableComparison != 0 ? tableComparison
                    : compareUtf8(left.orderingSourceKey(), right.orderingSourceKey());
        }
        if (leftHistorical != rightHistorical) {
            return leftHistorical ? 1 : -1;
        }
        return compareUtf8(left.evidenceId(), right.evidenceId());
    }

    private static int compareUtf8(String left, String right) {
        byte[] leftBytes = left.getBytes(StandardCharsets.UTF_8);
        byte[] rightBytes = right.getBytes(StandardCharsets.UTF_8);
        int sharedLength = Math.min(leftBytes.length, rightBytes.length);
        for (int i = 0; i < sharedLength; i++) {
            int comparison = Integer.compare(Byte.toUnsignedInt(leftBytes[i]), Byte.toUnsignedInt(rightBytes[i]));
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(leftBytes.length, rightBytes.length);
    }

    private static Long numericEvidenceId(String evidenceId) {
        if (evidenceId.startsWith("historical#") || evidenceId.startsWith("provenance#")) {
            return null;
        }
        int separator = evidenceId.lastIndexOf('#');
        if (separator < 0 || separator == evidenceId.length() - 1) {
            return null;
        }
        String suffix = evidenceId.substring(separator + 1);
        if (!suffix.chars().allMatch(Character::isDigit)) {
            return null;
        }
        try {
            return Long.parseLong(suffix);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }
}
