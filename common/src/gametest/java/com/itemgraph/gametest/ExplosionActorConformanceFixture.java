package com.itemgraph.gametest;

import com.itemgraph.db.DatabaseManager;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.sql.SQLException;

/** Who an explosion's block changes and dropped loot are attributed to: the player the game names, or nobody. */
public final class ExplosionActorConformanceFixture {
    public record Scenario(ServerPlayer player, BlockPos playerTnt, BlockPos playerCrystal,
                           BlockPos redstoneTnt, BlockPos creeper) { }

    private ExplosionActorConformanceFixture() { }

    public static Scenario trigger(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerPlayer player = GameTestValues.mockServerPlayerInLevel(helper);
        BlockPos crystalPos = helper.absolutePos(new BlockPos(10, 20, 2));
        EndCrystal crystal = new EndCrystal(level, crystalPos.getX(), crystalPos.getY(), crystalPos.getZ());
        return new Scenario(player,
                explode(helper, 2, primedTnt(level, player), null),
                explode(helper, 10, crystal, level.damageSources().explosion(crystal, player)),
                explode(helper, 18, primedTnt(level, null), null),
                explode(helper, 26, EntityType.CREEPER.create(level), null));
    }

    private static PrimedTnt primedTnt(ServerLevel level, LivingEntity igniter) {
        return new PrimedTnt(level, 0, 0, 0, igniter);
    }

    /** Blows up one dirt block high above the test and returns its position. */
    private static BlockPos explode(GameTestHelper helper, int x, Entity source, DamageSource damageSource) {
        ServerLevel level = helper.getLevel();
        BlockPos center = helper.absolutePos(new BlockPos(x, 20, 2));
        BlockPos target = center.above();
        level.setBlock(target, Blocks.DIRT.defaultBlockState(), 3);
        level.explode(source, damageSource, null, center.getX() + 0.5, center.getY() + 0.5, center.getZ() + 0.5,
                2.0F, false, Level.ExplosionInteraction.TNT);
        helper.assertTrue(level.getBlockState(target).isAir(), "fixture explosion did not destroy its target");
        return target;
    }

    public static void assertActors(GameTestHelper helper, Scenario scenario) {
        String uuid = scenario.player().getUUID().toString();
        String name = scenario.player().getGameProfile().getName();
        assertActor(helper, scenario.playerTnt(), uuid, name);
        assertActor(helper, scenario.playerCrystal(), uuid, name);
        assertActor(helper, scenario.redstoneTnt(), null, null);
        assertActor(helper, scenario.creeper(), null, null);
    }

    private static void assertActor(GameTestHelper helper, BlockPos pos, String uuid, String name) {
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT player_uuid, player_name FROM ig_audit_events
                     WHERE event_type = 'EXPLOSION_BLOCK_CHANGE' AND x = ? AND y = ? AND z = ?
                     ORDER BY id DESC LIMIT 1
                     """)) {
            statement.setDouble(1, pos.getX());
            statement.setDouble(2, pos.getY());
            statement.setDouble(3, pos.getZ());
            try (var rows = statement.executeQuery()) {
                helper.assertTrue(rows.next(), "explosion block change was not persisted at " + pos);
                helper.assertTrue(java.util.Objects.equals(uuid, rows.getString("player_uuid"))
                                && java.util.Objects.equals(name, rows.getString("player_name")),
                        "explosion at " + pos + " must name " + name + " but names " + rows.getString("player_name"));
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not inspect explosion actors", failure);
        }
        try (var connection = DatabaseManager.getInstance().openReadOnlyConnection();
             var statement = connection.prepareStatement("""
                     SELECT p.owner_uuid FROM ig_item_transformations t
                     LEFT JOIN ig_nodes p ON p.id = t.player_node_id
                     WHERE t.transformation_type = 'LOOT_GENERATION'
                       AND t.event_x = ? AND t.event_y = ? AND t.event_z = ?
                     ORDER BY t.id DESC LIMIT 1
                     """)) {
            statement.setDouble(1, pos.getX() + 0.5);
            statement.setDouble(2, pos.getY() + 0.5);
            statement.setDouble(3, pos.getZ() + 0.5);
            try (var rows = statement.executeQuery()) {
                helper.assertTrue(rows.next(), "explosion loot was not persisted at " + pos);
                helper.assertTrue(java.util.Objects.equals(uuid, rows.getString("owner_uuid")),
                        "explosion loot at " + pos + " must name " + name + " but names " + rows.getString("owner_uuid"));
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not inspect explosion actors", failure);
        }
    }
}
