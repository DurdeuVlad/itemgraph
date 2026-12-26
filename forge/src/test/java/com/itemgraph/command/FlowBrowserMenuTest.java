package com.itemgraph.command;

import net.minecraft.SharedConstants;
import com.itemgraph.query.FingerprintRef;
import com.itemgraph.query.QueryWindow;
import com.itemgraph.query.QueryLimits;
import com.itemgraph.query.TraceHop;
import com.itemgraph.query.TracePage;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FlowBrowserMenuTest {

    @AfterEach
    void resetPermissionChecker() {
        ItemGraphPermissions.setChecker(null);
        QueryLimits.configureMaxPageSize(100);
    }

    @BeforeAll
    static void initMinecraftRegistries() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), null);
        }
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable ignored) {
        }
    }

    @Test
    void usesVanillaSixRowMenuAndRejectsEveryItemMovementClick() {
        Inventory inventory = mock(Inventory.class);
        ServerPlayer player = mock(ServerPlayer.class);
        CommandSourceStack commandSource = mock(CommandSourceStack.class);
        when(player.createCommandSourceStack()).thenReturn(commandSource);
        when(commandSource.hasPermission(2)).thenReturn(true);
        ItemStack displayed = new ItemStack(Items.DIAMOND, 1);
        AtomicReference<FlowBrowserMenu.Action> selected = new AtomicReference<>();
        FlowBrowserMenu menu = new FlowBrowserMenu(1, inventory, List.of(displayed),
                Map.of(0, new FlowBrowserMenu.Action(FlowBrowserMenu.ActionType.ENTRY, 0)),
                (clickedPlayer, action) -> selected.set(action));

        assertEquals(MenuType.GENERIC_9x6, menu.getType());
        assertEquals(54, menu.getContainer().getContainerSize());
        assertFalse(menu.canDragTo(menu.slots.get(0)));
        assertFalse(menu.canTakeItemForPickAll(displayed, menu.slots.get(0)));
        assertTrue(menu.quickMoveStack(player, 0).isEmpty());

        menu.clicked(0, 0, ClickType.PICKUP, player);
        assertEquals(new FlowBrowserMenu.Action(FlowBrowserMenu.ActionType.ENTRY, 0), selected.get());
        assertEquals(1, menu.getContainer().getItem(0).getCount(), "opening details must not take the display item");

        selected.set(null);
        menu.clicked(0, 1, ClickType.PICKUP, player);
        menu.clicked(54, 0, ClickType.PICKUP, player);
        for (ClickType clickType : ClickType.values()) {
            if (clickType != ClickType.PICKUP) {
                menu.clicked(0, 0, clickType, player);
            }
            assertEquals(1, menu.getContainer().getItem(0).getCount(),
                    clickType + " must not mutate the display container");
        }
        assertNull(selected.get(), "right-click, player inventory clicks, shift-click, drag, throw, swap, clone, and pickup-all are ignored");
        assertFalse(menu.clickMenuButton(player, 0));

        ItemGraphPermissions.setChecker((checkedSource, node) ->
                !node.equals(ItemGraphPermissions.GUI) && checkedSource.hasPermission(2));
        menu.clicked(0, 0, ClickType.PICKUP, player);
        assertNull(selected.get(), "an explicit GUI denial must block every menu action even for an operator");
        verify(player).closeContainer();
        assertFalse(menu.stillValid(player), "the menu must close if permission level 2 is lost");
    }

    @Test
    void configuredMaximumControlsTimelineAndAmbiguousCandidatePages() {
        QueryLimits.configureMaxPageSize(4);
        assertEquals(4, FlowBrowserService.pageSize());
        List<FingerprintRef> candidates = java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(id -> new FingerprintRef(id, "minecraft:diamond", "candidate " + id, null)).toList();
        TracePage page = new TracePage("diamond", TracePage.Resolution.AMBIGUOUS, null, null,
                candidates, List.of(), List.of(), QueryWindow.unbounded(), FlowBrowserService.pageSize(),
                null, false, null, false);
        List<String> first = FlowBrowserService.pageCompanionLines(page, 0, 0);
        List<String> second = FlowBrowserService.pageCompanionLines(page, 1, 1);
        List<String> third = FlowBrowserService.pageCompanionLines(page, 2, 2);
        assertEquals(4, first.size());
        assertEquals(4, second.size());
        assertEquals(2, third.size());
        assertTrue(third.get(1).contains("candidate 10"));
    }

    @Test
    void flowEntryNamesExposeProvenanceConfidenceAndEvidenceWithoutUsingStackCount() {
        FingerprintRef fingerprint = new FingerprintRef(7, "minecraft:diamond", null, "hash-diamond");
        TraceHop observed = new TraceHop(TraceHop.Kind.OBSERVED, 11, null, null, 3,
                1_000L, 1_000L, null, "DROP_ITEM", fingerprint);
        TraceHop inferred = new TraceHop(TraceHop.Kind.INFERRED, 12, null, null, 2,
                2_000L, 3_000L, 0.9025, "ground bridge", fingerprint);

        ItemStack observedItem = FlowBrowserService.hopItem(observed);
        ItemStack inferredItem = FlowBrowserService.hopItem(inferred);
        String observedName = observedItem.getHoverName().getString();
        String inferredName = inferredItem.getHoverName().getString();

        assertTrue(observedName.startsWith("[OBSERVED]"), observedName);
        assertTrue(inferredName.startsWith("[INFERRED conf=0.9025]"), inferredName);
        assertEquals(1, observedItem.getCount(), "the icon count is not the observed movement quantity");
        assertTrue(loreLines(observedItem).stream()
                .anyMatch(line -> line.getString().contains("observation #11")));
        assertTrue(loreLines(inferredItem).stream()
                .anyMatch(line -> line.getString().contains("edge #12")));
        assertTrue(loreLines(inferredItem).stream()
                .noneMatch(line -> line.getString().contains("Quantity impact")),
                "the impact line is only useful when it differs from the amount");
        TraceHop unscored = new TraceHop(TraceHop.Kind.INFERRED, 14, null, null, 1,
                3_500L, 3_500L, null, "missing confidence", fingerprint, TraceHop.Source.INFERRED_EDGE);
        assertTrue(FlowBrowserService.hopItem(unscored).getHoverName().getString()
                .contains("[INFERRED conf=(not recorded)]"));

        TraceHop transformation = new TraceHop(TraceHop.Kind.OBSERVED, 13, null, null, 1,
                4_000L, 4_000L, null, "[TRANSFORMATION CRAFTING -> minecraft:emerald] (1 item)",
                new FingerprintRef(8, "minecraft:emerald", null, "hash-emerald"), TraceHop.Source.TRANSFORMATION);
        ItemStack transformationItem = FlowBrowserService.hopItem(transformation);
        assertTrue(transformationItem.getHoverName().getString()
                .startsWith("[OBSERVED] TRANSFORMATION #13"));
        assertEquals(Items.EMERALD, transformationItem.getItem(),
                "known transformation outputs should use their item icon instead of generic paper");
        assertTrue(loreLines(transformationItem).stream()
                .anyMatch(line -> line.getString().contains("Related fingerprint: minecraft:emerald")));
    }

    @Test
    void stepsInsideABoxShowTheBoxAndNameItOnce() {
        FingerprintRef box = new FingerprintRef(5, "minecraft:red_shulker_box", null, "hash-box");
        ItemStack icon = FlowBrowserService.hopItem(new TraceHop(TraceHop.Kind.OBSERVED, 11, null, null, 64,
                1_000L, 1_000L, null, "PICKUP_ITEM [inside fingerprint#5 minecraft:red_shulker_box]",
                new FingerprintRef(7, "minecraft:diamond", null, null), TraceHop.Source.OBSERVATION,
                com.itemgraph.audit.EventTaxonomy.EvidenceClass.OBSERVED, null, List.of(), false, 64, box));
        assertEquals(Items.RED_SHULKER_BOX, icon.getItem());
        List<String> lore = loreLines(icon).stream()
                .map(net.minecraft.network.chat.Component::getString).toList();
        assertTrue(lore.contains("Inside: minecraft:red_shulker_box"), lore.toString());
        assertTrue(lore.contains("Details: PICKUP_ITEM"), lore.toString());
    }

    @Test
    void longHoverTextIsSplitWithoutLosingAnything() {
        String text = "Contains: 1x 'Old Reliable', 40x diamond, 12x emerald, 64x cobbled_deepslate, +22 more hash="
                + "0123456789abcdef".repeat(8);
        List<String> lines = FlowBrowserService.wrapped(text);
        assertTrue(lines.size() > 2 && lines.stream().allMatch(line -> line.length() <= 66), lines.toString());
        assertEquals(text.replace(" ", ""), String.join("", lines).replace(" ", ""));
        assertEquals(List.of("Amount: 1x"), FlowBrowserService.wrapped("Amount: 1x"));
        assertEquals(List.of(""), FlowBrowserService.wrapped(""));
    }

    @Test
    void selectableEntryHoverNamesMatchCompanionNumbersAndMenuSlots() {
        String previousLocale = com.itemgraph.i18n.ItemGraphLanguage.getLocale();
        try {
            com.itemgraph.i18n.ItemGraphLanguage.setLocale("en_us");
            ItemStack secondSlot = FlowBrowserService.withMenuSlotLabel(
                    FlowBrowserService.hopItem(new TraceHop(TraceHop.Kind.OBSERVED, 11, null, null, 1,
                            1_000L, 1_000L, null, "DROP_ITEM",
                            new FingerprintRef(7, "minecraft:diamond", null, null))), 2);
            assertEquals("Slot 2: [OBSERVED] 1x minecraft:diamond",
                    secondSlot.getHoverName().getString());
            assertFalse(com.itemgraph.i18n.ItemGraphLanguage.keyFallbackInventory("nl_nl")
                    .contains("browser.menu_slot"), "Dutch needs a translated slot label");
            assertFalse(com.itemgraph.i18n.ItemGraphLanguage.keyFallbackInventory("zh_tw")
                    .contains("browser.menu_slot"), "Traditional Chinese needs a translated slot label");
        } finally {
            com.itemgraph.i18n.ItemGraphLanguage.setLocale(previousLocale);
        }
    }

    @Test
    void resolvedMenuTitlesStayInsideTheVanillaChestHeader() {
        FingerprintRef fingerprint = new FingerprintRef(100, "minecraft:netherite_boots",
                null, "0123456789abcdef".repeat(4));
        TracePage page = new TracePage(
                "item " + fingerprint.describeFull(), TracePage.Resolution.RESOLVED,
                fingerprint, null, List.of(), List.of(), List.of(), QueryWindow.unbounded(),
                45, null, false, null, false);

        assertEquals("netherite_boots", FlowBrowserService.menuTitle(page));

        assertEquals("container 602 120 600", FlowBrowserService.menuTitle(new TracePage(
                "container minecraft:overworld at [602, 120, 600]", TracePage.Resolution.RESOLVED, null,
                new com.itemgraph.query.NodeRef(819, "CONTAINER", null, "minecraft:overworld", 602.0, 120.0, 600.0),
                List.of(), List.of(), List.of(), QueryWindow.unbounded(), 45, null, false, null, false)));
        assertEquals("container at [602, 120, 600]".substring(0, 23) + "...",
                FlowBrowserService.menuTitle(new TracePage("container minecraft:overworld at [602, 120, 600]",
                        TracePage.Resolution.NOT_FOUND, null, null, List.of(), List.of(), List.of(),
                        QueryWindow.unbounded(), 45, null, false, null, false)));
        assertEquals("a".repeat(24) + "...", FlowBrowserService.fitted("a".repeat(60)));
        assertEquals("a".repeat(26), FlowBrowserService.fitted("a".repeat(26)));
    }

    @Test
    void pageCompanionLabelsObservedInferredAndUnresolvedRowsWithoutExposingRawMetadata() {
        FingerprintRef diamond = new FingerprintRef(7, "minecraft:diamond", "Named stack", "private-hash");
        TraceHop observed = new TraceHop(TraceHop.Kind.OBSERVED, 11, null, null, 3,
                1_700_000_000_000L, 1_700_000_000_000L, null, "DROP_ITEM", diamond);
        TraceHop inferred = new TraceHop(TraceHop.Kind.INFERRED, 12, null, null, 2,
                1_700_000_001_000L, 1_700_000_002_000L, 0.9, "ground bridge", diamond);
        TraceHop missing = new TraceHop(TraceHop.Kind.OBSERVED, 13, null, null, 1,
                1_700_000_003_000L, 1_700_000_003_000L, null, "PICKUP_ITEM", null);
        TracePage page = new TracePage("diamond", TracePage.Resolution.RESOLVED, diamond, null,
                List.of(), List.of(), List.of(observed, inferred, missing), QueryWindow.unbounded(),
                9, null, false, null, false);

        List<String> lines = FlowBrowserService.pageCompanionLines(page, 1);

        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("1. ") && !lines.get(0).contains("["));
        assertTrue(lines.get(0).contains("3x 'Named stack'"));
        assertTrue(lines.get(1).contains("2. ") && lines.get(1).endsWith("[inferred, confidence 0.9000]"));
        assertTrue(lines.get(2).contains("3. ") && lines.get(2).contains("1x unknown"));
        assertTrue(lines.stream().allMatch(line -> line.length() <= 100),
                "persistent chat rows should stay concise; hover details carry the full record");
        ItemStack observedHover = FlowBrowserService.hopItem(observed);
        assertTrue(loreLines(observedHover).stream()
                .anyMatch(line -> line.getString().contains("Time: 2023-11-14 22:13:20 UTC")));
        assertTrue(loreLines(observedHover).stream()
                .anyMatch(line -> line.getString().contains("Details: DROP_ITEM")));
        assertFalse(String.join(" ", lines).contains("private-hash"));
    }

    @Test
    void loadingStateDisablesPagingControlsAndMarksPageLabel() {
        Inventory inventory = mock(Inventory.class);
        ServerPlayer player = mock(ServerPlayer.class);
        java.util.List<ItemStack> items = new java.util.ArrayList<>(
                java.util.Collections.nCopies(FlowBrowserMenu.MENU_SLOT_COUNT, ItemStack.EMPTY));
        items.set(45, new ItemStack(Items.ARROW));
        ItemStack label = new ItemStack(Items.PAPER);
        label.setHoverName(net.minecraft.network.chat.Component.literal("Page 1"));
        items.set(49, label);
        items.set(53, new ItemStack(Items.ARROW));
        FlowBrowserMenu menu = new FlowBrowserMenu(1, inventory, items, Map.of(), (p, a) -> {});
        player.containerMenu = menu;

        FlowBrowserService.markMenuLoading(player);

        assertEquals(Items.GRAY_STAINED_GLASS_PANE, menu.getContainer().getItem(45).getItem(),
                "the previous-page control is visibly disabled while loading");
        assertEquals(Items.GRAY_STAINED_GLASS_PANE, menu.getContainer().getItem(53).getItem(),
                "the next-page control is visibly disabled while loading");
        assertEquals("Page 1 (loading)",
                menu.getContainer().getItem(49).getHoverName().getString());
        assertSame(menu, player.containerMenu,
                "the loading state mutates slots in place so the expected-menu check stays valid");

        FlowBrowserService.markMenuLoading(player);
        assertEquals("Page 1 (loading)",
                menu.getContainer().getItem(49).getHoverName().getString(),
                "re-marking a loading menu must not double the suffix");
    }

    @Test
    void loadingMarkerIgnoresPlayersWithoutAFlowMenuOpen() {
        ServerPlayer player = mock(ServerPlayer.class);
        player.containerMenu = null;
        assertDoesNotThrow(() -> FlowBrowserService.markMenuLoading(player));
    }

    @Test
    void pageCompanionKeepsContainerBreakCorrelationDetailsOnHover() {
        TraceHop removal = new TraceHop(TraceHop.Kind.OBSERVED, 31, null, null, 2,
                1_700_000_004_000L, 1_700_000_004_000L, null,
                "REMOVE_ITEM [evidence_event_id=evidence-uuid parent_event_id=parent-uuid break_event_id=break-uuid]",
                new FingerprintRef(7, "minecraft:diamond", null, null), TraceHop.Source.OBSERVATION);
        TracePage page = new TracePage("diamond", TracePage.Resolution.RESOLVED,
                removal.item(), null, List.of(), List.of(), List.of(removal), QueryWindow.unbounded(),
                9, null, false, null, false);

        List<String> lines = FlowBrowserService.pageCompanionLines(page, 0);

        assertTrue(lines.get(0).startsWith("1. "), lines.get(0));
        assertTrue(lines.get(0).contains("2x diamond"), lines.get(0));
        assertTrue(loreLines(FlowBrowserService.hopItem(removal)).stream()
                .anyMatch(line -> line.getString().contains("Details: REMOVE_ITEM")));
        assertFalse(String.join(" ", lines).contains("evidence_event_id"));
        assertFalse(String.join(" ", lines).contains("parent-uuid"));
        assertFalse(String.join(" ", lines).contains("break-uuid"));
    }

    @Test
    void pageCompanionKeepsAmbiguousTransformationAndUnresolvedStatesDistinct() {
        TraceHop ambiguous = new TraceHop(TraceHop.Kind.OBSERVED, 21, null, null, 1,
                1_700_000_004_000L, 1_700_000_004_000L, null,
                "DROP_ITEM [source group ambiguous #4; no independent quantity capacity; candidate match]",
                new FingerprintRef(21, "moddeditems:very_long_named_stack_with_special_metadata", null, null),
                TraceHop.Source.OBSERVATION);
        TraceHop transformation = new TraceHop(TraceHop.Kind.OBSERVED, 22, null, null, 1,
                1_700_000_005_000L, 1_700_000_005_000L, null,
                "[TRANSFORMATION CRAFTING -> minecraft:emerald] (1 item)", null,
                TraceHop.Source.TRANSFORMATION);
        TracePage transformationPage = new TracePage("diamond", TracePage.Resolution.RESOLVED,
                null, null, List.of(), List.of(), List.of(transformation), QueryWindow.unbounded(),
                9, null, false, null, false);
        assertTrue(FlowBrowserService.pageCompanionLines(transformationPage, 0).get(0)
                .endsWith("unknown, crafting into 1x unknown"));
        assertTrue(loreLines(FlowBrowserService.hopItem(transformation)).stream()
                .anyMatch(line -> line.getString().contains("TRANSFORMATION CRAFTING")),
                "the hover detail retains transformation evidence after the chat row is shortened");

        TracePage ambiguousTarget = new TracePage("diamond", TracePage.Resolution.AMBIGUOUS, null, null,
                List.of(new FingerprintRef(31, "minecraft:diamond", null, null)), List.of(), List.of(),
                QueryWindow.unbounded(), 9, null, false, null, false);
        TracePage unresolvedTarget = new TracePage("missing", TracePage.Resolution.NOT_FOUND, null, null,
                List.of(), List.of(), List.of(), QueryWindow.unbounded(), 9, null, false, null, false);
        TracePage emptyHistory = new TracePage("diamond", TracePage.Resolution.RESOLVED,
                new FingerprintRef(32, "minecraft:diamond", null, null), null, List.of(), List.of(), List.of(),
                QueryWindow.unbounded(), 9, null, false, null, false);

        assertTrue(FlowBrowserService.pageCompanionLines(ambiguousTarget, 0).stream()
                .anyMatch(line -> line.contains("AMBIGUOUS candidate")));
        assertTrue(FlowBrowserService.pageCompanionLines(unresolvedTarget, 0).stream()
                .anyMatch(line -> line.contains("UNRESOLVED: no matching")));
        assertTrue(FlowBrowserService.pageCompanionLines(emptyHistory, 0).stream()
                .anyMatch(line -> line.contains("UNRESOLVED: no observed or inferred movement")));

        List<FingerprintRef> tenCandidates = java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(id -> new FingerprintRef(id, "minecraft:diamond", "candidate " + id, "hash" + id))
                .toList();
        TracePage candidatePage = new TracePage("diamond", TracePage.Resolution.AMBIGUOUS, null, null,
                tenCandidates.stream().map(candidate -> new FingerprintRef(candidate.id(), candidate.itemId(),
                        candidate.id() == 10 ? "candidate 10"
                                : "A long custom item name that would wrap the candidate row",
                        candidate.fingerprintHash())).toList(),
                List.of(), List.of(), QueryWindow.unbounded(), 9,
                null, false, null, false);
        List<String> firstCandidatePage = FlowBrowserService.pageCompanionLines(candidatePage, 0, 0);
        List<String> secondCandidatePage = FlowBrowserService.pageCompanionLines(candidatePage, 1, 1);
        assertEquals(9, firstCandidatePage.size(), "all first-page candidate labels fit the nine-row companion");
        assertTrue(firstCandidatePage.stream().allMatch(line -> line.length() <= 80));
        assertTrue(secondCandidatePage.stream().allMatch(line -> line.length() <= 80));
        assertTrue(secondCandidatePage.get(0).contains("1. AMBIGUOUS candidate"));
        assertTrue(secondCandidatePage.get(0).contains("candidate 10"), "candidate ten stays reachable on page two");

        TracePage classifiedRows = new TracePage("mixed", TracePage.Resolution.RESOLVED, null, null,
                List.of(), List.of(), List.of(ambiguous, transformation), QueryWindow.unbounded(),
                9, null, false, null, false);
        List<String> rows = FlowBrowserService.pageCompanionLines(classifiedRows, 0);
        assertTrue(rows.get(0).endsWith("[ambiguous]"), rows.get(0));
        assertTrue(rows.get(1).contains("crafting into"));
        assertTrue(loreLines(FlowBrowserService.hopItem(ambiguous)).stream()
                .map(line -> line.getString().strip()).collect(java.util.stream.Collectors.joining(" "))
                .contains("no independent quantity capacity"),
                "the ambiguity explanation remains available on hover");
    }

    private static List<net.minecraft.network.chat.Component> loreLines(ItemStack stack) {
        return stack.getOrCreateTagElement("display").getList("Lore", net.minecraft.nbt.Tag.TAG_STRING).stream()
                .<net.minecraft.network.chat.Component>map(line ->
                        net.minecraft.network.chat.Component.Serializer.fromJson(line.getAsString()))
                .toList();
    }
}
