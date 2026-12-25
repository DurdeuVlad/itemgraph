package com.itemgraph.gametest;

import com.itemgraph.db.DatabaseManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Places blocks through the server's own click handling, in survival and in creative mode. Every placed
 * block must be stored with its final position and type, and a refused placement must not be stored.
 */
public final class BlockPlacementConformanceFixture {
    private BlockPlacementConformanceFixture() { }

    /**
     * @param exactRows true where each filled cell gives exactly one row. Forge reports a cell again
     *                  when one placement writes it twice.
     */
    public static void run(GameTestHelper helper, ServerPlayer player, boolean exactRows) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(new BlockPos(0, 1, 0));
        for (BlockPos cell : BlockPos.betweenClosed(floor, floor.offset(7, 6, 7))) {
            level.setBlock(cell, (cell.getY() == floor.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 3);
        }
        player.teleportTo(floor.getX() + 6.5, floor.getY() + 1, floor.getZ() + 6.5);
        player.setYRot(0);
        List<String> expected = new ArrayList<>();

        player.setGameMode(GameType.SURVIVAL);
        BlockPos stone = floor.offset(1, 1, 1);
        click(player, Items.STONE, stone.below(), Direction.UP);
        expect(expected, "stone", stone);
        click(player, Items.TORCH, stone, Direction.EAST);
        expect(expected, "wall_torch", stone.east());
        BlockPos door = floor.offset(4, 1, 1);
        click(player, Items.OAK_DOOR, door.below(), Direction.UP);
        expect(expected, "oak_door", door);
        expect(expected, "oak_door", door.above());
        BlockPos bed = floor.offset(6, 1, 1);
        click(player, Items.RED_BED, bed.below(), Direction.UP);
        expect(expected, "red_bed", bed);
        expect(expected, "red_bed", bed.south());
        BlockPos slab = floor.offset(1, 1, 4);
        click(player, Items.OAK_SLAB, slab.below(), Direction.UP);
        click(player, Items.OAK_SLAB, slab, Direction.UP);
        expect(expected, "oak_slab", slab);
        expect(expected, "oak_slab", slab);
        // Each further scaffolding lands on top of the column, away from the clicked cell.
        BlockPos scaffolding = floor.offset(4, 1, 4);
        click(player, Items.SCAFFOLDING, scaffolding.below(), Direction.UP);
        for (int height = 1; height < 5; height++) {
            click(player, Items.SCAFFOLDING, scaffolding, Direction.NORTH);
        }
        for (int height = 0; height < 5; height++) {
            expect(expected, "scaffolding", scaffolding.above(height));
        }
        // The player stands in the way.
        click(player, Items.GOLD_BLOCK, player.blockPosition().below(), Direction.UP);
        helper.assertTrue(level.getBlockState(player.blockPosition()).isAir(), "the player must block the placement");

        player.setGameMode(GameType.CREATIVE);
        BlockPos creative = floor.offset(1, 1, 6);
        click(player, Items.DIRT, creative.below(), Direction.UP);
        expect(expected, "dirt", creative);

        StoredEvidenceWait.awaitStored(() -> {
            List<String> stored = placements(player.getUUID().toString());
            GameTestValues.assertValueEqual(helper, exactRows ? stored : stored.stream().distinct().sorted().toList(),
                    exactRows ? expected.stream().sorted().toList() : expected.stream().distinct().sorted().toList(),
                    "recorded placements of the player");
        });
        helper.succeed();
    }

    private static void click(ServerPlayer player, Item item, BlockPos clicked, Direction face) {
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
        Vec3 point = Vec3.atCenterOf(clicked).relative(face, 0.5);
        player.gameMode.useItemOn(player, player.serverLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND,
                new BlockHitResult(point, face, clicked, false));
    }

    private static void expect(List<String> expected, String block, BlockPos position) {
        expected.add("minecraft:" + block + " " + position.toShortString());
    }

    private static List<String> placements(String playerUuid) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT subject_id, x, y, z FROM ig_audit_events
                     WHERE event_type = 'PLACE_BLOCK' AND player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid);
            List<String> stored = new ArrayList<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    stored.add(rows.getString("subject_id") + " " + BlockPos.containing(
                            rows.getDouble("x"), rows.getDouble("y"), rows.getDouble("z")).toShortString());
                }
            }
            return stored.stream().sorted().toList();
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read the stored placements", failure);
        }
    }
}
