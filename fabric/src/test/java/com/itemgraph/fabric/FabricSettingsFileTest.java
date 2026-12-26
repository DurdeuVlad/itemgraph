package com.itemgraph.fabric;

import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.config.Setting;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricSettingsFileTest {
    @TempDir
    Path config;

    @Test
    void aNewFileHoldsEverySettingWithItsDefaultAndDescription() throws Exception {
        FabricSettingsFile file = new FabricSettingsFile(config);
        file.addMissingSettings();

        String text = Files.readString(file.path());
        for (Setting setting : ItemGraphSettings.all()) {
            assertEquals(setting.defaultValue(), file.read(setting), setting.key());
            assertTrue(text.contains("# " + setting.description().getFirst()), setting.key());
        }
        file.addMissingSettings();
        assertEquals(text, Files.readString(file.path()));
    }

    @Test
    void anUpdateOnlyAddsTheNewSettingsAtTheEnd() throws Exception {
        String old = "#ItemGraph server configuration\ndatabase_password=p\\\\w\\=d\nmax_page_size=20\n";
        FabricSettingsFile file = file(old);
        file.addMissingSettings();

        String text = Files.readString(file.path());
        assertTrue(text.startsWith(old), text);
        assertEquals("p\\w=d", file.properties().getProperty("database_password"));
        assertEquals(20, file.read(ItemGraphSettings.get("query.max_page_size")));
        assertEquals(true, file.read(ItemGraphSettings.get("record.chat")));
        assertTrue(!text.contains("database_host"), "a login is never added to a file that works without it");
    }

    @Test
    void aChangeReplacesOnlyItsOwnLines() throws Exception {
        FabricSettingsFile file = file("""
                ! my notes \\
                exclude_items = minecraft:dirt,\\
                    minecraft:stone
                database_password=s\u00e9cret
                #exclude_items=old
                exclude_items=minecraft:sand
                query=x
                """);
        Setting items = ItemGraphSettings.get("exclude.items");
        assertEquals(List.of("minecraft:sand"), file.read(items));

        file.write(items, List.of("minecraft:dirt", "#minecraft:planks"));

        assertEquals("""
                ! my notes \\
                exclude_items=minecraft:dirt, #minecraft:planks
                database_password=s\u00e9cret
                #exclude_items=old
                query=x
                """, Files.readString(file.path(), StandardCharsets.ISO_8859_1).replace("\r\n", "\n"));
        assertEquals(List.of("minecraft:dirt", "#minecraft:planks"), file.read(items));

        Setting players = ItemGraphSettings.get("exclude.players");
        file.write(players, List.of("J\u00f3n\u4e2d", "a\\b"));
        assertEquals(List.of("J\u00f3n\u4e2d", "a\\b"), file.read(players));
        file.write(items, List.of());
        assertEquals(List.of(), file.read(items));
    }

    @Test
    void theFileKeepsItsPermissions() throws Exception {
        FabricSettingsFile file = file("database_password=x\n");
        if (!Files.getFileStore(file.path()).supportsFileAttributeView("posix")) return;
        Files.setPosixFilePermissions(file.path(), PosixFilePermissions.fromString("rw-------"));
        file.write(ItemGraphSettings.get("record.chat"), false);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.path())));
        try (var files = Files.list(config)) {
            assertEquals(1, files.count(), "no temporary file stays behind");
        }
    }

    @Test
    void aBadValueNamesItsSettingAndFile() throws Exception {
        FabricSettingsFile file = file("record_chat=maybe\n");
        String message = assertThrows(IOException.class, () -> file.read(ItemGraphSettings.get("record.chat"))).getMessage();
        assertTrue(message.contains("record.chat must be true or false") && message.contains("itemgraph.properties"), message);
    }

    private FabricSettingsFile file(String text) throws IOException {
        Files.write(config.resolve("itemgraph.properties"), text.getBytes(StandardCharsets.ISO_8859_1));
        return new FabricSettingsFile(config);
    }
}
