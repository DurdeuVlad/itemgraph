package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.FabricNativeAuditEventListener;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures furnace results a player takes. {@code checkTakeAchievements} runs for a normal click
 * and for a shift-click; {@code onTake} only sees an emptied stack after a shift-click.
 */
@Mixin(FurnaceResultSlot.class)
public abstract class FurnaceResultSlotMixin {
    @Shadow @Final private Player player;
    @Shadow private int removeCount;

    @Inject(method = "checkTakeAchievements", at = @At("HEAD"))
    private void itemgraph$recordSmelt(ItemStack output, CallbackInfo callback) {
        if (player instanceof ServerPlayer serverPlayer) {
            // Furnace slots do not count a hotbar-key swap, which always takes the whole stack.
            FabricNativeAuditEventListener.onSmelted(serverPlayer,
                    output.copyWithCount(removeCount > 0 ? removeCount : output.getCount()));
        }
    }
}
