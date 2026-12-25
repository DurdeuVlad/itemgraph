package com.itemgraph.listener;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Hands out one observing {@link LazyOptional} for each item handler Forge gives a
 * vanilla container block entity.
 *
 * <h2>Why a mixin feeds this class</h2>
 * <p>Forge 1.20.1 has no {@code RegisterCapabilitiesEvent}: vanilla containers answer
 * {@code getCapability} themselves, and {@code AttachCapabilitiesEvent} providers are
 * only asked after the block entity's own answer. No event can therefore see these
 * handlers, so {@code ContainerCapabilityMixin} passes the returned value through
 * {@link #observe}.
 *
 * <h2>Behaviour preservation</h2>
 * <ul>
 *   <li>The wrapper delegates to the exact handler Forge returned, so face rules,
 *       hopper cooldowns and the merged double chest view stay unchanged.</li>
 *   <li>Callers cache the {@code LazyOptional} and listen for its invalidation. The
 *       same original always maps to the same wrapper, and the wrapper is invalidated
 *       together with its original. {@code LazyOptional.lazyMap} does neither.</li>
 *   <li>The original is not resolved here. Resolving a chest looks at its neighbour
 *       block, which must stay the caller's decision.</li>
 * </ul>
 */
public final class ContainerCapabilityObserver {

    /** The vanilla containers for which Forge 1.20.1 exposes an item handler. */
    private static final Set<BlockEntityType<?>> OBSERVED_TYPES = Set.of(
            BlockEntityType.CHEST,
            BlockEntityType.TRAPPED_CHEST,
            BlockEntityType.BARREL,
            BlockEntityType.SHULKER_BOX,
            BlockEntityType.HOPPER,
            BlockEntityType.DISPENSER,
            BlockEntityType.DROPPER,
            BlockEntityType.FURNACE,
            BlockEntityType.BLAST_FURNACE,
            BlockEntityType.SMOKER,
            BlockEntityType.BREWING_STAND,
            BlockEntityType.CHISELED_BOOKSHELF);

    /** Implemented on {@code BlockEntity} by {@code BlockEntityObservedHandlersMixin}. */
    public interface Holder {
        /** The live wrappers of this block entity, or {@code null} before the first one. */
        ContainerCapabilityObserver itemgraph$getHandlerObserver();

        void itemgraph$setHandlerObserver(ContainerCapabilityObserver observer);
    }

    private record Pair(LazyOptional<?> original, LazyOptional<IItemHandler> observed) {
    }

    /** At most one entry per distinct handler, so three for a furnace and one for a chest. */
    private final List<Pair> pairs = new ArrayList<>(1);

    private ContainerCapabilityObserver() {
    }

    /**
     * Returns the observing wrapper for {@code original}, or {@code original} itself when
     * there is nothing to observe: an empty optional, a client level, a block entity
     * without a level, or a block entity type that belongs to another mod.
     */
    public static LazyOptional<?> observe(BlockEntity blockEntity, LazyOptional<?> original) {
        Level level = blockEntity.getLevel();
        if (level == null || level.isClientSide() || !original.isPresent()
                || !OBSERVED_TYPES.contains(blockEntity.getType())) {
            return original;
        }
        Holder holder = (Holder) blockEntity;
        ContainerCapabilityObserver observer = holder.itemgraph$getHandlerObserver();
        if (observer == null) {
            observer = new ContainerCapabilityObserver();
            holder.itemgraph$setHandlerObserver(observer);
        }
        return observer.wrap(blockEntity, level, original);
    }

    private synchronized LazyOptional<?> wrap(BlockEntity blockEntity, Level level, LazyOptional<?> original) {
        for (Pair pair : pairs) {
            // The second test covers a subclass that forwards to an observed superclass
            // method: its result already is a wrapper and must not be wrapped again.
            if (pair.original() == original || pair.observed() == original) {
                return pair.observed();
            }
        }
        var position = blockEntity.getBlockPos().immutable();
        var dimension = level.dimension();
        LazyOptional<IItemHandler> observed = LazyOptional.of(() -> ContainerCapabilityWrapper.of(
                (IItemHandler) original.orElseThrow(
                        () -> new IllegalStateException("Item handler was invalidated while being resolved")),
                position, dimension));
        pairs.add(new Pair(original, observed));
        original.addListener(invalidated -> {
            forget(observed);
            observed.invalidate();
        });
        return observed;
    }

    private synchronized void forget(LazyOptional<IItemHandler> observed) {
        pairs.removeIf(pair -> pair.observed() == observed);
    }

    /** A wrapper that keeps the {@link IItemHandlerModifiable} view callers may cast to. */
    static final class Modifiable extends ContainerCapabilityWrapper implements IItemHandlerModifiable {
        private final IItemHandlerModifiable delegate;

        Modifiable(IItemHandlerModifiable delegate, net.minecraft.core.BlockPos pos,
                   net.minecraft.resources.ResourceKey<Level> dimension) {
            super(delegate, pos, dimension);
            this.delegate = delegate;
        }

        @Override
        public void setStackInSlot(int slot, net.minecraft.world.item.ItemStack stack) {
            var before = delegate.getStackInSlot(slot).copy();
            delegate.setStackInSlot(slot, stack);
            emitReplacement(before, delegate.getStackInSlot(slot));
        }
    }
}
