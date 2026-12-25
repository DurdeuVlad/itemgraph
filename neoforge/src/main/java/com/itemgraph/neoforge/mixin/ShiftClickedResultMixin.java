package com.itemgraph.neoforge.mixin;

import com.itemgraph.audit.ShiftClickedResult;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.ItemCombinerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Keeps the clicked stack while anvil, smithing and grindstone menus handle a shift-click. */
@Mixin({ItemCombinerMenu.class, GrindstoneMenu.class})
public abstract class ShiftClickedResultMixin implements ShiftClickedResult {
    @Unique private ItemStack itemgraph$shiftClicked = ItemStack.EMPTY;

    @WrapMethod(method = "quickMoveStack")
    private ItemStack itemgraph$keepClickedStack(Player player, int slot, Operation<ItemStack> original) {
        var slots = ((AbstractContainerMenu) (Object) this).slots;
        itemgraph$shiftClicked = slot >= 0 && slot < slots.size()
                ? slots.get(slot).getItem().copy() : ItemStack.EMPTY;
        try {
            return original.call(player, slot);
        } finally {
            itemgraph$shiftClicked = ItemStack.EMPTY;
        }
    }

    @Override
    public ItemStack itemgraph$shiftClickedStack() {
        // Null only while a superclass constructor runs, before this field is set.
        return itemgraph$shiftClicked == null ? ItemStack.EMPTY : itemgraph$shiftClicked;
    }
}
