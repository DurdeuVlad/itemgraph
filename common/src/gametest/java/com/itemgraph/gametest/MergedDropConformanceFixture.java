package com.itemgraph.gametest;

import com.itemgraph.db.DatabaseManager;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Drops a stack onto a pile of the same item that absorbs it before the server tick ends.
 * The drop must still be stored as that player's drop, with the dropped amount.
 */
public final class MergedDropConformanceFixture {
    /** A resting pile looks for stacks to absorb every 40 ticks. */
    private static final int TICKS_BETWEEN_MERGES = 40;

    private MergedDropConformanceFixture() { }

    public static void run(GameTestHelper helper, ServerPlayer player) {
        long watermark = ItemMovementConformanceFixture.observationWatermark();
        BlockPos stand = helper.absolutePos(new BlockPos(3, 1, 3));
        player.teleportTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
        // The test structure can end in the chunk beside this one; the runner releases forced chunks afterwards.
        helper.getLevel().setChunkForced(stand.getX() >> 4, stand.getZ() >> 4, true);
        ItemEntity[] dropped = new ItemEntity[1];
        ItemEntity pile = new ItemEntity(helper.getLevel(), player.getX(), player.getEyeY() - 0.3, player.getZ(),
                new ItemStack(Items.EMERALD, 20), 0, 0, 0);
        pile.setNoGravity(true);
        pile.setNeverPickUp();
        helper.assertTrue(helper.getLevel().addFreshEntity(pile), "the level must accept the pile");

        var server = helper.getLevel().getServer();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    // The level ticks its items only once the chunk is ready.
                    StoredEvidenceWait.realTimeTick();
                    helper.assertTrue(pile.tickCount > 0, "the level must tick the pile");
                })
                // A real player's packets run between two ticks, not inside one like a GameTest does.
                .thenExecute(() -> server.tell(new TickTask(server.getTickCount(), () -> {
                    pile.setPickUpDelay(0);
                    pile.tickCount = TICKS_BETWEEN_MERGES - 1;
                    dropped[0] = player.drop(new ItemStack(Items.EMERALD, 5), true);
                    dropped[0].setDeltaMovement(Vec3.ZERO);
                })))
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(dropped[0] != null && dropped[0].isRemoved() && dropped[0].tickCount <= 1,
                            "the pile must absorb the dropped stack within one tick");
                    helper.assertValueEqual(pile.getItem().getCount(), 25, "emeralds in the pile");
                    pile.discard();
                    StoredEvidenceWait.awaitStored(() -> helper.assertValueEqual(
                            drops(watermark, player.getUUID().toString()),
                            List.of("DROP_ITEM minecraft:emerald x5 -> GROUND"), "recorded drops of the player"));
                })
                .thenSucceed();
    }

    private static List<String> drops(long watermark, String playerUuid) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT o.action_type, o.amount, fingerprint.item_id, target.node_type
                     FROM ig_observations o
                     JOIN ig_nodes source ON source.id = o.node_id
                     JOIN ig_nodes target ON target.id = o.target_node_id
                     JOIN ig_item_fingerprints fingerprint ON fingerprint.id = o.fingerprint_id
                     WHERE o.id > ? AND source.owner_uuid = ? ORDER BY o.id
                     """)) {
            statement.setLong(1, watermark);
            statement.setString(2, playerUuid);
            List<String> stored = new ArrayList<>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    stored.add(rows.getString("action_type") + " " + rows.getString("item_id")
                            + " x" + rows.getInt("amount") + " -> " + rows.getString("node_type"));
                }
            }
            return stored;
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read the stored drops", failure);
        }
    }
}
