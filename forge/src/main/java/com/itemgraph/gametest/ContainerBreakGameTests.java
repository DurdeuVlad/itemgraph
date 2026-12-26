package com.itemgraph.gametest;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** Forge live-server acceptance for player-broken inventory blocks. */
@GameTestHolder("itemgraph")
@PrefixGameTestTemplate(false)
public final class ContainerBreakGameTests {
    private static final ThreadLocal<BlockPos> CANCELED_BREAK_POSITION = new ThreadLocal<>();

    static {
        MinecraftForge.EVENT_BUS.addListener(ContainerBreakGameTests::cancelSelectedBreak);
    }

    private ContainerBreakGameTests() { }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_container_break",
            timeoutTicks = 1_000)
    public static void successfulPlayerBreakPersistsExactContainerContents(GameTestHelper helper) {
        ServerPlayer player = GameTestValues.mockServerPlayerInLevel(helper);
        ContainerBreakConformanceFixture.run(helper, player, "forge",
                ContainerBreakGameTests::attemptCanceledBreak);
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_filled_container",
            timeoutTicks = 1_000)
    public static void itemsInACarriedShulkerBoxKeepTheirTrail(GameTestHelper helper) {
        FilledContainerConformanceFixture.run(helper, GameTestValues.mockServerPlayerInLevel(helper));
    }

    private static void cancelSelectedBreak(BlockEvent.BreakEvent event) {
        BlockPos selected = CANCELED_BREAK_POSITION.get();
        if (selected != null && selected.equals(event.getPos())) event.setCanceled(true);
    }

    private static boolean attemptCanceledBreak(ServerPlayer player, BlockPos position) {
        CANCELED_BREAK_POSITION.set(position.immutable());
        try {
            return player.gameMode.destroyBlock(position);
        } finally {
            CANCELED_BREAK_POSITION.remove();
        }
    }
}
