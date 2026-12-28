package com.itemgraph.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.core.CommentedConfig;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A setting changed while the game reads the file again must not fall back. */
class RecentChangesTest {
    private final ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
    private final ModConfigSpec.IntValue first = builder.defineInRange("first", 1, 0, 100);
    private final ModConfigSpec.IntValue second = builder.defineInRange("second", 1, 0, 100);
    private final ModConfigSpec spec = builder.build();

    /** What NeoForge does with a file it has read. */
    private void read(int firstValue, int secondValue) throws ReflectiveOperationException {
        CommentedConfig config = CommentedConfig.inMemory();
        config.set("first", firstValue);
        config.set("second", secondValue);
        spec.correct(config);
        var loaded = Class.forName("net.neoforged.fml.config.LoadedConfig").getDeclaredConstructors()[0];
        loaded.setAccessible(true);
        spec.acceptConfig((IConfigSpec.ILoadedConfig) loaded.newInstance(config, null, null));
    }

    @BeforeEach
    void loadDefaults() throws ReflectiveOperationException {
        read(1, 1);
    }

    @Test
    void aChangeSurvivesAnOlderFile() throws ReflectiveOperationException {
        RecentChanges.set(spec, first, 5);
        RecentChanges.set(spec, second, 6);
        read(5, 1);

        assertTrue(RecentChanges.keep(spec, System.nanoTime()));
        assertEquals(5, first.get());
        assertEquals(6, second.get());
        assertFalse(RecentChanges.keep(spec, System.nanoTime()), "nothing is lost any more");
    }

    @Test
    void theNewestChangeCounts() throws ReflectiveOperationException {
        RecentChanges.set(spec, first, 5);
        RecentChanges.set(spec, first, 7);
        read(5, 1);

        assertTrue(RecentChanges.keep(spec, System.nanoTime()));
        assertEquals(7, first.get());
    }

    @Test
    void anEditOfTheFileCounts() throws ReflectiveOperationException {
        RecentChanges.set(spec, first, 5);
        read(5, 9);
        assertFalse(RecentChanges.keep(spec, System.nanoTime()), "another setting of the file");
        assertEquals(9, second.get());

        read(8, 9);
        assertFalse(RecentChanges.keep(spec, System.nanoTime() + 2 * RecentChanges.KEEP_NANOS), "a later edit");
        assertEquals(8, first.get());
    }
}
