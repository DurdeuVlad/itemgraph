package com.itemgraph.query;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An item inside a shulker box is found through every movement of the box. */
class ItemContentQueriesTest extends QueryTestBase {
    private final TraceQueryService traces = new TraceQueryService();
    private long diamond;
    private long box;
    private long player;
    private long pickup;

    @BeforeEach
    void carryABoxWithDiamonds() throws Exception {
        diamond = insertFingerprint("minecraft:diamond", "diamond");
        box = insertFingerprint("minecraft:red_shulker_box", "box");
        player = insertPlayerNode("Alice");
        long ground = insertGroundNode(10, 64, 10);
        pickup = insertObservation(now - 3_000, ground, player, box, "PICKUP_ITEM", 1);
        hold(box, diamond, 64);
    }

    private void hold(long holder, long content, int amount) throws Exception {
        try (var statement = conn.prepareStatement("INSERT INTO ig_fingerprint_contents VALUES (?, ?, ?)")) {
            statement.setLong(1, holder);
            statement.setLong(2, content);
            statement.setInt(3, amount);
            statement.executeUpdate();
        }
    }

    @Test
    void theTrailOfTheItemIncludesTheBoxItWasIn() throws Exception {
        long chest = insertContainerNode(1, 64, 1);
        insertObservation(now - 5_000, chest, player, diamond, "REMOVE_ITEM", 3);
        insertEdge(player, player, box, 2, now - 2_000, now - 1_000, 0.9, "test");

        TraceResult trail = traces.trace(conn, diamond, 20, QueryWindow.unbounded());

        assertEquals(List.of(3, 64, 128), trail.hops().stream().map(TraceHop::amount).toList());
        TraceHop direct = trail.hops().get(0);
        assertNull(direct.containedIn());
        TraceHop inside = trail.hops().get(1);
        assertEquals(pickup, inside.refId());
        assertEquals("minecraft:diamond", inside.item().itemId());
        assertEquals("minecraft:red_shulker_box", inside.containedIn().itemId());
        assertTrue(inside.detail().endsWith("[inside fingerprint#" + box + " minecraft:red_shulker_box]"), inside.detail());
        assertEquals(TraceHop.Kind.INFERRED, trail.hops().get(2).kind());
    }

    @Test
    void theTrailOfTheBoxSaysWhatIsInsideAndDoesNotBecomeATrailOfTheItem() throws Exception {
        TraceResult trail = traces.trace(conn, box, 20, QueryWindow.unbounded());

        assertEquals(1, trail.hops().size());
        assertEquals(1, trail.hops().get(0).amount());
        assertEquals("64x diamond", trail.fingerprint().contents());
        assertEquals("minecraft:red_shulker_box holding 64x diamond", trail.fingerprint().describe());
    }

    @Test
    void theNewestMovementsAreKeptAcrossBoxAndItem() throws Exception {
        for (int i = 0; i < 10; i++) {
            insertObservation(now - 1_000 + i, player, player, i % 2 == 0 ? box : diamond, "DROP_ITEM", 1);
        }
        TraceResult trail = traces.trace(conn, diamond, 4, QueryWindow.unbounded());
        assertTrue(trail.truncated());
        assertEquals(List.of(64, 1, 64, 1), trail.hops().stream().map(TraceHop::amount).toList());

        TracePage first = traces.traceItemPage(conn, "id:" + diamond, 6, QueryWindow.unbounded(), null);
        assertEquals(6, first.hops().size());
        assertTrue(first.hasNext());
    }

    @Test
    void aLongListOfContentsShowsNamedItemsFirstAndCountsTheRest() throws Exception {
        hold(box, insertFingerprint("minecraft:netherite_axe", "axe", "Old Reliable"), 1);
        hold(box, insertFingerprint("minecraft:dirt", "dirt"), 128);
        hold(box, insertFingerprint("minecraft:stick", "stick"), 2);
        assertEquals("1x 'Old Reliable', 128x dirt, 64x diamond, +1 more",
                ItemContentQueries.describe(conn, List.of(box, diamond)).get(box));
        assertEquals(1, ItemContentQueries.describe(conn, List.of(box, diamond)).size());
    }

