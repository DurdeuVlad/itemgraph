package com.itemgraph.listener;

import com.itemgraph.audit.AdminMutationCapture;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.tracker.ItemEntityTracker;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Forge event listener for tracking item drops and pickups (Phase 8A + 0.2.0).
 *
 * <p>Phase 8A: Records ItemEntity UUIDs in {@link ItemEntityTracker} for UUID-based
 * ground-bridge correlation confidence boosting.
 *
 * <p>0.2.0: Also writes {@code ITEMGRAPH_INTERNAL} observations so ItemGraph captures
 * drop and pickup movement even when GriefLogger is not installed. Drop observations are
 * emitted only after the ItemEntity is confirmed in the level; canceled tosses remain UNKNOWN.
 * The ground endpoint is recorded when the entity settles ({@code onGround}, near-zero
 * velocity, removal, or TTL expiry) rather than at spawn, so the node keys to the
 * "item lying in the world" position the pickup side uses — not the eye-level spawn point.
 *
 * <p>Partial pickups: {@code ItemEntityPickupEvent.Post} is documented to fire "if part
 * of the item was picked up", but {@code ItemEntity.playerTouch} gates it on
 * {@code Inventory.add()} returning true — and {@code Inventory.addItem} returns false
 * when only part of the stack fit (the return check compares against the count before
 * the final, failed add attempt). Partial pickups therefore never fire Post — no event,
 * no stat. To keep that movement observable, each {@code Pre} records the entity's
 * stack count before {@code add()}; a still-alive entity with a reduced count on the
 * next server tick proves an absorbed partial pickup by the Pre's player. A consumed
 * {@code Post} clears the pending entry, so full pickups are never double-counted.
 */
public class ItemEntityEventListener {
    private static volatile ItemEntityEventListener activeListener;

    private static final long PENDING_PICKUP_TTL_MS = 1000;
    private static final int PENDING_PICKUP_MAX = 512;
    private static final long PENDING_DROP_TTL_MS = 5000;
    private static final int PENDING_DROP_MAX = 512;
    private static final double DROP_SETTLE_SPEED_SQR = 0.0025;

    private static final class PendingDrop {
        final ItemEntity entity;
        final String actionType;
        final UUID playerUuid;
        final String playerName;
        final String level;
        final double playerX;
        final double playerY;
        final double playerZ;
        final int amount;
        final com.itemgraph.canon.CanonicalItem canonical;
        final long timestampMs;
        final long expiresAtMs;
        final String victimType;
        final String victimUuid;
        boolean observedAdded;

        PendingDrop(ItemEntity entity, String actionType, UUID playerUuid, String playerName,
                    String level, double playerX, double playerY, double playerZ,
                    int amount, com.itemgraph.canon.CanonicalItem canonical,
                    long timestampMs, long expiresAtMs) {
            this(entity, actionType, playerUuid, playerName, level, playerX, playerY, playerZ,
                    amount, canonical, timestampMs, expiresAtMs, null, null);
        }

        PendingDrop(ItemEntity entity, String actionType, UUID playerUuid, String playerName,
                    String level, double playerX, double playerY, double playerZ,
                    int amount, com.itemgraph.canon.CanonicalItem canonical,
                    long timestampMs, long expiresAtMs, String victimType, String victimUuid) {
            this.entity = entity;
            this.actionType = actionType;
            this.playerUuid = playerUuid;
            this.playerName = playerName;
            this.level = level;
            this.playerX = playerX;
            this.playerY = playerY;
            this.playerZ = playerZ;
            this.amount = amount;
            this.canonical = canonical;
            this.timestampMs = timestampMs;
            this.expiresAtMs = expiresAtMs;
            this.victimType = victimType;
            this.victimUuid = victimUuid;
        }
    }

    /** A pickup attempt recorded by Pre, awaiting count-delta resolution. */
    private record PendingPickup(
            ItemEntity entity,
            UUID playerUuid,
            String playerName,
            String level,
            double playerX, double playerY, double playerZ,
            int originalCount,
            com.itemgraph.canon.CanonicalItem canonical,
            long expiresAtMs) {}

