package com.itemgraph.query;

import com.itemgraph.audit.EventTaxonomy;
import com.itemgraph.db.migration.MigrationRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UnifiedEvidenceQueryServiceTest {
    private Connection conn;
    private UnifiedEvidenceQueryService service;
    private long playerNode;
    private long groundNode;
    private long stoneFingerprint;
    private long resultFingerprint;

    @BeforeEach
    void setUp() throws Exception {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        MigrationRunner.runMigrations(conn);
        service = new UnifiedEvidenceQueryService();
        playerNode = node("PLAYER", 10, 64, 10, "Alex", "uuid-alex");
        groundNode = node("GROUND", 10, 64, 10, null, null);
        stoneFingerprint = fingerprint("minecraft:stone", "hash-stone");
        resultFingerprint = fingerprint("minecraft:stone_bricks", "hash-bricks");
    }

    @AfterEach
    void tearDown() throws Exception {
        conn.close();
    }

    @Test
    void mergesAuditObservationTransformationAndImportedEvidenceInStableOrder() throws Exception {
        audit("BREAK_BLOCK", 1_000L, "minecraft:stone");
        observationWithRaw("ITEMGRAPH_INTERNAL", 2_000L, "DROP_ITEM", stoneFingerprint, 3,
                "{\"event\":\"drop\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        transformation("CRAFT", 3_000L);
        observationFromGround("GRIEFLOGGER", 4_000L, "PICKUP_ITEM", stoneFingerprint, 3);

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.break_block,drop_item,craft,pickup_item radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(4, rows.size());
        assertEquals(List.of("GRIEFLOGGER", "TRANSFORMATION", "OBSERVATION", "ITEMGRAPH_INTERNAL"),
                rows.stream().map(UnifiedEvidenceDetail::source).toList());
        assertEquals(List.of("PICKUP_ITEM", "CRAFT", "DROP_ITEM", "BREAK_BLOCK"),
                rows.stream().map(UnifiedEvidenceDetail::actionType).toList());
        assertEquals("observation#2", rows.get(0).evidenceId());
        assertEquals("OBSERVED", rows.get(0).evidenceClass());
        assertEquals("Alex", rows.get(0).playerName());
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest("{\"event\":\"drop\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                rows.get(2).sourcePayloadSha256());
    }

    @Test
    void lookingAroundLeavesOutChatAndCommandsButKeepsTheRest() throws Exception {
        audit("BREAK_BLOCK", 1_000L, "minecraft:stone");
        audit("COMMAND_ATTEMPT", 2_000L, "command");
        audit("COMMAND_EXECUTED", 3_000L, "command");
        audit("CHAT_MESSAGE", 4_000L, "chat");
        AuditLookupFilters all = AuditLookupFilters.parse("radius.100", 10_000L);
        assertEquals(4, service.findFiltered(conn, all, "minecraft:overworld", 10, 64, 10, 100, 0).size());
        assertEquals(List.of("BREAK_BLOCK"), service.findFiltered(conn, all.forLookingAround(),
                "minecraft:overworld", 10, 64, 10, 100, 0).stream().map(UnifiedEvidenceDetail::actionType).toList());
    }

    @Test
    void historicalNativeNameResolvesToTheSameUuidAcrossAuditAndItemFlow() throws Exception {
        audit("BREAK_BLOCK", 1_000L, "minecraft:stone");
        observation("ITEMGRAPH_INTERNAL", 2_000L, "DROP_ITEM", stoneFingerprint, 3);
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_player_name_history (
                    player_uuid, normalized_name, player_name, first_seen_ms, last_seen_ms
                ) VALUES ('uuid-alex', 'oldalex', 'OldAlex', 100, 900)
                """)) {
            statement.executeUpdate();
        }

        AuditLookupFilters filters = AuditLookupFilters.parse("user.oldalex radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(List.of("observation#1", "audit#1"),
                rows.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
    }

    @Test
    void auditEvidenceClassComesFromTaxonomyAndUnknownIdsStayUnclassified() throws Exception {
        audit("INTERACT_ENTITY_UNRESOLVED", 2_000L, "minecraft:villager");
        audit("FUTURE_MOD_EVENT", 1_000L, "example:subject");

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(List.of("INTERACT_ENTITY_UNRESOLVED", "FUTURE_MOD_EVENT"),
                rows.stream().map(UnifiedEvidenceDetail::actionType).toList());
        assertEquals(List.of("UNRESOLVED", EventTaxonomy.UNCLASSIFIED_EVIDENCE),
                rows.stream().map(UnifiedEvidenceDetail::evidenceClass).toList());
    }

    @Test
    void legacyCreativeTransformationRemainsTraceableButQuantityIsUnknown() throws Exception {
        transformation("CREATIVE_ITEM_TRANSFORM", 2_000L);
        try (PreparedStatement statement = conn.prepareStatement(
                "UPDATE ig_item_transformations SET quantity = 7, details = 'quantity=7' WHERE transformation_type = ?")) {
            statement.setString(1, "CREATIVE_ITEM_TRANSFORM");
            statement.executeUpdate();
        }

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("action.all radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        UnifiedEvidenceDetail row = rows.get(0);
        assertEquals("transformation#1", row.evidenceId());
        assertEquals("CREATIVE_ITEM_TRANSFORM", row.actionType());
        assertEquals("UNRESOLVED", row.evidenceClass());
        assertNull(row.quantity());
        assertTrue(row.detail().contains("reason=CREATIVE_TRANSFORM_CAUSE_NOT_REPORTED"));
        assertTrue(row.detail().contains("quantity=UNKNOWN"));
        assertTrue(row.detail().contains("legacy_details=OMITTED"));
        assertFalse(row.detail().contains("quantity=7"));

        String formatted = String.join("\n", QueryFormatter.formatUnifiedEvidence(rows, "test"));
        assertTrue(formatted.contains("[UNRESOLVED]"));
        assertTrue(formatted.contains("quantity=UNKNOWN"));
        assertFalse(formatted.contains("quantity=7"));
    }

    @Test
    void legacyCraftAndSmeltRowsNeverRenderAsVerifiedSourceToResultArrows() throws Exception {
        transformation("CRAFT", 2_000L);
        transformation("SMELT", 1_000L);

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("action.craft,smelt radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(2, rows.size());
        for (UnifiedEvidenceDetail row : rows) {
            assertEquals("UNRESOLVED", row.evidenceClass());
            assertNull(row.quantity());
            assertFalse(row.subjectId().contains(" -> "), row.subjectId());
            assertTrue(row.subjectId().contains("historical result (unverified)="), row.subjectId());
            assertTrue(row.detail().contains("legacy_details=OMITTED"), row.detail());
        }
    }

    @Test
    void appliesUserSubjectTimeRadiusAndGlobalPagingAcrossSources() throws Exception {
        audit("BREAK_BLOCK", 7_000L, "minecraft:stone");
        observation("ITEMGRAPH_INTERNAL", 6_000L, "DROP_ITEM", stoneFingerprint, 2);
        transformation("CRAFT", 5_000L);
        observation("ITEMGRAPH_INTERNAL", 4_000L, "DROP_ITEM", resultFingerprint, 1);

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.break_block,drop_item,craft user.uuid-alex include.stone time.1h radius.5", 10_000L);
        List<UnifiedEvidenceDetail> firstPage = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 2, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 2, 2);

        assertEquals(List.of("audit#1", "observation#1"),
                firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("transformation#1"),
                secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals("minecraft:stone", firstPage.get(1).subjectId());
    }

    @Test
    void exactInspectorTimelineMergesSourcesAndPagesWithoutAdjacentPositionBleed() throws Exception {
        long container = node("CONTAINER", 50, 64, 50, "container", null);
        long adjacent = node("CONTAINER", 51, 64, 50, "adjacent", null);
        long inspectorActor = node("PLAYER", 50, 64, 50, "Morgan", "uuid-morgan");
        auditAt("minecraft:overworld", 1_000L, 50, 64, 50, "block-history");
        insertObservation("ITEMGRAPH_INTERNAL", 2_000L, "DROP_ITEM", stoneFingerprint, 3,
                container, playerNode, null);
        transformation("CRAFT", 3_000L, inspectorActor);
        insertObservation("ITEMGRAPH_INTERNAL", 4_000L, "PICKUP_ITEM", stoneFingerprint, 1,
                adjacent, playerNode, null);
        long unrelatedContainer = node("CONTAINER", 52, 64, 50, "outside", null);
        insertObservation("ITEMGRAPH_INTERNAL", 5_000L, "PICKUP_ITEM", stoneFingerprint, 1,
                unrelatedContainer, playerNode, null);
        auditAt("minecraft:the_nether", 6_000L, 50, 64, 50, "wrong-dimension");

        List<AuditEventQueryService.ExactPosition> target = List.of(
                new AuditEventQueryService.ExactPosition(50, 64, 50),
                new AuditEventQueryService.ExactPosition(51, 64, 50),
                new AuditEventQueryService.ExactPosition(50, 64, 50));
        List<UnifiedEvidenceDetail> firstPage = service.findExact(conn, "minecraft:overworld", target, 2, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findExact(conn, "minecraft:overworld", target, 2, 2);

        assertEquals(List.of("observation#2", "transformation#1"),
                firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("observation#1", "audit#1"),
                secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertFalse(java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .anyMatch(row -> "minecraft:the_nether".equals(row.levelName())));
        UnifiedEvidenceDetail containerDelta = secondPage.get(0);
        assertEquals(50.0, containerDelta.x(),
                "the inspected container endpoint supplies the displayed position even when the player endpoint is elsewhere");
        assertTrue(java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .noneMatch(row -> "observation#3".equals(row.evidenceId())),
                "an observation is selected by either endpoint, but unrelated container positions stay out");
        assertThrows(IllegalArgumentException.class, () -> service.findExact(conn, "minecraft:overworld",
                java.util.stream.IntStream.range(0, 9)
                        .mapToObj(i -> new AuditEventQueryService.ExactPosition(i, 64, 0)).toList(), 10, 0));
    }

    @Test
    void exactInspectorPagesTiedAuditTimestampsWithoutDuplicatesOrOmissions() throws Exception {
        auditAt("minecraft:overworld", 1_000L, 50, 64, 50, "older-id");
        auditAt("minecraft:overworld", 1_000L, 50, 64, 50, "newer-id");
        List<AuditEventQueryService.ExactPosition> target =
                List.of(new AuditEventQueryService.ExactPosition(50, 64, 50));

        List<UnifiedEvidenceDetail> firstPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 1);

        assertEquals(List.of("audit#2"), firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("audit#1"), secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(2, java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .map(UnifiedEvidenceDetail::evidenceId).distinct().count());
    }

    @Test
    void exactInspectorKeepsHistoricalKeyOrderingAcrossTiedTimestampPages() throws Exception {
        insertHistoricalLookup("items", "pk#1", 1_000L);
        insertHistoricalLookup("items", "pk#2", 1_000L);
        List<AuditEventQueryService.ExactPosition> target =
                List.of(new AuditEventQueryService.ExactPosition(50, 64, 50));

        List<UnifiedEvidenceDetail> firstPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 1);

        assertEquals(List.of("historical#items#pk#1"),
                firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("historical#items#pk#2"),
                secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(2, java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .map(UnifiedEvidenceDetail::evidenceId).distinct().count());
    }

    @Test
    void exactInspectorUsesDatabaseByteOrderingForUnicodeHistoricalKeys() throws Exception {
        String supplementaryCharacter = new String(Character.toChars(0x10000));
        String highBmpCharacter = new String(Character.toChars(0xE000));
        String firstKey = "pk:" + highBmpCharacter;
        String secondKey = "pk:" + supplementaryCharacter;
        insertHistoricalLookup("items", secondKey, 1_000L);
        insertHistoricalLookup("items", firstKey, 1_000L);
        List<AuditEventQueryService.ExactPosition> target =
                List.of(new AuditEventQueryService.ExactPosition(50, 64, 50));

        List<UnifiedEvidenceDetail> firstPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 1);

        assertEquals(List.of("historical#items#" + firstKey),
                firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("historical#items#" + secondKey),
                secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(2, java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .map(UnifiedEvidenceDetail::evidenceId).distinct().count());
    }

    @Test
    void exactInspectorUsesTupleOrderingForHistoricalTablePrefixes() throws Exception {
        insertHistoricalLookup("a!", "key", 1_000L);
        insertHistoricalLookup("a", "key", 1_000L);
        List<AuditEventQueryService.ExactPosition> target =
                List.of(new AuditEventQueryService.ExactPosition(50, 64, 50));

        List<UnifiedEvidenceDetail> firstPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 0);
        List<UnifiedEvidenceDetail> secondPage = service.findExact(
                conn, "minecraft:overworld", target, 1, 1);

        assertEquals(List.of("historical#a#key"),
                firstPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(List.of("historical#a!#key"),
                secondPage.stream().map(UnifiedEvidenceDetail::evidenceId).toList());
        assertEquals(2, java.util.stream.Stream.concat(firstPage.stream(), secondPage.stream())
                .map(UnifiedEvidenceDetail::evidenceId).distinct().count());
    }

    @Test
    void suppressesNewProjectileAuditProjectionButKeepsOlderAuditOnlyRows() throws Exception {
        byte[] projectionIdentity = "{\"capture\":\"projectile_spawn\",\"event_id\":\"test-event\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        auditWithDetailAndRaw("SHOOT_ITEM", 3_000L, "minecraft:arrow", "quantity=2", projectionIdentity);
        observationWithRaw("ITEMGRAPH_INTERNAL", 3_000L, "SHOOT_ITEM", stoneFingerprint, 2, projectionIdentity);
        auditWithDetail("SHOOT_ITEM", 2_000L, "minecraft:arrow", null);

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.shoot_item radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(2, rows.size());
        assertEquals("observation#1", rows.get(0).evidenceId());
        assertEquals("audit#2", rows.get(1).evidenceId());
        assertEquals(2, rows.get(0).quantity());
    }

    @Test
    void keepsProjectileAuditProjectionWhenObservationWasNotPersisted() throws Exception {
        byte[] projectionIdentity = "{\"capture\":\"projectile_spawn\",\"event_id\":\"lost-event\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        auditWithDetailAndRaw("SHOOT_ITEM", 3_000L, "minecraft:arrow", "quantity=2", projectionIdentity);

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.shoot_item radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        assertEquals("audit#1", rows.get(0).evidenceId());
        assertEquals("SHOOT_ITEM", rows.get(0).actionType());
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(projectionIdentity)), rows.get(0).sourcePayloadSha256());
    }

    @Test
    void excludeSubjectRemovesMatchingItemsAndPreservesImportedSource() throws Exception {
        observationFromGround("GRIEFLOGGER", 2_000L, "PICKUP_ITEM", stoneFingerprint, 3);
        observation("ITEMGRAPH_INTERNAL", 1_000L, "DROP_ITEM", resultFingerprint, 1);

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.drop_item,pickup_item exclude.stone radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        assertEquals("OBSERVATION", rows.get(0).source());
        assertEquals("minecraft:stone_bricks", rows.get(0).subjectId());
    }

    @Test
    void exclusionKeepsRowsWithUnknownSubjects() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement(
                "INSERT INTO ig_audit_events (event_type, timestamp_ms, level_id, x, y, z) "
                        + "VALUES ('CHAT_MESSAGE', 1, 'minecraft:overworld', 10, 64, 10)")) {
            statement.executeUpdate();
        }
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observations
                    (source_type, source_event_id, timestamp_ms, node_id, target_node_id,
                     fingerprint_id, action_type, amount)
                VALUES ('ITEMGRAPH_INTERNAL', 77, 2, ?, ?, 9999, 'DROP_ITEM', 1)
                """)) {
            statement.setLong(1, playerNode);
            statement.setLong(2, groundNode);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_item_transformations
                    (transformation_type, player_node_id, source_fingerprint_id,
                     result_fingerprint_id, quantity, timestamp_ms)
                VALUES ('ANVIL_REPAIR', ?, 9998, 9997, 1, 3)
                """)) {
            statement.setLong(1, playerNode);
            statement.executeUpdate();
        }

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.all exclude.stone radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(3, rows.size());
        assertTrue(rows.stream().anyMatch(row -> "CHAT_MESSAGE".equals(row.actionType())),
                "exclusion should retain audit evidence with no item subject");
        assertTrue(rows.stream().anyMatch(row -> row.evidenceId().startsWith("observation#")),
                "exclusion should retain item evidence whose fingerprint is unresolved");
        assertTrue(rows.stream().anyMatch(row -> row.evidenceId().startsWith("transformation#")),
                "exclusion should retain transformation evidence whose fingerprints are unresolved");
    }

    @Test
    void mergesNormalizedHistoricalGriefLoggerRowsWithProvenance() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_grieflogger_lookup
                    (source_sha256, raw_byte_hash, table_name, source_key, timestamp_ms, level_name,
                     x, y, z, player_name, player_uuid, action_type, quantity,
                     subject_id, detail, evidence_class, unresolved_reason)
                VALUES ('source-hash', 'raw-payload-hash', 'items', 'pk:42', 5_000, 'minecraft:overworld',
                        10, 64, 10, 'Alex', 'uuid-alex', 'DROP_ITEM', 2,
                        'minecraft:stone', 'source=GRIEFLOGGER table=items key=pk:42',
                        'UNRESOLVED', 'opaque_binary_field')
                """)) {
            statement.executeUpdate();
        }

        AuditLookupFilters filters = AuditLookupFilters.parse(
                "action.drop_item include.stone user.uuid-alex radius.5", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 10, 0);

        assertEquals(1, rows.size());
        assertEquals("GRIEFLOGGER", rows.get(0).source());
        assertEquals("historical#items#pk:42", rows.get(0).evidenceId());
        assertEquals("DROP_ITEM", rows.get(0).actionType());
        assertEquals("minecraft:stone", rows.get(0).subjectId());
        assertEquals("UNRESOLVED", rows.get(0).evidenceClass());
        assertEquals("source-hash", rows.get(0).sourceSha256());
        assertEquals("raw-payload-hash", rows.get(0).sourcePayloadSha256());
        assertEquals("items", rows.get(0).orderingTableName());
        assertEquals("pk:42", rows.get(0).orderingSourceKey());
        assertTrue(rows.get(0).detail().contains("table=items"));
    }

    @Test
    void exactHistoricalProvenanceLookupReturnsReferenceRows() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_grieflogger_rows
                    (source_sha256, schema_fingerprint, table_name, source_key,
                     row_ordinal, payload_json, action_id, imported_at, unresolved_reason)
                VALUES ('source-hash', 'schema-hash', 'usernames', 'pk:7',
                        1, '{"time":42,"name":"OldAlex"}', NULL, 5_000, NULL)
                """)) {
            statement.executeUpdate();
        }

        List<UnifiedEvidenceDetail> rows = service.findHistoricalProvenance(
                conn, "source-hash", "usernames", "pk:7", 10, 0);

        assertEquals(1, rows.size());
        assertEquals("provenance#usernames#pk:7", rows.get(0).evidenceId());
        assertEquals("HISTORICAL_PROVENANCE", rows.get(0).actionType());
        assertEquals("PROVENANCE_ONLY", rows.get(0).evidenceClass());
        assertTrue(rows.get(0).detail().contains("OldAlex"));
    }

    @Test
    void stateFilterNamesDanglingTransformationFingerprintSeparatelyFromMissingEndpoint() throws Exception {
        long unknownEndpoint = node("UNKNOWN", 11, 64, 10, "unknown endpoint", null);
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_item_transformations
                    (transformation_type, player_node_id, source_fingerprint_id,
                     result_fingerprint_id, quantity, timestamp_ms, details)
                VALUES ('ANVIL_RENAME', ?, 9998, ?, 4, 2_000, 'missing source fingerprint fixture'),
                       ('ANVIL_RENAME', ?, ?, ?, 2, 2_000, 'missing player endpoint fixture'),
                       ('ANVIL_RENAME', ?, 9999, ?, 1, 2_000, 'missing both endpoint and fingerprint fixture')
                """)) {
            statement.setLong(1, playerNode);
            statement.setLong(2, resultFingerprint);
            statement.setLong(3, unknownEndpoint);
            statement.setLong(4, stoneFingerprint);
            statement.setLong(5, resultFingerprint);
            statement.setLong(6, unknownEndpoint);
            statement.setLong(7, resultFingerprint);
            statement.executeUpdate();
        }

        AuditLookupFilters unresolved = AuditLookupFilters.parse(
                "state.unresolved radius.100", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, unresolved, "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(3, rows.size());
        UnifiedEvidenceDetail missingFingerprint = rows.stream()
                .filter(row -> row.detail().contains("missing source fingerprint fixture"))
                .findFirst().orElseThrow();
        UnifiedEvidenceDetail missingEndpoint = rows.stream()
                .filter(row -> row.detail().contains("missing player endpoint fixture"))
                .findFirst().orElseThrow();
        assertEquals("UNRESOLVED", missingFingerprint.evidenceClass());
        assertEquals("ITEM_FINGERPRINT_UNRESOLVED", missingFingerprint.reasonCode());
        assertEquals(4, missingFingerprint.quantity());
        assertEquals(0, missingFingerprint.quantityImpact());
        assertEquals("UNKNOWN_ENDPOINT", missingEndpoint.reasonCode());
        assertEquals(0, missingEndpoint.quantityImpact());
        UnifiedEvidenceDetail missingBoth = rows.stream()
                .filter(row -> row.detail().contains("missing both endpoint and fingerprint fixture"))
                .findFirst().orElseThrow();
        assertEquals("ITEM_FINGERPRINT_UNRESOLVED", missingBoth.reasonCode());
        assertEquals(0, missingBoth.quantityImpact());
        assertTrue(service.findFiltered(conn, AuditLookupFilters.parse(
                        "state.observed radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0).isEmpty());
    }

    @Test
    void unresolvedDispositionRemainsVisibleInFilteredLookupWithZeroQuantityImpact() throws Exception {
        observation("ITEMGRAPH_INTERNAL", 2_000L, "EQUIP_ARMOR_STAND", stoneFingerprint, 1);
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observation_dispositions
                    (observation_id, reason_code, detail, created_at_ms)
                VALUES (1, 'PRE_USE_ARMOR_STAND_TRANSFER_UNVERIFIED', 'fixture', 2_001)
                """)) {
            statement.executeUpdate();
        }

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("state.unresolved radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        assertEquals("observation#1", rows.get(0).evidenceId());
        assertEquals("UNRESOLVED", rows.get(0).evidenceClass());
        assertEquals("PRE_USE_ARMOR_STAND_TRANSFER_UNVERIFIED", rows.get(0).reasonCode());
        assertEquals(0, rows.get(0).quantityImpact());
    }

    @Test
    void danglingObservationFingerprintIsVisibleAsUnresolvedWithoutAllocatingQuantity() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observations
                    (source_type, timestamp_ms, node_id, target_node_id, fingerprint_id,
                     action_type, amount, raw_data)
                VALUES ('ITEMGRAPH_INTERNAL', 2_000, ?, ?, 999_991, 'DROP_ITEM', 8, '{}')
                """)) {
            statement.setLong(1, playerNode);
            statement.setLong(2, groundNode);
            statement.executeUpdate();
        }

        List<UnifiedEvidenceDetail> unresolved = service.findFiltered(conn,
                AuditLookupFilters.parse("state.unresolved radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, unresolved.size());
        assertEquals("ITEM_FINGERPRINT_UNRESOLVED", unresolved.getFirst().reasonCode());
        assertEquals(8, unresolved.getFirst().quantity());
        assertEquals(0, unresolved.getFirst().quantityImpact());
        assertTrue(service.findFiltered(conn, AuditLookupFilters.parse("state.observed radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0).isEmpty());
    }

    @Test
    void danglingFingerprintTakesPrecedenceWhenObservationAlsoHasAmbiguousSourceGroup() throws Exception {
        observation("ITEMGRAPH_INTERNAL", 2_000L, "DROP_ITEM", 999_992, 6);
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observation_groups (state, match_basis, explanation, created_at_ms)
                VALUES ('AMBIGUOUS', 'fixture', 'two unresolved source candidates', 2_001)
                """, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                try (PreparedStatement member = conn.prepareStatement("""
                        INSERT INTO ig_observation_group_members (group_id, observation_id, member_role)
                        VALUES (?, 1, 'CANDIDATE')
                        """)) {
                    member.setLong(1, keys.getLong(1));
                    member.executeUpdate();
                }
            }
        }

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("state.unresolved radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        assertEquals("UNRESOLVED", rows.getFirst().evidenceClass());
        assertEquals("ITEM_FINGERPRINT_UNRESOLVED", rows.getFirst().reasonCode());
        assertEquals(0, rows.getFirst().quantityImpact());
    }

    @Test
    void ambiguousSourceGroupReturnsSortedCandidateEvidenceWithoutAllocatingQuantity() throws Exception {
        observation("GRIEFLOGGER", 2_000L, "PICKUP_ITEM", stoneFingerprint, 1);
        observationFromGround("ITEMGRAPH_INTERNAL", 2_001L, "PICKUP_ITEM", stoneFingerprint, 1);
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observation_groups (state, match_basis, explanation, created_at_ms)
                VALUES ('AMBIGUOUS', 'fixture', 'competing source rows', 2_002)
                """, PreparedStatement.RETURN_GENERATED_KEYS)) {
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                long groupId = keys.getLong(1);
                try (PreparedStatement member = conn.prepareStatement("""
                        INSERT INTO ig_observation_group_members (group_id, observation_id, member_role)
                        VALUES (?, ?, 'CANDIDATE')
                        """)) {
                    member.setLong(1, groupId);
                    member.setLong(2, 2);
                    member.executeUpdate();
                    member.setLong(1, groupId);
                    member.setLong(2, 1);
                    member.executeUpdate();
                }
            }
        }

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("state.ambiguous radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(2, rows.size());
        for (UnifiedEvidenceDetail row : rows) {
            assertEquals("AMBIGUOUS", row.evidenceClass());
            assertEquals("SOURCE_EQUIVALENCE_AMBIGUOUS", row.reasonCode());
            assertEquals(List.of("observation#1", "observation#2"), row.candidateEvidenceIds());
            assertEquals(0, row.quantityImpact());
        }
    }

    @Test
    void inferredStateLookupReturnsPersistedConfidenceCandidatesAndQuantityImpact() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_inferred_edges
                    (from_node_id, to_node_id, fingerprint_id, amount, time_start, time_end,
                     confidence, explanation, created_at, competing_observation_ids,
                     competing_candidates_truncated)
                VALUES (?, ?, ?, 3, 1_000, 2_000, 0.8125, 'scored fixture', 2_100, '17,21', 1)
                """)) {
            statement.setLong(1, playerNode);
            statement.setLong(2, groundNode);
            statement.setLong(3, stoneFingerprint);
            statement.executeUpdate();
        }
        citeADropFromAllLinks();

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("state.inferred radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        assertEquals(1, rows.size());
        UnifiedEvidenceDetail edge = rows.get(0);
        assertEquals("edge#1", edge.evidenceId());
        assertEquals("INFERRED", edge.source());
        assertEquals("INFERRED", edge.evidenceClass());
        assertEquals("CORRELATION_COMPETING_CANDIDATES", edge.reasonCode());
        assertEquals(List.of("observation#17", "observation#21"), edge.candidateEvidenceIds());
        assertTrue(edge.candidateEvidenceTruncated());
        assertEquals(3, edge.quantityImpact());
        assertTrue(edge.detail().contains("confidence=0.8125"));
    }

    @Test
    void inferredLookupDistinguishesLegacyUnavailableCandidatesFromKnownEmptySet() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_inferred_edges
                    (from_node_id, to_node_id, fingerprint_id, amount, time_start, time_end,
                     confidence, explanation, created_at, competing_observation_ids,
                     competing_candidates_truncated)
                VALUES (?, ?, ?, 1, 1_000, 2_000, 0.8, 'legacy unknown set', 2_100, NULL, 0),
                       (?, ?, ?, 1, 1_001, 2_001, 0.8, 'known empty set', 2_101, '', 0)
                """)) {
            statement.setLong(1, playerNode);
            statement.setLong(2, groundNode);
            statement.setLong(3, stoneFingerprint);
            statement.setLong(4, playerNode);
            statement.setLong(5, groundNode);
            statement.setLong(6, stoneFingerprint);
            statement.executeUpdate();
        }
        citeADropFromAllLinks();

        List<UnifiedEvidenceDetail> rows = service.findFiltered(conn,
                AuditLookupFilters.parse("state.inferred radius.100", 10_000L),
                "minecraft:overworld", 10, 64, 10, 100, 0);

        UnifiedEvidenceDetail legacy = rows.stream().filter(row -> row.detail().contains("legacy unknown set"))
                .findFirst().orElseThrow();
        UnifiedEvidenceDetail knownEmpty = rows.stream().filter(row -> row.detail().contains("known empty set"))
                .findFirst().orElseThrow();
        assertEquals("CORRELATION_CANDIDATES_UNAVAILABLE", legacy.reasonCode());
        assertNull(knownEmpty.reasonCode());
    }

    @Test
    void unifiedHistoricalLookupUsesLatestCompletedSourceSnapshot() throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_grieflogger_import_runs
                    (source_path, source_sha256, schema_fingerprint, started_at, completed_at, status)
                VALUES ('old.db', 'old-hash', 'schema', 1, 10, 'COMPLETE'),
                       ('new.db', 'new-hash', 'schema', 2, 20, 'COMPLETE')
                """)) {
            statement.executeUpdate();
        }
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_grieflogger_lookup
                    (source_sha256, table_name, source_key, timestamp_ms, level_name,
                     x, y, z, action_type, quantity, detail, evidence_class)
                VALUES (?, 'items', 'pk:1', ?, 'minecraft:overworld', 10, 64, 10,
                        'DROP_ITEM', 1, ?, 'OBSERVED')
                """)) {
            statement.setString(1, "old-hash");
            statement.setLong(2, 1_000);
            statement.setString(3, "old snapshot");
            statement.addBatch();
            statement.setString(1, "new-hash");
            statement.setLong(2, 2_000);
            statement.setString(3, "new snapshot");
            statement.addBatch();
            statement.executeBatch();
        }

        AuditLookupFilters filters = AuditLookupFilters.parse("action.drop_item radius.5", 10_000L);
        List<UnifiedEvidenceDetail> rows = service.findFiltered(
                conn, filters, "minecraft:overworld", 10, 64, 10, 10, 0);

        assertEquals(1, rows.size());
        assertEquals(2_000, rows.get(0).timestampMs());
        assertTrue(rows.get(0).detail().contains("new snapshot"));
    }

    private long node(String type, double x, double y, double z, String label, String owner) throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_nodes (node_type, owner_uuid, level_id, x, y, z, custom_label)
                VALUES (?, ?, 'minecraft:overworld', ?, ?, ?, ?)
                """, PreparedStatement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, type);
            statement.setString(2, owner);
            statement.setDouble(3, x);
            statement.setDouble(4, y);
            statement.setDouble(5, z);
            statement.setString(6, label);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private long fingerprint(String item, String hash) throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_item_fingerprints (item_id, fingerprint_hash)
                VALUES (?, ?)
                """, PreparedStatement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, item);
            statement.setString(2, hash);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private void audit(String action, long timestamp, String subject) throws Exception {
        auditWithDetail(action, timestamp, subject, null);
    }

    /** Every link of the correlation engine cites its drop. */
    private void citeADropFromAllLinks() throws Exception {
        observation("ITEMGRAPH_INTERNAL", 1_000L, "DROP_ITEM", stoneFingerprint, 9);
        try (java.sql.Statement statement = conn.createStatement()) {
            statement.executeUpdate("INSERT INTO ig_edge_evidence (edge_id, observation_id)"
                    + " SELECT e.id, o.id FROM ig_inferred_edges e, ig_observations o");
        }
    }

    private void auditWithDetail(String action, long timestamp, String subject, String detail) throws Exception {
        auditWithDetailAndRaw(action, timestamp, subject, detail, null);
    }

    private void auditWithDetailAndRaw(String action, long timestamp, String subject, String detail, byte[] rawData)
            throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_audit_events
                    (event_type, timestamp_ms, player_uuid, player_name, level_id, x, y, z, subject_id, detail, source_type, raw_data, source_event_id)
                VALUES (?, ?, 'uuid-alex', 'Alex', 'minecraft:overworld', 10, 64, 10, ?, ?, 'ITEMGRAPH_INTERNAL', ?, ?)
                """)) {
            statement.setString(1, action);
            statement.setLong(2, timestamp);
            statement.setString(3, subject);
            statement.setString(4, detail);
            if (rawData == null) {
                statement.setNull(5, java.sql.Types.BLOB);
            } else {
                statement.setBytes(5, rawData);
            }
            // The game listeners give both records of a shot the same id.
            statement.setObject(6, rawData == null ? null : timestamp);
            statement.executeUpdate();
        }
    }

    private void auditAt(String dimension, long timestamp, double x, double y, double z, String detail)
            throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_audit_events
                    (event_type, timestamp_ms, level_id, x, y, z, detail)
                VALUES ('BREAK_BLOCK', ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, timestamp);
            statement.setString(2, dimension);
            statement.setDouble(3, x);
            statement.setDouble(4, y);
            statement.setDouble(5, z);
            statement.setString(6, detail);
            statement.executeUpdate();
        }
    }

    private void insertHistoricalLookup(String table, String sourceKey, long timestamp) throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_grieflogger_lookup
                    (source_sha256, table_name, source_key, timestamp_ms, level_name,
                     x, y, z, action_type, quantity, detail, evidence_class)
                VALUES ('source-hash', ?, ?, ?, 'minecraft:overworld', 50, 64, 50,
                        'INTERACT_BLOCK_ATTEMPT', 0, 'historical fixture', 'OBSERVED')
                """)) {
            statement.setString(1, table);
            statement.setString(2, sourceKey);
            statement.setLong(3, timestamp);
            statement.executeUpdate();
        }
    }

    private void observation(String source, long timestamp, String action, long fingerprint, int amount)
            throws Exception {
        observationWithRaw(source, timestamp, action, fingerprint, amount, null);
    }

    private void observationWithRaw(String source, long timestamp, String action, long fingerprint, int amount,
                                    byte[] rawData) throws Exception {
        insertObservation(source, timestamp, action, fingerprint, amount, playerNode, groundNode, rawData);
    }

    private void observationFromGround(String source, long timestamp, String action, long fingerprint, int amount)
            throws Exception {
        insertObservation(source, timestamp, action, fingerprint, amount, groundNode, playerNode, null);
    }

    private void insertObservation(String source, long timestamp, String action, long fingerprint, int amount,
                                   long origin, long destination, byte[] rawData) throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_observations
                    (source_type, source_event_id, timestamp_ms, node_id, target_node_id,
                     fingerprint_id, action_type, amount, raw_data)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, source);
            statement.setLong(2, timestamp);
            statement.setLong(3, timestamp);
            statement.setLong(4, origin);
            statement.setLong(5, destination);
            statement.setLong(6, fingerprint);
            statement.setString(7, action);
            statement.setInt(8, amount);
            if (rawData == null) {
                statement.setNull(9, java.sql.Types.BLOB);
            } else {
                statement.setBytes(9, rawData);
            }
            statement.executeUpdate();
        }
    }

    private void transformation(String type, long timestamp) throws Exception {
        transformation(type, timestamp, playerNode);
    }

    private void transformation(String type, long timestamp, long actorNode) throws Exception {
        try (PreparedStatement statement = conn.prepareStatement("""
                INSERT INTO ig_item_transformations
                    (transformation_type, player_node_id, source_fingerprint_id,
                     result_fingerprint_id, quantity, timestamp_ms, details)
                VALUES (?, ?, ?, ?, 1, ?, 'fixture')
                """)) {
            statement.setString(1, type);
            statement.setLong(2, actorNode);
            statement.setLong(3, stoneFingerprint);
            statement.setLong(4, resultFingerprint);
            statement.setLong(5, timestamp);
            statement.executeUpdate();
        }
    }
}
