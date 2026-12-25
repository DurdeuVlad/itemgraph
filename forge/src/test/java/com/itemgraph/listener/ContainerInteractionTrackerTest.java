package com.itemgraph.listener;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.listener.ContainerInteractionTracker.ContainerKey;
import com.itemgraph.listener.ContainerInteractionTracker.InventoryTotals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link ContainerInteractionTracker} (0.2.0 — Issue 3).
 *
 * <p>The tracker is pure Java: container contents are supplied as
 * {@link InventoryTotals} snapshots by the listener, so session binding, baseline
 * diffing, capability-credit subtraction, and ambiguous attribution are all
 * exercised here without a Minecraft runtime.
 */
class ContainerInteractionTrackerTest {

    private static final ContainerKey KEY = new ContainerKey("minecraft:overworld", 10, 64, -20);
    private static final ContainerKey KEY_B = new ContainerKey("minecraft:overworld", 11, 64, -20);

    private static final CanonicalItem DIAMOND =
            new CanonicalItem("minecraft:diamond", "fp-diamond", null, null, null);
    private static final CanonicalItem IRON =
            new CanonicalItem("minecraft:iron_ingot", "fp-iron", null, null, null);

    private static final UUID STEVE = UUID.randomUUID();
    private static final UUID ALEX = UUID.randomUUID();

    /** A player whose own inventory does not explain any change. */
    private static final Supplier<InventoryTotals> NOTHING = () -> new InventoryTotals(Map.of(), Map.of());

    private ContainerInteractionTracker tracker;

    @BeforeEach
    void reset() {
        tracker = ContainerInteractionTracker.getInstance();
        tracker.clearAll();
        pendingObservations().clear();
    }

    private static InventoryTotals totals(Object... fpCounts) {
        Map<String, Long> counts = new HashMap<>();
        Map<String, CanonicalItem> exemplars = new HashMap<>();
        for (int i = 0; i < fpCounts.length; i += 2) {
            CanonicalItem item = (CanonicalItem) fpCounts[i];
            counts.put(item.fingerprintHash(), ((Number) fpCounts[i + 1]).longValue());
            exemplars.put(item.fingerprintHash(), item);
        }
        return new InventoryTotals(counts, exemplars);
    }

    /** One click of the player that leaves the container with these contents. */
    private void click(UUID player, AtomicReference<InventoryTotals> container, InventoryTotals after) {
        tracker.beginClick(player);
        container.set(after);
        tracker.endClick(player);
    }

    private static InventoryTotals empty() {
        return new InventoryTotals(Map.of(), Map.of());
    }

    // -------------------------------------------------------------------------
    // Sole-player attribution
    // -------------------------------------------------------------------------

