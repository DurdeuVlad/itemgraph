package com.itemgraph.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.itemgraph.db.DatabaseManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Uses an enchanting table, a grindstone, a smithing table and an anvil through their real menus,
 * taking results with a normal click and with a shift-click. Each use must store one
 * transformation with exactly the items the station consumed and produced. Crafted and smelted
 * results store the amount taken.
 */
public final class WorkstationConformanceFixture {
    private static final int LEVELS = 50;

    private WorkstationConformanceFixture() { }

    /**
     * @param enchantingInputsObserved false on NeoForge, whose enchanting event has neither the item
     *                                 before enchanting nor the costs nor the table's position
     */
    public static void run(GameTestHelper helper, ServerPlayer player, boolean enchantingInputsObserved) {
        long watermark = ItemGraphReplayReportFixture.transformationWatermark();
        player.setGameMode(GameType.SURVIVAL);
        player.setExperienceLevels(LEVELS);

        BlockPos enchantingPos = place(helper, new BlockPos(3, 1, 3), Blocks.ENCHANTING_TABLE);
        EnchantmentMenu enchanting = open(player, new EnchantmentMenu(
                101, player.getInventory(), ContainerLevelAccess.create(helper.getLevel(), enchantingPos)));
        enchanting.getSlot(1).set(new ItemStack(Items.LAPIS_LAZULI, 5));
        enchanting.getSlot(0).set(new ItemStack(Items.DIAMOND_SWORD));
        helper.assertTrue(enchanting.costs[0] > 0, "the enchanting table must offer its first enchantment");
        helper.assertTrue(enchanting.clickMenuButton(player, 0), "the enchantment must be accepted");
        helper.assertTrue(enchanting.getSlot(0).getItem().isEnchanted(), "the sword must be enchanted");
        close(player);

        BlockPos clickedGrindstonePos = place(helper, new BlockPos(7, 1, 3), Blocks.GRINDSTONE);
        useGrindstone(helper, player, clickedGrindstonePos, ClickType.PICKUP);
        BlockPos shiftClickedGrindstonePos = place(helper, new BlockPos(9, 1, 3), Blocks.GRINDSTONE);
        useGrindstone(helper, player, shiftClickedGrindstonePos, ClickType.QUICK_MOVE);

        BlockPos smithingPos = place(helper, new BlockPos(11, 1, 3), Blocks.SMITHING_TABLE);
        SmithingMenu smithing = open(player, new SmithingMenu(
                103, player.getInventory(), ContainerLevelAccess.create(helper.getLevel(), smithingPos)));
        smithing.getSlot(0).set(new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 3));
        smithing.getSlot(1).set(new ItemStack(Items.DIAMOND_HELMET));
        smithing.getSlot(2).set(new ItemStack(Items.NETHERITE_INGOT, 4));
        smithing.clicked(3, 0, ClickType.QUICK_MOVE, player);
        helper.assertTrue(smithing.getSlot(0).getItem().getCount() == 2
                        && smithing.getSlot(2).getItem().getCount() == 3,
                "the smithing table must consume one template and one ingot");
        close(player);

        // On the ground: an anvil in the air falls and adds records that other tests count.
        BlockPos anvilPos = place(helper, new BlockPos(13, 0, 3), Blocks.ANVIL);
        AnvilMenu anvil = open(player, new AnvilMenu(
                104, player.getInventory(), ContainerLevelAccess.create(helper.getLevel(), anvilPos)));
        anvil.getSlot(0).set(new ItemStack(Items.GOLDEN_SWORD));
        anvil.setItemName("Shift Blade");
        anvil.clicked(2, 0, ClickType.QUICK_MOVE, player);
        helper.assertTrue(anvil.getSlot(0).getItem().isEmpty(), "the anvil must consume its input");
        close(player);

