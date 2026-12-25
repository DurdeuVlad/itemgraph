package com.itemgraph.listener;

import net.minecraft.world.item.ItemStack;

import java.util.Objects;

/** One item with its tag, without its count. */
record StackKey(ItemStack one) {
    static StackKey of(ItemStack stack) {
        return new StackKey(stack.copyWithCount(1));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StackKey key && ItemStack.isSameItemSameTags(one, key.one);
    }

    @Override
    public int hashCode() {
        return Objects.hash(one.getItem(), one.getTag());
    }
}