    @Test
    void solePlayerDepositEmitsAddItem() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        click(STEVE, live, totals(DIAMOND, 13)); // player put 8 diamonds in
        tracker.closeSession(STEVE, 1, 64, 1);

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs, "a +8 residual must emit one observation");
        assertEquals("ADD_ITEM", obs.actionType());
        assertEquals(STEVE.toString(), obs.playerUuid());
        assertEquals("Steve", obs.playerName());
        assertEquals(8, obs.amount());
        assertEquals("CONTAINER", obs.targetType());
        assertEquals((double) KEY.x(), obs.targetX());
        assertSame(DIAMOND, obs.item());
        assertTrue(new String(obs.rawData(), StandardCharsets.UTF_8)
                .contains("\"capture\":\"container_session_net_delta\""));
        assertTrue(pendingObservations().isEmpty());
    }

    @Test
    void solePlayerWithdrawalEmitsRemoveItem() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 10));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        click(STEVE, live, totals(DIAMOND, 3));
        tracker.closeSession(STEVE, 1, 64, 1);

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs);
        assertEquals("REMOVE_ITEM", obs.actionType());
        assertEquals(STEVE.toString(), obs.playerUuid());
        assertEquals(7, obs.amount());
    }

    @Test
    void noDeltaEmitsNothing() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        tracker.closeSession(STEVE, 1, 64, 1);

        assertTrue(pendingObservations().isEmpty(), "unchanged contents must not emit");
    }

    @Test
    void outAndBackSessionChangesAreNotPresentedAsNetMovement() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 10));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        click(STEVE, live, totals(DIAMOND, 5));
        click(STEVE, live, totals(DIAMOND, 10));
        tracker.closeSession(STEVE, 1, 64, 1);

        assertTrue(pendingObservations().isEmpty(),
                "a zero-net session must not be presented as an observed item flow");
    }

    @Test
    void removedItemKeepsBaselineExemplar() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(IRON, 4));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        click(STEVE, live, empty()); // all iron removed
        tracker.closeSession(STEVE, 1, 64, 1);

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs, "a fully-emptied fingerprint must still emit (exemplar from baseline)");
        assertEquals("REMOVE_ITEM", obs.actionType());
        assertEquals(4, obs.amount());
        assertSame(IRON, obs.item());
    }

    // -------------------------------------------------------------------------
    // Automation credits — concurrent machine traffic is not attributed to players
    // -------------------------------------------------------------------------

    @Test
    void capabilityDeltaFullyOffsetsContainerNetChange() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        live.set(totals(DIAMOND, 10));           // capability insert +5 while open
        tracker.recordCapabilityDelta(KEY, DIAMOND, 5, true);
        tracker.closeSession(STEVE, 1, 64, 1);

        assertTrue(pendingObservations().isEmpty(),
                "a delta fully explained by capability credits must emit nothing");
    }

    @Test
    void capabilityDeltaLeavesPlayerResidual() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());

        live.set(totals(DIAMOND, 10));
        tracker.recordCapabilityDelta(KEY, DIAMOND, 5, true);
        click(STEVE, live, totals(DIAMOND, 13));
        tracker.closeSession(STEVE, 1, 64, 1);

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs);
        assertEquals("ADD_ITEM", obs.actionType());
        assertEquals(3, obs.amount(), "only the residual beyond the capability delta is attributed to the player");
    }

    @Test
    void creditOnUnwatchedContainerIsIgnored() {
        tracker.recordCapabilityDelta(KEY, DIAMOND, 5, true);
        assertEquals(0, tracker.watchCount(), "credits must never create a watch");
    }

    @Test
    void aliasedPositionFeedsSameWatch() {
        // Double chest: watch keyed at clicked half, capability call on partner half.
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of(KEY_B));

        live.set(totals(DIAMOND, 9));
        tracker.recordCapabilityDelta(KEY_B, DIAMOND, 4, true); // capability call hit the other half
        tracker.closeSession(STEVE, 1, 64, 1);

        assertTrue(pendingObservations().isEmpty(),
                "a capability call on the aliased half must credit the shared watch");
        assertEquals(0, tracker.watchCount(), "watch must be destroyed after last close");
    }

    @Test
    void reopeningFormerAliasStartsIndependentWatchAfterTopologyChange() {
        AtomicReference<InventoryTotals> oldChest = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, oldChest::get, NOTHING, List.of(KEY_B));

        // The double chest is split while Steve still has the original menu open.
        AtomicReference<InventoryTotals> newContainer = new AtomicReference<>(empty());
        tracker.openSession(ALEX, "Alex", KEY_B, newContainer::get, NOTHING, List.of());

        assertEquals(2, tracker.watchCount(),
                "a former partner position must not resolve to the old canonical watch");
        assertTrue(tracker.isWatched(KEY_B));

        tracker.closeSession(ALEX, 1, 64, 1);
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(0, tracker.watchCount());
        assertTrue(pendingObservations().isEmpty());
    }

    @Test
    void existingSingleWatchClosesAgainstItsOwnKeyWhenAliasIsClaimed() {
        AtomicReference<InventoryTotals> oldSingle = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY_B, oldSingle::get, NOTHING, List.of());

        AtomicReference<InventoryTotals> doubleChest = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(ALEX, "Alex", KEY, doubleChest::get, NOTHING, List.of(KEY_B));

        assertEquals(2, tracker.watchCount());
        oldSingle.set(totals(DIAMOND, 8));
        doubleChest.set(totals(DIAMOND, 8));
        tracker.recordCapabilityDelta(KEY_B, DIAMOND, 3, true);
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(1, tracker.watchCount(),
                "closing the older single-container session must not remove the double-chest watch");
        assertEquals(1, tracker.sessionCount());

        tracker.closeSession(ALEX, 1, 64, 1);
        assertTrue(pendingObservations().isEmpty(),
                "a capability-mediated change must not be attributed to either viewer");
    }

    // -------------------------------------------------------------------------
    // Ambiguous attribution
    // -------------------------------------------------------------------------

    @Test
    void aChangeBetweenClicksThatSeveralViewersExplainIsAmbiguous() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        AtomicReference<InventoryTotals> steve = new AtomicReference<>(totals(DIAMOND, 10));
        AtomicReference<InventoryTotals> alex = new AtomicReference<>(totals(DIAMOND, 10));
        tracker.openSession(STEVE, "Steve", KEY, live::get, steve::get, List.of());
        tracker.openSession(ALEX, "Alex", KEY, live::get, alex::get, List.of());

        live.set(totals(DIAMOND, 9)); // no click, but both viewers lost some diamonds
        steve.set(totals(DIAMOND, 7));
        alex.set(totals(DIAMOND, 8));
        tracker.closeSession(STEVE, 1, 64, 1);

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs);
        assertEquals("ADD_ITEM", obs.actionType());
        assertEquals(ContainerInteractionTracker.AMBIGUOUS_UUID, obs.playerUuid(),
                "two participants during the window must not guess one actor");
        assertEquals(ContainerInteractionTracker.AMBIGUOUS_NAME, obs.playerName());
        String raw = new String(obs.rawData(), StandardCharsets.UTF_8);
        assertTrue(raw.contains("Steve") && raw.contains("Alex"),
                "raw_data must preserve the candidate list: " + raw);
        assertEquals(4, obs.amount(), "exactly one row — quantity must not multiply per candidate");
        assertTrue(pendingObservations().isEmpty());

        // Alex still holds the container: her close diff covers only the new window.
        tracker.closeSession(ALEX, 1, 64, 1);
        assertTrue(pendingObservations().isEmpty(),
                "baseline reset at first close must prevent double-counting");
    }

    @Test
    void sequentialSessionsAttributeIndependently() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        click(STEVE, live, totals(DIAMOND, 7));
        tracker.closeSession(STEVE, 1, 64, 1);   // +2 → Steve

        tracker.openSession(ALEX, "Alex", KEY, live::get, NOTHING, List.of());
        click(ALEX, live, totals(DIAMOND, 4));
        tracker.closeSession(ALEX, 1, 64, 1);    // -3 → Alex

        InternalObservationService.InternalObservation first = pendingObservations().poll();
        InternalObservationService.InternalObservation second = pendingObservations().poll();
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(STEVE.toString(), first.playerUuid());
        assertEquals("ADD_ITEM", first.actionType());
        assertEquals(ALEX.toString(), second.playerUuid());
        assertEquals("REMOVE_ITEM", second.actionType());
        assertEquals(3, second.amount());
    }

    // -------------------------------------------------------------------------
    // Session bookkeeping
    // -------------------------------------------------------------------------

    @Test
    void closeWithoutSessionIsNoop() {
        tracker.closeSession(STEVE, 0, 0, 0);
        assertTrue(pendingObservations().isEmpty());
    }

    @Test
    void reopeningWithoutCloseImplicitlyClosesOldSession() {
        AtomicReference<InventoryTotals> liveA = new AtomicReference<>(totals(DIAMOND, 5));
        tracker.openSession(STEVE, "Steve", KEY, liveA::get, NOTHING, List.of());
        click(STEVE, liveA, totals(DIAMOND, 8));

        AtomicReference<InventoryTotals> liveB = new AtomicReference<>(empty());
        tracker.openSession(STEVE, "Steve", KEY_B, liveB::get, NOTHING, List.of());

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs, "the abandoned session must flush its delta before rebinding");
        assertEquals("ADD_ITEM", obs.actionType());
        assertEquals(3, obs.amount());
        assertEquals(1, tracker.sessionCount(), "one player can hold exactly one session");
    }

    @Test
    void closeAllSessionsContinuesAfterOneSnapshotFails() {
        AtomicBoolean firstSnapshot = new AtomicBoolean(true);
        tracker.openSession(STEVE, "Steve", KEY, () -> {
            if (firstSnapshot.getAndSet(false)) {
                return totals(DIAMOND, 5);
            }
            throw new IllegalStateException("container disappeared");
        }, NOTHING, List.of());
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(IRON, 2));
        tracker.openSession(ALEX, "Alex", KEY_B, live::get, NOTHING, List.of());
        click(ALEX, live, totals(IRON, 6));

        tracker.closeAllSessions();

        InternalObservationService.InternalObservation obs = pendingObservations().poll();
        assertNotNull(obs, "a healthy session must still flush after another snapshot fails");
        assertEquals(ALEX.toString(), obs.playerUuid());
        assertEquals("ADD_ITEM", obs.actionType());
        assertEquals(4, obs.amount());
        assertEquals(0, tracker.sessionCount());
        assertEquals(0, tracker.watchCount());
    }

    // -------------------------------------------------------------------------
    // Hoppers and machines that work while the player has the container open
    // -------------------------------------------------------------------------

    private List<String> emitted() {
        List<String> rows = new java.util.ArrayList<>();
        pendingObservations().forEach(row -> rows.add(
                row.playerName() + " " + row.actionType() + " " + row.itemId() + " x" + row.amount()));
        pendingObservations().clear();
        return rows;
    }

    @Test
    void aDepositThatAHopperTakesAwayIsStillThePlayersDeposit() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(empty());
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        click(STEVE, live, totals(DIAMOND, 1));
        live.set(empty());
        tracker.recordCapabilityDelta(KEY, DIAMOND, -1, true);
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of("Steve ADD_ITEM minecraft:diamond x1"), emitted());
    }

    @Test
    void aMachineWithoutAnyRecordOfItsOwnIsNotBlamedOnTheViewer() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 64, IRON, 3));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        live.set(totals(DIAMOND, 59, IRON, 4));
        click(STEVE, live, totals(DIAMOND, 49, IRON, 4)); // the player takes 10
        live.set(totals(DIAMOND, 44, IRON, 5));
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of("Steve REMOVE_ITEM minecraft:diamond x10"), emitted());
    }

    @Test
    void aButtonThatMovesItemsWithoutAClickIsConfirmedByTheInventory() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(empty());
        AtomicReference<InventoryTotals> own = new AtomicReference<>(totals(DIAMOND, 8));
        tracker.openSession(STEVE, "Steve", KEY, live::get, own::get, List.of());
        live.set(totals(DIAMOND, 11)); // 8 from the player, 3 from a pipe
        own.set(empty());
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of("Steve ADD_ITEM minecraft:diamond x8"), emitted());
    }

    @Test
    void anItemThrownAwayByAClickDoesNotExplainWhatAPipeBrings() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(empty());
        AtomicReference<InventoryTotals> own = new AtomicReference<>(totals(DIAMOND, 8));
        tracker.openSession(STEVE, "Steve", KEY, live::get, own::get, List.of());
        tracker.beginClick(STEVE);
        own.set(empty());
        tracker.endClick(STEVE);
        live.set(totals(DIAMOND, 3));
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of(), emitted());
    }

    @Test
    void clicksOfTwoViewersNameTheRightPlayerEach() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 20));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        tracker.openSession(ALEX, "Alex", KEY, live::get, NOTHING, List.of());
        click(STEVE, live, totals(DIAMOND, 15));
        click(ALEX, live, totals(DIAMOND, 17));
        live.set(totals(DIAMOND, 14)); // a machine takes 3
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of("Steve REMOVE_ITEM minecraft:diamond x5"), emitted());
        click(ALEX, live, totals(DIAMOND, 15));
        tracker.closeSession(ALEX, 1, 64, 1);
        assertEquals(List.of("Alex ADD_ITEM minecraft:diamond x3"), emitted());
    }

    @Test
    void automationSetOffByAClickKeepsItsOwnRowOnly() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(empty());
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        tracker.beginClick(STEVE);
        live.set(totals(DIAMOND, 4));
        tracker.recordCapabilityDelta(KEY, DIAMOND, 4, true);
        tracker.endClick(STEVE);
        tracker.closeSession(STEVE, 1, 64, 1);
        assertEquals(List.of(), emitted());
    }

    @Test
    void aClickThatClosesTheScreenStillCounts() {
        AtomicReference<InventoryTotals> live = new AtomicReference<>(totals(DIAMOND, 4));
        tracker.openSession(STEVE, "Steve", KEY, live::get, NOTHING, List.of());
        tracker.beginClick(STEVE);
        live.set(empty());
        tracker.closeSession(STEVE, 1, 64, 1);
        tracker.endClick(STEVE);
        assertEquals(List.of("Steve REMOVE_ITEM minecraft:diamond x4"), emitted());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static BlockingQueue<InternalObservationService.InternalObservation> pendingObservations() {
        try {
            Field f = InternalObservationService.class.getDeclaredField("queue");
            f.setAccessible(true);
            return (BlockingQueue<InternalObservationService.InternalObservation>)
                    f.get(InternalObservationService.getInstance());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("cannot reach InternalObservationService.queue", e);
        }
    }
}
