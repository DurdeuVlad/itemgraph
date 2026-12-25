package com.itemgraph.fabric.mixin;

import com.itemgraph.automation.PendingLoot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Tells the hopper capture which containers still have loot to generate. */
@Mixin(RandomizableContainerBlockEntity.class)
public abstract class PendingLootMixin implements PendingLoot {
    @Shadow protected ResourceLocation lootTable;

    @Override
    public boolean itemgraph$hasPendingLoot() {
        return lootTable != null;
    }
}