        long auditWatermark = BucketPickupConformanceFixture.auditWatermark();
        BlockPos craftingPos = place(helper, new BlockPos(15, 1, 3), Blocks.CRAFTING_TABLE);
        CraftingMenu crafting = open(player, new CraftingMenu(
                105, player.getInventory(), ContainerLevelAccess.create(helper.getLevel(), craftingPos)));
        for (ClickType click : List.of(ClickType.PICKUP, ClickType.QUICK_MOVE)) {
            crafting.getSlot(1).set(new ItemStack(Items.OAK_LOG));
            crafting.clicked(0, 0, click, player);
            helper.assertTrue(crafting.getSlot(1).getItem().isEmpty(), "the crafting table must consume its log");
            crafting.setCarried(ItemStack.EMPTY);
        }
        close(player);

        BlockPos furnacePos = place(helper, new BlockPos(17, 1, 3), Blocks.FURNACE);
        FurnaceBlockEntity furnace = (FurnaceBlockEntity) helper.getLevel().getBlockEntity(furnacePos);
        AbstractContainerMenu smelting = open(player, furnace.createMenu(106, player.getInventory(), player));
        for (ClickType click : List.of(ClickType.PICKUP, ClickType.QUICK_MOVE)) {
            furnace.setItem(2, new ItemStack(Items.IRON_INGOT, 3));
            smelting.clicked(2, 0, click, player);
            helper.assertTrue(furnace.getItem(2).isEmpty(), "the player must take the smelted ingots");
            smelting.setCarried(ItemStack.EMPTY);
        }
        close(player);

