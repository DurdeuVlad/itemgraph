package com.itemgraph.listener;

import com.itemgraph.automation.HopperTransferCapture;
import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.ingest.InternalObservationService;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Non-invasive {@link IItemHandler} wrapper that observes capability-mediated item
 * insertions and extractions on vanilla container block entities (0.2.0 — Issue 4).
 *
 * <h2>What this observes</h2>
 * <p>This wrapper observes item changes made through a block's {@code IItemHandler}
 * capability. The interface does not identify its caller, so rows use
 * {@code CAPABILITY_INSERT}/{@code CAPABILITY_EXTRACT} and an UNKNOWN remote endpoint;
 * a hopper, pipe, or modded interface is not asserted without direct evidence. Player
 * GUI clicks mutate the menu's {@code Container} directly and are observed by
 * {@link ContainerInteractionTracker} session net deltas instead.
 *
 * <h2>Simulation guard</h2>
 * <p>IItemHandler callers first call with {@code simulate=true} to preview the
 * result. Only {@code simulate=false} with a real quantity moved emits.
 *
 * <h2>Session reconciliation</h2>
 * <p>While a player has the container open the wrapper reports the signed delta to
 * {@link ContainerInteractionTracker}. Accepted rows are excluded from player session
 * deltas; a queue rejection is retained as unresolved and retried at session close.
 */
