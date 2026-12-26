package com.itemgraph.gametest;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** NeoForge live-server acceptance for items players take from workstations, drop onto piles, and store. */
@GameTestHolder("itemgraph")
@PrefixGameTestTemplate(false)
public final class PlayerActionGameTests {
    private PlayerActionGameTests() { }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_workstations",
            timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public static void workstationMenusPersistConsumedAndProducedItems(GameTestHelper helper) {
        WorkstationConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel(), false);
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_merged_drop",
            timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public static void dropAbsorbedByAPileStaysThePlayersDrop(GameTestHelper helper) {
        MergedDropConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_drained_deposit",
            timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public static void depositThatAHopperTakesAwayStaysThePlayersDeposit(GameTestHelper helper) {
        DrainedDepositConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_block_placement",
            timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public static void placedBlocksAreRecordedInEveryGameMode(GameTestHelper helper) {
        BlockPlacementConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel(), false);
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_filled_container",
            timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public static void itemsInACarriedShulkerBoxKeepTheirTrail(GameTestHelper helper) {
        FilledContainerConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }
}
