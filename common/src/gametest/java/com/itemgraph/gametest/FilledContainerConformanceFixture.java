package com.itemgraph.gametest;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.query.AuditLookupFilters;
import com.itemgraph.query.QueryWindow;
import com.itemgraph.query.TraceQueryService;
import com.itemgraph.query.UnifiedEvidenceQueryService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.sql.SQLException;
import java.util.List;

/**
 * Breaks a filled shulker box, picks it up and places it elsewhere. The trail of an item inside must go
 * along without a gap, also for an item in a bundle in the box, and no quantity may be made up.
 */
public final class FilledContainerConformanceFixture {
    private FilledContainerConformanceFixture() { }

    public static void run(GameTestHelper helper, ServerPlayer player) {
        ServerLevel level = helper.getLevel();
        BlockPos floor = helper.absolutePos(new BlockPos(0, 1, 0));
        for (BlockPos cell : BlockPos.betweenClosed(floor, floor.offset(7, 4, 7))) {
            level.setBlock(cell, (cell.getY() == floor.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 3);
        }
        player.teleportTo(floor.getX() + 6.5, floor.getY() + 1, floor.getZ() + 6.5);
        player.setGameMode(GameType.SURVIVAL);

        String run = player.getUUID().toString().substring(0, 8);
        ItemStack loose = named(Items.DIAMOND, 5, "Loose " + run);
        ItemStack bundled = named(Items.EMERALD, 3, "Bundled " + run);
        ItemStack bundle = new ItemStack(Items.BUNDLE);
        bundle.getOrCreateTag().put("Items", items(bundled));
        BlockPos first = floor.offset(1, 1, 1);
        level.setBlock(first, Blocks.RED_SHULKER_BOX.defaultBlockState(), 3);
        ShulkerBoxBlockEntity box = (ShulkerBoxBlockEntity) level.getBlockEntity(first);
        box.setItem(4, loose.copy());
        box.setItem(9, bundle);

        ItemStack carried = breakAndPickUp(helper, player, first);
        BlockPos second = floor.offset(3, 1, 3);
        place(player, carried, second);
        helper.assertTrue(level.getBlockEntity(second) instanceof ShulkerBoxBlockEntity placed
                && placed.getItem(4).getCount() == 5, "the placed box must hold the diamonds");

        StoredEvidenceWait.awaitStored(() -> {
            assertEqual(helper, trail(player, Items.DIAMOND.toString(), "Loose " + run), List.of(
                    "CONTAINER -> GROUND 5 null",
                    "GROUND -> PLAYER 5 minecraft:red_shulker_box",
                    "PLAYER -> CONTAINER 5 null"), "trail of an item in the box");
            assertEqual(helper, trail(player, Items.EMERALD.toString(), "Bundled " + run), List.of(
                    "CONTAINER -> GROUND 3 minecraft:bundle",
                    "GROUND -> PLAYER 3 minecraft:red_shulker_box",
                    "PLAYER -> CONTAINER 3 minecraft:bundle"), "trail of an item in a bundle in the box");
            assertEqual(helper, pickupsFoundByContents(level, second, "Loose " + run), List.of(
                    "minecraft:red_shulker_box holding=[5x 'Loose " + run + "', 3x 'Bundled " + run + "', 1x bundle]"),
                    "pickups found by the name of an item in the box");
            assertEqual(helper, brokenWithoutDestination(player), 0, "breaks whose contents went to an unknown place");
        });

        // In creative mode the box in the hand stays there, so its contents did not leave the player.
        player.setGameMode(GameType.CREATIVE);
        ItemStack kept = new ItemStack(Items.BLUE_SHULKER_BOX);
        kept.getOrCreateTagElement("BlockEntityTag").put("Items", items(named(Items.GOLD_INGOT, 7, "Creative " + run)));
        place(player, kept, floor.offset(5, 1, 1));
        StoredEvidenceWait.awaitStored(() -> assertEqual(helper, 
                trail(player, Items.GOLD_INGOT.toString(), "Creative " + run).stream()
                        .filter(hop -> hop.endsWith("null")).toList(),
                List.of("UNKNOWN -> CONTAINER 7 null"), "trail of an item in a box placed in creative mode"));
        helper.succeed();
    }

    private static void assertEqual(GameTestHelper helper, Object actual, Object expected, String what) {
        helper.assertTrue(actual.equals(expected), what + ": expected " + expected + " but was " + actual);
    }

    private static ListTag items(ItemStack stack) {
        ListTag items = new ListTag();
        CompoundTag saved = stack.save(new CompoundTag());
        saved.putByte("Slot", (byte) 0);
        items.add(saved);
        return items;
    }

    private static ItemStack named(net.minecraft.world.item.Item item, int count, String name) {
        ItemStack stack = new ItemStack(item, count);
        stack.setHoverName(Component.literal(name));
        return stack;
    }

    private static ItemStack breakAndPickUp(GameTestHelper helper, ServerPlayer player, BlockPos position) {
        helper.assertTrue(player.gameMode.destroyBlock(position), "the player must break the box");
        List<ItemEntity> drops = player.serverLevel().getEntitiesOfClass(ItemEntity.class, new AABB(position).inflate(1),
                item -> item.getItem().is(Items.RED_SHULKER_BOX));
        helper.assertTrue(!drops.isEmpty(), "the box must drop as an item");
        // The game's own mock player counts as creative and as survival at once, so the box drops twice.
        // The second drop is the one of survival mode, which a loader's own break event may miss.
        ItemEntity drop = drops.stream().max(java.util.Comparator.comparingInt(ItemEntity::getId)).orElseThrow();
        drops.stream().filter(other -> other != drop).forEach(ItemEntity::discard);
        drop.setNoPickUpDelay();
        drop.playerTouch(player);
        ItemStack carried = player.getInventory().items.stream()
                .filter(stack -> stack.is(Items.RED_SHULKER_BOX)).findFirst().orElse(ItemStack.EMPTY);
        helper.assertTrue(!carried.isEmpty(), "the player must carry the box");
        ItemStack held = carried.copy();
        carried.setCount(0);
        String dropped = drop.getUUID().toString();
        StoredEvidenceWait.awaitStored(() -> assertEqual(helper, itemsLinkedTo(dropped), 3,
                "records of the two items in the box and of the pickup that name the dropped box"));
        return held;
    }

    private static int itemsLinkedTo(String itemEntity) {
        return count("SELECT COUNT(*) FROM ig_observations WHERE item_entity_uuid = ?", itemEntity);
    }

    private static void place(ServerPlayer player, ItemStack stack, BlockPos position) {
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        BlockPos below = position.below();
        player.gameMode.useItemOn(player, player.serverLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(below).relative(Direction.UP, 0.5), Direction.UP, below, false));
    }

