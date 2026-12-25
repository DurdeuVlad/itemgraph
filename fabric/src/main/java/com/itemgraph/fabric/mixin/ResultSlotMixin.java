package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.FabricNativeAuditEventListener;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures crafting results a player takes. {@code checkTakeAchievements} runs for a normal click
 * and for a shift-click; {@code onTake} only sees an emptied stack after a shift-click.
 */
@Mixin(ResultSlot.class)
public abstract class ResultSlotMixin {
    @Shadow @Final private CraftingContainer craftSlots;
    @Shadow @Final private Player player;
    @Shadow private int removeCount;

    @Inject(method = "checkTakeAchievements", at = @At("HEAD"))
    private void itemgraph$recordCraft(ItemStack output, CallbackInfo callback) {
        if (removeCount > 0 && player instanceof ServerPlayer serverPlayer) {
            FabricNativeAuditEventListener.onCrafted(serverPlayer, craftSlots, output.copyWithCount(removeCount));
        }
    }
}
