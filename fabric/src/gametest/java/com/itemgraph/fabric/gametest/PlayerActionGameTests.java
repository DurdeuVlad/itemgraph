package com.itemgraph.fabric.gametest;

import com.itemgraph.gametest.BlockPlacementConformanceFixture;
import com.itemgraph.gametest.DrainedDepositConformanceFixture;
import com.itemgraph.gametest.FilledContainerConformanceFixture;
import com.itemgraph.gametest.MergedDropConformanceFixture;
import com.itemgraph.gametest.WorkstationConformanceFixture;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Fabric live-server acceptance for items players take from workstations, drop onto piles, and store. */
public final class PlayerActionGameTests implements FabricGameTest {
    @GameTest(template = "fabric-gametest-api-v1:empty", batch = "itemgraph_workstations", timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public void workstationMenusPersistConsumedAndProducedItems(GameTestHelper helper) {
        WorkstationConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel(), true);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", batch = "itemgraph_merged_drop", timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public void dropAbsorbedByAPileStaysThePlayersDrop(GameTestHelper helper) {
        MergedDropConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", batch = "itemgraph_drained_deposit", timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public void depositThatAHopperTakesAwayStaysThePlayersDeposit(GameTestHelper helper) {
        DrainedDepositConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", batch = "itemgraph_block_placement", timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public void placedBlocksAreRecordedInEveryGameMode(GameTestHelper helper) {
        BlockPlacementConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel(), true);
    }

    @GameTest(template = "fabric-gametest-api-v1:empty", batch = "itemgraph_filled_container", timeoutTicks = 1_000)
    @SuppressWarnings("removal")
    public void itemsInACarriedShulkerBoxKeepTheirTrail(GameTestHelper helper) {
        FilledContainerConformanceFixture.run(helper, helper.makeMockServerPlayerInLevel());
    }
}
