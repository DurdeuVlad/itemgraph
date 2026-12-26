package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.FabricNativeAuditEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tells when a player's block break is over. Fabric's own event after a break runs before the block drops
 * its items, so it cannot tell that a shulker box dropped with its contents.
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeMixin {
    @Inject(method = "destroyBlock", at = @At("RETURN"))
    private void itemgraph$finishContainerBreak(BlockPos position, CallbackInfoReturnable<Boolean> callback) {
        FabricNativeAuditEventListener.finishContainerBreak(position);
    }
}
