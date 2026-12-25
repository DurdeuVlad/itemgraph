package com.itemgraph.listener;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.ingest.InternalObservationService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records what a player moved through a storage screen that {@link ContainerInteractionTracker}
 * cannot watch: blocks of other mods whose slots are not backed by a vanilla container, chest
 * minecarts, chest boats, and ridden pack animals.
 *
 * <p>The contents of such a screen are not trusted on their own, because they may hold filter
 * ghosts, or change through machines and pipes. A transfer is recorded only up to the amount the
 * player's own inventory changed in the opposite direction, first during each click and then, for
 * what the clicks do not explain, over the whole time the screen was open. A hopper that takes an
 * item away again therefore does not hide who put it there.</p>
 */
public final class MenuTransferTracker {
    private static final Logger LOGGER = LoggerFactory.getLogger(MenuTransferTracker.class);
    private static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();

    private MenuTransferTracker() {}

    private record Session(ServerPlayer player, AbstractContainerMenu menu, String levelId, BlockPos pos,
                           String storage, long startMs, Map<StackKey, Long> stored, Map<StackKey, Long> carried,
                           Clicks clicks) {}

    /** What the clicks of a session moved into the storage, and the contents before the current click. */
    private static final class Clicks {
        private final Map<StackKey, Long> moved = new HashMap<>();
        private Map<StackKey, Long> storedBefore;
        private Map<StackKey, Long> carriedBefore;
    }

    /**
     * Starts a session if the screen belongs to a storage with a known place.
     *
     * @param clickedStorage the block entity position the player clicked to open it, or null
     */
    public static void open(ServerPlayer player, AbstractContainerMenu menu, BlockPos clickedStorage) {
        SESSIONS.remove(player.getUUID());
        if (menu instanceof EnchantmentMenu) return; // Hands its items back on close.
        try {
            start(player, menu, clickedStorage);
        } catch (RuntimeException failure) {
            // A screen of another mod must never fail to open because its contents could not be read.
            LOGGER.warn("ItemGraph could not read the storage screen {}: {}",
                    menu.getClass().getName(), failure.toString());
        }
    }

    private static void start(ServerPlayer player, AbstractContainerMenu menu, BlockPos clickedStorage) {
        BlockPos pos = clickedStorage;
        String storage = "block";
        Entity entity = storageEntity(player, menu);
        if (entity != null) {
            pos = entity.blockPosition();
            storage = "entity:" + entity.getUUID();
        }
        if (pos == null) return;
        SESSIONS.put(player.getUUID(), new Session(player, menu,
                player.level().dimension().location().toString(), pos.immutable(), storage,
                System.currentTimeMillis(), storedItems(menu), carriedItems(player, menu), new Clicks()));
    }

