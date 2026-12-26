package com.itemgraph.canon;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads what an item carries inside: shulker boxes and every other item that keeps
 * {@code Items} for the block it places, and bundles. Holders inside holders are followed.
 */
public final class ItemContents {
    public static final List<String> COMPONENT_IDS = List.of("minecraft:block_entity_data", "minecraft:bundle_contents");
    /** Deeper nesting is impossible in the vanilla game; the bound protects against crafted item data. */
    private static final int MAX_DEPTH = 4;
    /** Different items remembered per holder. A vanilla shulker box without bundles has at most 27. */
    static final int MAX_KINDS = 256;

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private ItemContents() { }

    static List<ItemContent> of(CompoundTag tag) {
        if (tag == null) return List.of();
        List<ItemStack> stacks = new ArrayList<>();
        if (tag.get("BlockEntityTag") instanceof CompoundTag block) addStacks(stacks, block.get("Items"));
        addStacks(stacks, tag.get("Items"));
        return of(stacks);
    }

    private static void addStacks(List<ItemStack> stacks, Tag items) {
        if (!(items instanceof ListTag list)) return;
        for (Tag entry : list) {
            // A copy, because the game writes a missing Damage value into the tag it loads a tool from.
            if (entry instanceof CompoundTag stack) stacks.add(ItemStack.of(stack.copy()));
        }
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
            Tag value = tag(JsonParser.parseString(canonicalValue));
            List<ItemStack> stacks = new ArrayList<>();
            addStacks(stacks, value instanceof CompoundTag block && COMPONENT_IDS.get(0).equals(componentId)
                    ? block.get("Items") : value);
            return of(stacks);
        } catch (RuntimeException | StackOverflowError unreadable) {
            return List.of();
        }
    }

    /**
     * The reverse of {@link ItemTagComponents#canonicalJson}. That form does not keep which number or list type
     * a value had, and gives the same text again for the types chosen here, so fingerprints stay the same.
     */
    private static Tag tag(JsonElement json) {
        if (json instanceof JsonObject object) {
            CompoundTag compound = new CompoundTag();
            object.entrySet().forEach(entry -> compound.put(entry.getKey(), tag(entry.getValue())));
            return compound;
        }
        if (json instanceof JsonArray array) {
            ListTag list = new ListTag();
            for (JsonElement element : array) {
                Tag value = tag(element);
                // A list holds one type, so whole numbers between fractions become fractions too.
                if (value instanceof LongTag whole && !list.isEmpty() && list.get(0) instanceof DoubleTag) {
                    value = DoubleTag.valueOf(whole.getAsDouble());
                } else if (value instanceof DoubleTag && !list.isEmpty() && list.get(0) instanceof LongTag) {
                    ListTag fractions = new ListTag();
                    list.forEach(earlier -> fractions.add(DoubleTag.valueOf(((LongTag) earlier).getAsDouble())));
                    list = fractions;
                }
                list.add(value);
            }
            return list;
        }
        JsonPrimitive primitive = json.getAsJsonPrimitive();
        if (!primitive.isNumber()) return StringTag.valueOf(primitive.getAsString());
        BigDecimal number = primitive.getAsBigDecimal();
        try {
            return LongTag.valueOf(number.longValueExact());
        } catch (ArithmeticException fraction) {
            return DoubleTag.valueOf(number.doubleValue());
        }
    }
}
