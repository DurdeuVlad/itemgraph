package com.itemgraph.audit;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Implemented by station menus while a player shift-clicks an item out of them.
 *
 * <p>On a shift-click Minecraft first moves the result into the inventory and then calls the result
 * slot's {@code onTake} with the emptied stack, so anvil, smithing and grindstone captures that
 * only read that argument would lose the output.
 */
public interface ShiftClickedResult {
    /** A copy of the clicked stack during a shift-click, otherwise the empty stack. */
    ItemStack itemgraph$shiftClickedStack();

    /** The stack a player took from a result slot, whichever way they clicked it. */
    static ItemStack taken(Player player, ItemStack onTakeStack) {
        if (player != null && player.containerMenu instanceof ShiftClickedResult menu) {
            ItemStack clicked = menu.itemgraph$shiftClickedStack();
            if (!clicked.isEmpty()) {
                return clicked;
            }
        }
        return onTakeStack == null ? ItemStack.EMPTY : onTakeStack;
    }
}
