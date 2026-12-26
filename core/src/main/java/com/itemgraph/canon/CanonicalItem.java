package com.itemgraph.canon;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Represents a canonicalized Minecraft item with its deterministic fingerprint hash
 * and extracted human-readable component metadata.
 *
 * @param itemId           Canonical item registry ID (e.g. "minecraft:diamond_sword")
 * @param fingerprintHash  Deterministic SHA-256 hex string computed from canonical attributes
 * @param customName       Extracted custom display name, or null if unset
 * @param rarity           Extracted item rarity name (e.g. "COMMON", "EPIC"), or null if unset
 * @param componentSummary Human-readable explanation of key extracted components, or null if default
 * @param searchableComponents Persistent canonical component values, never intended for player display
 * @param componentIndexState COMPLETE when every patched component was serializable, otherwise PARTIAL
 * @param contents         What the item carries inside, nested holders included; empty for most items
 */
public record CanonicalItem(
        String itemId,
        String fingerprintHash,
        String customName,
        String rarity,
        String componentSummary,
        Map<String, String> searchableComponents,
        String componentIndexState,
        List<ItemContent> contents
) {
    public CanonicalItem {
        searchableComponents = Map.copyOf(searchableComponents == null ? Map.of() : searchableComponents);
        componentIndexState = componentIndexState == null ? "PARTIAL" : componentIndexState;
        contents = contents == null ? List.of() : List.copyOf(contents);
    }

    public CanonicalItem(String itemId, String fingerprintHash, String customName, String rarity,
                         String componentSummary, Map<String, String> searchableComponents,
                         String componentIndexState) {
        this(itemId, fingerprintHash, customName, rarity, componentSummary, searchableComponents,
                componentIndexState, List.of());
    }

    /** The fingerprint covers everything else, so a full box is as cheap to look up as a loose item. */
    @Override
    public int hashCode() {
        return Objects.hashCode(fingerprintHash);
    }

    /** Retains the existing construction shape for callers which supply no component projection. */
    public CanonicalItem(String itemId, String fingerprintHash, String customName,
                         String rarity, String componentSummary) {
        this(itemId, fingerprintHash, customName, rarity, componentSummary, Map.of(), "LEGACY_UNKNOWN");
    }
}
