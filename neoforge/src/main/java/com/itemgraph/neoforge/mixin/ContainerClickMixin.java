package com.itemgraph.neoforge.mixin;

import com.itemgraph.listener.ContainerClicks;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Separates what a click moved from what hoppers and machines move while the screen is open.
 * No event of either loader surrounds a click, and screens of other mods may override
 * {@code clicked}, so the hook is around its only call for a click packet.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ContainerClickMixin {
    private static final String CLICKED = "Lnet/minecraft/world/inventory/AbstractContainerMenu;clicked("
            + "IILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/entity/player/Player;)V";

    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleContainerClick", at = @At(value = "INVOKE", target = CLICKED), require = 1)
    private void itemgraph$beginClick(ServerboundContainerClickPacket packet, CallbackInfo callback) {
        ContainerClicks.begin(player);
    }

    @Inject(method = "handleContainerClick", at = @At(value = "INVOKE", target = CLICKED,
            shift = At.Shift.AFTER), require = 1)
    private void itemgraph$endClick(ServerboundContainerClickPacket packet, CallbackInfo callback) {
        ContainerClicks.end(player);
    }
}