    @Test
    void aLookupForTheItemFindsTheBox() throws Exception {
        var service = new UnifiedEvidenceQueryService();
        for (String filter : List.of("include.diamond radius.32", "item.minecraft:diamond radius.32",
                "include.red_shulker_box radius.32")) {
            var rows = service.findFiltered(conn, AuditLookupFilters.parse(filter, now), "minecraft:overworld",
                    10, 64, 10, 20, 0);
            assertEquals(1, rows.size(), filter);
            assertEquals("minecraft:red_shulker_box", rows.get(0).subjectId());
            assertTrue(rows.get(0).detail().endsWith(" holding=[64x diamond]"), rows.get(0).detail());
        }
        assertTrue(service.findFiltered(conn, AuditLookupFilters.parse("include.emerald radius.32", now),
                "minecraft:overworld", 10, 64, 10, 20, 0).isEmpty());
        assertEquals(1, service.findFiltered(conn, AuditLookupFilters.parse("exclude.diamond radius.32", now),
                "minecraft:overworld", 10, 64, 10, 20, 0).size(), "leaving out diamonds must not hide a box");
    }

    @Test
    void aMetadataFilterLooksInsideOnlyWhereTheAnswerIsCertain() throws Exception {
        var service = new UnifiedEvidenceQueryService();
        var filter = AuditLookupFilters.parse("name.\"Old Reliable\" radius.32", now);
        conn.createStatement().executeUpdate("UPDATE ig_item_fingerprints SET component_index_state = 'COMPLETE'");
        assertTrue(service.findFiltered(conn, filter, "minecraft:overworld", 10, 64, 10, 20, 0).isEmpty());

        long unknown = insertFingerprint("minecraft:netherite_axe", "axe", "Old Reliable");
        hold(box, unknown, 1);
        assertTrue(service.findFiltered(conn, filter, "minecraft:overworld", 10, 64, 10, 20, 0).isEmpty(),
                "an item without a complete index never counts as a match inside a box");
    }

    @Test
    void lootWithoutTheNamedItemIsNoPossibleMatch() throws Exception {
        long nothing = insertFingerprint("itemgraph:non_item_endpoint", "none");
        try (var statement = conn.prepareStatement("""
                INSERT INTO ig_item_transformations (transformation_type, player_node_id, source_fingerprint_id,
                    result_fingerprint_id, quantity, timestamp_ms, event_level_id, event_x, event_y, event_z)
                VALUES ('LOOT_GENERATION', ?, ?, ?, 1, ?, 'minecraft:overworld', 0, 0, 0)""")) {
            statement.setLong(1, player);
            statement.setLong(2, nothing);
            statement.setLong(3, box);
            statement.setLong(4, now - 500);
            statement.executeUpdate();
        }
        conn.createStatement().executeUpdate("UPDATE ig_item_fingerprints SET component_index_state = 'COMPLETE' "
                + "WHERE item_id LIKE 'minecraft:%'");
        assertEquals(List.of(), new UnifiedEvidenceQueryService().findFiltered(conn,
                AuditLookupFilters.parse("name.\"Old Reliable\" state.observed radius.32 action.loot_generation", now),
                "minecraft:overworld", 0, 0, 0, 20, 0));
        assertEquals(1, new UnifiedEvidenceQueryService().findFiltered(conn,
                AuditLookupFilters.parse("item.minecraft:red_shulker_box radius.32 action.loot_generation", now),
                "minecraft:overworld", 0, 0, 0, 20, 0).size());
    }

    @Test
    void anEventSaysWhatTheMovedItemHeld() throws Exception {
        var event = new EventQueryService().findObservation(conn, pickup).orElseThrow();
        assertEquals("64x diamond", event.fingerprint().contents());
    }
}