    /** What a tick-end check should do with a pending pickup entry. */
    enum PendingOutcome { EMIT, KEEP, DROP }

    /**
     * Decides the fate of a pending pickup entry. Pure logic, unit-tested.
     *
     * <p>EMIT only while the entity is alive with a reduced count — a removed entity's
     * count drop cannot be distinguished from a merge/despawn, so it is dropped rather
     * than risk a false observation.
     */
    static PendingOutcome resolvePendingPickup(
            int originalCount, int currentCount, boolean entityAlive, long nowMs, long expiresAtMs) {
        if (entityAlive && currentCount < originalCount) {
            return PendingOutcome.EMIT;
        }
        if (!entityAlive || nowMs >= expiresAtMs) {
            return PendingOutcome.DROP;
        }
        return PendingOutcome.KEEP;
    }

    private final LinkedHashMap<UUID, PendingPickup> pendingPickups = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, PendingDrop> pendingDrops = new LinkedHashMap<>();
    private final ItemEntityTracker tracker;

    public ItemEntityEventListener() {
        this(ItemEntityTracker.getInstance());
    }

    public ItemEntityEventListener(ItemEntityTracker tracker) {
        this.tracker = tracker;
        activeListener = this;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onItemToss(ItemTossEvent event) {
        Player player = event.getPlayer();
        ItemEntity itemEntity = event.getEntity();
        if (player == null || itemEntity == null || player.level().isClientSide()) {
            return;
        }
        // A canceled toss removes the item from inventory but never adds the entity to the world.
        if (event.isCanceled()) {
            if (player instanceof ServerPlayer serverPlayer
                    && AdminMutationCapture.deferGiveDropSafely(
                            serverPlayer, itemEntity, itemEntity.getItem(), true)) return;
            emitUnresolvedDrop(player, itemEntity, "DROP_CANCELLED", "item_toss_cancelled");
            return;
        }
        if (player instanceof ServerPlayer serverPlayer
                && AdminMutationCapture.isCreativeSlotDropInProgress(serverPlayer)) {
            return;
        }
        if (player instanceof ServerPlayer serverPlayer
                && AdminMutationCapture.deferGiveDropSafely(serverPlayer, itemEntity, itemEntity.getItem())) return;
        queuePendingDrop(player, itemEntity, "DROP_ITEM");
    }

    /** Replays reentrant tosses after /give resolves which ItemEntity it returned. */
    public static void replayDeferredGiveDrops(List<AdminMutationCapture.DeferredGiveDrop> deferredDrops) {
        ItemEntityEventListener listener = activeListener;
        if (listener == null || deferredDrops == null) return;
        for (AdminMutationCapture.DeferredGiveDrop deferred : deferredDrops) {
            if (deferred.canceled()) {
                listener.emitUnresolvedDrop(deferred.player(), deferred.entity(), "DROP_CANCELLED",
                        "item_toss_cancelled_during_give");
                continue;
            }
            if (deferred.accepted()) {
                listener.queuePendingDrop(deferred.player(), deferred.entity(), "DROP_ITEM");
            } else {
                listener.emitUnresolvedDrop(deferred.player(), deferred.entity(), "DROP_REJECTED",
                        "give_overflow_entity_not_added_to_level");
            }
        }
    }

    /**
     * Records a pending pickup attempt. {@code EntityItemPickupEvent} fires before
     * {@code Inventory.add()}; if vanilla skips the add because the item belongs to another
     * player, nothing can be absorbed and no entry is recorded. The highest priority reads
     * the full stack before another mod's handler moves part of it, for example into a
     * backpack.
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onItemPickupPre(EntityItemPickupEvent event) {
        Player player = event.getEntity();
        ItemEntity itemEntity = event.getItem();
        if (player == null || itemEntity == null || player.level().isClientSide()) {
            return;
        }
        if (itemEntity.hasPickUpDelay()) {
            return;
        }
        UUID target = ((com.itemgraph.forge.mixin.ItemEntityAccessor) itemEntity).itemgraph$getTarget();
        if (target != null && !target.equals(player.getUUID())) {
            return;
        }

        ItemStack stack = itemEntity.getItem();
        if (stack.isEmpty()) {
            return;
        }

        UUID id = itemEntity.getUUID();
        // A second touch on the same entity must resolve the earlier attempt first —
        // its absorbed delta is attributable to the earlier player.
        resolvePending(id);
        if (pendingPickups.size() >= PENDING_PICKUP_MAX) {
            pendingPickups.remove(pendingPickups.keySet().iterator().next());
        }
        long now = System.currentTimeMillis();
        pendingPickups.put(id, new PendingPickup(
                itemEntity,
                player.getUUID(),
                player.getGameProfile().getName(),
                player.level().dimension().location().toString(),
                player.getX(), player.getY(), player.getZ(),
                stack.getCount(),
                com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack),
                now + PENDING_PICKUP_TTL_MS));
    }

    @SubscribeEvent
    public void onItemPickup(PlayerEvent.ItemPickupEvent event) {
        Player player = event.getEntity();
        ItemEntity itemEntity = event.getOriginalEntity();
        if (player == null || itemEntity == null) {
            return;
        }
        if (player.level().isClientSide()) {
            return;
        }

        confirmPendingDrop(itemEntity.getUUID());

        // This event reports the authoritative amount; cancel any pending entry so the
        // tick sweep never double-counts this pickup.
        PendingPickup pending = pendingPickups.remove(itemEntity.getUUID());

        // getStack() already holds only the amount the inventory absorbed. A handler that
        // answered the earlier event with ALLOW moved the items itself before that count was
        // taken, so the stack recorded then, minus what the entity still holds, can be larger.
        ItemStack stack = event.getStack();
        int amount = stack.getCount();
        com.itemgraph.canon.CanonicalItem canonical;
        if (pending != null && pending.playerUuid().equals(player.getUUID())) {
            amount = Math.max(amount, pending.originalCount() - itemEntity.getItem().getCount());
            canonical = pending.canonical();
        } else if (!stack.isEmpty()) {
            canonical = com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack);
        } else {
            return;
        }
        if (amount <= 0) {
            return;
        }

        String itemId = canonical.itemId();
        String level = player.level().dimension().location().toString();
        int x = (int) Math.floor(itemEntity.getX());
        int y = (int) Math.floor(itemEntity.getY());
        int z = (int) Math.floor(itemEntity.getZ());
        long now = System.currentTimeMillis();

        // Phase 8A: UUID tracking for correlation boost
        this.tracker.recordPickup(
                itemEntity.getUUID(),
                player.getUUID(),
                level, x, y, z, itemId, amount, now
        );

        // 0.2.0: Write full PICKUP_ITEM observation (GROUND -> player)
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                now,
                "PICKUP_ITEM",
                player.getUUID().toString(),
                player.getGameProfile().getName(),
                level,
                player.getX(), player.getY(), player.getZ(),
                level,
                (double) x, (double) y, (double) z,
                "GROUND",
                canonical,
                amount,
                itemEntity.getUUID().toString()
        ));
    }

    /**
     * Captures player death-drop attempts but records ground movement only after the
     * ItemEntity is confirmed in the level. A canceled event records no ground endpoint.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onLivingDrops(LivingDropsEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity.level().isClientSide()) {
            return;
        }
        if (!(entity instanceof Player player)) {
            recordNonPlayerDeathDrops(event, entity);
            return;
        }

        if (event.isCanceled()) {
            for (ItemEntity itemEntity : event.getDrops()) {
                emitCancelledDeathDropAttempt(player, itemEntity);
            }
            return;
        }
        for (ItemEntity itemEntity : event.getDrops()) {
            if (!itemEntity.getItem().isEmpty()) {
                queuePendingDrop(player, itemEntity, "DEATH_DROP");
            }
        }
    }

    /**
     * Non-player victims drop ground items through the same authoritative
     * {@link LivingDropsEvent} collection. The dead entity replaces the player
     * actor; the observation keeps victim type/UUID in raw_data and never
     * promotes the victim to item identity.
     */
    private void recordNonPlayerDeathDrops(LivingDropsEvent event, LivingEntity victim) {
        String victimType = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString();
        if (event.isCanceled()) {
            java.util.Map<String, String> metadata = new java.util.TreeMap<>();
            metadata.put("victim_entity_uuid", victim.getUUID().toString());
            metadata.put("victim_entity_type", victimType);
            com.itemgraph.audit.EntityLifecycleCapture.submitUnresolved(
                    victim.level().dimension().location().toString(),
                    victim.getX(), victim.getY(), victim.getZ(), victimType,
                    victim.getUUID().toString(), "living_drops_cancelled",
                    "ENTITY_CAUSE_NOT_REPORTED", metadata);
            return;
        }
        String level = victim.level().dimension().location().toString();
        for (ItemEntity itemEntity : event.getDrops()) {
            ItemStack stack = itemEntity.getItem();
            if (stack.isEmpty()) {
                continue;
            }
            long now = System.currentTimeMillis();
            PendingDrop pending = new PendingDrop(
                    itemEntity,
                    "DEATH_DROP",
                    null,
                    null,
                    level,
                    victim.getX(), victim.getY(), victim.getZ(),
                    stack.getCount(),
                    com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack),
                    now,
                    now + PENDING_DROP_TTL_MS,
                    victimType,
                    victim.getUUID().toString());
            PendingDrop replaced = pendingDrops.remove(itemEntity.getUUID());
            if (replaced != null) {
                emitUnresolvedDrop(replaced, "pending_entity_reused");
            }
            if (pendingDrops.size() >= PENDING_DROP_MAX) {
                UUID oldest = pendingDrops.keySet().iterator().next();
                emitUnresolvedDrop(pendingDrops.remove(oldest), "pending_capacity");
            }
            pendingDrops.put(itemEntity.getUUID(), pending);
        }
    }

