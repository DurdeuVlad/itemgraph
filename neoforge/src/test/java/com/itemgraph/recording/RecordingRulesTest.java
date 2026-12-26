package com.itemgraph.recording;

import com.itemgraph.audit.EventTaxonomy;
import com.itemgraph.audit.TransformationEvidence;
import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.ingest.InternalObservationService.InternalAuditEvent;
import com.itemgraph.ingest.InternalObservationService.InternalObservation;
import com.itemgraph.ingest.InternalObservationService.InternalTransformation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingRulesTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String ALICE = "10920508-d5d8-3eed-93d2-92f193afe7d7";
    private final InternalObservationService recorder = InternalObservationService.getInstance();

    @BeforeEach
    @AfterEach
    void recordEverything() {
        recorder.clear();
        recorder.configureRecording(RecordingRules.EVERYTHING);
    }

    @Test
    void theDefaultsRecordEverything() {
        Map<String, Object> defaults = new HashMap<>();
        ItemGraphSettings.all().forEach(setting -> defaults.put(setting.key(), setting.defaultValue()));

        assertSame(RecordingRules.EVERYTHING, RecordingRules.of(defaults));
        assertEquals("", RecordingRules.EVERYTHING.describe());
    }

    @Test
    void eachSwitchLeavesOutItsOwnEventsAndNothingElse() {
        Map<String, Set<String>> examples = Map.of(
                "chat", Set.of("CHAT_MESSAGE"),
                "commands", Set.of("COMMAND_ATTEMPT"),
                "sessions", Set.of("PLAYER_JOIN", "PLAYER_QUIT"),
                "blocks", Set.of("PLACE_BLOCK", "BREAK_BLOCK", "INTERACT_BLOCK_ATTEMPT", "CREATIVE_BLOCK_RESULT"),
                "entities", Set.of("INTERACT_ENTITY", "KILL_ENTITY", "ENTITY_KILL", "THROW_ITEM", "PROJECTILE_IMPACT"),
                "world_changes", Set.of("EXPLOSION_BLOCK_CHANGE", "PISTON_BLOCK_MOVE", "FLUID_BLOCK_CHANGE"),
                "automation", Set.of("o:HOPPER_INSERT", "o:DROPPER_DROP", "o:CAPABILITY_EXTRACT", "o:TRANSFER_ITEM"),
                "crafting", Set.of("t:TRADE", "t:LOOT_GENERATION", "t:ANVIL_RENAME", "CRAFT_OUTPUT_UNRESOLVED", "TRANSFORMATION_UNRESOLVED"),
                // Changes what is remembered about a moved item, never which movements are recorded.
                "item_contents", Set.of());
        Set<String> never = Set.of("CONTAINER_BREAK_COMPLETED", "ADMIN_ITEM_COMMAND_EFFECT", "CREATIVE_SLOT_EFFECT",
                "ITEM_ENTITY_SPAWN", "ITEM_ENTITY_DESPAWN", "o:ADD_ITEM", "o:REMOVE_ITEM", "o:DROP_ITEM", "o:PICKUP_ITEM",
                "o:THROW_ITEM", "o:DEATH_DROP", "o:ADD_ITEM_ENDER", "o:ADMIN_ITEM_CREATE", "o:CREATIVE_ITEM_CREATE",
                "t:ADMIN_ITEM_TRANSFORM");
        Set<String> seen = new TreeSet<>();
        for (String kind : RecordingRules.KINDS) {
            Set<String> leftOut = leftOutTypes(RecordingRules.of(Map.of("record." + kind, false)));
            assertTrue(leftOut.containsAll(examples.get(kind)), kind + " " + leftOut);
            assertTrue(leftOut.stream().noneMatch(never::contains), kind + " " + leftOut);
            assertTrue(leftOut.stream().allMatch(seen::add), kind + " shares an event with another switch: " + leftOut);
        }
    }

    private static Set<String> leftOutTypes(RecordingRules rules) {
        return EventTaxonomy.definitions().stream().filter(type -> !switch (type.surface()) {
            case AUDIT_EVENT -> rules.keeps(event(type.id(), "Alice", OVERWORLD, "minecraft:stone", "text"));
            case ITEM_OBSERVATION -> rules.keeps(moved(type.id(), "Alice", OVERWORLD, "minecraft:stone"));
            case TRANSFORMATION -> rules.keeps(made(type.id(), "minecraft:stone", "minecraft:stick"));
        }).map(type -> switch (type.surface()) {
            case AUDIT_EVENT -> "";
            case ITEM_OBSERVATION -> "o:";
            case TRANSFORMATION -> "t:";
        } + type.id()).collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void excludedIdsMatchExactlyOrByPatternInTheirOwnList() {
        RecordingRules rules = exclude("items", "minecraft:cobblestone", "create:*", "*_carpet");

        assertFalse(rules.keeps(moved("DROP_ITEM", "Alice", OVERWORLD, "minecraft:cobblestone")));
        assertFalse(rules.keeps(moved("ADD_ITEM", "Alice", OVERWORLD, "create:cogwheel")));
        assertFalse(rules.keeps(moved("HOPPER_INSERT", null, OVERWORLD, "somemod:red_carpet")));
        assertTrue(rules.keeps(moved("DROP_ITEM", "Alice", OVERWORLD, "minecraft:cobblestone_wall")));
        assertTrue(rules.keeps(event("BREAK_BLOCK", "Alice", OVERWORLD, "minecraft:cobblestone", null)));
        assertFalse(rules.keeps(event("ITEM_ENTITY_SPAWN", null, OVERWORLD, "minecraft:cobblestone", null)));

        RecordingRules blocks = exclude("blocks", "minecraft:cobblestone");
        assertFalse(blocks.keeps(event("BREAK_BLOCK", "Alice", OVERWORLD, "minecraft:cobblestone", null)));
        assertFalse(blocks.keeps(event("PISTON_BLOCK_MOVE", null, OVERWORLD, "minecraft:cobblestone", null)));
        assertTrue(blocks.keeps(moved("DROP_ITEM", "Alice", OVERWORLD, "minecraft:cobblestone")));
        assertTrue(exclude("blocks", "minecraft:chest").keeps(
                event("CONTAINER_BREAK_COMPLETED", "Alice", OVERWORLD, "minecraft:chest", null)));

        RecordingRules mobs = exclude("entities", "minecraft:zombie");
        assertFalse(mobs.keeps(event("KILL_ENTITY", "Alice", OVERWORLD, "minecraft:zombie", null)));
        assertTrue(mobs.keeps(event("KILL_ENTITY", "Alice", OVERWORLD, "minecraft:cow", null)));
    }

    @Test
    void excludedCommandsMatchTheirFirstWord() {
        RecordingRules rules = exclude("commands", "login", "msg");

        assertFalse(rules.keeps(event("COMMAND_ATTEMPT", "Alice", OVERWORLD, null, "login hunter2")));
        assertFalse(rules.keeps(event("COMMAND_ATTEMPT", "Alice", OVERWORLD, null, "/Login hunter2")));
        assertTrue(rules.keeps(event("COMMAND_ATTEMPT", "Alice", OVERWORLD, null, "loginfo")));
        assertTrue(rules.keeps(event("COMMAND_ATTEMPT", "Alice", OVERWORLD, null, "say login")));
        assertTrue(rules.keeps(event("CHAT_MESSAGE", "Alice", OVERWORLD, null, "login")));
    }

    @Test
    void excludedPlayersAndWorldsLeaveOutEverythingExceptItemsMadeByCommands() {
        RecordingRules bots = exclude("players", "alice", "fake_*");
        assertFalse(bots.keeps(moved("DROP_ITEM", "Alice", OVERWORLD, "minecraft:stone")));
        assertFalse(bots.keeps(event("CHAT_MESSAGE", "Fake_7", OVERWORLD, null, "hi")));
        assertTrue(bots.keeps(moved("DROP_ITEM", "Bob", OVERWORLD, "minecraft:stone")));
        assertTrue(bots.keeps(moved("ADMIN_ITEM_CREATE", "Alice", OVERWORLD, "minecraft:stone")));
        assertTrue(bots.keeps(moved("CREATIVE_ITEM_CREATE", "Alice", OVERWORLD, "minecraft:stone")));
        assertTrue(bots.keeps(event("ADMIN_ITEM_COMMAND_EFFECT", "Alice", OVERWORLD, "minecraft:stone", null)));
        assertFalse(exclude("players", ALICE.toUpperCase()).keeps(moved("DROP_ITEM", "Renamed", OVERWORLD, "minecraft:stone")));

        RecordingRules end = exclude("worlds", "minecraft:the_end");
        assertFalse(end.keeps(moved("CREATIVE_ITEM_CREATE", "Alice", "minecraft:the_end", "minecraft:stone")));
        assertFalse(end.keeps(event("CONTAINER_BREAK_COMPLETED", "Alice", "minecraft:the_end", "minecraft:chest", null)));
        assertTrue(end.keeps(moved("ADMIN_ITEM_CREATE", "Alice", "minecraft:the_end", "minecraft:stone")));
        assertTrue(end.keeps(event("CHAT_MESSAGE", "Alice", OVERWORLD, null, "hi")));
    }

    @Test
    void craftingFollowsTheMadeItem() {
        RecordingRules rules = exclude("items", "minecraft:stick");

        assertFalse(rules.keeps(made("TRADE", "minecraft:oak_planks", "minecraft:stick")));
        assertTrue(rules.keeps(made("TRADE", "minecraft:stick", "minecraft:torch")));
        assertFalse(rules.keeps(made("TRADE", "minecraft:stick", TransformationEvidence.NON_ITEM_ENDPOINT.itemId())));
    }

    @Test
    void theRecorderTreatsLeftOutEvidenceAsAcceptedAndCountsIt() {
        recorder.configureTransferMerging(60);
        recorder.configureRecording(exclude("items", "minecraft:stone"));
        InternalObservation stone = moved("REMOVE_ITEM", "Alice", OVERWORLD, "minecraft:stone");
        InternalObservation bread = moved("REMOVE_ITEM", "Alice", OVERWORLD, "minecraft:bread");

        assertTrue(recorder.submit(stone));
        assertTrue(recorder.submitNativeCapture(stone));
        assertTrue(recorder.mergeRoutineTransfer(stone));
        assertTrue(recorder.submitTransformation(made("TRADE", "minecraft:bread", "minecraft:stone")));
        assertTrue(recorder.submitAuditEvent(event("ITEM_ENTITY_SPAWN", null, OVERWORLD, "minecraft:stone", null)));
        assertEquals(0, recorder.getQueueSize());
        assertEquals(5, recorder.getTotalLeftOut());
        assertEquals(0, recorder.getTotalDropped());

        assertTrue(recorder.submitAll(List.of(stone, bread)));
        assertEquals(1, recorder.getObservationQueueSize());
        assertTrue(recorder.submitEvidenceBatch(List.of(stone, bread),
                List.of(event("CONTAINER_BREAK_COMPLETED", "Alice", OVERWORLD, "minecraft:chest", null))));
        assertEquals(1, recorder.getAuditEventQueueSize());
        assertEquals(7, recorder.getTotalLeftOut());
    }

    @Test
    void transfersMergedBeforeAChangeAreStillStored() {
        recorder.configureTransferMerging(60);
        InternalObservation transfer = moved("HOPPER_INSERT", null, OVERWORLD, "minecraft:stone");
        assertFalse(recorder.mergeRoutineTransfer(transfer), "the first one is stored at once by its caller");
        assertTrue(recorder.mergeRoutineTransfer(transfer));

        recorder.configureRecording(RecordingRules.of(Map.of("record.automation", false)));

        assertEquals(1, recorder.getObservationQueueSize());
        assertEquals(0, recorder.getTotalLeftOut());
    }

    @Test
    void entriesAreCleanedAndNonsenseIsRefused() {
        assertEquals("minecraft:stone", RecordingRules.cleanIdOrTag(" Stone "));
        assertEquals("#minecraft:planks", RecordingRules.cleanIdOrTag("#planks"));
        assertEquals("*_carpet", RecordingRules.cleanId("*_carpet"));
        assertEquals("minecraft:diamond_*", RecordingRules.cleanId("diamond_*"));
        assertEquals("login", RecordingRules.cleanCommand("/Login"));
        List<String> bad = new ArrayList<>(List.of("two words", "a:b:c", "stone!", "#a*"));
        bad.forEach(text -> assertThrows(IllegalArgumentException.class, () -> RecordingRules.cleanIdOrTag(text), text));
        assertThrows(IllegalArgumentException.class, () -> RecordingRules.cleanCommand("login secret"));
        assertEquals("off: chat; exclude.items: a:a, b:b", RecordingRules.of(Map.of("record.chat", false,
                "exclude.items", List.of("b:b", "a:a"))).describe());
    }

    private static RecordingRules exclude(String list, String... entries) {
        return RecordingRules.of(Map.of("exclude." + list, List.of(entries)));
    }

    private static InternalObservation moved(String action, String player, String world, String item) {
        return new InternalObservation(1_000, action, player == null ? null : ALICE, player, world, 1, 2, 3,
                world, 4.0, 5.0, 6.0, "CONTAINER", item(item), 1, null);
    }

    private static InternalAuditEvent event(String type, String player, String world, String subject, String detail) {
        return new InternalAuditEvent(1_000, type, player == null ? null : ALICE, player, world, 1, 2, 3, subject, detail, null);
    }

    private static InternalTransformation made(String type, String from, String to) {
        return new InternalTransformation(1_000, type, ALICE, "Alice", OVERWORLD, 1, 2, 3, item(from), item(to), 1, "{}");
    }

    private static CanonicalItem item(String id) {
        return new CanonicalItem(id, "hash-of-" + id, null, null, null);
    }
}
