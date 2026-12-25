package com.itemgraph.neoforge.mixin;

import com.itemgraph.audit.ShiftClickedResult;
import com.itemgraph.listener.TransformationEventListener;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

/**
 * {@code GrindstoneEvent.OnTakeItem} fires inside the result slot's {@code onTake} but does not
 * carry the result. This hands the taken stack to the listener for the duration of that call.
 */
@Mixin(targets = "net.minecraft.world.inventory.GrindstoneMenu$4")
public abstract class GrindstoneResultSlotMixin {
    @WrapMethod(method = "onTake")
    private void itemgraph$keepTakenResult(Player player, ItemStack onTakeStack, Operation<Void> original) {
        if (player == null || player.level().isClientSide()) {
            original.call(player, onTakeStack);
            return;
        }
        TransformationEventListener.whileTakingGrindstoneResult(
                ShiftClickedResult.taken(player, onTakeStack), () -> original.call(player, onTakeStack));
    }
}
