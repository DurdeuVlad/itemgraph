package com.itemgraph.audit;

import com.google.gson.JsonObject;
import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.ingest.InternalObservationService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Records what came along when a player places a filled shulker box or another container that keeps its
 * contents as an item. Without it, taking an item out of the placed box would be the first record there.
 */
public final class ContainerPlacementCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerPlacementCapture.class);
    private static final int MAX_SLOTS = 512;

    private ContainerPlacementCapture() { }

    /** Call after the game has placed the block and filled it from the item. */
    public static void record(ServerPlayer player, ServerLevel level, BlockPos pos) {
        InternalObservationService service = InternalObservationService.getInstance();
        if (!service.recordingRules().keepsItemContents()
                || !(level.getBlockEntity(pos) instanceof Container container)
                // Looking into a container with an unopened loot table would roll its loot.
                || container instanceof RandomizableContainer loot && loot.getLootTable() != null) {
            return;
        }
        try {
            int size = container.getContainerSize();
            if (size > MAX_SLOTS) return;
            List<InternalObservationService.InternalObservation> observations = new ArrayList<>();
            String levelName = level.dimension().location().toString();
            long now = System.currentTimeMillis();
            for (int slot = 0; slot < size; slot++) {
                ItemStack stack = container.getItem(slot);
                if (stack == null || stack.isEmpty()) continue;
                CanonicalItem item = ItemCanonicalizer.canonicalizeStack(stack);
                String eventId = UUID.randomUUID().toString();
                JsonObject details = new JsonObject();
                details.addProperty("capture", "container_placed_with_contents");
                details.addProperty("event_id", eventId);
                details.addProperty("block_id",
                        BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString());
                details.addProperty("slot", slot);
                observations.add(new InternalObservationService.InternalObservation(
                        now, "ADD_ITEM", player.getUUID().toString(), player.getGameProfile().getName(),
                        levelName, player.getX(), player.getY(), player.getZ(),
                        levelName, (double) pos.getX(), (double) pos.getY(), (double) pos.getZ(),
                        // In creative mode the player keeps the item, so the contents did not come from them.
                        player.hasInfiniteMaterials() ? "ADMIN_CREATE_CONTAINER" : "CONTAINER",
                        item.itemId(), details.toString().getBytes(StandardCharsets.UTF_8), item, stack.getCount(),
                        null, null, InternalObservationService.sourceEventIdForUuid(eventId), eventId));
            }
            if (!observations.isEmpty()) service.submitAll(observations);
        } catch (RuntimeException failure) {
            LOGGER.error("ItemGraph could not record the contents of a placed container", failure);
        }
    }
}
