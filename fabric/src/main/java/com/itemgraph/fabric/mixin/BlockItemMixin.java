package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.FabricNativeAuditEventListener;
import com.itemgraph.audit.AdminMutationCapture;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Fabric has no completed block-placement event, so two hooks observe BlockItem.place.
 *
 * <p>The first records PLACE_BLOCK for every player, in any game mode. It wraps the call that writes the
 * block, because only there the final position and state are known: scaffolding moves away from the
 * clicked cell, and a torch item can place a wall torch. The rest of the method adds the other cells of
 * doors, beds and tall plants, so the record is written when the method returns.
 *
 * <p>The second records the separate CREATIVE_BLOCK_* evidence for creative players.
 */
@Mixin(BlockItem.class)
public abstract class BlockItemMixin {
    private static final int SNAPSHOT_RADIUS = 2;

    @WrapOperation(method = "place", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/BlockItem;placeBlock(Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean itemgraph$observePlacedBlock(BlockItem item, BlockPlaceContext context, BlockState state,
            Operation<Boolean> original,
            @Share("placement") LocalRef<FabricNativeAuditEventListener.BlockPlacement> placement) {
        FabricNativeAuditEventListener.BlockPlacement started =
                FabricNativeAuditEventListener.beginBlockPlacement(context, state);
        boolean placed = original.call(item, context, state);
        if (placed) {
            placement.set(started);
        }
        return placed;
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void itemgraph$recordPlacedBlock(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> result,
            @Share("placement") LocalRef<FabricNativeAuditEventListener.BlockPlacement> placement) {
        FabricNativeAuditEventListener.finishBlockPlacement(placement.get());
    }

    @WrapMethod(method = "place")
    private InteractionResult itemgraph$captureCreativePlacement(BlockPlaceContext context,
                                                          Operation<InteractionResult> original) throws Throwable {
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        boolean creativeServerPlayer = context != null && context.getPlayer() instanceof ServerPlayer player
                && player.getAbilities().instabuild && context.getLevel() instanceof ServerLevel;
        BlockItem item = (BlockItem) (Object) this;
        ServerPlayer creativePlayer = creativeServerPlayer ? (ServerPlayer) context.getPlayer() : null;
        String intendedBlockId = creativeServerPlayer
                ? BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString() : null;
        String mutationEventId = creativeServerPlayer
                ? AdminMutationCapture.recordCreativeBlockAttemptSafely(creativePlayer, "place",
                        intendedBlockId, context.getClickedPos(), false)
                : null;
        try {
            if (creativeServerPlayer && context.getLevel() instanceof ServerLevel level) {
                BlockPos center = context.getClickedPos();
                for (int dx = -SNAPSHOT_RADIUS; dx <= SNAPSHOT_RADIUS; dx++) {
                    for (int dy = -SNAPSHOT_RADIUS; dy <= SNAPSHOT_RADIUS; dy++) {
                        for (int dz = -SNAPSHOT_RADIUS; dz <= SNAPSHOT_RADIUS; dz++) {
                            BlockPos pos = center.offset(dx, dy, dz).immutable();
                            before.put(pos, level.getBlockState(pos));
                        }
                    }
                }
            }
        } catch (Throwable failure) {
            AdminMutationCapture.recordCreativeBlockCaptureFailureSafely("fabric_placement_snapshot", failure);
            before.clear();
        }
        InteractionResult result;
        try {
            result = original.call(context);
        } catch (Throwable failure) {
            boolean changed = recordPartialCreativePlacement(context, before, item,
                    "fabric_block_item_place_exception", mutationEventId);
            if (!changed && mutationEventId != null) {
                AdminMutationCapture.recordCreativeBlockUnresolvedSafely(creativePlayer, "place", intendedBlockId,
                        context.getClickedPos(), "fabric_block_item_place_exception_no_state_change",
                        mutationEventId);
            }
            throw failure;
        }
        if (mutationEventId != null && before.isEmpty()) {
            AdminMutationCapture.recordCreativeBlockUnresolvedSafely(creativePlayer, "place", intendedBlockId,
                    context.getClickedPos(), "fabric_before_snapshot_unavailable", mutationEventId);
        } else if (creativeServerPlayer && mutationEventId != null) {
            FabricNativeAuditEventListener.onCreativeBlockItemPlacedSafely(context, (BlockItem) (Object) this,
                    result, before, mutationEventId);
        }
        return result;
    }

    private static boolean recordPartialCreativePlacement(BlockPlaceContext context,
                                                          Map<BlockPos, BlockState> before,
                                                          BlockItem item, String causeStatus,
                                                          String mutationEventId) {
        if (mutationEventId == null) return false;
        boolean changed = false;
        try {
            if (context == null || !(context.getPlayer() instanceof ServerPlayer player)
                    || !player.getAbilities().instabuild || !(context.getLevel() instanceof ServerLevel level)) {
                return false;
            }
            for (Map.Entry<BlockPos, BlockState> entry : before.entrySet()) {
                BlockState after = level.getBlockState(entry.getKey());
                if (AdminMutationCapture.isCreativePlacedBlockChange(entry.getValue(), after, item.getBlock(),
                        entry.getKey().equals(context.getClickedPos()))) {
                        changed = true;
                    AdminMutationCapture.recordCreativeBlockUnresolvedSafely(player, "place",
                            BuiltInRegistries.BLOCK.getKey(after.getBlock()).toString(), entry.getKey(), causeStatus,
                            mutationEventId);
                }
            }
        } catch (Throwable failure) {
            AdminMutationCapture.recordCreativeBlockCaptureFailureSafely("fabric_placement_exception", failure);
        }
        return changed;
    }
}
