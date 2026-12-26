package com.itemgraph.canon;

import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads what an item carries inside: shulker boxes and every other item with the vanilla
 * {@code container} component, and bundles. Holders inside holders are followed.
 */
public final class ItemContents {
    public static final List<String> COMPONENT_IDS = List.of("minecraft:container", "minecraft:bundle_contents");
    /** Deeper nesting is impossible in the vanilla game; the bound protects against crafted item data. */
    private static final int MAX_DEPTH = 4;
    /** Different items remembered per holder. A vanilla shulker box without bundles has at most 27. */
    static final int MAX_KINDS = 256;

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private ItemContents() { }

    static List<ItemContent> of(DataComponentMap components) {
        if (components == null) return List.of();
        ItemContainerContents container = components.get(DataComponents.CONTAINER);
        BundleContents bundle = components.get(DataComponents.BUNDLE_CONTENTS);
        List<ItemStack> stacks = new ArrayList<>();
        if (container != null) container.nonEmptyItems().forEach(stacks::add);
        if (bundle != null) bundle.items().forEach(stacks::add);
        return of(stacks);
    }

    private static List<ItemContent> of(List<ItemStack> stacks) {
        int depth = DEPTH.get();
        if (stacks.isEmpty() || depth >= MAX_DEPTH) return List.of();
        DEPTH.set(depth + 1);
        try {
            Map<CanonicalItem, Long> counts = new LinkedHashMap<>();
            for (ItemStack stack : stacks) {
                if (stack == null || stack.isEmpty()) continue;
                CanonicalItem item = ItemCanonicalizer.canonicalizeStack(stack);
                add(counts, item, stack.getCount());
                for (ItemContent nested : item.contents()) {
                    add(counts, nested.item(), (long) nested.count() * stack.getCount());
                }
            }
            List<ItemContent> contents = new ArrayList<>(counts.size());
            counts.forEach((item, count) -> contents.add(new ItemContent(item, (int) Math.min(Integer.MAX_VALUE, count))));
            return contents;
        } finally {
            if (depth == 0) DEPTH.remove();
            else DEPTH.set(depth);
        }
    }

    private static void add(Map<CanonicalItem, Long> counts, CanonicalItem item, long count) {
        if (counts.containsKey(item) || counts.size() < MAX_KINDS) counts.merge(item, count, Long::sum);
    }

    /** Reads the contents back from a stored component value; empty when the value can no longer be read. */
    static List<ItemContent> fromStored(String componentId, String canonicalValue) {
        try {
            var id = net.minecraft.resources.ResourceLocation.tryParse(componentId);
            DataComponentType<?> type = id == null ? null : BuiltInRegistries.DATA_COMPONENT_TYPE.get(id);
            if (type == null || type.codec() == null) return List.of();
            Object value = type.codec().parse(RegistryOps.create(JsonOps.INSTANCE,
                    ItemCanonicalizer.registryAccessOrFallback()), JsonParser.parseString(canonicalValue)).result().orElse(null);
            if (value instanceof ItemContainerContents container) {
                List<ItemStack> stacks = new ArrayList<>();
                container.nonEmptyItems().forEach(stacks::add);
                return of(stacks);
            }
            if (value instanceof BundleContents bundle) {
                List<ItemStack> stacks = new ArrayList<>();
                bundle.items().forEach(stacks::add);
                return of(stacks);
            }
            return List.of();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }
}
