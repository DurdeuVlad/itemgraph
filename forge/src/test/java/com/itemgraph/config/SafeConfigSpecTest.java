package com.itemgraph.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.loading.FMLConfig;
import net.minecraftforge.fml.loading.FMLPaths;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeConfigSpecTest {
    @TempDir
    Path folder;
    private Path file;
    private ForgeConfigSpec.IntValue rows;
    private ForgeConfigSpec.IntValue seconds;
    private SafeConfigSpec spec;

    @BeforeEach
    void defineSettings() {
        file = folder.resolve("settings.toml");
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder().push("general");
        rows = builder.defineInRange("rows", 10, 1, 100);
        seconds = builder.defineInRange("seconds", 60, 1, 100);
        spec = new SafeConfigSpec(builder.pop().build(), settings -> { });
    }

    @Test
    void anOlderFileGetsTheNewSettingsAndKeepsItsOwn() throws IOException {
        CommentedFileConfig config = load("[general]\nrows = 25\n");

        assertEquals(25, rows.get());
        assertEquals(60, seconds.get());
        assertEquals(60, config.getInt("general.seconds"));
        assertTrue(Files.readString(file).contains("seconds = 60"));
        try (var files = Files.list(folder)) {
            assertEquals(List.of(file), files.toList());
        }
    }

    @Test
    void anEmptiedFileIsReadAgainInsteadOfBeingReset() throws Exception {
        CommentedFileConfig config = load("[general]\nrows = 25\n");
        String edited = Files.readString(file).replace("rows = 25", "rows = 40");
        Files.writeString(file, "");
        config.load();

        CompletableFuture<Boolean> correct = CompletableFuture.supplyAsync(() -> spec.isCorrect(config));
        CompletableFuture<Void> change = CompletableFuture.runAsync(() -> spec.acceptChange(config));
        Thread.sleep(100);
        assertFalse(correct.isDone());
        assertEquals(25, rows.get());
        Files.writeString(file, edited);

        assertTrue(correct.get());
        change.get();
        assertEquals(40, rows.get());
        assertEquals(edited, Files.readString(file));
    }

    @Test
    void aFileThatStaysIncompleteChangesNothing() throws IOException {
        CommentedFileConfig config = load("[general]\nrows = 25\nseconds = 30\n");
        Files.writeString(file, "[general]\nrows = 40\n");
        config.load();

        spec.acceptChange(config);
        assertEquals(25, rows.get());
        assertFalse(spec.isCorrect(config));
    }

    @Test
    void aFileThatStaysEmptyGetsTheSettingsInUseBack() throws IOException {
        for (String empty : List.of("", "# nothing here\n")) {
            CommentedFileConfig config = load("[general]\nrows = 25\n");
            spec.save(config, seconds.getPath(), 30);
            Files.writeString(file, empty);
            config.load();

            assertTrue(spec.isCorrect(config), "Forge would save the defaults");
            spec.acceptChange(config);

            assertEquals(25, rows.get());
            assertTrue(Files.readString(file).contains("rows = 25") && Files.readString(file).contains("seconds = 30"));
            assertEquals(25, config.getInt("general.rows"));
        }
    }

    @Test
    void anEditThatForgeMissedSurvivesItsLastSave() throws IOException {
        CommentedFileConfig config = load("[general]\nrows = 25\nseconds = 30\n");

        Files.writeString(file, "[general]\nrows = 40\nseconds = 30\n");
        spec.acceptMissedChange(config);
        config.save();
        assertTrue(Files.readString(file).contains("rows = 40"));

        Files.writeString(file, "[general]\nrows = \n");
        FMLPaths.loadAbsolutePaths(folder.resolve("game")); // Forge's backup needs to know the game folder.
        FMLConfig.load();
        spec.acceptMissedChange(config);
        config.save();
        assertTrue(Files.readString(file).contains("rows = 25"), "the settings in use");
        assertEquals("[general]\nrows = \n", Files.readString(folder.resolve("settings-1.toml.bak")));

        Files.writeString(file, "");
        spec.acceptMissedChange(config);
        config.save();
        assertTrue(Files.readString(file).contains("rows = 25"), "the settings in use");
    }

    @Test
    void aMistakeOnARunningServerDoesNotResetWhatFollowsIt() throws IOException {
        CommentedFileConfig config = load("[general]\nrows = 25\nseconds = 30\n");
        String mistake = "[general]\nrows = = 40\nseconds = 30\n";
        Files.writeString(file, mistake);
        config.clear(); // Forge read the file while the editor had only emptied it.

        assertTrue(spec.isCorrect(config));
        spec.acceptChange(config);
        assertEquals(25, rows.get());
        assertEquals(30, seconds.get());
        assertEquals(mistake, Files.readString(file));
    }

    @Test
    void aSavedValueReachesTheFileAndLeavesTheRestAlone() throws IOException {
        CommentedFileConfig config = load("[general]\nrows = 25\nseconds = 30\n");

        spec.save(config, rows.getPath(), 40);

        assertEquals(40, rows.get());
        assertEquals(40, config.getInt("general.rows"));
        String text = Files.readString(file);
        assertTrue(text.contains("rows = 40") && text.contains("seconds = 30"), text);

        Files.writeString(file, "");
        assertThrows(IllegalStateException.class, () -> spec.save(config, rows.getPath(), 50));
        assertEquals("", Files.readString(file));
        assertEquals(40, rows.get());
    }

    private CommentedFileConfig load(String toml) throws IOException {
        Files.writeString(file, toml);
        CommentedFileConfig config = CommentedFileConfig.builder(file).sync().preserveInsertionOrder().build();
        config.load();
        spec.acceptConfig(config);
        return config;
    }
}
