package com.itemgraph.gametest;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** Forge live-server acceptance for workstation and block placement evidence. */
@GameTestHolder("itemgraph")
@PrefixGameTestTemplate(false)
public final class WorkstationGameTests {
    private WorkstationGameTests() { }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_workstations",
            timeoutTicks = 1_000)
    public static void workstationMenusPersistConsumedAndProducedItems(GameTestHelper helper) {
        WorkstationConformanceFixture.run(helper, GameTestValues.mockServerPlayerInLevel(helper));
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "itemgraph_block_placement",
            timeoutTicks = 1_000)
    public static void placedBlocksAreRecordedInEveryGameMode(GameTestHelper helper) {
        BlockPlacementConformanceFixture.run(helper, GameTestValues.mockServerPlayerInLevel(helper), false);
    }
}
