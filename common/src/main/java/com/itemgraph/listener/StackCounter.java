package com.itemgraph.listener;

import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.listener.ContainerInteractionTracker.InventoryTotals;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts the items of a container or a player per fingerprint. A session counts them again around
 * every click, so each distinct item is canonicalized only once per counter. Server thread only.
 */
public final class StackCounter {
    private final Map<StackKey, CanonicalItem> known = new HashMap<>();

    public InventoryTotals contents(Container container) {
        InventoryTotals totals = new InventoryTotals(new HashMap<>(), new HashMap<>());
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            add(totals, container.getItem(slot));
        }
        return totals;
    }

    /** The player's own inventory and the stack held by the cursor. */
    public InventoryTotals carried(Player player, AbstractContainerMenu menu) {
        InventoryTotals totals = contents(player.getInventory());
        add(totals, menu.getCarried());
        return totals;
    }

    private void add(InventoryTotals totals, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        CanonicalItem item = known.computeIfAbsent(StackKey.of(stack),
                key -> ItemCanonicalizer.canonicalizeStack(key.one()));
        totals.counts().merge(item.fingerprintHash(), (long) stack.getCount(), Long::sum);
        totals.exemplars().putIfAbsent(item.fingerprintHash(), item);
    }
}