    private static List<String> trail(ServerPlayer player, String itemId, String name) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement(
                     "SELECT id FROM ig_item_fingerprints WHERE custom_name = ?")) {
            statement.setString(1, name);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return List.of("no such item: " + itemId);
                return new TraceQueryService().trace(connection, rows.getLong(1), 50, QueryWindow.unbounded())
                        .hops().stream().filter(hop -> hop.origin() != null && hop.destination() != null)
                        .map(hop -> hop.origin().nodeType() + " -> " + hop.destination().nodeType() + " " + hop.amount()
                                + " " + (hop.containedIn() == null ? null : hop.containedIn().itemId())).toList();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read the trail of " + name, failure);
        }
    }

    private static List<String> pickupsFoundByContents(ServerLevel level, BlockPos near, String name) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection()) {
            return new UnifiedEvidenceQueryService().findFiltered(connection,
                            AuditLookupFilters.parse("action.pickup_item name.\"" + name + "\" radius.20",
                                    System.currentTimeMillis()),
                            level.dimension().location().toString(), near.getX(), near.getY(), near.getZ(), 10, 0)
                    .stream().map(row -> row.subjectId() + row.detail().substring(row.detail().indexOf(" holding="))).toList();
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not look up " + name, failure);
        }
    }

    private static int brokenWithoutDestination(ServerPlayer player) {
        return count("SELECT COUNT(*) FROM ig_audit_events WHERE event_type = 'CONTAINER_BREAK_UNRESOLVED' "
                + "AND player_uuid = ?", player.getUUID().toString());
    }

    private static int count(String sql, String argument) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement(sql)) {
            statement.setString(1, argument);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not count stored records", failure);
        }
    }
}