    /**
     * Confirms pending ItemEntity spawns and resolves partial pickup count changes once
     * per server tick. Unconfirmed spawn attempts and removed partial-pickup entities
     * remain unresolved rather than receiving a fabricated ground transfer.
     */
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        InternalObservationService.getInstance().onServerTick();
        long now = System.currentTimeMillis();
        resolvePendingDrops(now);
        if (pendingPickups.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, PendingPickup>> it = pendingPickups.entrySet().iterator();
        while (it.hasNext()) {
            PendingPickup pending = it.next().getValue();
            boolean alive = !pending.entity().isRemoved();
            int remaining = alive ? pending.entity().getItem().getCount() : -1;
            switch (resolvePendingPickup(pending.originalCount(), remaining, alive, now, pending.expiresAtMs())) {
                case EMIT -> {
                    emitPartialPickup(pending, pending.originalCount() - remaining);
                    it.remove();
                }
                case DROP -> it.remove();
                case KEEP -> { }
            }
        }
    }

    private void emitCancelledDeathDropAttempt(Player player, ItemEntity itemEntity) {
        ItemStack stack = itemEntity.getItem();
        if (stack.isEmpty()) {
            return;
        }
        String level = player.level().dimension().location().toString();
        com.itemgraph.canon.CanonicalItem canonical =
                com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack);
        byte[] rawData = "{\"capture\":\"living_drops\",\"cancelled\":true,\"movement\":\"not_observed\"}"
                .getBytes(StandardCharsets.UTF_8);
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                System.currentTimeMillis(),
                "DEATH_DROP_CANCELLED",
                player.getUUID().toString(),
                player.getGameProfile().getName(),
                level,
                player.getX(), player.getY(), player.getZ(),
                level,
                null, null, null,
                null,
                canonical.itemId(),
                rawData,
                canonical,
                stack.getCount(),
                null,
                null));
    }

    private void queuePendingDrop(Player player, ItemEntity itemEntity, String actionType) {
        ItemStack stack = itemEntity.getItem();
        if (stack.isEmpty()) {
            return;
        }

        long now = System.currentTimeMillis();
        String level = player.level().dimension().location().toString();
        PendingDrop pending = new PendingDrop(
                itemEntity,
                actionType,
                player.getUUID(),
                player.getGameProfile().getName(),
                level,
                player.getX(), player.getY(), player.getZ(),
                stack.getCount(),
                com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack),
                now,
                now + PENDING_DROP_TTL_MS);

        PendingDrop replaced = pendingDrops.remove(itemEntity.getUUID());
        if (replaced != null) {
            emitUnresolvedDrop(replaced, "pending_entity_reused");
        }
        if (pendingDrops.size() >= PENDING_DROP_MAX) {
            UUID oldest = pendingDrops.keySet().iterator().next();
            emitUnresolvedDrop(pendingDrops.remove(oldest), "pending_capacity");
        }
        pendingDrops.put(itemEntity.getUUID(), pending);
    }

    /**
     * Confirms that the level accepted a dropped item. The end-of-tick check alone is too late:
     * an item dropped onto a matching pile can merge into it and be removed within the same tick.
     */
    public static void onItemEntityAdded(ItemEntity itemEntity) {
        ItemEntityEventListener listener = activeListener;
        PendingDrop pending = listener == null ? null : listener.pendingDrops.get(itemEntity.getUUID());
        if (pending != null && pending.entity == itemEntity) {
            pending.observedAdded = true;
        }
    }

    /** The server has stopped, so nothing will land any more: records waiting drops where they are now. */
    public static void recordDropsStillInTheAir() {
        ItemEntityEventListener listener = activeListener;
        if (listener != null) listener.resolvePendingDrops(Long.MAX_VALUE);
    }

    private void resolvePendingDrops(long nowMs) {
        Iterator<Map.Entry<UUID, PendingDrop>> it = pendingDrops.entrySet().iterator();
        while (it.hasNext()) {
            PendingDrop pending = it.next().getValue();
            ItemEntity entity = pending.entity;
            if (!pending.observedAdded) {
                if (!entity.isAddedToWorld()) {
                    if (entity.isRemoved() || nowMs >= pending.expiresAtMs) {
                        emitUnresolvedDrop(pending, "entity_not_added_to_level");
                        it.remove();
                    }
                    continue;
                }
                pending.observedAdded = true;
            }
            if (entity.isRemoved()
                    || entity.onGround()
                    || entity.getDeltaMovement().lengthSqr() <= DROP_SETTLE_SPEED_SQR
                    || nowMs >= pending.expiresAtMs) {
                emitConfirmedDrop(pending);
                it.remove();
            }
        }
    }

    private void confirmPendingDrop(UUID entityUuid) {
        PendingDrop pending = pendingDrops.remove(entityUuid);
        if (pending != null) {
            emitConfirmedDrop(pending);
        }
    }

    private void emitConfirmedDrop(PendingDrop pending) {
        ItemEntity itemEntity = pending.entity;
        int x = (int) Math.floor(itemEntity.getX());
        int y = (int) Math.floor(itemEntity.getY());
        int z = (int) Math.floor(itemEntity.getZ());
        String itemId = pending.canonical.itemId();

        tracker.recordDrop(
                itemEntity.getUUID(), pending.playerUuid, pending.level, x, y, z,
                itemId, pending.amount, pending.timestampMs);
        byte[] rawData = pending.victimType == null ? null
                : ("{\"capture\":\"living_drops\",\"victim\":\"" + pending.victimType
                        + "\",\"victim_uuid\":\"" + pending.victimUuid + "\"}")
                        .getBytes(StandardCharsets.UTF_8);
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                pending.timestampMs,
                pending.actionType,
                pending.playerUuid == null ? null : pending.playerUuid.toString(),
                pending.playerName,
                pending.level,
                pending.playerX, pending.playerY, pending.playerZ,
                pending.level,
                (double) x, (double) y, (double) z,
                "GROUND",
                pending.canonical.itemId(),
                rawData,
                pending.canonical,
                pending.amount,
                itemEntity.getUUID().toString(),
                null));
    }

    private void emitUnresolvedDrop(PendingDrop pending, String reason) {
        String actionType = "DEATH_DROP".equals(pending.actionType)
                ? "DEATH_DROP_UNRESOLVED" : "DROP_UNRESOLVED";
        emitUnresolvedDrop(pending.playerUuid, pending.playerName, pending.level,
                pending.playerX, pending.playerY, pending.playerZ, pending.canonical,
                pending.amount, pending.timestampMs, actionType, reason);
    }

    private void emitUnresolvedDrop(Player player, ItemEntity itemEntity, String actionType, String reason) {
        ItemStack stack = itemEntity.getItem();
        if (stack.isEmpty()) {
            return;
        }
        String level = player.level().dimension().location().toString();
        emitUnresolvedDrop(player.getUUID(), player.getGameProfile().getName(), level,
                player.getX(), player.getY(), player.getZ(),
                com.itemgraph.canon.ItemCanonicalizer.canonicalizeStack(stack),
                stack.getCount(), System.currentTimeMillis(), actionType, reason);
    }

    private void emitUnresolvedDrop(UUID playerUuid, String playerName, String level,
                                    double playerX, double playerY, double playerZ,
                                    com.itemgraph.canon.CanonicalItem canonical, int amount,
                                    long timestampMs, String actionType, String reason) {
        byte[] rawData = ("{\"capture\":\"drop_attempt\",\"resolution\":\"unknown_destination\",\"reason\":\""
                + reason + "\"}").getBytes(StandardCharsets.UTF_8);
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                timestampMs,
                actionType,
                playerUuid == null ? null : playerUuid.toString(),
                playerName,
                level,
                playerX, playerY, playerZ,
                level,
                null, null, null,
                "UNKNOWN",
                canonical.itemId(),
                rawData,
                canonical,
                amount,
                null,
                null));
    }

    private void resolvePending(UUID entityUuid) {
        PendingPickup pending = pendingPickups.remove(entityUuid);
        if (pending == null || pending.entity().isRemoved()) {
            return;
        }
        int absorbed = pending.originalCount() - pending.entity().getItem().getCount();
        if (absorbed > 0) {
            emitPartialPickup(pending, absorbed);
        }
    }

    /**
     * Emits the PICKUP_ITEM a silent partial absorb produced. Tagged in raw_data so
     * the evidence records that the amount came from the Pre/stack-delta pairing
     * rather than a fired Post event.
     */
    private void emitPartialPickup(PendingPickup pending, int amount) {
        ItemEntity itemEntity = pending.entity();
        confirmPendingDrop(itemEntity.getUUID());
        int x = (int) Math.floor(itemEntity.getX());
        int y = (int) Math.floor(itemEntity.getY());
        int z = (int) Math.floor(itemEntity.getZ());
        long now = System.currentTimeMillis();
        String itemId = pending.canonical() != null
                ? pending.canonical().itemId()
                : BuiltInRegistries.ITEM.getKey(itemEntity.getItem().getItem()).toString();

        this.tracker.recordPickup(
                itemEntity.getUUID(),
                pending.playerUuid(),
                pending.level(), x, y, z, itemId, amount, now
        );

        byte[] rawData = ("{\"detection\":\"pre_post_pairing\",\"originalEntityCount\":"
                + pending.originalCount() + "}")
                .getBytes(StandardCharsets.UTF_8);
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                now,
                "PICKUP_ITEM",
                pending.playerUuid().toString(),
                pending.playerName(),
                pending.level(),
                pending.playerX(), pending.playerY(), pending.playerZ(),
                pending.level(),
                (double) x, (double) y, (double) z,
                "GROUND",
                itemId,
                rawData,
                pending.canonical(),
                amount,
                itemEntity.getUUID().toString()
        ));
    }
}
