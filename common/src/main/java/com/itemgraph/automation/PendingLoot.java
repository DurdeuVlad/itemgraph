package com.itemgraph.automation;

/**
 * Added to vanilla containers by each loader's mixin. Minecraft 1.20.1 keeps the loot table of an
 * unopened container in a protected field, and reading a slot would generate the loot.
 */
public interface PendingLoot {
    boolean itemgraph$hasPendingLoot();
}
