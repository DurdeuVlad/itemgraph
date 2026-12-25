package com.itemgraph.gametest;

import com.itemgraph.db.DatabaseManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * A player puts an item into a chest above a hopper and keeps the chest open until the hopper has
 * taken it. The deposit is the player's, and what the hopper takes from the chest is not.
 */
public final class DrainedDepositConformanceFixture {
    private static final int UNTOUCHED_SLOT = 5;
    /** The first hotbar slot in the menu of a 27-slot chest. */
    private static final int FIRST_HOTBAR_SLOT = 54;

    private DrainedDepositConformanceFixture() { }

    public static void run(GameTestHelper helper, ServerPlayer player) {
        long watermark = ItemMovementConformanceFixture.observationWatermark();
        BlockPos chestPos = helper.absolutePos(new BlockPos(2, 3, 2));
        var level = helper.getLevel();
        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
        Container chest = (Container) level.getBlockEntity(chestPos);
        // One of each item: a hopper's repeats are merged and stored later, inside some other test.
        chest.setItem(UNTOUCHED_SLOT, new ItemStack(Items.COBBLESTONE));
        level.setBlock(chestPos.below(), Blocks.HOPPER.defaultBlockState(), 3);
        player.teleportTo(chestPos.getX() + 0.5, chestPos.getY(), chestPos.getZ() + 1.5);
        player.getInventory().clearContent();
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));

        player.openMenu((MenuProvider) chest);
        var menu = player.containerMenu;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId,
                menu.getStateId(), FIRST_HOTBAR_SLOT, 0, ClickType.QUICK_MOVE, ItemStack.EMPTY,
                new Int2ObjectOpenHashMap<>()));
        helper.assertTrue(chest.getItem(0).is(Items.DIAMOND_SWORD), "the click must move the sword into the chest");

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(chest.isEmpty(),
                        "the hopper must take the sword and the cobblestone"))
                .thenExecute(() -> {
                    player.closeContainer();
                    StoredEvidenceWait.awaitStored(() -> GameTestValues.assertValueEqual(helper, 
                            containerMoves(watermark, player.getUUID().toString()),
                            List.of("ADD_ITEM minecraft:diamond_sword x1"), "recorded chest moves of the player"));
                })
                .thenSucceed();
    }

    private static List<String> containerMoves(long watermark, String playerUuid) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT o.action_type, o.amount, fingerprint.item_id
                     FROM ig_observations o
                     JOIN ig_nodes source ON source.id = o.node_id
                     JOIN ig_nodes target ON target.id = o.target_node_id
                     JOIN ig_item_fingerprints fingerprint ON fingerprint.id = o.fingerprint_id
                     WHERE o.id > ? AND ? IN (source.owner_uuid, target.owner_uuid)
                       AND o.action_type IN ('ADD_ITEM', 'REMOVE_ITEM') ORDER BY o.id
                     """)) {
            statement.setLong(1, watermark);
            statement.setString(2, playerUuid);
            List<String> stored = new ArrayList<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    stored.add(rows.getString("action_type") + " " + rows.getString("item_id")
                            + " x" + rows.getInt("amount"));
                }
            }
            return stored;
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read the stored chest moves", failure);
        }
    }
}
