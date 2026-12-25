package com.itemgraph.listener;

import net.minecraft.server.level.ServerPlayer;

/**
 * Called by both loaders right before and right after the server applies one click of a player to the
 * open screen. Hoppers and machines run between clicks, so what changes in here is the player's work.
 */
public final class ContainerClicks {
    private ContainerClicks() { }

    public static void begin(ServerPlayer player) {
        ContainerInteractionTracker.getInstance().beginClick(player.getUUID());
        MenuTransferTracker.beginClick(player);
    }

    public static void end(ServerPlayer player) {
        ContainerInteractionTracker.getInstance().endClick(player.getUUID());
        MenuTransferTracker.endClick(player);
    }
}
