package com.itemgraph.listener;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.ingest.InternalObservationService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracks open player container sessions and capability-mediated deltas (0.2.0 — Issue 3).
 *
 * <h2>Session evidence</h2>
 * <p>Vanilla container menus mutate the backing {@code Container} directly. The loaders therefore
 * call {@link #beginClick} and {@link #endClick} around every click, and the container's change in
 * between belongs to the clicking player, whatever hoppers do before and after it. A closed session
 * emits the sum per fingerprint. Each row is an interval-bounded session net delta, not a click-time
 * event. Transfers that return the container to its baseline are not represented and their absence
 * is not evidence that no interaction occurred.
 *
 * <h2>Changes between clicks</h2>
 * <p>Hoppers, droppers, furnaces and other machines also change an open container, and a screen
 * button of a mod can move a player's items without a click. Such a change counts as a player's
 * transfer only up to the amount that the inventory of a viewer changed in the opposite direction,
 * also between clicks. The signed changes that {@link ContainerCapabilityWrapper} and the hopper
 * capture observed are excluded first, whether their raw row was queued or retained as unresolved
 * after queue rejection.
 *
 * <h2>Attribution</h2>
 * <p>Clicks name their player, also with several viewers. A change between clicks that the
 * inventories of several viewers explain emits one ambiguous row with the candidate players in
 * {@code raw_data}. Quantity is never multiplied by the number of viewers.
 *
 * <h2>Threading</h2>
 * <p>All callers run on the server thread. The maps remain safe for concurrent access.
 */
public class ContainerInteractionTracker {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerInteractionTracker.class);
    public static final String UNKNOWN_CALLER_UUID = "00000000-0000-0000-0000-000000000000";
    public static final String UNKNOWN_CALLER_NAME = "[capability caller unknown]";

    private static final ContainerInteractionTracker INSTANCE = new ContainerInteractionTracker();

    /** Sentinel identity for transfers whose actor cannot be resolved to one player. */
    public static final String AMBIGUOUS_UUID = "00000000-0000-0000-0000-000000000001";
    public static final String AMBIGUOUS_NAME = "[ambiguous]";

    public static ContainerInteractionTracker getInstance() {
        return INSTANCE;
    }

    /** Location key for one physical container (a double chest uses the clicked half). */
    public record ContainerKey(String levelId, int x, int y, int z) {}

    /**
     * Fingerprint-level snapshot of a container's contents: total count per
     * fingerprint plus one representative {@link CanonicalItem} per fingerprint.
     */
    public record InventoryTotals(Map<String, Long> counts, Map<String, CanonicalItem> exemplars) {}

    private record CapabilityGapKey(String fingerprintHash, String actionType) {}

    private record CapabilityGap(CanonicalItem item, long amount) {}

    private static final class Session {
        final String name;
        final Supplier<InventoryTotals> inventorySource;
        final long startMs = System.currentTimeMillis();
        /** The player's own items when the current window started. */
        Map<String, Long> inventoryBaseline;
        /** Change of the player's own items during clicks of the current window. */
        final Map<String, Long> inventoryClicked = new HashMap<>();
        /** Change of the container that belongs to this player since the session started. */
        final Map<String, Long> moved = new HashMap<>();
        /** Contents right before the click that is being applied, or null. */
        Map<String, Long> containerBeforeClick;
        Map<String, Long> inventoryBeforeClick;

        Session(String name, Supplier<InventoryTotals> inventorySource) {
            this.name = name;
            this.inventorySource = inventorySource;
        }
    }

    private static final class Watch {
        final ContainerKey key;
        final Supplier<InventoryTotals> snapshotSource;
        /** Players that currently hold this container open. */
        final Map<UUID, Session> sessions = new LinkedHashMap<>();
        Map<String, Long> baseline;
        final Map<String, CanonicalItem> exemplars = new HashMap<>();
        long windowStartMs;
        /** Change made by the clicks of all viewers in the current window. */
        final Map<String, Long> clicked = new HashMap<>();
        /** Signed automation deltas observed while watched: +insert, -extract. */
        final Map<String, Long> capabilityDelta = new ConcurrentHashMap<>();
        final Map<CapabilityGapKey, CapabilityGap> unpersistedCapabilityTransfers = new HashMap<>();

        Watch(ContainerKey key, Supplier<InventoryTotals> snapshotSource) {
            this.key = key;
            this.snapshotSource = snapshotSource;
        }

        Map<String, Long> contents() {
            return remember(snapshotSource.get());
        }

        /** Keeps one example of every item seen, also of those that are gone when the session ends. */
        Map<String, Long> remember(InventoryTotals totals) {
            exemplars.putAll(totals.exemplars());
            return totals.counts();
        }
    }

    /** Canonical container key -> active watch. */
    private final Map<ContainerKey, Watch> watches = new ConcurrentHashMap<>();
    /** Secondary positions (e.g. the second half of a double chest) -> canonical key. */
    private final Map<ContainerKey, ContainerKey> aliases = new ConcurrentHashMap<>();
    /** Player uuid -> canonical key of the container they have open. */
    private final Map<UUID, ContainerKey> playerSessions = new ConcurrentHashMap<>();
    private final AtomicLong totalCapabilityQueueRejections = new AtomicLong();

    private ContainerInteractionTracker() {}

    /**
     * Opens a player session on the container at {@code key}. {@code snapshotSource}
     * must return a fresh {@link InventoryTotals} of the container's live contents;
     * it is invoked immediately for the baseline, around every click, and on session close.
     * {@code inventorySource} does the same for the player's own items.
     * {@code aliases} are secondary positions (double-chest partner half) whose
     * capability calls must resolve to the same watch.
     */
    public void openSession(UUID playerUuid, String playerName, ContainerKey key,
                            Supplier<InventoryTotals> snapshotSource,
                            Supplier<InventoryTotals> inventorySource, List<ContainerKey> aliases) {
        // A menu switch can skip a loader close callback. Flush a player-owned
        // Ender Chest session before replacing it with a block-container watch.
        if (!EnderChestInteractionTracker.getInstance().closeSession(
                playerUuid, Double.NaN, Double.NaN, Double.NaN)) {
            // Keep the old Ender session retryable rather than tracking two
            // containers for one player after a failed final snapshot.
            return;
        }
        ContainerKey previous = playerSessions.get(playerUuid);
        if (previous != null) {
            // Defensive: a menu switch without an intervening Close event — flush
            // the previous window, anchored at the previous container's position.
            closeSession(playerUuid, previous.x(), previous.y(), previous.z());
        }
        // The loader resolves the current block topology before opening a session and
        // supplies that deterministic anchor as {@code key}. Treat it as authoritative
        // here and retire any older alias for the same physical position. A double
        // chest can be split while another viewer still has the old watch open; without
        // this invalidation, a new standalone container at the former partner position
        // would incorrectly attach to the old watch and snapshot source.
        this.aliases.remove(key);
        ContainerKey canonical = key;
        Session session = new Session(playerName, inventorySource);
        InventoryTotals carried = inventorySource.get();
        session.inventoryBaseline = carried.counts();
        Watch watch = watches.computeIfAbsent(canonical, k -> {
            Watch w = new Watch(k, snapshotSource);
            w.baseline = w.contents();
            w.windowStartMs = System.currentTimeMillis();
            return w;
        });
        if (aliases != null) {
            for (ContainerKey alias : aliases) {
                if (!alias.equals(canonical)) {
                    this.aliases.put(alias, canonical);
                }
            }
        }
        watch.remember(carried);
        watch.sessions.put(playerUuid, session);
        playerSessions.put(playerUuid, canonical);
    }

    /** The server is about to apply one click of this player to the open screen. */
    public void beginClick(UUID playerUuid) {
        Watch watch = watchOf(playerUuid);
        Session session = watch == null ? null : watch.sessions.get(playerUuid);
        if (session == null) {
            return;
        }
        session.containerBeforeClick = null;
        try {
            session.inventoryBeforeClick = watch.remember(session.inventorySource.get());
            session.containerBeforeClick = watch.contents();
        } catch (RuntimeException e) {
            // A click must never fail because it could not be watched.
            LOGGER.warn("ItemGraph: failed to snapshot a click of {} at {}: {}", playerUuid, watch.key, e.toString());
        }
    }

    /** The click has been applied: what changed since {@link #beginClick} is this player's work. */
    public void endClick(UUID playerUuid) {
        Watch watch = watchOf(playerUuid);
        Session session = watch == null ? null : watch.sessions.get(playerUuid);
        if (session == null || session.containerBeforeClick == null) {
            return;
        }
        Map<String, Long> containerBefore = session.containerBeforeClick;
        session.containerBeforeClick = null;
        try {
            Map<String, Long> inventoryNow = watch.remember(session.inventorySource.get());
            difference(containerBefore, watch.contents()).forEach((fp, change) -> {
                add(watch.clicked, fp, change);
                add(session.moved, fp, change);
            });
            difference(session.inventoryBeforeClick, inventoryNow)
                    .forEach((fp, change) -> add(session.inventoryClicked, fp, change));
        } catch (RuntimeException e) {
            LOGGER.warn("ItemGraph: failed to compare a click of {} at {}: {}", playerUuid, watch.key, e.toString());
        }
    }

    /**
     * Prefers the exact watch key recorded when this player opened the menu. A later topology change
     * may install an alias at that position for a new double-chest watch; resolving the old player's
     * key first would use the wrong snapshot and orphan the original watch.
     */
    private Watch watchOf(UUID playerUuid) {
        ContainerKey key = playerSessions.get(playerUuid);
        if (key == null) {
            return null;
        }
        Watch watch = watches.get(key);
        return watch != null ? watch : watches.get(resolve(key));
    }

    public void recordCapabilityDelta(ContainerKey key, CanonicalItem item, long delta, boolean persisted) {
        if (!persisted) {
            totalCapabilityQueueRejections.incrementAndGet();
        }
        ContainerKey resolvedKey = resolve(key);
        Watch exactWatch = watches.get(key);
        Watch resolvedWatch = watches.get(resolvedKey);
        if (exactWatch == null && resolvedWatch == null) {
            return;
        }

        // During a topology transition, an older single-container watch can still
        // coexist with the new canonical double-chest watch. Credit both watches so
        // neither can mistake the same capability-mediated change for player traffic.
        // Queue-overflow recovery is emitted once on the resolved/current watch.
        if (exactWatch != null) {
            applyCapabilityDelta(exactWatch, item, delta,
                    !persisted && exactWatch == resolvedWatch);
        }
        if (resolvedWatch != null && resolvedWatch != exactWatch) {
            applyCapabilityDelta(resolvedWatch, item, delta, !persisted);
        }
    }

    private static void applyCapabilityDelta(Watch watch, CanonicalItem item, long delta,
                                             boolean recoverQueueOverflow) {
        add(watch.capabilityDelta, item.fingerprintHash(), delta);
        for (Session session : watch.sessions.values()) {
            if (session.containerBeforeClick != null) {
                // The click set off this automation, which has a row of its own.
                add(watch.clicked, item.fingerprintHash(), -delta);
                add(session.moved, item.fingerprintHash(), -delta);
            }
        }
        if (!recoverQueueOverflow) {
            return;
        }
        String actionType = delta > 0 ? "CAPABILITY_INSERT" : "CAPABILITY_EXTRACT";
        CapabilityGapKey gapKey = new CapabilityGapKey(item.fingerprintHash(), actionType);
        watch.unpersistedCapabilityTransfers.merge(gapKey,
                new CapabilityGap(item, Math.abs(delta)),
                (existing, added) -> new CapabilityGap(existing.item(), existing.amount() + added.amount()));
    }

    public long getTotalCapabilityQueueRejections() {
        return totalCapabilityQueueRejections.get();
    }

    /**
     * Whether a session watch exists for the container at {@code key}.
     */
    public boolean isWatched(ContainerKey key) {
        return watches.containsKey(resolve(key));
    }

    /**
     * Closes the player's session and emits one interval-bounded {@code ADD_ITEM}/{@code REMOVE_ITEM}
     * net observation per fingerprint that the player moved. {@code x,y,z} is the closing player's
     * position.
     */
    public boolean closeSession(UUID playerUuid, double x, double y, double z) {
        ContainerKey key = playerSessions.get(playerUuid);
        if (key == null) {
            return true;
        }
        endClick(playerUuid); // A click of another mod's button can close the screen.
        Watch watch = watchOf(playerUuid);
        if (watch == null) {
            playerSessions.remove(playerUuid, key);
            return true;
        }

        Map<String, Long> now;
        Map<UUID, Map<String, Long>> carried = new LinkedHashMap<>();
        try {
            now = watch.contents();
            watch.sessions.forEach((uuid, session) ->
                    carried.put(uuid, watch.remember(session.inventorySource.get())));
        } catch (RuntimeException e) {
            LOGGER.warn("ItemGraph: failed to snapshot container session for {} at {}: {}",
                    playerUuid, key, e.toString());
            return false;
        }
        playerSessions.remove(playerUuid, key);
        long windowEndMs = System.currentTimeMillis();
        attributeChangesBetweenClicks(watch, now, carried, windowEndMs);
        Session closed = watch.sessions.remove(playerUuid);
        if (closed != null) {
            byte[] rawData = sessionWindowJson(closed.startMs, windowEndMs, null);
            closed.moved.forEach((fp, change) -> emit(watch, fp, change, playerUuid.toString(), closed.name,
                    x, y, z, rawData, closed.startMs, windowEndMs));
        }
        emitUnpersistedCapabilityTransfers(watch, watch.windowStartMs, windowEndMs);

        // The window ends here: the next one starts from now, and only the still-open
        // sessions can be responsible for further changes.
        watch.baseline = now;
        watch.windowStartMs = windowEndMs;
        watch.clicked.clear();
        watch.capabilityDelta.clear();
        watch.unpersistedCapabilityTransfers.clear();
        watch.sessions.forEach((uuid, session) -> {
            session.inventoryBaseline = carried.get(uuid);
            session.inventoryClicked.clear();
        });
        if (watch.sessions.isEmpty()) {
            watches.remove(watch.key);
            aliases.values().removeIf(watch.key::equals);
        }
        return true;
    }

    /**
     * Gives the container's changes between clicks to the viewers whose own inventory changed in the
     * opposite direction, also between clicks. Everything else is the work of machines.
     */
    private static void attributeChangesBetweenClicks(Watch watch, Map<String, Long> now,
                                                      Map<UUID, Map<String, Long>> carried, long windowEndMs) {
        Map<String, Long> unexplained = difference(watch.baseline, now);
        watch.clicked.forEach((fp, change) -> add(unexplained, fp, -change));
        watch.capabilityDelta.forEach((fp, change) -> add(unexplained, fp, -change));
        unexplained.forEach((fp, change) -> {
            Map<UUID, String> candidates = new LinkedHashMap<>();
            Session candidate = null;
            long opposite = 0;
            for (Map.Entry<UUID, Session> viewer : watch.sessions.entrySet()) {
                Session session = viewer.getValue();
                long own = carried.get(viewer.getKey()).getOrDefault(fp, 0L)
                        - session.inventoryBaseline.getOrDefault(fp, 0L)
                        - session.inventoryClicked.getOrDefault(fp, 0L);
                if (MenuTransferTracker.confirmed(change, own) != 0) {
                    candidates.put(viewer.getKey(), session.name);
                    candidate = session;
                    opposite += own;
                }
            }
            long confirmed = MenuTransferTracker.confirmed(change, opposite);
            if (candidates.size() == 1) {
                add(candidate.moved, fp, confirmed);
            } else if (confirmed != 0) {
                emit(watch, fp, confirmed, AMBIGUOUS_UUID, AMBIGUOUS_NAME,
                        watch.key.x(), watch.key.y(), watch.key.z(),
                        sessionWindowJson(watch.windowStartMs, windowEndMs, candidates),
                        watch.windowStartMs, windowEndMs);
            }
        });
    }

    /**
     * Flushes every active session at server shutdown using the container key as
     * the final position anchor. This preserves the last interval delta when a
     * disconnect callback is skipped during an orderly lifecycle stop.
     */
    public void closeAllSessions() {
        try {
            for (Map.Entry<UUID, ContainerKey> entry : new ArrayList<>(playerSessions.entrySet())) {
                ContainerKey key = entry.getValue();
                try {
                    closeSession(entry.getKey(), key.x(), key.y(), key.z());
                } catch (RuntimeException e) {
                    LOGGER.warn("ItemGraph: failed to flush container session for {} at {}: {}",
                            entry.getKey(), key, e.toString());
                }
            }
        } finally {
            watches.clear();
            aliases.clear();
            playerSessions.clear();
        }
    }

    private static Map<String, Long> difference(Map<String, Long> before, Map<String, Long> after) {
        Map<String, Long> changes = new HashMap<>(after);
        before.forEach((fp, count) -> add(changes, fp, -count));
        changes.values().removeIf(change -> change == 0);
        return changes;
    }

    private static void add(Map<String, Long> changes, String fingerprint, long change) {
        changes.merge(fingerprint, change, Long::sum);
    }

    private void emitUnpersistedCapabilityTransfers(Watch watch, long sessionStartMs, long sessionEndMs) {
        for (Map.Entry<CapabilityGapKey, CapabilityGap> entry : watch.unpersistedCapabilityTransfers.entrySet()) {
            long remaining = entry.getValue().amount();
            while (remaining > 0) {
                int amount = (int) Math.min(Integer.MAX_VALUE, remaining);
                byte[] rawData = ("{\"capture\":\"queue_overflow_recovery\",\"sessionStartMs\":"
                        + sessionStartMs + ",\"sessionEndMs\":" + sessionEndMs + "}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                InternalObservationService.getInstance().submit(
                        new InternalObservationService.InternalObservation(
                                sessionStartMs,
                                entry.getKey().actionType(),
                                UNKNOWN_CALLER_UUID,
                                UNKNOWN_CALLER_NAME,
                                watch.key.levelId(),
                                watch.key.x(), watch.key.y(), watch.key.z(),
                                watch.key.levelId(),
                                (double) watch.key.x(), (double) watch.key.y(), (double) watch.key.z(),
                                "CONTAINER",
                                entry.getValue().item().itemId(),
                                rawData,
                                entry.getValue().item(),
                                amount,
                                null,
                                sessionEndMs
                        )
                );
                remaining -= amount;
            }
        }
    }

    private static void emit(Watch watch, String fingerprint, long delta, String actorUuid, String actorName,
                             double x, double y, double z, byte[] rawData, long startMs, long endMs) {
        CanonicalItem canonical = watch.exemplars.get(fingerprint);
        if (delta == 0 || canonical == null) {
            return;
        }
        InternalObservationService.getInstance().submit(
                new InternalObservationService.InternalObservation(
                        startMs,
                        delta > 0 ? "ADD_ITEM" : "REMOVE_ITEM",
                        actorUuid,
                        actorName,
                        watch.key.levelId(),
                        x, y, z,
                        watch.key.levelId(),
                        (double) watch.key.x(), (double) watch.key.y(), (double) watch.key.z(),
                        "CONTAINER",
                        canonical.itemId(),
                        rawData,
                        canonical,
                        (int) Math.abs(delta),
                        null,
                        endMs
                )
        );
    }

    private static byte[] sessionWindowJson(long startMs, long endMs, Map<UUID, String> participants) {
        StringBuilder json = new StringBuilder("{\"capture\":\"container_session_net_delta\",\"sessionStartMs\":")
                .append(startMs).append(",\"sessionEndMs\":").append(endMs);
        if (participants != null) {
            String candidates = new String(candidatesJson(participants), java.nio.charset.StandardCharsets.UTF_8);
            json.append(',').append(candidates, 1, candidates.length() - 1);
        }
        return json.append('}').toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] candidatesJson(Map<UUID, String> participants) {
        StringBuilder sb = new StringBuilder("{\"ambiguousActorCandidates\":[");
        boolean first = true;
        for (Map.Entry<UUID, String> p : participants.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"uuid\":\"").append(p.getKey())
                    .append("\",\"name\":\"").append(escapeJson(p.getValue())).append("\"}");
        }
        return sb.append("]}").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private ContainerKey resolve(ContainerKey key) {
        ContainerKey canonical = aliases.get(key);
        return canonical != null ? canonical : key;
    }

    // Test support ------------------------------------------------------------

    /** Removes all watches, sessions and aliases (tests only). */
    public void clearAll() {
        watches.clear();
        aliases.clear();
        playerSessions.clear();
        totalCapabilityQueueRejections.set(0);
    }

    public int watchCount() {
        return watches.size();
    }

    public int sessionCount() {
        return playerSessions.size();
    }
}