        String playerUuid = player.getUUID().toString();
        StoredEvidenceWait.awaitStored(() -> {
            JsonObject enchanted = onlyDetail(helper, watermark, playerUuid, "ENCHANTING",
                    enchantingInputsObserved ? enchantingPos : null);
            helper.assertTrue(enchanted.getAsJsonArray("applied_enchantments").size() > 0,
                    "enchanting evidence must name the applied enchantments");
            if (enchantingInputsObserved) {
                assertAmounts(helper, enchanted, List.of("minecraft:diamond_sword x1", "minecraft:lapis_lazuli x1"),
                        "minecraft:diamond_sword x1");
                helper.assertValueEqual(enchanted.get("levels_spent").getAsInt(), 1,
                        "levels spent on the first enchantment");
                helper.assertFalse(enchanted.getAsJsonArray("inputs").get(0).getAsJsonObject().get("fingerprint")
                                .equals(enchanted.getAsJsonObject("output").get("fingerprint")),
                        "the enchanted sword must have its own fingerprint");
            } else {
                helper.assertTrue(enchanted.get("unobserved_inputs").getAsBoolean(),
                        "enchanting evidence must say that its inputs were not observed");
            }

            for (BlockPos grindstonePos : List.of(clickedGrindstonePos, shiftClickedGrindstonePos)) {
                assertAmounts(helper, onlyDetail(helper, watermark, playerUuid, "GRINDSTONE", grindstonePos),
                        List.of("minecraft:iron_pickaxe x1"), "minecraft:iron_pickaxe x1");
            }

            JsonObject smithed = onlyDetail(helper, watermark, playerUuid, "SMITHING", smithingPos);
            assertAmounts(helper, smithed, List.of("minecraft:netherite_upgrade_smithing_template x1",
                    "minecraft:diamond_helmet x1", "minecraft:netherite_ingot x1"), "minecraft:netherite_helmet x1");
            helper.assertValueEqual(smithed.get("smithing_recipe").getAsString(),
                    "minecraft:netherite_helmet_smithing", "recorded smithing recipe");

            helper.assertValueEqual(details(watermark, playerUuid, "ANVIL_RENAME", null),
                    List.of("Renamed 'minecraft:golden_sword' -> 'Shift Blade'"), "recorded anvil rename");

            helper.assertValueEqual(takenOutputs(auditWatermark, playerUuid, "CRAFT_OUTPUT_UNRESOLVED"),
                    List.of("minecraft:oak_planks x4", "minecraft:oak_planks x4"), "recorded crafts");
            helper.assertValueEqual(takenOutputs(auditWatermark, playerUuid, "SMELT_OUTPUT_UNRESOLVED"),
                    List.of("minecraft:iron_ingot x3", "minecraft:iron_ingot x3"), "recorded smelts");
        });
        helper.succeed();
    }

    private static void useGrindstone(GameTestHelper helper, ServerPlayer player, BlockPos position,
                                      ClickType click) {
        GrindstoneMenu grindstone = open(player, new GrindstoneMenu(
                102, player.getInventory(), ContainerLevelAccess.create(helper.getLevel(), position)));
        ItemStack enchantedPickaxe = new ItemStack(Items.IRON_PICKAXE);
        enchantedPickaxe.enchant(helper.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                .getHolderOrThrow(Enchantments.UNBREAKING), 2);
        grindstone.getSlot(0).set(enchantedPickaxe);
        grindstone.clicked(2, 0, click, player);
        helper.assertTrue(grindstone.getSlot(0).getItem().isEmpty(), "the grindstone must consume its input");
        grindstone.setCarried(ItemStack.EMPTY);
        close(player);
    }

    private static BlockPos place(GameTestHelper helper, BlockPos relative, Block block) {
        BlockPos position = helper.absolutePos(relative);
        helper.getLevel().setBlock(position, block.defaultBlockState(), 3);
        return position;
    }

    private static <T extends AbstractContainerMenu> T open(ServerPlayer player, T menu) {
        player.containerMenu = menu;
        return menu;
    }

    private static void close(ServerPlayer player) {
        player.containerMenu = player.inventoryMenu;
    }

    private static JsonObject onlyDetail(GameTestHelper helper, long watermark, String playerUuid,
                                         String type, BlockPos position) {
        List<String> stored = details(watermark, playerUuid, type, position);
        helper.assertValueEqual(stored.size(), 1, "stored " + type + " rows at " + position);
        return JsonParser.parseString(stored.get(0)).getAsJsonObject();
    }

    /** Details of the player's transformations of one type, at one block or anywhere if it is null. */
    private static List<String> details(long watermark, String playerUuid, String type, BlockPos position) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT trans.details, trans.event_x, trans.event_y, trans.event_z
                     FROM ig_item_transformations trans
                     JOIN ig_nodes player ON player.id = trans.player_node_id
                     WHERE trans.id > ? AND player.owner_uuid = ? AND trans.transformation_type = ?
                     ORDER BY trans.id
                     """)) {
            statement.setLong(1, watermark);
            statement.setString(2, playerUuid);
            statement.setString(3, type);
            List<String> stored = new ArrayList<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    BlockPos storedAt = BlockPos.containing(rows.getDouble("event_x"),
                            rows.getDouble("event_y"), rows.getDouble("event_z"));
                    if (position == null || position.equals(storedAt)) {
                        stored.add(rows.getString("details"));
                    }
                }
            }
            return stored;
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read " + type + " evidence", failure);
        }
    }

    private static List<String> takenOutputs(long watermark, String playerUuid, String eventType) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT raw_data FROM ig_audit_events
                     WHERE id > ? AND player_uuid = ? AND event_type = ? ORDER BY id
                     """)) {
            statement.setLong(1, watermark);
            statement.setString(2, playerUuid);
            statement.setString(3, eventType);
            List<String> stored = new ArrayList<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    JsonObject output = JsonParser.parseString(
                                    new String(rows.getBytes("raw_data"), StandardCharsets.UTF_8)).getAsJsonObject()
                            .getAsJsonObject("observed_output");
                    stored.add(output.get("item_id").getAsString() + " x" + output.get("quantity").getAsInt());
                }
            }
            return stored;
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read " + eventType + " evidence", failure);
        }
    }

    private static void assertAmounts(GameTestHelper helper, JsonObject detail, List<String> inputs, String output) {
        List<String> stored = new ArrayList<>();
        JsonArray storedInputs = detail.getAsJsonArray("inputs");
        storedInputs.forEach(input -> stored.add(amount(input.getAsJsonObject())));
        helper.assertValueEqual(stored, inputs, "consumed items");
        helper.assertValueEqual(amount(detail.getAsJsonObject("output")), output, "produced item");
    }

    private static String amount(JsonObject item) {
        return item.get("item").getAsString() + " x" + item.get("qty").getAsInt();
    }
}
