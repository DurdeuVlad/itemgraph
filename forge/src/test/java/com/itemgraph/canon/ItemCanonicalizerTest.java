package com.itemgraph.canon;

import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class ItemCanonicalizerTest {

    private static RegistryAccess registryAccess;

    @BeforeAll
    static void initMinecraftRegistries() {
        if (net.minecraftforge.fml.loading.LoadingModList.get() == null) {
            net.minecraftforge.fml.loading.LoadingModList.of(java.util.List.of(), java.util.List.of(), null);
        }
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable expectedOutsideRealGameLaunch) {
            // Intentionally swallowed - see comment above.
        }
        registryAccess = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /** An item tag in the text form that {@code /give} and GriefLogger 1.x use. */
    private static CompoundTag tag(String text) {
        try {
            return TagParser.parseTag(text);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException invalid) {
            throw new AssertionError(invalid);
        }
    }

    private static CanonicalItem canonicalTag(String itemId, String text) {
        return ItemCanonicalizer.canonicalizeTag(itemId, tag(text));
    }

    /** What GriefLogger 1.x stores: the tag's text, encoded as ASCII. */
    private static byte[] griefLoggerOneBlob(CompoundTag tag) {
        return tag.getAsString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    /** What GriefLogger 2.x stores: the tag as compressed binary NBT. */
    private static byte[] griefLoggerTwoBlob(CompoundTag tag) throws java.io.IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, bytes);
        return bytes.toByteArray();
    }

    @Test
    void testVanillaItemWithoutTagProducesDeterministicHash() {
        CanonicalItem item1 = ItemCanonicalizer.canonicalize("minecraft:diamond_sword", null, registryAccess);
        CanonicalItem item2 = ItemCanonicalizer.canonicalize("diamond_sword", new byte[0], registryAccess);

        assertNotNull(item1.fingerprintHash());
        assertEquals("minecraft:diamond_sword", item1.itemId());
        assertEquals(item1.fingerprintHash(), item2.fingerprintHash());
        assertNull(item1.customName());
        assertNull(item1.componentSummary());
    }

    @Test
    void malformedTagGetsAnOpaqueFingerprint() {
        byte[] malformedTag = HexFormat.of().parseHex("0500000004");

        CanonicalItem fallback = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_sword", malformedTag, registryAccess);
        CanonicalItem withoutTag = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_sword", null, registryAccess);
        CanonicalItem otherMalformed = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_sword", HexFormat.of().parseHex("0500000005"), registryAccess);

        String rawHash = ItemCanonicalizer.sha256Hex(malformedTag);
        assertNotEquals(withoutTag.fingerprintHash(), fallback.fingerprintHash());
        assertNotEquals(fallback.fingerprintHash(), otherMalformed.fingerprintHash(),
                "different opaque tags must not collapse to one partial fingerprint");
        assertNull(fallback.customName());
        assertTrue(fallback.componentSummary().contains("component_decode=UNRESOLVED"));
        assertTrue(fallback.componentSummary().contains(rawHash));
        assertEquals("PARTIAL", fallback.componentIndexState());
        assertFalse(fallback.searchableComponents().containsKey("minecraft:custom_name#plain_text"));
    }

    @Test
    void repeatedMalformedTagUsesOnePerRegistryFailureEntry() {
        var metrics = com.itemgraph.metrics.OperationalMetrics.getInstance();
        metrics.reset();
        ItemCanonicalizer.clearOpaqueDecodeFailureCache();
        byte[] malformedTag = HexFormat.of().parseHex("0500000004");

        ItemCanonicalizer.canonicalize("minecraft:diamond_sword", malformedTag, registryAccess);
        ItemCanonicalizer.canonicalize("minecraft:diamond_sword", malformedTag, registryAccess);

        assertEquals(1, ItemCanonicalizer.opaqueDecodeFailureCacheSize());
        assertEquals(2, metrics.snapshot().unresolvedPayloadDecodeFailures(),
                "the aggregate count includes the initial failed decode and the negative-cache hit");
        assertEquals(1, metrics.snapshot().decodeFailureCacheInsertions());
        assertEquals(1, metrics.snapshot().decodeCacheHits());

        // A new server registry context must permit a legitimate retry.
        ItemCanonicalizer.setRegistryAccess(registryAccess);
        assertEquals(0, ItemCanonicalizer.opaqueDecodeFailureCacheSize());
        metrics.reset();
    }

    @Test
    void testCanonicalComponentsForPublicItemSnapshot() {
        ItemStack stack = new ItemStack(Items.DIAMOND_SWORD, 2);
        stack.setHoverName(Component.literal("Excalibur"));

        var components = ItemCanonicalizer.canonicalComponents(stack);
        com.itemgraph.api.ItemSnapshot snapshot = com.itemgraph.api.ItemSnapshot.of(stack);
        CanonicalItem canonical = ItemCanonicalizer.canonicalizeStack(stack);

        assertEquals("Excalibur", components.get("minecraft:custom_name"));
        assertEquals(canonical.itemId(), snapshot.itemId());
        assertEquals(2, snapshot.amount());
        assertEquals(canonical.customName(), snapshot.customName());
        assertEquals(components, snapshot.components());
    }

    @Test
    void canonicalStackBuildsPersistentSearchIndexAndReadableAliases() {
        ItemStack stack = new ItemStack(Items.IRON_SWORD, 1);
        stack.setHoverName(Component.literal("Old Reliable"));
        stack.setDamageValue(42);

        CanonicalItem canonical = ItemCanonicalizer.canonicalizeStack(stack);

        assertEquals("COMPLETE", canonical.componentIndexState());
        assertEquals("42", canonical.searchableComponents().get("minecraft:damage"));
        assertEquals("\"Old Reliable\"",
                canonical.searchableComponents().get("minecraft:custom_name#plain_text"));
        assertTrue(canonical.searchableComponents().containsKey("minecraft:custom_name"));
    }

    @Test
    void testCustomNameDifferentiatesFingerprint() {
        CanonicalItem vanilla = ItemCanonicalizer.canonicalize("minecraft:diamond_sword", null, registryAccess);
        CanonicalItem named = canonicalTag("minecraft:diamond_sword", "{display:{Name:'{\"text\":\"Excalibur\"}'}}");

        assertEquals("Excalibur", named.customName());
        assertNotEquals(vanilla.fingerprintHash(), named.fingerprintHash());
        assertTrue(named.componentSummary().contains("custom_name=Excalibur"));
    }

    @Test
    void testTwoItemsWithSameMetadataProduceIdenticalHash() {
        CanonicalItem item1 = canonicalTag("minecraft:iron_sword",
                "{Damage:42,display:{Name:'{\"text\":\"Old Reliable\"}'}}");
        CanonicalItem item2 = canonicalTag("minecraft:iron_sword",
                "{display:{Name:'{\"text\":\"Old Reliable\"}'},Damage:42}");

        assertEquals(item1.fingerprintHash(), item2.fingerprintHash());
        assertEquals("Old Reliable", item1.customName());
        assertEquals(item1.componentSummary(), item2.componentSummary());
        assertTrue(item1.componentSummary().contains("custom_name=Old Reliable"));
        assertTrue(item1.componentSummary().contains("damage=42"));
    }

    @Test
    void testTwoItemsDifferingOnlyInCustomNameProduceDifferentHashes() {
        CanonicalItem item1 = canonicalTag("minecraft:diamond_sword",
                "{Damage:10,display:{Name:'{\"text\":\"Sword A\"}'}}");
        CanonicalItem item2 = canonicalTag("minecraft:diamond_sword",
                "{Damage:10,display:{Name:'{\"text\":\"Sword B\"}'}}");

        assertNotEquals(item1.fingerprintHash(), item2.fingerprintHash());
        assertEquals("Sword A", item1.customName());
        assertEquals("Sword B", item2.customName());
    }

    @Test
    void bothGriefLoggerFormatsMatchTheLiveStack() throws Exception {
        ItemStack stack = new ItemStack(Items.DIAMOND_CHESTPLATE);
        stack.setHoverName(Component.literal("Okhotnik za Golovami"));
        stack.setDamageValue(7);
        stack.enchant(net.minecraft.world.item.enchantment.Enchantments.ALL_DAMAGE_PROTECTION, 4);
        stack.enchant(net.minecraft.world.item.enchantment.Enchantments.UNBREAKING, 3);
        stack.getOrCreateTag().putString("SomeMod:Owner", "Alice");
        CanonicalItem live = ItemCanonicalizer.canonicalizeStack(stack);

        CanonicalItem fromText = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_chestplate", griefLoggerOneBlob(stack.getTag()), registryAccess);
        CanonicalItem fromBinary = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_chestplate", griefLoggerTwoBlob(stack.getTag()), registryAccess);

        assertEquals("Okhotnik za Golovami", live.customName());
        assertEquals(live.fingerprintHash(), fromText.fingerprintHash());
        assertEquals(live.fingerprintHash(), fromBinary.fingerprintHash());
        assertEquals("7", live.searchableComponents().get("minecraft:damage"));
        assertTrue(live.searchableComponents().containsKey("minecraft:enchantments"));
        assertEquals("\"Alice\"", live.searchableComponents().get("nbt:somemod_owner"));
    }

    @Test
    void anUndamagedToolHasTheSameFingerprintWithAndWithoutADamageEntry() {
        assertEquals(ItemCanonicalizer.canonicalizeStack(new ItemStack(Items.IRON_PICKAXE)).fingerprintHash(),
                ItemCanonicalizer.canonicalize("minecraft:iron_pickaxe", null, registryAccess).fingerprintHash());
    }

    @Test
    void trailingBytesAreKeptOpaque() {
        // 0A 00 00 00 is a complete empty binary tag; the final byte must not be ignored.
        byte[] withTrailingByte = HexFormat.of().parseHex("0a00000001");

        CanonicalItem item = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_sword", withTrailingByte, registryAccess);

        assertNull(item.customName());
        assertTrue(item.componentSummary().contains("component_decode=UNRESOLVED"));
        assertTrue(item.componentSummary().contains(ItemCanonicalizer.sha256Hex(withTrailingByte)));
        assertEquals(ItemCanonicalizer.canonicalize("minecraft:diamond_sword", null, registryAccess).fingerprintHash(),
                ItemCanonicalizer.canonicalize("minecraft:diamond_sword",
                        HexFormat.of().parseHex("0a000000"), registryAccess).fingerprintHash());
    }

    @Test
    void overLimitTagStaysOpaqueWithoutDecoding() {
        byte[] oversizedTag = new byte[1_048_577];

        CanonicalItem item = ItemCanonicalizer.canonicalize(
                "minecraft:diamond_sword", oversizedTag, registryAccess);

        assertEquals("PARTIAL", item.componentIndexState());
        assertTrue(item.componentSummary().contains("component_decode=UNRESOLVED"));
        assertTrue(item.componentSummary().contains(ItemCanonicalizer.sha256Hex(oversizedTag)));
    }

    @Test
    void aSmallCompressedFileCannotUnpackWithoutBound() throws Exception {
        CompoundTag bomb = new CompoundTag();
        bomb.putByteArray("zeros", new byte[64 * 1_048_576]);
        byte[] blob = griefLoggerTwoBlob(bomb);
        assertTrue(blob.length < 1_048_576, "the fixture must pass the raw size limit");

        CanonicalItem item = ItemCanonicalizer.canonicalize("minecraft:diamond_sword", blob, registryAccess);

        assertTrue(item.componentSummary().contains("component_decode=UNRESOLVED"));
    }
}
