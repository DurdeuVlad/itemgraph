package com.itemgraph.fabric.gametest;

import com.itemgraph.gametest.BlockPlacementConformanceFixture;
import com.itemgraph.gametest.GameTestValues;
import com.itemgraph.gametest.WorkstationConformanceFixture;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Fabric live-server acceptance for workstation and block placement evidence. */
public final class WorkstationGameTests implements FabricGameTest {
    @GameTest(template = "itemgraph:empty", batch = "itemgraph_workstations", timeoutTicks = 1_000)
    public void workstationMenusPersistConsumedAndProducedItems(GameTestHelper helper) {
        WorkstationConformanceFixture.run(helper, GameTestValues.mockServerPlayerInLevel(helper));
    }

    @GameTest(template = "itemgraph:empty", batch = "itemgraph_block_placement", timeoutTicks = 1_000)
    public void placedBlocksAreRecordedInEveryGameMode(GameTestHelper helper) {
        BlockPlacementConformanceFixture.run(helper, GameTestValues.mockServerPlayerInLevel(helper), true);
    }
}
