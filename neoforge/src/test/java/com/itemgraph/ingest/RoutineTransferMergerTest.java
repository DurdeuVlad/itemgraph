package com.itemgraph.ingest;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.ingest.InternalObservationService.InternalObservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutineTransferMergerTest {
    private static final CanonicalItem IRON = new CanonicalItem("minecraft:iron_ingot", "fp-iron", null, null, null);
    private final RoutineTransferMerger merger = new RoutineTransferMerger();

    @BeforeEach
    void configure() {
        merger.configure(60);
    }

    private static InternalObservation transfer(long time, String action, double x, int amount) {
        return new InternalObservation(time, action, "uuid", "name", "minecraft:overworld", x, 64, 0,
                "minecraft:overworld", x, 64.0, 0.0, "CONTAINER", IRON.itemId(),
                "{\"capture\":\"test\"}".getBytes(StandardCharsets.UTF_8), IRON, amount, null, null);
    }

    @Test
    void theFirstTransferIsStoredAtOnceAndRepeatsBecomeOneExactTotal() {
        assertFalse(merger.merge(transfer(1_000, "HOPPER_INSERT", 0, 1)));
        assertTrue(merger.merge(transfer(1_400, "HOPPER_INSERT", 0, 1)));
        assertTrue(merger.merge(transfer(1_800, "HOPPER_INSERT", 0, 3)));
        assertEquals(List.of(), merger.drain(60_999, false));

        List<InternalObservation> summaries = merger.drain(61_000, false);
        assertEquals(1, summaries.size());
        InternalObservation summary = summaries.getFirst();
        assertEquals(4, summary.amount());
        assertEquals(1_400, summary.timestampMs());
        assertEquals(1_800L, summary.timestampEndMs());
        assertEquals("{\"capture\":\"merged_transfers\",\"transfers\":2,\"source\":{\"capture\":\"test\"}}",
                new String(summary.rawData(), StandardCharsets.UTF_8));
    }

    @Test
    void directionsAndContainersNeverShareATotal() {
        assertFalse(merger.merge(transfer(0, "HOPPER_INSERT", 0, 1)));
        assertFalse(merger.merge(transfer(0, "HOPPER_EXTRACT", 0, 1)));
        assertFalse(merger.merge(transfer(0, "HOPPER_INSERT", 1, 1)));
    }

    @Test
    void aSingleRepeatKeepsItsOriginalEvidence() {
        merger.merge(transfer(0, "HOPPER_INSERT", 0, 1));
        InternalObservation repeat = transfer(500, "HOPPER_INSERT", 0, 2);
        merger.merge(repeat);
        assertEquals(List.of(repeat), merger.drain(60_000, false));
        assertNull(repeat.timestampEndMs());
    }

    @Test
    void idleStreamsAreForgottenAndShutdownDrainsOpenWindows() {
        merger.merge(transfer(0, "HOPPER_INSERT", 0, 1));
        assertEquals(List.of(), merger.drain(60_000, false));
        assertEquals(0, merger.streamCount(), "an idle stream must not be retained");

        merger.merge(transfer(70_000, "HOPPER_INSERT", 0, 1));
        merger.merge(transfer(70_400, "HOPPER_INSERT", 0, 1));
        assertEquals(1, merger.drain(70_500, true).size());
        assertEquals(0, merger.streamCount());
    }

    @Test
    void theStreamCountIsBoundedAndTotalsNeverOverflow() {
        for (int x = 0; x <= RoutineTransferMerger.MAX_STREAMS; x++) {
            assertFalse(merger.merge(transfer(0, "HOPPER_INSERT", x, 1)));
        }
        assertEquals(RoutineTransferMerger.MAX_STREAMS, merger.streamCount());
        assertTrue(merger.merge(transfer(1, "HOPPER_INSERT", 0, Integer.MAX_VALUE)));
        assertFalse(merger.merge(transfer(2, "HOPPER_INSERT", 0, 1)), "store it alone instead of overflowing");
    }

    @Test
    void zeroSecondsStoresEveryTransfer() {
        merger.configure(0);
        assertFalse(merger.merge(transfer(0, "HOPPER_INSERT", 0, 1)));
        assertFalse(merger.merge(transfer(1, "HOPPER_INSERT", 0, 1)));
        assertEquals(0, merger.streamCount());
    }
}
