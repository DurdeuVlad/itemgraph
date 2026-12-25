package com.itemgraph.listener;

import net.minecraft.world.item.ItemStack;

/** One item with its components, without its count. */
record StackKey(ItemStack one) {
    static StackKey of(ItemStack stack) {
        return new StackKey(stack.copyWithCount(1));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StackKey key && ItemStack.isSameItemSameComponents(one, key.one);
    }

    @Override
    public int hashCode() {
        return ItemStack.hashItemAndComponents(one);
    }
}
