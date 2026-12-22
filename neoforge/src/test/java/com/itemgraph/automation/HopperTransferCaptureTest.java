package com.itemgraph.automation;

import com.itemgraph.automation.HopperTransferCapture.Delta;
import com.itemgraph.automation.HopperTransferCapture.Move;
import com.itemgraph.automation.HopperTransferCapture.Slots;
import com.itemgraph.canon.ItemCanonicalizer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class HopperTransferCaptureTest {
    private static final BlockPos HOPPER = new BlockPos(0, 64, 0);
    private static final BlockPos TARGET = HOPPER.east();

    @BeforeAll
    static void bootstrap() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable ignored) {
            // The registries used here are ready even when loader-only bootstrap steps fail.
        }
    }

    private static Slots slots(ItemStack... stacks) {
        Item[] items = new Item[stacks.length];
        DataComponentPatch[] patches = new DataComponentPatch[stacks.length];
        int[] counts = new int[stacks.length];
        for (int slot = 0; slot < stacks.length; slot++) {
            if (!stacks[slot].isEmpty()) {
                items[slot] = stacks[slot].getItem();
                patches[slot] = stacks[slot].getComponentsPatch();
                counts[slot] = stacks[slot].getCount();
            }
        }
        return new Slots(items, patches, counts);
    }

    private static ItemStack dirt(int count) {
        return new ItemStack(Items.DIRT, count);
    }

    @Test
    void aMovedItemProducesOneConservingPairOfDeltas() {
        var dirt = ItemCanonicalizer.canonicalizeStack(dirt(1));
        List<Delta> deltas = HopperTransferCapture.deltas(
                Map.of(HOPPER, slots(dirt(1), new ItemStack(Items.STONE, 2)), TARGET, slots(ItemStack.EMPTY)),
                Map.of(HOPPER, slots(ItemStack.EMPTY, new ItemStack(Items.STONE, 2)), TARGET, slots(dirt(1))));
        assertEquals(2, deltas.size());
        assertTrue(deltas.contains(new Delta(HOPPER, dirt, 1, false)));
        assertTrue(deltas.contains(new Delta(TARGET, dirt, 1, true)));
    }

    @Test
    void aHopperMoveNamesBothContainersAndNeverCountsAnItemTwice() {
        BlockPos above = HOPPER.above();
        var dirt = ItemCanonicalizer.canonicalizeStack(dirt(1));
        // Pushed one dirt out and pulled one in: the hopper itself did not change.
        assertEquals(List.of(new Move(HOPPER, TARGET, dirt, 1), new Move(above, HOPPER, dirt, 1)),
                HopperTransferCapture.moves(HOPPER, List.of(
                        new Delta(TARGET, dirt, 1, true), new Delta(above, dirt, 1, false))));
        // Picked up a dropped stack of four while pushing one out.
        assertEquals(List.of(new Move(HOPPER, TARGET, dirt, 1), new Move(null, HOPPER, dirt, 4)),
                HopperTransferCapture.moves(HOPPER, List.of(
                        new Delta(HOPPER, dirt, 3, true), new Delta(TARGET, dirt, 1, true))));
        // The target is not a container the watcher can read.
        assertEquals(List.of(new Move(HOPPER, null, dirt, 1)),
                HopperTransferCapture.moves(HOPPER, List.of(new Delta(HOPPER, dirt, 1, false))));
    }

    @Test
    void itemsWithDifferentComponentsStayDistinct() {
        ItemStack named = dirt(3);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Evidence"));
        List<Delta> deltas = HopperTransferCapture.deltas(
                Map.of(TARGET, slots(dirt(3))), Map.of(TARGET, slots(named)));
        assertEquals(2, deltas.size(), "same item and count, but the name changed");
        assertEquals(0, deltas.stream().mapToInt(d -> d.inserted() ? d.amount() : -d.amount()).sum());
    }

    @Test
    void reorderingSlotsInsideOneContainerIsNotATransfer() {
        assertEquals(List.of(), HopperTransferCapture.deltas(
                Map.of(TARGET, slots(dirt(5), ItemStack.EMPTY)), Map.of(TARGET, slots(ItemStack.EMPTY, dirt(5)))));
    }

    @Test
    void theSnapshotKeepsTheOldItemAfterTheLiveStackIsEmptied() {
        ItemStack live = dirt(1);
        Slots before = slots(live);
        live.shrink(1);
        assertEquals(List.of(new Delta(HOPPER, ItemCanonicalizer.canonicalizeStack(dirt(1)), 1, false)),
                HopperTransferCapture.deltas(Map.of(HOPPER, before), Map.of(HOPPER, slots(live))));
    }

    @Test
    void anUnloadedOrReplacedContainerInvalidatesTheAfterSnapshot() {
        ServerLevel level = mock(ServerLevel.class);
        assertNull(HopperTransferCapture.snapshot(level, List.of(TARGET), true));
        verify(level, never()).getBlockEntity(TARGET);
        when(level.hasChunkAt(TARGET)).thenReturn(true);
        assertNull(HopperTransferCapture.snapshot(level, List.of(TARGET), true));
        assertEquals(Map.of(), HopperTransferCapture.snapshot(level, List.of(TARGET), false));
    }

    @Test
    void anUnopenedLootChestIsNeverRead() {
        ServerLevel level = mock(ServerLevel.class);
        BlockEntity chest = mock(BlockEntity.class, withSettings().extraInterfaces(RandomizableContainer.class));
        when(level.hasChunkAt(TARGET)).thenReturn(true);
        when(level.getBlockEntity(TARGET)).thenReturn(chest);
        when(((RandomizableContainer) chest).getLootTable()).thenReturn(ResourceKey.create(
                Registries.LOOT_TABLE, ResourceLocation.withDefaultNamespace("chests/simple_dungeon")));

        assertEquals(Map.of(), HopperTransferCapture.snapshot(level, List.of(TARGET), false));
        verify((Container) chest, never()).getItem(anyInt());
    }

    @Test
    void oversizedInventoriesAreSkippedBeforeTheirSlotsAreRead() {
        assertFalse(HopperTransferCapture.slotCountWithinBound(5, Integer.MAX_VALUE));
        assertTrue(HopperTransferCapture.slotCountWithinBound(5, 507));
        assertFalse(HopperTransferCapture.slotCountWithinBound(5, 508));

        ServerLevel level = mock(ServerLevel.class);
        BlockEntity huge = mock(BlockEntity.class, withSettings().extraInterfaces(Container.class));
        when(level.hasChunkAt(TARGET)).thenReturn(true);
        when(level.getBlockEntity(TARGET)).thenReturn(huge);
        when(((Container) huge).getContainerSize()).thenReturn(Integer.MAX_VALUE);
        assertNull(HopperTransferCapture.snapshot(level, List.of(TARGET), false));
        verify((Container) huge, never()).getItem(anyInt());
    }

    @Test
    void equalStacksReuseOneCanonicalItem() {
        var first = ItemCanonicalizer.canonicalizeStack(dirt(1));
        assertNotNull(first.fingerprintHash());
        assertTrue(first == ItemCanonicalizer.canonicalizeStack(dirt(64)));
    }
}
