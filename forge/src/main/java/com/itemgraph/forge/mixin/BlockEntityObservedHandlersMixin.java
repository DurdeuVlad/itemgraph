package com.itemgraph.forge.mixin;

import com.itemgraph.listener.ContainerCapabilityObserver;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Lets a block entity carry the observing item handlers already handed out for it. */
@Mixin(BlockEntity.class)
public abstract class BlockEntityObservedHandlersMixin implements ContainerCapabilityObserver.Holder {
    @Unique private ContainerCapabilityObserver itemgraph$handlerObserver;

    @Override
    public ContainerCapabilityObserver itemgraph$getHandlerObserver() {
        return itemgraph$handlerObserver;
    }

    @Override
    public void itemgraph$setHandlerObserver(ContainerCapabilityObserver observer) {
        itemgraph$handlerObserver = observer;
    }
}
