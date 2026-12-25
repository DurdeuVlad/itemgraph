package com.itemgraph.listener;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MenuTransferTrackerTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable ignored) {
            // The classes needed here load without a complete registry.
        }
    }

    @Test
    void onlyOppositeChangesOfThePlayerConfirmATransfer() {
        assertEquals(5, MenuTransferTracker.confirmed(5, -5));
        assertEquals(-5, MenuTransferTracker.confirmed(-5, 5));
        assertEquals(3, MenuTransferTracker.confirmed(5, -3), "a pipe added the other 2");
        assertEquals(0, MenuTransferTracker.confirmed(1, 0), "a filter ghost costs the player nothing");
        assertEquals(0, MenuTransferTracker.confirmed(-4, 0), "a machine used its input");
        assertEquals(0, MenuTransferTracker.confirmed(4, 4));
    }

    @Test
    void anUnreadableScreenOfAnotherModStillOpens() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        AbstractContainerMenu broken = mock(AbstractContainerMenu.class); // Has no slot list at all.
        assertDoesNotThrow(() -> MenuTransferTracker.open(player, broken, new BlockPos(1, 2, 3)));
        assertDoesNotThrow(() -> MenuTransferTracker.close(player));
    }
}
