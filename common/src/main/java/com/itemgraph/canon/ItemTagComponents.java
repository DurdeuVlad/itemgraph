package com.itemgraph.canon;

import com.google.gson.JsonPrimitive;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * Reads the item tag of Minecraft 1.20.1 as named components.
 *
 * <p>Item components do not exist before Minecraft 1.20.5. ItemGraph's storage and search filters are
 * built on component IDs, so each entry of the tag gets one: entries that became a vanilla component
 * later use that component's ID (for example {@code display.Name} is {@code minecraft:custom_name}),
 * and every other entry is {@code nbt:<name>} with the name in lower case. Values are the tag's own
 * content written as canonical JSON, not the later component format.
 */
public final class ItemTagComponents {
    static final String OTHER_NAMESPACE = "nbt:";
    /** Upper bound for the memory one unpacked GriefLogger tag may take, so a small file cannot fill the heap. */
    private static final long MAX_DECODED_TAG_BYTES = 16L * 1_048_576L;

    private static final Map<String, String> VANILLA_IDS = Map.ofEntries(
            Map.entry("Enchantments", "minecraft:enchantments"),
            Map.entry("StoredEnchantments", "minecraft:stored_enchantments"),
            Map.entry("Damage", "minecraft:damage"),
            Map.entry("Unbreakable", "minecraft:unbreakable"),
            Map.entry("RepairCost", "minecraft:repair_cost"),
            Map.entry("Trim", "minecraft:trim"),
            Map.entry("CustomModelData", "minecraft:custom_model_data"),
            Map.entry("AttributeModifiers", "minecraft:attribute_modifiers"),
            Map.entry("CanDestroy", "minecraft:can_break"),
            Map.entry("CanPlaceOn", "minecraft:can_place_on"),
            Map.entry("BlockEntityTag", "minecraft:block_entity_data"),
            Map.entry("BlockStateTag", "minecraft:block_state"),
            Map.entry("EntityTag", "minecraft:entity_data"),
            Map.entry("Potion", "minecraft:potion_contents"),
            Map.entry("SkullOwner", "minecraft:profile"),
            Map.entry("Items", "minecraft:bundle_contents"),
            Map.entry("ChargedProjectiles", "minecraft:charged_projectiles"),
            Map.entry("Fireworks", "minecraft:fireworks"),
            Map.entry("Explosion", "minecraft:firework_explosion"),
            Map.entry("map", "minecraft:map_id"),
            Map.entry("Decorations", "minecraft:map_decorations"),
            Map.entry("instrument", "minecraft:instrument"),
            Map.entry("Recipes", "minecraft:recipes"));
    private static final Map<String, String> VANILLA_DISPLAY_IDS = Map.of(
            "Name", "minecraft:custom_name",
            "Lore", "minecraft:lore",
            "color", "minecraft:dyed_color",
            "MapColor", "minecraft:map_color");

    private ItemTagComponents() {}

    /** Component IDs offered as suggestions for the {@code component} filter. */
    public static List<String> knownIds() {
        return Stream.concat(
                Stream.concat(VANILLA_IDS.values().stream(), VANILLA_DISPLAY_IDS.values().stream()),
                Stream.of("minecraft:rarity")).sorted().toList();
    }

    /** One tag entry: the name it has in the tag, the component ID it is searched by, and its value. */
    record Entry(String tagPath, String componentId, Tag value) {}

    /** The entries of a tag in a fixed order. Empty {@code display} compounds carry nothing and are left out. */
    static List<Entry> entries(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return List.of();
        }
        Map<String, Entry> entries = new TreeMap<>();
        for (String key : tag.getAllKeys()) {
            Tag value = tag.get(key);
            if (key.equals("display") && value instanceof CompoundTag display) {
                for (String displayKey : display.getAllKeys()) {
                    String path = "display." + displayKey;
                    entries.put(path, new Entry(path,
                            VANILLA_DISPLAY_IDS.getOrDefault(displayKey, otherId(path)), display.get(displayKey)));
                }
            } else {
                entries.put(key, new Entry(key, VANILLA_IDS.getOrDefault(key, otherId(key)), value));
            }
        }
        return List.copyOf(entries.values());
    }

    private static String otherId(String path) {
        return OTHER_NAMESPACE + path.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9/._-]", "_");
    }

    /**
     * Decodes the {@code data} column of a GriefLogger database written on Minecraft 1.20.1.
     * GriefLogger 1.x stores the tag as text; GriefLogger 2.x stores it as compressed binary NBT.
     *
     * @throws IOException if the bytes are neither, or have content after the tag
     */
    static CompoundTag decode(byte[] rawData) throws IOException {
        if (rawData.length >= 2 && (rawData[0] & 0xff) == 0x1f && (rawData[1] & 0xff) == 0x8b) {
            try (InputStream unzipped = new GZIPInputStream(new ByteArrayInputStream(rawData))) {
                return readBinary(unzipped);
            }
        }
        if (rawData.length > 0 && rawData[0] == Tag.TAG_COMPOUND) {
            return readBinary(new ByteArrayInputStream(rawData));
        }
        try {
            return TagParser.parseTag(new String(rawData, StandardCharsets.UTF_8));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException invalid) {
            throw new IOException("not an item tag in text or binary form", invalid);
        }
    }

    private static CompoundTag readBinary(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(input);
        CompoundTag tag = NbtIo.read(data, new NbtAccounter(MAX_DECODED_TAG_BYTES));
        if (data.read() != -1) {
            throw new IOException("bytes after the end of the item tag");
        }
        return tag;
    }

    /** Compact JSON with sorted keys and plain numbers, the form {@code CanonicalJson} gives a search filter. */
    static String canonicalJson(Tag tag) {
        if (tag instanceof CompoundTag compound) {
            return new java.util.TreeSet<>(compound.getAllKeys()).stream()
                    .map(key -> quoted(key) + ":" + canonicalJson(compound.get(key)))
                    .collect(Collectors.joining(",", "{", "}"));
        }
        if (tag instanceof ByteArrayTag || tag instanceof IntArrayTag || tag instanceof LongArrayTag
                || tag instanceof CollectionTag<?>) {
            return ((CollectionTag<?>) tag).stream().map(ItemTagComponents::canonicalJson)
                    .collect(Collectors.joining(",", "[", "]"));
        }
        if (tag instanceof NumericTag number) {
            return canonicalNumber(number);
        }
        return quoted(tag.getAsString());
    }

    private static String canonicalNumber(NumericTag tag) {
        String text = tag.getAsNumber().toString();
        try {
            BigDecimal number = new BigDecimal(text).stripTrailingZeros();
            // The same bound as CanonicalJson; NaN and infinity have no JSON number either.
            return Math.abs(number.scale()) > 128 ? quoted(text) : number.toPlainString();
        } catch (NumberFormatException notFinite) {
            return quoted(text);
        }
    }

    private static String quoted(String value) {
        return new JsonPrimitive(value).toString();
    }
}
