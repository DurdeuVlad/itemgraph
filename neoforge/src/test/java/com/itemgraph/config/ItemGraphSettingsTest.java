package com.itemgraph.config;

import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.query.QueryLimits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemGraphSettingsTest {
    /** A file kept in memory. */
    private static final class MemoryStore implements SettingsStore {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public Object read(Setting setting) {
            assertTrue(setting.access() != Setting.Access.HIDDEN, "logins stay with the loader");
            return values.getOrDefault(setting.key(), setting.defaultValue());
        }

        @Override
        public void write(Setting setting, Object value) {
            values.put(setting.key(), value);
        }

        @Override
        public String fileOf(Setting setting) {
            return setting.store().fileName();
        }
    }

    private final MemoryStore store = new MemoryStore();

    @AfterEach
    void defaults() throws Exception {
        store.values.clear();
        ItemGraphSettings.start(store);
        ItemGraphSettings.useDefaults();
        QueryLimits.configureMaxPageSize(QueryLimits.MAX_LIMIT);
        InternalObservationService.getInstance().configureAmbientEvents(false);
        ItemGraphLanguage.setOverrideDirectory(null);
        ItemGraphLanguage.setLocale("en_us");
    }

    @Test
    void everySettingIsInExactlyTheFileItNames() {
        Set<String> inFiles = new HashSet<>();
        for (Setting setting : ItemGraphSettings.all()) {
            var value = ItemGraphConfig.value(setting.key());
            assertNotNull(value, setting.key());
            assertEquals(List.of(setting.section(), setting.name()), value.getPath());
            assertEquals(setting.defaultValue(), value.getDefault(), setting.key());
            assertTrue(inFiles.add(setting.key()) && !setting.description().isEmpty(), setting.key());
        }
        assertEquals(ItemGraphSettings.all().size(), ItemGraphSettings.all().stream().map(Setting::fabricKey).distinct().count());
        // What is left out can name players, so it has its own file.
        assertTrue(ItemGraphSettings.all().stream().filter(setting -> setting.store() == Setting.Store.SERVER)
                .noneMatch(setting -> setting.section().equals("record") || setting.section().equals("exclude")));
    }

    @Test
    void thePublishedDefaultsAreUnchanged() {
        assertEquals(10, QueryLimits.defaultLimit());
        assertEquals(5, ItemGraphSettings.number("query.near_radius"));
        assertEquals(30, ItemGraphSettings.number("retention.purge_minimum_days"));
        assertTrue(InternalObservationService.getInstance().recordingRules().recordsEverything());
    }

    @Test
    void changesAreSavedAndApplyAtOnceUnlessTheyNeedARestart() throws Exception {
        ItemGraphSettings.start(store);
        ItemGraphSettings.change(ItemGraphSettings.get("query.default_rows"), 25);
        ItemGraphSettings.change(ItemGraphSettings.get("capture.ambient_events"), true);
        ItemGraphSettings.change(ItemGraphSettings.get("exclude.items"), List.of("Stone", "minecraft:stone"));
        ItemGraphSettings.change(ItemGraphSettings.get("capture.enabled"), false);

        assertEquals(25, QueryLimits.defaultLimit());
        assertTrue(InternalObservationService.getInstance().recordsAmbientEvents());
        assertEquals(List.of("minecraft:stone"), InternalObservationService.getInstance().recordingRules().excluded("items"));
        assertEquals(false, store.values.get("capture.enabled"));
        assertEquals(true, ItemGraphSettings.running(ItemGraphSettings.get("capture.enabled")));

        ItemGraphSettings.change(ItemGraphSettings.get("query.max_page_size"), 20);
        assertEquals(20, QueryLimits.defaultLimit(), "the cap wins");
        assertThrows(IllegalArgumentException.class, () -> ItemGraphSettings.change(ItemGraphSettings.get("query.near_radius"), 0));
        assertFalse(store.values.containsKey("query.near_radius"));
    }

    @Test
    void typedTextIsReadStrictly() {
        assertEquals(List.of("minecraft:stone", "#minecraft:planks"),
                ItemGraphSettings.get("exclude.items").parse("stone, #planks,"));
        assertEquals(List.of(), ItemGraphSettings.get("exclude.items").parse(""));
        assertEquals("query.near_radius must be between 1 and 1024, got: 5000", assertThrows(IllegalArgumentException.class,
                () -> ItemGraphSettings.get("query.near_radius").parse("5000")).getMessage());
        assertThrows(IllegalArgumentException.class, () -> ItemGraphSettings.get("record.chat").parse("yes"));
        assertThrows(IllegalArgumentException.class, () -> ItemGraphSettings.get("retention.raw_evidence").parse("3"));
    }

    @Test
    void ownTextsReplaceBundledOnesAndCanAddALanguage(@TempDir Path directory) throws Exception {
        ItemGraphLanguage.setOverrideDirectory(directory);
        Files.writeString(directory.resolve("en_us.properties"), """
                goto.invalid=That link is dead.
                config.value=Broken {5}
                no.such.text=x
                """);
        Files.writeString(directory.resolve("de_de.properties"), "goto.invalid=Dieser Link ist ungültig.\n");
        ItemGraphLanguage.setLocale("en_us");
        assertEquals("That link is dead.", ItemGraphLanguage.text("goto.invalid", "x"));
        assertEquals("[ItemGraph] a = b", ItemGraphLanguage.text("config.value", "[ItemGraph] {0} = {1}", "a", "b"));

        ItemGraphLanguage.setLocale("de_de");
        assertEquals("Dieser Link ist ungültig.", ItemGraphLanguage.text("goto.invalid", "x"));
        assertEquals("[ItemGraph] a = b", ItemGraphLanguage.text("config.value", "[ItemGraph] {0} = {1}", "a", "b"));
        assertThrows(IllegalArgumentException.class, () -> ItemGraphLanguage.setLocale("fr_fr"));
    }
}
