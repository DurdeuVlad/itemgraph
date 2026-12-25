package com.itemgraph.fabric.capture;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootTable;

/** Finds the id a loot table was loaded under. Implemented by the server's loot data manager. */
public interface LootTableIds {
    /** The table's id, or null for a table that data packs did not define. */
    ResourceLocation itemgraph$idOf(LootTable table);
}
