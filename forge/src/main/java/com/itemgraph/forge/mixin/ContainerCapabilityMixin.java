package com.itemgraph.forge.mixin;

import com.itemgraph.listener.ContainerCapabilityObserver;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Observes the item handlers of vanilla containers at every class that answers
 * {@code getCapability} for them. Forge 1.20.1 offers no event for this, see
 * {@link ContainerCapabilityObserver}.
 */
@Mixin({BaseContainerBlockEntity.class, ChestBlockEntity.class, AbstractFurnaceBlockEntity.class,
        BrewingStandBlockEntity.class, ChiseledBookShelfBlockEntity.class})
public abstract class ContainerCapabilityMixin {
    // getCapability is added by Forge, so it has the same name in development and production.
    @SuppressWarnings("unchecked")
    @ModifyReturnValue(method = "getCapability(Lnet/minecraftforge/common/capabilities/Capability;Lnet/minecraft/core/Direction;)Lnet/minecraftforge/common/util/LazyOptional;",
            at = @At("RETURN"), remap = false)
    private <T> LazyOptional<T> itemgraph$observeItemHandler(LazyOptional<T> original,
                                                             Capability<T> capability, Direction side) {
        if (capability != ForgeCapabilities.ITEM_HANDLER) {
            return original;
        }
        BlockEntity self = (BlockEntity) (Object) this;
        return self.isRemoved() ? original : (LazyOptional<T>) ContainerCapabilityObserver.observe(self, original);
    }
}
