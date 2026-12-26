package com.itemgraph.canon;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.recording.RecordingRules;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemContentsTest {
    @TempDir
    Path directory;

    private Connection connection;

    @BeforeAll
    static void initMinecraftRegistries() {
        ItemCanonicalizerTest.initMinecraftRegistries();
    }

    @BeforeEach
    void openDatabase() throws Exception {
        DatabaseManager.getInstance().initialize(directory.resolve("itemgraph.db"));
        connection = DatabaseManager.getInstance().getConnection();
    }

    @AfterEach
    void close() {
        InternalObservationService.getInstance().configureRecording(RecordingRules.EVERYTHING);
        DatabaseManager.getInstance().close();
    }

    private static ItemStack box(ItemStack... inside) {
        ItemStack box = new ItemStack(Items.RED_SHULKER_BOX);
        box.getOrCreateTagElement("BlockEntityTag").put("Items", items(inside));
        return box;
    }

    private static ListTag items(ItemStack... stacks) {
        ListTag items = new ListTag();
        for (int slot = 0; slot < stacks.length; slot++) {
            if (stacks[slot].isEmpty()) continue;
            CompoundTag saved = stacks[slot].save(new CompoundTag());
            saved.putByte("Slot", (byte) slot);
            items.add(saved);
        }
        return items;
    }

    private static ItemStack bundle(ItemStack... inside) {
        ItemStack bundle = new ItemStack(Items.BUNDLE);
        bundle.getOrCreateTag().put("Items", items(inside));
        return bundle;
    }

    private static ItemStack named(Item item, String name) {
        ItemStack stack = new ItemStack(item);
        stack.setHoverName(Component.literal(name));
        return stack;
    }

    private static List<String> inside(ItemStack stack) {
        return ItemCanonicalizer.canonicalizeStack(stack).contents().stream()
                .map(content -> content.count() + " " + (content.item().customName() == null
                        ? content.item().itemId() : content.item().customName())).toList();
    }

    @Test
    void stacksOfTheSameItemAreAddedUpAndVariantsStayApart() {
        assertEquals(List.of("70 minecraft:diamond", "1 Old Reliable", "1 minecraft:netherite_axe"),
                inside(box(new ItemStack(Items.DIAMOND, 64), ItemStack.EMPTY, new ItemStack(Items.DIAMOND, 6),
                        named(Items.NETHERITE_AXE, "Old Reliable"), new ItemStack(Items.NETHERITE_AXE))));
    }

    @Test
    void itemsInABundleInABoxAreInTheBoxToo() {
        assertEquals(List.of("1 minecraft:bundle", "10 minecraft:emerald", "2 minecraft:stick"),
                inside(box(bundle(new ItemStack(Items.EMERALD, 10)), new ItemStack(Items.STICK, 2))));
    }

    @Test
    void otherItemsHoldNothing() {
        assertEquals(List.of(), inside(new ItemStack(Items.DIAMOND, 3)));
        assertEquals(List.of(), inside(new ItemStack(Items.RED_SHULKER_BOX)));
        assertEquals(List.of(), inside(box()));
    }

    @Test
    void nestedItemDataFromACheatCannotBlowUp() {
        ItemStack nested = new ItemStack(Items.DIAMOND);
        for (int depth = 0; depth < 40; depth++) nested = box(nested);
        assertTrue(inside(nested).size() <= 4, inside(nested).toString());
    }

    @Test
    void contentsAreStoredOnceAndFilledInForOlderRecords() throws Exception {
        CanonicalItem item = ItemCanonicalizer.canonicalizeStack(
                box(new ItemStack(Items.DIAMOND, 64), bundle(new ItemStack(Items.EMERALD, 3))));
        long box = store(item);
        List<String> expected = List.of("minecraft:bundle 1", "minecraft:diamond 64", "minecraft:emerald 3");
        assertEquals(expected, stored(box));
        assertEquals(box, store(item));
        assertEquals(expected, stored(box));

        // What a database from before 1.2.0 looks like.
        connection.createStatement().executeUpdate("DELETE FROM ig_fingerprint_contents");
        long last = 0;
        for (int round = 0; last >= 0; round++) {
            assertTrue(round < 10, "filling in must come to an end");
            last = FingerprintContents.backfill(connection, last, 1);
        }
        assertEquals(expected, stored(box));
    }

    @Test
    void itemsReadBackFromStorageKeepTheirFingerprint() {
        ItemStack sword = named(Items.DIAMOND_SWORD, "Old Reliable");
        sword.enchant(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS, 5);
        sword.setDamageValue(12);
        CompoundTag extra = sword.getOrCreateTag();
        extra.putIntArray("numbers", new int[] {1, 2});
        extra.putFloat("charge", 0.1f);
        ListTag mixed = new ListTag();
        mixed.add(net.minecraft.nbt.DoubleTag.valueOf(1));
        mixed.add(net.minecraft.nbt.DoubleTag.valueOf(1.5));
        extra.put("position", mixed);
        CanonicalItem box = ItemCanonicalizer.canonicalizeStack(box(sword, bundle(new ItemStack(Items.EMERALD, 3))));
        String component = ItemContents.COMPONENT_IDS.get(0);
        assertEquals(box.contents(), ItemContents.fromStored(component, box.searchableComponents().get(component)));
        CanonicalItem bundle = ItemCanonicalizer.canonicalizeStack(bundle(sword));
        component = ItemContents.COMPONENT_IDS.get(1);
        assertEquals(bundle.contents(), ItemContents.fromStored(component, bundle.searchableComponents().get(component)));
    }

    @Test
    void lookingInsideDoesNotChangeTheItem() {
        ItemStack sword = named(Items.DIAMOND_SWORD, "Old Reliable");
        sword.removeTagKey("Damage");
        ItemStack box = box(sword);
        box.getTagElement("BlockEntityTag").getList("Items", 10).getCompound(0).getCompound("tag").remove("Damage");
        CompoundTag before = box.getTag().copy();
        ItemCanonicalizer.canonicalComponents(box);
        assertEquals(before, box.getTag());
        assertSame(ItemCanonicalizer.canonicalizeStack(box), ItemCanonicalizer.canonicalizeStack(box.copy()),
                "an unchanged box must come from the cache");
    }

    @Test
    void contentsSurviveTheFileThatKeepsUnsavedRecordsAcrossAStop() {
        CanonicalItem item = ItemCanonicalizer.canonicalizeStack(box(bundle(new ItemStack(Items.EMERALD, 3))));
        var gson = new com.google.gson.Gson();
        assertEquals(item, gson.fromJson(gson.toJson(item), CanonicalItem.class));
    }

    @Test
    void theSettingAndTheItemListAreRespected() throws Exception {
        var service = InternalObservationService.getInstance();
        service.configureRecording(RecordingRules.of(Map.of("record.item_contents", false)));
        long unknown = store(ItemCanonicalizer.canonicalizeStack(box(new ItemStack(Items.DIAMOND, 1))));
        assertEquals(List.of(), stored(unknown));

        service.configureRecording(RecordingRules.of(Map.of("exclude.items", List.of("minecraft:dirt"))));
        long partly = store(ItemCanonicalizer.canonicalizeStack(
                box(new ItemStack(Items.DIAMOND, 2), new ItemStack(Items.DIRT, 64))));
        assertNotEquals(unknown, partly);
        assertEquals(List.of("minecraft:diamond 2"), stored(partly));
    }

    private long store(CanonicalItem item) throws Exception {
        return InternalObservationService.getInstance().getOrCreateFingerprint(connection, item);
    }

    private List<String> stored(long holder) throws Exception {
        List<String> found = new ArrayList<>();
        try (var statement = connection.prepareStatement("""
                SELECT inside.item_id, held.amount FROM ig_fingerprint_contents held
                JOIN ig_item_fingerprints inside ON inside.id = held.content_fingerprint_id
                WHERE held.fingerprint_id = ? ORDER BY inside.item_id
                """)) {
            statement.setLong(1, holder);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) found.add(rows.getString(1) + " " + rows.getInt(2));
            }
        }
        return found;
    }
}
