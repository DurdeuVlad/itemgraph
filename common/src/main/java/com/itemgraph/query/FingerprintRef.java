package com.itemgraph.query;

/**
 * A resolved {@code ig_item_fingerprints} row, flattened for display.
 *
 * <p>The charter is explicit that a named item is distinctive evidence, not a guaranteed
 * identity, so the fingerprint id and hash are always available for display: two stacks
 * sharing a fingerprint are indistinguishable <em>by metadata</em>, which is a different
 * claim from being the same physical stack.
 *
 * @param id              {@code ig_item_fingerprints.id}, the value {@code /ig trace item} takes
 * @param itemId          registry id, e.g. {@code minecraft:netherite_chestplate}
 * @param customName      custom name if the item carried one, else null
 * @param fingerprintHash deterministic canonical-metadata hash
 * @param contents        short text of what the item carries inside, or null when nothing is known to be inside
 */
public record FingerprintRef(long id, String itemId, String customName, String fingerprintHash,
                             boolean componentDecodeFailed, boolean componentIndexUnresolved, String contents) {

    public FingerprintRef(long id, String itemId, String customName, String fingerprintHash,
                          boolean componentDecodeFailed, boolean componentIndexUnresolved) {
        this(id, itemId, customName, fingerprintHash, componentDecodeFailed, componentIndexUnresolved, null);
    }

    public FingerprintRef withContents(String contents) {
        return new FingerprintRef(id, itemId, customName, fingerprintHash, componentDecodeFailed,
                componentIndexUnresolved, contents);
    }

    public FingerprintRef(long id, String itemId, String customName, String fingerprintHash) {
        this(id, itemId, customName, fingerprintHash, false, false);
    }

    public FingerprintRef(long id, String itemId, String customName, String fingerprintHash,
                         boolean componentDecodeFailed) {
        this(id, itemId, customName, fingerprintHash, componentDecodeFailed, false);
    }

    /** A fingerprint id with no corresponding row (dangling reference). */
    public static FingerprintRef missing(long id) {
        return new FingerprintRef(id, null, null, null, false, false);
    }

    public boolean resolved() {
        return itemId != null;
    }

    /**
     * Short form used inline: {@code 'Old Reliable' (minecraft:netherite_chestplate)}, or
     * {@code minecraft:shulker_box holding 64x diamond}.
     */
    public String describe() {
        if (!resolved()) {
            return "fingerprint#" + id + " (no such row in ig_item_fingerprints)";
        }
        return ((customName != null && !customName.isBlank())
                ? ("'" + customName + "' (" + itemId + ")")
                : itemId) + (contents == null ? "" : " holding " + contents);
    }

    /** Detail form, adding the fingerprint id and hash for cross-referencing. */
    public String describeFull() {
        if (!resolved()) {
            return describe();
        }
        return describe() + " [fingerprint#" + id + " hash=" + fingerprintHash + "]";
    }
}