    static void beginClick(ServerPlayer player) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null) return;
        Clicks clicks = session.clicks();
        clicks.storedBefore = null;
        try {
            clicks.carriedBefore = carriedItems(player, session.menu());
            clicks.storedBefore = storedItems(session.menu());
        } catch (RuntimeException failure) {
            reportUnreadableClick(session, failure);
        }
    }

    static void endClick(ServerPlayer player) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null || session.clicks().storedBefore == null) return;
        Clicks clicks = session.clicks();
        try {
            Map<StackKey, Long> stored = difference(clicks.storedBefore, storedItems(session.menu()));
            Map<StackKey, Long> carried = difference(clicks.carriedBefore, carriedItems(player, session.menu()));
            stored.forEach((item, change) -> clicks.moved.merge(item,
                    confirmed(change, carried.getOrDefault(item, 0L)), Long::sum));
        } catch (RuntimeException failure) {
            reportUnreadableClick(session, failure);
        } finally {
            clicks.storedBefore = null;
        }
    }

    private static void reportUnreadableClick(Session session, RuntimeException failure) {
        LOGGER.warn("ItemGraph could not watch a click in the storage screen {} at {}: {}",
                session.menu().getClass().getName(), session.pos(), failure.toString());
    }

    /** Ends the session after the game has returned any temporary items to the player. */
    public static void close(ServerPlayer player) {
        Session session = SESSIONS.remove(player.getUUID());
        if (session == null) return;
        try {
            Map<StackKey, Long> stored = difference(session.stored(), storedItems(session.menu()));
            Map<StackKey, Long> carried = difference(session.carried(), carriedItems(player, session.menu()));
            Map<StackKey, Long> clicked = session.clicks().moved;
            clicked.keySet().forEach(item -> stored.putIfAbsent(item, 0L));
            stored.forEach((item, change) -> {
                long byClicks = clicked.getOrDefault(item, 0L);
                long moved = byClicks + confirmed(change - byClicks, carried.getOrDefault(item, 0L) + byClicks);
                if (moved != 0) submit(session, item.one(), moved);
            });
        } catch (RuntimeException failure) {
            LOGGER.warn("ItemGraph could not compare the storage screen {} at {}: {}",
                    session.menu().getClass().getName(), session.pos(), failure.toString());
        }
    }

    public static void closeAll() {
        SESSIONS.values().forEach(session -> close(session.player()));
    }

    public static void clear() {
        SESSIONS.clear();
    }

    /** The part of a storage change that the player's opposite change confirms; positive is into the storage. */
    static long confirmed(long storageChange, long playerChange) {
        if (storageChange > 0 && playerChange < 0) return Math.min(storageChange, -playerChange);
        if (storageChange < 0 && playerChange > 0) return -Math.min(-storageChange, playerChange);
        return 0;
    }

    private static Entity storageEntity(ServerPlayer player, AbstractContainerMenu menu) {
        for (Slot slot : menu.slots) {
            if (slot.container instanceof Entity entity) return entity;
        }
        return menu instanceof HorseInventoryMenu && player.getVehicle() instanceof AbstractHorse horse ? horse : null;
    }

    private static Map<StackKey, Long> storedItems(AbstractContainerMenu menu) {
        Map<StackKey, Long> totals = new HashMap<>();
        for (Slot slot : menu.slots) {
            if (!(slot.container instanceof Inventory)) add(totals, slot.getItem());
        }
        return totals;
    }

    private static Map<StackKey, Long> carriedItems(ServerPlayer player, AbstractContainerMenu menu) {
        Map<StackKey, Long> totals = new HashMap<>();
        Inventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) add(totals, inventory.getItem(slot));
        add(totals, menu.getCarried());
        return totals;
    }

    private static void add(Map<StackKey, Long> totals, ItemStack stack) {
        if (stack != null && !stack.isEmpty()) totals.merge(StackKey.of(stack), (long) stack.getCount(), Long::sum);
    }

    private static Map<StackKey, Long> difference(Map<StackKey, Long> before, Map<StackKey, Long> after) {
        Map<StackKey, Long> changes = new HashMap<>(after);
        before.forEach((item, count) -> changes.merge(item, -count, Long::sum));
        changes.values().removeIf(change -> change == 0);
        return changes;
    }

    private static void submit(Session session, ItemStack item, long moved) {
        CanonicalItem canonical = ItemCanonicalizer.canonicalizeStack(item);
        long endMs = System.currentTimeMillis();
        ServerPlayer player = session.player();
        BlockPos pos = session.pos();
        byte[] rawData = ("{\"capture\":\"storage_screen_matched_delta\",\"storage\":\"" + session.storage()
                + "\",\"sessionStartMs\":" + session.startMs() + ",\"sessionEndMs\":" + endMs + "}")
                .getBytes(StandardCharsets.UTF_8);
        InternalObservationService.getInstance().submit(new InternalObservationService.InternalObservation(
                session.startMs(), moved > 0 ? "ADD_ITEM" : "REMOVE_ITEM",
                player.getUUID().toString(), player.getGameProfile().getName(),
                session.levelId(), player.getX(), player.getY(), player.getZ(),
                session.levelId(), (double) pos.getX(), (double) pos.getY(), (double) pos.getZ(), "CONTAINER",
                canonical.itemId(), rawData, canonical, (int) Math.min(Integer.MAX_VALUE, Math.abs(moved)),
                null, endMs));
    }
}