public class ContainerCapabilityWrapper implements IItemHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerCapabilityWrapper.class);

    public static final String UNKNOWN_CALLER_UUID = ContainerInteractionTracker.UNKNOWN_CALLER_UUID;
    public static final String UNKNOWN_CALLER_NAME = ContainerInteractionTracker.UNKNOWN_CALLER_NAME;

    private final IItemHandler delegate;
    private final BlockPos pos;
    private final ResourceKey<Level> dimension;

    public ContainerCapabilityWrapper(IItemHandler delegate, BlockPos pos, ResourceKey<Level> dimension) {
        this.delegate = delegate;
        this.pos = pos;
        this.dimension = dimension;
    }

    /** Wraps {@code delegate}, keeping {@link IItemHandlerModifiable} when it has it. */
    static ContainerCapabilityWrapper of(IItemHandler delegate, BlockPos pos, ResourceKey<Level> dimension) {
        return delegate instanceof IItemHandlerModifiable modifiable
                ? new ContainerCapabilityObserver.Modifiable(modifiable, pos, dimension)
                : new ContainerCapabilityWrapper(delegate, pos, dimension);
    }

    // -------------------------------------------------------------------------
    // IItemHandler delegation — unmodified behaviour, observation-only side effects
    // -------------------------------------------------------------------------

    @Override
    public int getSlots() {
        return delegate.getSlots();
    }

    @Override
    public ItemStack getStackInSlot(int slot) {
        return delegate.getStackInSlot(slot);
    }

    @Override
    public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
        ItemStack remainder = delegate.insertItem(slot, stack, simulate);
        if (shouldEmit(simulate, stack.getCount(), remainder.getCount())) {
            int movedCount = stack.getCount() - remainder.getCount();
            ItemStack movedStack = stack.copyWithCount(movedCount);
            emitObservation("INSERT", movedStack);
        }
        return remainder;
    }

    @Override
    public ItemStack extractItem(int slot, int amount, boolean simulate) {
        ItemStack extracted = delegate.extractItem(slot, amount, simulate);
        if (shouldEmit(simulate, extracted.getCount(), 0)) {
            emitObservation("EXTRACT", extracted);
        }
        return extracted;
    }

    @Override
    public int getSlotLimit(int slot) {
        return delegate.getSlotLimit(slot);
    }

    @Override
    public boolean isItemValid(int slot, ItemStack stack) {
        return delegate.isItemValid(slot, stack);
    }

    // -------------------------------------------------------------------------
    // Observation writing
    // -------------------------------------------------------------------------

    /**
     * Whether a completed {@code insertItem}/{@code extractItem} call represents a
     * real transfer worth observing: not a simulation ({@code simulate=false}) and
     * the remainder/result count differs from the requested amount (items actually
     * moved). For extractions pass {@code remainder=0}: any non-empty result
     * counts as moved.
     */
    static boolean shouldEmit(boolean simulate, int requestedCount, int remainderCount) {
        return !simulate && requestedCount != remainderCount;
    }

    /** Observes a slot overwritten through {@link IItemHandlerModifiable#setStackInSlot}. */
    final void emitReplacement(ItemStack before, ItemStack after) {
        if (ItemStack.isSameItemSameTags(before, after)) {
            int change = after.getCount() - before.getCount();
            if (change != 0) {
                emitObservation(change > 0 ? "INSERT" : "EXTRACT", after.copyWithCount(Math.abs(change)));
            }
            return;
        }
        if (!before.isEmpty()) {
            emitObservation("EXTRACT", before);
        }
        if (!after.isEmpty()) {
            emitObservation("INSERT", after);
        }
    }

    private void emitObservation(String direction, ItemStack stack) {
        try {
            CanonicalItem canonical = ItemCanonicalizer.canonicalizeStack(stack);
            if (HopperTransferCapture.isWatching(dimension.location().toString(), pos)) {
                // The hopper capture stores this change with its action. Only keep player
                // session totals correct here, or the same items would be counted twice.
                recordSessionDelta(direction, stack.getCount(), canonical, true);
                return;
            }
            submitObservation(direction, stack.getCount(), canonical);
        } catch (Exception e) {
            LOGGER.error("ContainerCapabilityWrapper: error submitting observation for {} at {}", direction, pos, e);
        }
    }

    /**
     * Builds and submits the observation for a completed capability-mediated transfer.
     * The remote endpoint is not knowable from an {@code IItemHandler} call, so persistence
     * anchors the row to this container and leaves the other endpoint UNKNOWN rather than
     * fabricating a self-referencing edge.
     *
     * <p>Package-private for unit tests: a bare {@code gradlew test} JVM cannot
     * bootstrap Minecraft items, so the {@link ItemStack}-based path cannot be
     * exercised directly. Tests drive this method with an explicit
     * {@link CanonicalItem} instead.
     */
    boolean submitObservation(String direction, int amount, CanonicalItem canonical) {
        String actionType = "INSERT".equals(direction) ? "CAPABILITY_INSERT" : "CAPABILITY_EXTRACT";
        String levelId = dimension.location().toString();
        byte[] rawData = "{\"capture\":\"item_handler_capability\",\"caller\":\"unknown\"}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        InternalObservationService service = InternalObservationService.getInstance();
        InternalObservationService.InternalObservation transfer =
                new InternalObservationService.InternalObservation(
                        System.currentTimeMillis(),
                        actionType,
                        UNKNOWN_CALLER_UUID,
                        UNKNOWN_CALLER_NAME,
                        levelId,
                        pos.getX(), pos.getY(), pos.getZ(),
                        levelId,
                        (double) pos.getX(), (double) pos.getY(), (double) pos.getZ(),
                        "CONTAINER",
                        canonical.itemId(),
                        rawData,
                        canonical,
                        amount,
                        null,
                        null
                );
        boolean persisted = service.mergeRoutineTransfer(transfer) || service.submit(transfer);
        recordSessionDelta(direction, amount, canonical, persisted);
        return persisted;
    }

    private void recordSessionDelta(String direction, int amount, CanonicalItem canonical, boolean persisted) {
        long delta = "INSERT".equals(direction) ? amount : -amount;
        ContainerInteractionTracker.getInstance().recordCapabilityDelta(
                new ContainerInteractionTracker.ContainerKey(
                        dimension.location().toString(), pos.getX(), pos.getY(), pos.getZ()),
                canonical,
                delta,
                persisted);
    }
}
