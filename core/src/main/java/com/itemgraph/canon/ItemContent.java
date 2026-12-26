package com.itemgraph.canon;

/**
 * One kind of item inside another item, such as the diamonds in a shulker box item.
 *
 * @param item  what is inside, canonicalized exactly like a loose stack of it
 * @param count how many of it one holding item carries, over all its slots and nested holders
 */
public record ItemContent(CanonicalItem item, int count) {
    public ItemContent {
        if (item == null || count < 1) throw new IllegalArgumentException("item content needs an item and a count");
    }
}
