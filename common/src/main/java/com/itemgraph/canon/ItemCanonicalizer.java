package com.itemgraph.canon;

import com.itemgraph.metrics.OperationalMetrics;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Item canonicalization engine for ItemGraph (Phase 3).
 *
 * Replaces Phase 2 bare-id hashing with item tag decoding and canonical
 * fingerprinting. Minecraft 1.20.1 keeps item data in one NBT tag; {@link ItemTagComponents}
 * names its entries like the item components of later versions.
 *
 * =========================================================================
 * CANONICAL FINGERPRINT SPECIFICATION (per CLAUDE.md "Item identity" section)
 * =========================================================================
 * The canonical payload entering the SHA-256 hash consists of a deterministic,
 * ordered key-value string:
 *
 *   id=<registry_id>[;custom_name=<name>][;enchantments=<ench1:lvl,ench2:lvl>][;damage=<dmg>][;trim=<mat/pat>][;lore=<line1|line2>]
 *
 * Components included:
 * 1. Registry ID: canonical item ResourceLocation (e.g. "minecraft:diamond_sword"),
 *    resolved via BuiltInRegistries.ITEM when available.
 * 2. custom_name: string representation of display.Name (via Component.getString()).
 * 3. enchantments: sorted alphabetically by enchantment ResourceLocation (e.g. "minecraft:sharpness:5,minecraft:unbreaking:3")
 *    from the Enchantments list.
 * 4. damage: integer durability damage from Damage; items that can break always have one, 0 when new.
 * 5. trim: material/pattern resource location pair from Trim.
 * 6. lore: ordered list of strings joined by "|" from display.Lore.
 *
 * Every other entry of the tag follows as ";component=<tag entry>:<canonical JSON>".
 * Items without a tag share one fingerprint. A raw tag
 * that cannot be decoded is represented by "id=<registry_id>;opaque_data_sha256=<hash>"
 * so the source evidence remains distinct and explicitly unresolved.
 */
