package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.capture.LootTableIds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootDataManager;
import net.minecraft.world.level.storage.loot.LootDataType;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Mixin justification: on Fabric 1.20.1 neither {@code LootTable} nor Fabric API exposes a table's
 * id, and scanning every table for each dropped block would be too slow. The index lives in the
 * manager because a data pack reload creates a new manager.
 */
@Mixin(LootDataManager.class)
public abstract class LootDataManagerMixin implements LootTableIds {
    // Volatile because chunk workers generate chest loot too.
    @Unique private volatile Map<LootTable, ResourceLocation> itemgraph$ids;

    @Override
    public ResourceLocation itemgraph$idOf(LootTable table) {
        Map<LootTable, ResourceLocation> ids = itemgraph$ids;
        if (ids == null) {
            LootDataManager manager = (LootDataManager) (Object) this;
            ids = new IdentityHashMap<>();
            for (ResourceLocation id : manager.getKeys(LootDataType.TABLE)) {
                ids.put(manager.getLootTable(id), id);
            }
            itemgraph$ids = ids;
        }
        return ids.get(table);
    }
}
