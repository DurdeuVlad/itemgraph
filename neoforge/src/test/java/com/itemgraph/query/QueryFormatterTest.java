package com.itemgraph.query;

import com.itemgraph.audit.AuditReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QueryFormatterTest {

    @Test
    void localizedObservationKeepsForensicValuesAndChangesOnlyAuthoredLabels() {
        NodeRef origin = new NodeRef(1, "PLAYER", "Alice", "minecraft:overworld", null, null, null);
        FingerprintRef fp = new FingerprintRef(1, "minecraft:diamond_sword", "Excalibur", "hash123");
        ObservationDetail obs = new ObservationDetail(
                42L, "GRIEFLOGGER", 999L, 1_000_000L, origin, null, fp,
                "DROP_ITEM", 4, null, null, null);

        com.itemgraph.i18n.ItemGraphLanguage.setLocale("nl_nl");
        List<String> nl = QueryFormatter.formatEvent(obs);
        assertTrue(nl.stream().anyMatch(line -> line.contains("tijd:") && line.contains("1970-01-01 00:16:40 UTC")));
        assertTrue(nl.stream().anyMatch(line -> line.contains("DROP_ITEM") && line.contains("4x")));
        assertTrue(nl.stream().anyMatch(line -> line.contains("minecraft:diamond_sword") && line.contains("Excalibur")));

        com.itemgraph.i18n.ItemGraphLanguage.setLocale("zh_tw");
        List<String> zh = QueryFormatter.formatEvent(obs);
        assertTrue(zh.stream().anyMatch(line -> line.contains("時間：") && line.contains("1970-01-01 00:16:40 UTC")));
        assertTrue(zh.stream().anyMatch(line -> line.contains("DROP_ITEM") && line.contains("4x")));
        assertTrue(zh.stream().anyMatch(line -> line.contains("minecraft:diamond_sword") && line.contains("Excalibur")));
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("en_us");
    }

    @Test
    void testFormatTime() {
        assertEquals("1970-01-01 00:00:00 UTC", QueryFormatter.formatTime(0L));
        assertEquals("2023-11-14 22:13:20 UTC", QueryFormatter.formatTime(1_700_000_000_000L));
    }

    @Test
    void unresolvedContainerBreakWithoutPlayerIdentityRendersActorUnavailable() {
        AuditEventDetail missingActor = new AuditEventDetail(1, "CONTAINER_BREAK_UNRESOLVED", 1_700_000_000_000L,
                null, null, "minecraft:overworld", 1, 64, 2, "minecraft:chest", "reason=CONTAINER_BREAK_ACTOR_UNAVAILABLE");
        AuditEventDetail knownActor = new AuditEventDetail(2, "CONTAINER_BREAK_UNRESOLVED", 1_700_000_000_001L,
                "player-uuid", "Admin", "minecraft:overworld", 1, 64, 2, "minecraft:chest", "reason=CONTAINER_OBSERVATION_QUEUE_REJECTED");

        String formatted = String.join("\n", QueryFormatter.formatAuditEvents(List.of(missingActor, knownActor), "all"));

        assertTrue(formatted.contains("actor=(actor unavailable)"), formatted);
        assertTrue(formatted.contains("actor=Admin"), formatted);
        assertFalse(formatted.contains("actor=(unknown player)"), formatted);

        UnifiedEvidenceDetail unified = new UnifiedEvidenceDetail("AUDIT", "audit#1", 1_700_000_000_000L,
                "minecraft:overworld", 1d, 64d, 2d, null, "CONTAINER_BREAK_UNRESOLVED", 0,
                "minecraft:chest", "reason=CONTAINER_BREAK_ACTOR_UNAVAILABLE", "UNRESOLVED");
        String unifiedFormatted = String.join("\n", QueryFormatter.formatUnifiedEvidence(List.of(unified), "all"));
        assertTrue(unifiedFormatted.contains("actor=(actor unavailable)"), unifiedFormatted);
    }

    @Test
    void worldAndEntityCausesRenderTheirTypedActorInsteadOfAnUnknownPlayer() {
        String entityId = "ca09b379-5162-4b1c-bdd3-9442fe5ef109";
        AuditEventDetail enderman = new AuditEventDetail(3, "ENDERMAN_BLOCK_MOVE", 1_700_000_000_002L,
                null, null, "minecraft:overworld", 1, 64, 2, "minecraft:dirt",
                "{\"actor\":{\"kind\":\"ENTITY\",\"entity_type\":\"minecraft:enderman\","
                        + "\"entity_uuid\":\"" + entityId + "\"},\"owner_provenance\":{\"status\":\"NOT_APPLICABLE\"}}");
        AuditEventDetail fire = new AuditEventDetail(4, "FIRE_BLOCK_CHANGE", 1_700_000_000_003L,
                null, null, "minecraft:overworld", 1, 64, 2, "minecraft:oak_log", "{}");

        String formatted = String.join("\n", QueryFormatter.formatAuditEvents(List.of(enderman, fire), "all"));

        assertTrue(formatted.contains("actor=entity:minecraft:enderman id=" + entityId), formatted);
        assertTrue(formatted.contains("actor=world/environment"), formatted);
        assertFalse(formatted.contains("(unknown player)"), formatted);
    }

    @Test
    void unresolvedAuditEventsUseTheirTaxonomyEvidenceLabel() {
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("en_us");
        AuditEventDetail event = new AuditEventDetail(3, "CRAFT_OUTPUT_UNRESOLVED", 1_700_000_000_000L,
                "player-uuid", "Admin", "minecraft:overworld", 1, 64, 2,
                "minecraft:diamond", "reason=TRANSFORMATION_INPUTS_NOT_OBSERVED");

        String formatted = String.join("\n", QueryFormatter.formatAuditEvents(List.of(event), "all"));

        assertTrue(formatted.contains("[UNRESOLVED] audit#3 CRAFT_OUTPUT_UNRESOLVED"), formatted);
        assertFalse(formatted.contains("[OBSERVED] audit#3"), formatted);
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("en_us");
    }

    @Test
    void testFormatDuration() {
        assertEquals("0ms", QueryFormatter.formatDuration(0));
        assertEquals("999ms", QueryFormatter.formatDuration(999));
        assertEquals("1s", QueryFormatter.formatDuration(1000));
        assertEquals("59s", QueryFormatter.formatDuration(59_000));
        assertEquals("1m0s", QueryFormatter.formatDuration(60_000));
        assertEquals("2m35s", QueryFormatter.formatDuration(155_000));
        assertEquals("1h0m", QueryFormatter.formatDuration(3_600_000));
        assertEquals("2h30m", QueryFormatter.formatDuration(9_000_000));

        // Negative duration branch
        assertEquals("-5s", QueryFormatter.formatDuration(-5000));
        assertEquals("-1m30s", QueryFormatter.formatDuration(-90_000));
    }

    @Test
    void testFormatConfidence() {
        assertEquals("0.9990", QueryFormatter.formatConfidence(0.999));
        assertEquals("0.5000", QueryFormatter.formatConfidence(0.5));
        assertEquals("1.0000", QueryFormatter.formatConfidence(1.0));
        assertEquals("0.0000", QueryFormatter.formatConfidence(0.0));
        assertEquals("0.1235", QueryFormatter.formatConfidence(0.123456)); // Rounded to 4 decimals
    }

    @Test
    void testFormatEventFullDetail() {
        NodeRef origin = new NodeRef(1, "PLAYER", "Alice", "minecraft:overworld", null, null, null);
        NodeRef dest = new NodeRef(2, "GROUND", null, "minecraft:overworld", 10.0, 64.0, 20.0);
        FingerprintRef fp = new FingerprintRef(1, "minecraft:diamond_sword", "Excalibur", "hash123");

        ObservationDetail obs = new ObservationDetail(
                42L, "GRIEFLOGGER", 999L, 1_000_000L, origin, dest, fp,
                "DROP_ITEM", 1, 2_000_000L, "CORRELATED", "uuid-item-1"
        );

        List<String> lines = QueryFormatter.formatEvent(obs);
        assertNotNull(lines);
        assertTrue(lines.get(0).contains("=== OBSERVATION #42 [OBSERVED] ==="));
        assertTrue(lines.stream().anyMatch(l -> l.contains("event#999")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("action:      DROP_ITEM")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Excalibur")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("entity UUID: uuid-item-1")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("correlated:  ") && !l.contains("not yet evaluated")));
    }

    @Test
    void testFormatEventUncorrelatedNoEntityUuid() {
        NodeRef origin = new NodeRef(1, "PLAYER", "Bob", "minecraft:overworld", null, null, null);
        FingerprintRef fp = new FingerprintRef(2, "minecraft:iron_ingot", null, "hash456");

        ObservationDetail obs = new ObservationDetail(
                10L, "ITEMGRAPH_INTERNAL", null, 1_000_000L, origin, null, fp,
                "EQUIP_ARMOR_STAND", 1, null, "PENDING", null
        );

        List<String> lines = QueryFormatter.formatEvent(obs);
        assertTrue(lines.stream().anyMatch(l -> l.contains("(no source event id)")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("destination: (none recorded)")));
        assertTrue(lines.stream().noneMatch(l -> l.contains("entity UUID:")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("not yet evaluated by the correlation engine")));
    }

    @Test
    void testEventNotFound() {
        String msg = QueryFormatter.eventNotFound(105L);
        assertEquals("[ItemGraph] There is no recorded observation #105. Trace and lookup results show the numbers.", msg);
    }

    @Test
    void testFormatExplainWithEvidenceAndTruncation() {
        NodeRef from = new NodeRef(1, "PLAYER", "Alice", "minecraft:overworld", null, null, null);
        NodeRef to = new NodeRef(2, "PLAYER", "Bob", "minecraft:overworld", null, null, null);
        FingerprintRef fp = new FingerprintRef(1, "minecraft:diamond", null, "hash1");

        ObservationDetail obs1 = new ObservationDetail(1L, "GRIEFLOGGER", 1L, 1000L, from, null, fp, "DROP_ITEM", 1, null, null, null);
        ObservationDetail obs2 = new ObservationDetail(2L, "GRIEFLOGGER", 2L, 2000L, null, to, fp, "PICKUP_ITEM", 1, null, null, null);

        EdgeExplanation edge = new EdgeExplanation(
                15L, from, to, fp, 1, 1000L, 2000L, 0.95,
                "Ground bridge match", 3000L, List.of(obs1, obs2), true
        );

        List<String> lines = QueryFormatter.formatExplain(edge);
        assertTrue(lines.get(0).contains("=== INFERRED EDGE #15 [INFERRED conf=0.9500] ==="));
        assertTrue(lines.stream().anyMatch(l -> l.contains("WARNING: this is a reconstruction")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("supporting evidence (2 observed rows):")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("observation #1")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("observation #2")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("evidence listing truncated at " + QueryLimits.MAX_EVIDENCE_ROWS + " rows")));
    }

    @Test
    void testFormatExplainNoEvidence() {
        NodeRef from = new NodeRef(1, "PLAYER", "Alice", "minecraft:overworld", null, null, null);
        NodeRef to = new NodeRef(2, "PLAYER", "Bob", "minecraft:overworld", null, null, null);
        FingerprintRef fp = new FingerprintRef(1, "minecraft:diamond", null, "hash1");

        EdgeExplanation edge = new EdgeExplanation(
                20L, from, to, fp, 1, 1000L, 2000L, 0.50,
                null, 3000L, List.of(), false
        );

        List<String> lines = QueryFormatter.formatExplain(edge);
        assertTrue(lines.stream().anyMatch(l -> l.contains("supporting evidence: NONE RECORDED")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("why:         (no explanation stored)")));
    }

    @Test
    void testExplainNotFound() {
        String msg = QueryFormatter.explainNotFound(404L);
        assertEquals("[ItemGraph] There is no inferred edge #404. Click an inferred line of a trace to open its explanation.", msg);
    }

    @Test
    void testFormatTraceEmpty() {
        QueryWindow window = QueryWindow.unbounded();
        TraceResult result = new TraceResult("item #1", null, List.of(), window, 50, 50, false);

        List<String> lines = QueryFormatter.formatTrace(result);
        assertTrue(lines.stream().anyMatch(l -> l.contains("No observed, inferred, ambiguous, or unresolved evidence recorded")));
    }

    @Test
    void emptyUnifiedLookupExplainsThatNoEvidenceMatchedTheFilters() {
        List<String> lines = QueryFormatter.formatUnifiedEvidence(List.of(),
                "action=break_block page=1 limit=10");

        assertEquals(2, lines.size());
        assertTrue(lines.get(0).contains("action=break_block page=1 limit=10"));
        assertEquals("[ItemGraph] No audit, item-flow, transformation, or imported evidence matched the requested filters.",
                lines.get(1));
    }

    @Test
    void sessionNetDeltaTraceHopShowsItsFullTimeInterval() {
        NodeRef container = new NodeRef(1, "CONTAINER", null, "minecraft:overworld", 10.0, 64.0, -20.0);
        NodeRef player = new NodeRef(2, "PLAYER", "Steve", "minecraft:overworld", null, null, null);
        TraceHop sessionDelta = new TraceHop(
                TraceHop.Kind.OBSERVED, 42L, container, player, 3,
                1_000L, 5_000L, null, "REMOVE_ITEM session net delta",
                new FingerprintRef(1, "minecraft:diamond", null, "hash1"));
        TraceResult result = new TraceResult("container at 10,64,-20", null,
                List.of(sessionDelta), QueryWindow.unbounded(), 50, 50, false);

        List<String> lines = QueryFormatter.formatTrace(result);

        assertTrue(lines.stream().anyMatch(line -> line.contains("session net delta")
                && line.contains("1970-01-01 00:00:01 UTC")
                && line.contains("1970-01-01 00:00:05 UTC")));
        assertTrue(lines.stream().anyMatch(line -> line.contains("net container deltas")
                && line.contains("intra-session order is unknown")));
    }

    @Test
    void queueOverflowRecoveryIsNotLabeledAsPlayerSessionNetDelta() {
        NodeRef unknown = NodeRef.missing(2);
        ObservationDetail observation = new ObservationDetail(
                9L, "ITEMGRAPH_INTERNAL", null, 1_000L, unknown, unknown,
                new FingerprintRef(1, "minecraft:diamond", null, "hash1"),
                "CAPABILITY_INSERT", 3, null, "PENDING", null,
                5_000L, "queue_overflow_recovery", null);

        List<String> lines = QueryFormatter.formatEvent(observation);
        String formatted = String.join("\n", lines);

        assertTrue(formatted.contains("time window:"));
        assertTrue(formatted.contains("coalesced capability transfers recovered after queue rejection"));
        assertFalse(formatted.contains("session net delta"));
    }

    @Test
    void testFormatTraceWithCappingAndTruncation() {
        QueryWindow window = QueryWindow.unbounded();
        NodeRef p1 = new NodeRef(1, "PLAYER", "Alice", "minecraft:overworld", null, null, null);
        NodeRef p2 = new NodeRef(2, "PLAYER", "Bob", "minecraft:overworld", null, null, null);
        FingerprintRef fp = new FingerprintRef(1, "minecraft:diamond", null, "hash1");

        TraceHop hopObs = new TraceHop(TraceHop.Kind.OBSERVED, 1L, p1, p2, 1, 1000L, 1000L, null, "DROP", fp);
        TraceHop transformation = new TraceHop(TraceHop.Kind.OBSERVED, 3L, p1, p2, 1,
                1500L, 1500L, null, "TRANSFORMATION CRAFTING", fp, TraceHop.Source.TRANSFORMATION);
        TraceHop hopInf = new TraceHop(TraceHop.Kind.INFERRED, 2L, p1, p2, 1, 2000L, 3000L, 0.9990, "UUID continuity", fp);

        TraceResult result = new TraceResult("item #1", fp, List.of(hopObs, transformation, hopInf), window, 50, 100, true);
        TraceHop unscored = new TraceHop(TraceHop.Kind.INFERRED, 4L, p1, p2, 1,
                2500L, 2500L, null, "missing confidence", fp, TraceHop.Source.INFERRED_EDGE);

        List<String> lines = QueryFormatter.formatTrace(result);
        assertTrue(lines.stream().anyMatch(l -> l.contains("(capped from 100)")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("[OBSERVED]")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("[INFERRED conf=0.9990]")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("2 observed, 1 inferred, 0 ambiguous, 0 unresolved result(s).")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("(transformation#3 TRANSFORMATION CRAFTING)")));
        assertTrue(QueryFormatter.formatHop(unscored).contains("[INFERRED conf=(not recorded)]"));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Use /ig event <id> only for observation# IDs")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("/ig gui item \"id:1\"")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Only the newest 50 steps")));
    }

    @Test
    void testFormatAuditHealthy() {
        AuditReport report = new AuditReport(true, 10, 5, 5, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
        List<String> lines = QueryFormatter.formatAudit(report);
        assertTrue(lines.stream().anyMatch(l -> l.contains("HEALTHY (ALL INVARIANTS SATISFIED)")));
        assertTrue(lines.stream().noneMatch(l -> l.contains("Violations:")));
    }

    @Test
    void testFormatAuditViolations() {
        AuditReport report = new AuditReport(false, 10, 5, 5, 0, 2, 0, 0, 0, 0, 0, 0,
                List.of("Conservation violation on obs#1: allocated 12 > capacity 10"));
        List<String> lines = QueryFormatter.formatAudit(report);
        assertTrue(lines.stream().anyMatch(l -> l.contains("VIOLATIONS DETECTED")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Conservation violations: 2")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Invalid edge allocations: 0")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Invalid edge timestamps: 0")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("Conservation violation on obs#1")));
    }

    @Test
    void supersededNativeAuditEventIsFormattedAsUnresolved() {
        AuditEventDetail event = new AuditEventDetail(4, "INTERACT_BLOCK", 1_000L,
                null, "Alex", "minecraft:overworld", 1, 64, 2, "minecraft:chest",
                "opened", 9L, "BLOCK_REMOVED_AT_TARGET");

        String output = String.join("\n", QueryFormatter.formatAuditEvents(List.of(event), "all"));

        assertTrue(output.contains("[UNRESOLVED] audit#4"));
        assertTrue(output.contains("reason=EVIDENCE_SUPERSEDED"));
        assertTrue(output.contains("superseded_by=audit#9"));
    }

    @Test
    void testMiscellaneousQueries() {
        assertEquals("[ItemGraph] Query failed: connection error", QueryFormatter.queryFailed("connection error"));
        assertEquals("[ItemGraph] There is no recorded item with number #99.", QueryFormatter.traceNoSuchFingerprint(99L));
        assertEquals("[ItemGraph] No recorded item matches 'sword'. Check the spelling, or use an item id such as minecraft:bread.", QueryFormatter.traceNoSuchFingerprint("sword"));
        assertEquals("[ItemGraph] No recorded history found for player Alice.", QueryFormatter.traceNoSuchTarget("player Alice"));

        FingerprintRef c1 = new FingerprintRef(1, "minecraft:diamond_sword", "Sword1", "h1");
        List<String> candidates = QueryFormatter.formatFingerprintCandidates("sword", List.of(c1));
        assertTrue(candidates.get(0).contains("Query 'sword' matched 1 item fingerprints:"));
        assertTrue(candidates.get(1).contains("#1: 'Sword1' (minecraft:diamond_sword) [hash=h1]"));
        assertTrue(candidates.get(2).contains("id:<id>"));

        List<String> nodes = QueryFormatter.formatNodeCandidates("player 'Alex'", List.of(
                new NodeRef(2, "PLAYER", "Alex", "minecraft:overworld", null, null, null),
                new NodeRef(3, "PLAYER", "Alex", "minecraft:the_nether", null, null, null)));
        assertTrue(nodes.get(0).contains("player 'Alex' matches multiple stored nodes"));
        assertTrue(nodes.get(1).contains("node#2"));
        assertTrue(nodes.get(2).contains("node#3"));
    }
}