public class ItemCanonicalizer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ItemCanonicalizer.class);
    private static final int MAX_SEARCHABLE_COMPONENTS = 128;
    private static final int MAX_SEARCHABLE_COMPONENT_VALUE_CHARS = 16_384;
    private static final int MAX_SEARCHABLE_COMPONENT_TOTAL_CHARS = 65_536;
    private static final int MAX_RAW_TAG_BYTES = 1_048_576;
    /**
     * A bad historical blob can be referenced by many GriefLogger rows. Keep a
     * bounded registry-aware negative cache so a known failure is not decoded and
     * diagnosed once per row while its entry remains resident. The registry is part
     * of the key, so a new server starts with a clean cache.
     */
    private static final int MAX_OPAQUE_DECODE_CACHE_ENTRIES = 4096;
    private static final int OPAQUE_DECODE_LOCK_STRIPES = 64;
    private static final LinkedHashMap<OpaqueDecodeKey, Boolean> OPAQUE_DECODE_FAILURES =
            new LinkedHashMap<>(128, 0.75f, true);
    /**
     * Live stacks repeat constantly (hoppers, pipes, farms) and encoding every component is
     * expensive. Tags compare by value, so equal stacks share one bounded entry.
     */
    private static final int MAX_LIVE_STACK_CACHE_ENTRIES = 1_024;
    private static final Map<LiveStackKey, CanonicalItem> LIVE_STACKS = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<LiveStackKey, CanonicalItem> eldest) {
            return size() > MAX_LIVE_STACK_CACHE_ENTRIES;
        }
    };

    private record LiveStackKey(Item item, CompoundTag tag) { }

    private static final Object[] OPAQUE_DECODE_LOCKS = createDecodeLocks();
    private static volatile RegistryAccess activeRegistryAccess;

    private static Object[] createDecodeLocks() {
        Object[] locks = new Object[OPAQUE_DECODE_LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    private static final class OpaqueDecodeKey {
        private final RegistryAccess registryAccess;
        private final String rawDataHash;

        private OpaqueDecodeKey(RegistryAccess registryAccess, String rawDataHash) {
            this.registryAccess = registryAccess;
            this.rawDataHash = rawDataHash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof OpaqueDecodeKey that)) {
                return false;
            }
            return registryAccess == that.registryAccess && rawDataHash.equals(that.rawDataHash);
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(registryAccess) + rawDataHash.hashCode();
        }
    }

    /** Supplies the server's registry view from a loader adapter without binding this class to that loader. */
    public static void setRegistryAccess(RegistryAccess registryAccess) {
        activeRegistryAccess = registryAccess;
        synchronized (LIVE_STACKS) {
            LIVE_STACKS.clear();
        }
        clearOpaqueDecodeFailureCache();
    }

    public static CanonicalItem canonicalize(String rawItemId, byte[] rawData) {
        return canonicalize(rawItemId, rawData, null);
    }

    public static CanonicalItem canonicalize(String rawItemId, byte[] rawData, RegistryAccess registryAccess) {
        String itemId = resolveRegistryId(rawItemId);

        CompoundTag tag = null;
        String rawPatchHash = null;
        String opaqueDataHash = null;
        if (rawData != null && rawData.length > 0) {
            RegistryAccess regAccess = registryAccess == null
                    ? registryAccessOrFallback() : registryAccess;

            String rawDataHash = sha256Hex(rawData);
            rawPatchHash = rawDataHash;
            OpaqueDecodeKey decodeKey = new OpaqueDecodeKey(regAccess, rawDataHash);
            if (hasOpaqueDecodeFailure(decodeKey)) {
                OperationalMetrics.getInstance().recordUnresolvedPayloadDecodeFailure();
                OperationalMetrics.getInstance().recordDecodeCacheHit();
                return extractAndBuild(itemId, null, null, rawDataHash, rawDataHash);
            }

            synchronized (decodeLock(decodeKey)) {
                // A second worker can arrive while the first worker is decoding.
                // Recheck after acquiring the stripe so failed payloads are truly
                // single-flight rather than merely single-log.
                if (hasOpaqueDecodeFailure(decodeKey)) {
                    OperationalMetrics.getInstance().recordUnresolvedPayloadDecodeFailure();
                    OperationalMetrics.getInstance().recordDecodeCacheHit();
                    return extractAndBuild(itemId, null, null, rawDataHash, rawDataHash);
                }
                try {
                    if (rawData.length > MAX_RAW_TAG_BYTES) {
                        throw new IllegalArgumentException("item tag exceeds the 1048576-byte decode limit");
                    }
                    tag = ItemTagComponents.decode(rawData);
                } catch (Exception | StackOverflowError e) {
                    opaqueDataHash = rawDataHash;
                    OperationalMetrics.getInstance().recordUnresolvedPayloadDecodeFailure();
                    if (rememberOpaqueDecodeFailure(decodeKey)) {
                        OperationalMetrics.getInstance().recordDecodeFailureCacheInsertion();
                        LOGGER.debug("Could not decode the stored item tag for item '{}' ({} bytes); "
                                        + "raw data SHA-256={} and component metadata remain unresolved",
                                itemId, rawData.length, opaqueDataHash, e);
                    }
                    tag = null;
                }
            }
        }

        return extractAndBuild(itemId, tag, null, rawPatchHash, opaqueDataHash);
    }

    private static Object decodeLock(OpaqueDecodeKey key) {
        return OPAQUE_DECODE_LOCKS[Math.floorMod(key.hashCode(), OPAQUE_DECODE_LOCK_STRIPES)];
    }

    private static boolean hasOpaqueDecodeFailure(OpaqueDecodeKey key) {
        synchronized (OPAQUE_DECODE_FAILURES) {
            return OPAQUE_DECODE_FAILURES.get(key) != null;
        }
    }

    /**
     * Records a failed hash and returns true only for the first failure in the
     * current registry context. The caller uses that result to keep diagnostics
     * useful without allowing repeated source rows to flood the log.
     */
    private static boolean rememberOpaqueDecodeFailure(OpaqueDecodeKey key) {
        synchronized (OPAQUE_DECODE_FAILURES) {
            if (OPAQUE_DECODE_FAILURES.containsKey(key)) {
                OPAQUE_DECODE_FAILURES.get(key); // refresh LRU order
                return false;
            }
            if (OPAQUE_DECODE_FAILURES.size() >= MAX_OPAQUE_DECODE_CACHE_ENTRIES) {
                OPAQUE_DECODE_FAILURES.remove(OPAQUE_DECODE_FAILURES.keySet().iterator().next());
            }
            OPAQUE_DECODE_FAILURES.put(key, Boolean.TRUE);
            return true;
        }
    }

    static void clearOpaqueDecodeFailureCache() {
        synchronized (OPAQUE_DECODE_FAILURES) {
            OPAQUE_DECODE_FAILURES.clear();
        }
    }

    static int opaqueDecodeFailureCacheSize() {
        synchronized (OPAQUE_DECODE_FAILURES) {
            return OPAQUE_DECODE_FAILURES.size();
        }
    }

    /** Canonicalizes an item from its registry ID and its already decoded tag. */
    public static CanonicalItem canonicalizeTag(String rawItemId, CompoundTag tag) {
        return extractAndBuild(resolveRegistryId(rawItemId), tag, null, null, null);
    }

    public static CanonicalItem canonicalizeStack(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return new CanonicalItem("minecraft:air", sha256Hex("id=minecraft:air"), null, null, null);
        }
        return canonicalizeTag(stack.getItem(), stack.getTag());
    }

    /** The tag is only read, so callers may pass the one a live stack holds. */
    public static CanonicalItem canonicalizeTag(Item item, CompoundTag tag) {
        synchronized (LIVE_STACKS) {
            CanonicalItem cached = LIVE_STACKS.get(new LiveStackKey(item, tag));
            if (cached != null) {
                return cached;
            }
        }
        // The cache outlives this call and the game changes tags in place, so its key holds a copy.
        LiveStackKey key = new LiveStackKey(item, tag == null ? null : tag.copy());
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        CanonicalItem canonical = extractAndBuild(itemId, key.tag(), null, null, null);
        synchronized (LIVE_STACKS) {
            LIVE_STACKS.put(key, canonical);
        }
        return canonical;
    }

    /** Canonical component strings for the public immutable ItemSnapshot DTO. */
    public static Map<String, String> canonicalComponents(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Map.of();
        }
        Map<String, String> components = new LinkedHashMap<>();
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        extractAndBuild(itemId, stack.getTag(), components, null, null);
        return Map.copyOf(components);
    }

    private static ItemStack registeredStack(String itemId, CompoundTag tag) {
        ResourceLocation location = ResourceLocation.tryParse(itemId);
        if (location == null || !BuiltInRegistries.ITEM.containsKey(location)) {
            return null;
        }
        try {
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(location));
            stack.setTag(tag == null ? null : tag.copy());
            return stack;
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static RegistryAccess registryAccessOrFallback() {
        RegistryAccess registryAccess = activeRegistryAccess;
        if (registryAccess != null) {
            return registryAccess;
        }
        try {
            return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        } catch (RuntimeException unavailable) {
            return RegistryAccess.EMPTY;
        }
    }

    private static CanonicalItem extractAndBuild(String itemId, CompoundTag tag,
                                                 Map<String, String> components, String rawPatchHash,
                                                 String opaqueDataHash) {
        ItemStack stack = registeredStack(itemId, tag);
        String customName = null;
        List<String> sortedEnchantments = new ArrayList<>();
        Integer damage = null;
        String trimSummary = null;
        List<String> loreLines = new ArrayList<>();
        String rarity = null;
        Map<String, String> searchableComponents = new TreeMap<>();
        Map<String, String> fingerprintComponents = new TreeMap<>();
        boolean componentIndexComplete = opaqueDataHash == null && stack != null;
        int componentCount = 0;
        int indexedComponentChars = 0;

        for (ItemTagComponents.Entry entry : ItemTagComponents.entries(tag)) {
            String canonicalValue;
            try {
                canonicalValue = ItemTagComponents.canonicalJson(entry.value());
            } catch (RuntimeException | StackOverflowError unreadable) {
                componentIndexComplete = false;
                continue;
            }
            if (!isNamedInFingerprint(entry.componentId())) {
                fingerprintComponents.put(entry.tagPath(),
                        canonicalValue.length() <= MAX_SEARCHABLE_COMPONENT_VALUE_CHARS
                                ? canonicalValue : "sha256:" + sha256Hex(canonicalValue));
            }
            componentCount++;
            // Two entries can only share a search ID when their names differ in case or special characters.
            if (componentCount <= MAX_SEARCHABLE_COMPONENTS
                    && !searchableComponents.containsKey(entry.componentId())
                    && canonicalValue.length() <= MAX_SEARCHABLE_COMPONENT_VALUE_CHARS
                    && indexedComponentChars + canonicalValue.length() <= MAX_SEARCHABLE_COMPONENT_TOTAL_CHARS) {
                searchableComponents.put(entry.componentId(), canonicalValue);
                indexedComponentChars += canonicalValue.length();
            } else {
                componentIndexComplete = false;
            }
        }

        if (tag != null && tag.get("display") instanceof CompoundTag display) {
            if (display.get("Name") instanceof StringTag name) {
                String plainName = plainText(name.getAsString());
                if (plainName != null && !plainName.isEmpty()) {
                    customName = plainName;
                    if (searchableComponents.containsKey("minecraft:custom_name")) {
                        searchableComponents.put("minecraft:custom_name#plain_text", jsonString(plainName));
                    }
                } else if (plainName == null) {
                    fingerprintComponents.put("display.Name", jsonString(name.getAsString()));
                }
            }
            if (display.get("Lore") instanceof ListTag lore) {
                int lineIndex = 0;
                for (Tag line : lore) {
                    String plainLine = plainText(line.getAsString());
                    if (plainLine == null) {
                        plainLine = line.getAsString(); // The game drops such lines; the evidence keeps them.
                    }
                    loreLines.add(plainLine);
                    if (searchableComponents.containsKey("minecraft:lore")) {
                        searchableComponents.put("minecraft:lore#plain_text/" + lineIndex, jsonString(plainLine));
                    }
                    lineIndex++;
                }
            }
        }

        if (tag != null && tag.get("Enchantments") instanceof ListTag enchantments) {
            for (Tag element : enchantments) {
                if (!(element instanceof CompoundTag enchantment)) {
                    continue;
                }
                String enchantmentId = registryName(enchantment.getString("id"));
                int level = enchantment.getInt("lvl");
                sortedEnchantments.add(enchantmentId + ":" + level);
                if (searchableComponents.containsKey("minecraft:enchantments")) {
                    searchableComponents.put("minecraft:enchantments/" + enchantmentId, Integer.toString(level));
                }
            }
            Collections.sort(sortedEnchantments);
        }

        if (tag != null && tag.get("Damage") instanceof NumericTag damageValue) {
            damage = damageValue.getAsInt();
        } else if (stack != null && stack.getItem().canBeDepleted() && opaqueDataHash == null) {
            damage = 0; // The game writes Damage:0 on some new items and nothing on others.
        }
        if (damage != null) {
            searchableComponents.put("minecraft:damage", damage.toString());
        }

        if (tag != null && tag.get("Trim") instanceof CompoundTag trim) {
            trimSummary = trimPart(trim.get("material")) + "/" + trimPart(trim.get("pattern"));
            if (searchableComponents.containsKey("minecraft:trim")) {
                searchableComponents.put("minecraft:trim#material_pattern", jsonString(trimSummary));
            }
        }

        if (stack != null) {
            try {
                Rarity rarityValue = stack.getRarity();
                rarity = rarityValue.name();
                searchableComponents.put("minecraft:rarity", jsonString(rarity.toLowerCase(java.util.Locale.ROOT)));
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.debug("Could not read the rarity of {}: {}", itemId, failure.getMessage());
            }
        }

        if (components != null) {
            if (customName != null) {
                components.put("minecraft:custom_name", customName);
            }
            if (!sortedEnchantments.isEmpty()) {
                components.put("minecraft:enchantments", String.join(",", sortedEnchantments));
            }
            if (damage != null) {
                components.put("minecraft:damage", damage.toString());
            }
            if (trimSummary != null && !trimSummary.isEmpty()) {
                components.put("minecraft:trim", trimSummary);
            }
            if (!loreLines.isEmpty()) {
                components.put("minecraft:lore", String.join("|", loreLines));
            }
            if (rarity != null) {
                components.put("minecraft:rarity", rarity);
            }
        }

        int storedComponentCount = 0;
        int storedComponentChars = 0;
        var componentIterator = searchableComponents.entrySet().iterator();
        while (componentIterator.hasNext()) {
            Map.Entry<String, String> component = componentIterator.next();
            int componentChars = component.getKey().length() + component.getValue().length();
            if (storedComponentCount >= MAX_SEARCHABLE_COMPONENTS
                    || component.getValue().length() > MAX_SEARCHABLE_COMPONENT_VALUE_CHARS
                    || storedComponentChars + componentChars > MAX_SEARCHABLE_COMPONENT_TOTAL_CHARS) {
                componentIterator.remove();
                componentIndexComplete = false;
                continue;
            }
            storedComponentCount++;
            storedComponentChars += componentChars;
        }

        // Deterministic canonical string
        StringBuilder canon = new StringBuilder();
        canon.append("id=").append(itemId);
        if (customName != null) {
            canon.append(";custom_name=").append(customName);
        }
        if (!sortedEnchantments.isEmpty()) {
            canon.append(";enchantments=").append(String.join(",", sortedEnchantments));
        }
        if (damage != null) {
            canon.append(";damage=").append(damage);
        }
        if (trimSummary != null && !trimSummary.isEmpty()) {
            canon.append(";trim=").append(trimSummary);
        }
        if (!loreLines.isEmpty()) {
            canon.append(";lore=").append(String.join("|", loreLines));
        }
        if (opaqueDataHash != null) {
            canon.append(";opaque_data_sha256=").append(opaqueDataHash);
        }
        if (!componentIndexComplete && rawPatchHash != null && opaqueDataHash == null) {
            // Decoded but partially readable tags retain a conservative,
            // byte-derived discriminator so unsupported values cannot collapse
            // onto another partial fingerprint with the same known fields.
            canon.append(";partial_patch_sha256=").append(rawPatchHash);
        }
        for (Map.Entry<String, String> component : fingerprintComponents.entrySet()) {
            canon.append(";component=").append(component.getKey()).append(':').append(component.getValue());
        }
        if (!componentIndexComplete) {
            canon.append(";component_index=PARTIAL");
        }

        String fingerprintHash = sha256Hex(canon.toString());

        // Human-readable summary for explainability
        List<String> summaryParts = new ArrayList<>();
        if (customName != null) {
            summaryParts.add("custom_name=" + customName);
        }
        if (!sortedEnchantments.isEmpty()) {
            summaryParts.add("enchantments=[" + String.join(", ", sortedEnchantments) + "]");
        }
        if (damage != null && damage > 0) {
            summaryParts.add("damage=" + damage);
        }
        if (trimSummary != null && !trimSummary.isEmpty()) {
            summaryParts.add("trim=" + trimSummary);
        }
        if (!loreLines.isEmpty()) {
            summaryParts.add("lore=[" + String.join(", ", loreLines) + "]");
        }
        if (opaqueDataHash != null) {
            summaryParts.add("component_decode=UNRESOLVED;raw_data_sha256=" + opaqueDataHash);
        }
        if (!componentIndexComplete && rawPatchHash != null && opaqueDataHash == null) {
            summaryParts.add("raw_patch_sha256=" + rawPatchHash);
        }
        if (!componentIndexComplete) {
            summaryParts.add("component_index=PARTIAL");
        }
        String componentSummary = summaryParts.isEmpty() ? null : String.join("; ", summaryParts);

        return new CanonicalItem(itemId, fingerprintHash, customName, rarity, componentSummary,
                searchableComponents, componentIndexComplete ? "COMPLETE" : "PARTIAL", ItemContents.of(tag));
    }

    /** Entries the fingerprint already names in readable form, before the generic component list. */
    private static boolean isNamedInFingerprint(String componentId) {
        return switch (componentId) {
            case "minecraft:custom_name", "minecraft:enchantments", "minecraft:damage",
                    "minecraft:trim", "minecraft:lore" -> true;
            default -> false;
        };
    }

    /** Text of a JSON chat component, or null when it is not one. */
    private static String plainText(String json) {
        try {
            Component text = Component.Serializer.fromJson(json);
            return text == null ? null : text.getString();
        } catch (RuntimeException | StackOverflowError invalid) {
            return null;
        }
    }

    private static String registryName(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        return location == null ? id : location.toString();
    }

    private static String trimPart(Tag part) {
        if (part == null) {
            return "";
        }
        return part instanceof StringTag ? registryName(part.getAsString()) : ItemTagComponents.canonicalJson(part);
    }

    private static String jsonString(String value) {
        return new com.google.gson.JsonPrimitive(value).toString();
    }

    public static String normalizeItemId(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return "minecraft:air";
        }
        materialName = materialName.trim();
        if (materialName.contains(":")) {
            return materialName;
        }
        return "minecraft:" + materialName;
    }

    private static volatile boolean bootstrapped = false;

    public static void ensureBootstrapped() {
        if (!bootstrapped) {
            synchronized (ItemCanonicalizer.class) {
                if (!bootstrapped) {
                    try {
                        SharedConstants.tryDetectVersion();
                        Bootstrap.bootStrap();
                    } catch (Throwable ignored) {
                        // Expected outside a real game launch in test environments
                    }
                    bootstrapped = true;
                }
            }
        }
    }

    public static String resolveRegistryId(String rawItemId) {
        String normalized = normalizeItemId(rawItemId);
        try {
            ensureBootstrapped();
            ResourceLocation loc = ResourceLocation.tryParse(normalized);
            if (loc != null && BuiltInRegistries.ITEM != null && BuiltInRegistries.ITEM.containsKey(loc)) {
                Item item = BuiltInRegistries.ITEM.get(loc);
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
                if (key != null) {
                    return key.toString();
                }
            }
        } catch (Throwable ignored) {
            // Fallback to normalized if registries are uninitialized or unavailable
        }
        return normalized;
    }

    public static String sha256Hex(String input) {
        return sha256Hex(input.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256Hex(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input);
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm unavailable", e);
        }
    }
}
