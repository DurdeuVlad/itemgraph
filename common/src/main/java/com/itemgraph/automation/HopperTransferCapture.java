package com.itemgraph.automation;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.listener.ContainerInteractionTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Captures committed net inventory deltas around vanilla hopper transfers, on both loaders.
 *
 * <p>An idle hopper calls {@code tryMoveItems} on every tick, so the snapshot taken before the
 * call must stay cheap: it holds only item, component patch, and count references for the
 * containers the hopper can touch. Items are canonicalized after a confirmed move, and only
 * for the slots that changed.
 */
public final class HopperTransferCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger(HopperTransferCapture.class);
    static final int MAX_NESTING = 16;
    static final int MAX_TOTAL_SLOTS = 512;
    private static final AtomicLong SKIPPED_SNAPSHOTS = new AtomicLong();
    private static final AtomicLong CAPTURE_FAILURES = new AtomicLong();
    private static final ThreadLocal<Deque<Capture>> CAPTURES = new ThreadLocal<>();

    /** One container's slots, held by reference. Component patches are copy-on-write in Minecraft. */
    record Slots(Item[] items, DataComponentPatch[] patches, int[] counts) { }

    private record Capture(ServerLevel level, HopperBlockEntity hopper, Map<BlockPos, Slots> before) { }

    /** A committed change of {@code amount} matching items in one container. */
    public record Delta(BlockPos pos, CanonicalItem item, int amount, boolean inserted) { }

    /** Items that went from one container to another. A side is null when the watcher did not see it. */
    record Move(BlockPos from, BlockPos to, CanonicalItem item, int amount) { }

    private HopperTransferCapture() { }

    public static void begin(Level level, BlockPos pos, HopperBlockEntity hopper) {
        if (!(level instanceof ServerLevel serverLevel) || pos == null || hopper == null
                || !InternalObservationService.getInstance().isCaptureEnabled()) {
            return;
        }
        Deque<Capture> pending = CAPTURES.get();
        if (pending == null) {
            pending = new ArrayDeque<>();
            CAPTURES.set(pending);
        }
        if (pending.size() >= MAX_NESTING) {
            // A nested call that threw has no RETURN callback; do not retain its snapshot.
            pending.clear();
        }
        Map<BlockPos, Slots> before = null;
        try {
            before = snapshot(serverLevel, touchedPositions(serverLevel, pos, hopper), false);
        } catch (RuntimeException failure) {
            reportFailure("pre-transfer snapshot failed: " + failure);
        }
        pending.push(new Capture(serverLevel, hopper, before));
    }

    /** Emits net changes when the transfer method reports success. */
    public static void finish(Level level, BlockPos pos, HopperBlockEntity hopper, boolean moved, String captureName) {
        Deque<Capture> pending = CAPTURES.get();
        if (pending == null) {
            return;
        }
        Capture capture = pending.poll();
        while (capture != null && capture.hopper() != hopper) {
            capture = pending.poll();
        }
        if (pending.isEmpty()) {
            CAPTURES.remove();
        }
        if (capture == null || !moved || capture.before() == null) {
            return;
        }
        try {
            Map<BlockPos, Slots> after = snapshot(capture.level(), capture.before().keySet(), true);
            if (after == null) {
                reportFailure("a container changed or unloaded during the transfer");
                return;
            }
            List<Delta> deltas = deltas(capture.before(), after);
            String dimension = capture.level().dimension().location().toString();
            for (Delta delta : deltas) {
                // A player who has one of these containers open did not move this.
                ContainerInteractionTracker.getInstance().recordCapabilityDelta(
                        new ContainerInteractionTracker.ContainerKey(dimension,
                                delta.pos().getX(), delta.pos().getY(), delta.pos().getZ()),
                        delta.item(), delta.inserted() ? delta.amount() : -delta.amount(), true);
            }
            for (Move move : moves(capture.hopper().getBlockPos(), deltas)) {
                submit(capture.level(), capture.hopper().getBlockPos(), move, captureName);
            }
        } catch (RuntimeException failure) {
            reportFailure("transfer capture failed: " + failure);
        }
    }

    /**
     * Whether a hopper transfer on this thread already watches this container. Its endpoint
     * deltas cover the change, so a second row from the item handler would count it twice.
     */
    public static boolean isWatching(String dimension, BlockPos pos) {
        Deque<Capture> pending = CAPTURES.get();
        if (pending == null) {
            return false;
        }
        Capture capture = pending.peek();
        return capture != null && capture.before() != null && capture.before().containsKey(pos)
                && capture.level().dimension().location().toString().equals(dimension);
    }

    /** The hopper, its target, the block above it, and the second halves of double chests. */
    private static Set<BlockPos> touchedPositions(ServerLevel level, BlockPos hopperPos, HopperBlockEntity hopper) {
        Set<BlockPos> positions = new LinkedHashSet<>();
        positions.add(hopperPos.immutable());
        BlockState state = hopper.getBlockState();
        if (state.hasProperty(HopperBlock.FACING)) {
            addContainer(level, hopperPos.relative(state.getValue(HopperBlock.FACING)), positions);
        }
        addContainer(level, hopperPos.relative(Direction.UP), positions);
        return positions;
    }

    private static void addContainer(ServerLevel level, BlockPos pos, Set<BlockPos> positions) {
        if (!level.hasChunkAt(pos)) {
            return;
        }
        positions.add(pos);
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            positions.add(pos.relative(ChestBlock.getConnectedDirection(state)));
        }
    }

    /** Returns null when the snapshot would be incomplete. */
    static Map<BlockPos, Slots> snapshot(ServerLevel level, Iterable<BlockPos> positions, boolean requireEveryContainer) {
        Map<BlockPos, Slots> result = new LinkedHashMap<>();
        int visitedSlots = 0;
        for (BlockPos pos : positions) {
            BlockEntity blockEntity = level.hasChunkAt(pos) ? level.getBlockEntity(pos) : null;
            if (!(blockEntity instanceof Container container)) {
                if (requireEveryContainer) {
                    return null;
                }
                continue;
            }
            if (blockEntity instanceof RandomizableContainer loot && loot.getLootTable() != null) {
                // Reading a slot would generate the loot. Leave that to the game.
                if (requireEveryContainer) {
                    return null;
                }
                continue;
            }
            int size = container.getContainerSize();
            if (!slotCountWithinBound(visitedSlots, size)) {
                reportSkipped();
                return null;
            }
            visitedSlots += size;
            Item[] items = new Item[size];
            DataComponentPatch[] patches = new DataComponentPatch[size];
            int[] counts = new int[size];
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = container.getItem(slot);
                if (stack != null && !stack.isEmpty()) {
                    items[slot] = stack.getItem();
                    patches[slot] = stack.getComponentsPatch();
                    counts[slot] = stack.getCount();
                }
            }
            result.put(pos.immutable(), new Slots(items, patches, counts));
        }
        return result;
    }

    static boolean slotCountWithinBound(int visitedSlots, int candidateSlots) {
        return visitedSlots >= 0 && visitedSlots <= MAX_TOTAL_SLOTS
                && candidateSlots >= 0
                && candidateSlots <= MAX_TOTAL_SLOTS - visitedSlots;
    }

    /** Net change per container and canonical item. Slot moves inside one container cancel out. */
    static List<Delta> deltas(Map<BlockPos, Slots> before, Map<BlockPos, Slots> after) {
        List<Delta> result = new ArrayList<>();
        before.forEach((pos, old) -> {
            Slots now = after.get(pos);
            if (now == null || now.items().length != old.items().length) {
                return;
            }
            Map<CanonicalItem, Integer> changes = new LinkedHashMap<>();
            for (int slot = 0; slot < old.items().length; slot++) {
                boolean sameItem = old.items()[slot] == now.items()[slot]
                        && (old.items()[slot] == null || old.patches()[slot].equals(now.patches()[slot]));
                if (sameItem) {
                    int change = now.counts()[slot] - old.counts()[slot];
                    if (change != 0) {
                        changes.merge(canonical(now, slot), change, Integer::sum);
                    }
                    continue;
                }
                if (old.items()[slot] != null) {
                    changes.merge(canonical(old, slot), -old.counts()[slot], Integer::sum);
                }
                if (now.items()[slot] != null) {
                    changes.merge(canonical(now, slot), now.counts()[slot], Integer::sum);
                }
            }
            changes.forEach((item, change) -> {
                if (change != 0) {
                    result.add(new Delta(pos, item, Math.abs(change), change > 0));
                }
            });
        });
        return List.copyOf(result);
    }

    /**
     * Joins the net changes of one transfer. Within {@code tryMoveItems} everything the target gains comes
     * out of the hopper, and everything the source above loses goes into it. What these moves do not
     * explain in the hopper itself, such as a picked up item entity, keeps an unknown other side.
     */
    static List<Move> moves(BlockPos hopper, List<Delta> deltas) {
        List<Move> result = new ArrayList<>();
        Map<CanonicalItem, Integer> unexplained = new LinkedHashMap<>();
        for (Delta delta : deltas) {
            int change = delta.inserted() ? delta.amount() : -delta.amount();
            if (!delta.pos().equals(hopper)) {
                result.add(delta.inserted() ? new Move(hopper, delta.pos(), delta.item(), delta.amount())
                        : new Move(delta.pos(), hopper, delta.item(), delta.amount()));
            }
            // A gain elsewhere explains the same loss in the hopper, and the other way round.
            unexplained.merge(delta.item(), change, Integer::sum);
        }
        unexplained.forEach((item, change) -> {
            if (change != 0) {
                result.add(change > 0 ? new Move(null, hopper, item, change) : new Move(hopper, null, item, -change));
            }
        });
        return List.copyOf(result);
    }

    private static CanonicalItem canonical(Slots slots, int index) {
        return ItemCanonicalizer.canonicalizeStack(new ItemStack(
                slots.items()[index].builtInRegistryHolder(), slots.counts()[index], slots.patches()[index]));
    }

    private static void submit(ServerLevel level, BlockPos hopper, Move move, String captureName) {
        String dimension = level.dimension().location().toString();
        // What the hopper pushes out is an insert into its target; what it pulls in is an extract from its source.
        boolean insert = move.to() != null && (move.from() == null || move.from().equals(hopper));
        BlockPos pos = insert ? move.to() : move.from();
        BlockPos other = insert ? move.from() : move.to();
        BlockPos counterpart = other == null ? pos : other;
        byte[] raw = ("{\"capture\":\"" + captureName + "\""
                + (other == null ? ",\"endpoint\":\"unknown\"" : "") + "}").getBytes(StandardCharsets.UTF_8);
        boolean accepted = InternalObservationService.getInstance().submitRoutineTransfer(
                new InternalObservationService.InternalObservation(
                        System.currentTimeMillis(), insert ? "HOPPER_INSERT" : "HOPPER_EXTRACT",
                        ContainerInteractionTracker.UNKNOWN_CALLER_UUID,
                        ContainerInteractionTracker.UNKNOWN_CALLER_NAME,
                        dimension, counterpart.getX(), counterpart.getY(), counterpart.getZ(),
                        dimension, (double) pos.getX(), (double) pos.getY(), (double) pos.getZ(),
                        "CONTAINER", move.item().itemId(), raw,
                        move.item(), move.amount(), null, null));
        if (!accepted) {
            reportFailure("the capture queue is full");
        }
    }

    private static void reportSkipped() {
        long skipped = SKIPPED_SNAPSHOTS.incrementAndGet();
        if (skipped == 1 || skipped % 100_000 == 0) {
            LOGGER.warn("ItemGraph skipped {} hopper snapshots next to containers larger than {} slots",
                    skipped, MAX_TOTAL_SLOTS);
        }
    }

    private static void reportFailure(String reason) {
        long failures = CAPTURE_FAILURES.incrementAndGet();
        if (failures == 1 || failures % 1_000 == 0) {
            LOGGER.warn("ItemGraph omitted hopper evidence ({} total); latest reason: {}", failures, reason);
        }
    }
}
