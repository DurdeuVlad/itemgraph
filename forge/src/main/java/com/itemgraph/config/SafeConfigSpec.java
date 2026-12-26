package com.itemgraph.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.core.io.ParsingMode;
import com.electronwill.nightconfig.core.utils.UnmodifiableConfigWrapper;
import com.electronwill.nightconfig.toml.TomlFormat;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.IConfigSpec;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/**
 * Keeps a config file from losing its settings on Forge 1.20.1.
 *
 * <p>A second thread of Forge reads a config file again whenever it changes, and clears the settings in memory
 * while it does so. Correcting a file saves it once per value, so on a busy computer the correction can meet the
 * cleared settings, take all of them for missing and save the defaults. The same happens if that thread reads a
 * file that a text editor has emptied but not yet filled. This spec therefore corrects a copy, replaces the file
 * in one step and reads a file again before it believes that settings are missing.
 *
 * <p>The values come from that copy, so {@code ConfigValue.set} does not reach the file. Use {@link #save}.
 */
public final class SafeConfigSpec extends UnmodifiableConfigWrapper<ForgeConfigSpec>
        implements IConfigSpec<SafeConfigSpec> {
    private static final int READ_ATTEMPTS = 100;
    private static final long READ_PAUSE_MS = 10;

    private final Consumer<CommentedConfig> beforeLoading;

    /** @param beforeLoading may change the corrected settings of a file before they are saved and used */
    SafeConfigSpec(ForgeConfigSpec spec, Consumer<CommentedConfig> beforeLoading) {
        super(spec);
        this.beforeLoading = beforeLoading;
    }

    /**
     * Called when a file has been loaded. A client also gets the settings of a remote server, which have no file;
     * those are used but never saved.
     */
    @Override
    public void acceptConfig(CommentedConfig data) {
        if (data instanceof FileConfig file) {
            use(file, read(file.getNioPath()));
        } else {
            config.acceptConfig(data);
        }
    }

    /**
     * Uses the settings of a file that changed after it was loaded. Nothing changes while the file is incomplete:
     * something is still writing it, and that causes the next call.
     */
    public void acceptChange(FileConfig file) {
        for (int attempt = 0; attempt < READ_ATTEMPTS; attempt++) {
            try {
                CommentedConfig settings = read(file.getNioPath());
                if (config.isCorrect(settings)) {
                    use(file, settings);
                    return;
                }
            } catch (ParsingException halfWritten) {
                // Read it again.
            }
            if (!pause()) {
                return;
            }
        }
    }

    private void use(FileConfig file, CommentedConfig settings) {
        synchronized (SafeConfigSpec.class) { // the server thread and the file watcher can both get here
            String saved = write(settings);
            config.correct(settings);
            beforeLoading.accept(settings);
            if (!write(settings).equals(saved)) {
                replaceFile(file, settings);
            }
            config.acceptConfig(settings);
        }
    }

    /** Changes one value in the file and uses it at once. Everything else in the file stays as it is. */
    void save(FileConfig file, List<String> path, Object value) {
        synchronized (SafeConfigSpec.class) {
            CommentedConfig settings = read(file.getNioPath());
            if (!config.isCorrect(settings)) {
                throw new IllegalStateException(file.getNioPath() + " is incomplete; something else is writing it");
            }
            settings.set(path, value);
            replaceFile(file, settings);
            config.acceptConfig(settings);
        }
    }

    /** Forge asks this after it has read a changed file, and writes the defaults if the answer is no. */
    @Override
    public boolean isCorrect(CommentedConfig data) {
        boolean correct = config.isCorrect(data);
        if (data instanceof FileConfig file) {
            for (int attempt = 0; !correct && attempt < READ_ATTEMPTS && pause(); attempt++) {
                try {
                    file.load();
                    correct = config.isCorrect(data);
                } catch (ParsingException halfWritten) {
                    // Read it again; a real mistake in the file is still there after the last attempt.
                }
            }
        }
        return correct;
    }

    private static boolean pause() {
        try {
            Thread.sleep(READ_PAUSE_MS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public boolean isCorrecting() {
        return config.isCorrecting();
    }

    @Override
    public int correct(CommentedConfig data) {
        return config.correct(data);
    }

    @Override
    public void afterReload() {
        config.afterReload();
    }

    /** The settings in a file, detached from it, so that changing them saves nothing. */
    static CommentedConfig read(Path file) {
        CommentedConfig settings = CommentedConfig.of(LinkedHashMap::new, TomlFormat.instance());
        try {
            TomlFormat.instance().createParser().parse(Files.readString(file), settings, ParsingMode.REPLACE);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read " + file, failure);
        }
        return settings;
    }

    /** Replaces the file in one step, so no reader ever meets an incomplete one, and loads it again. */
    static void replaceFile(FileConfig config, UnmodifiableConfig settings) {
        Path file = config.getNioPath();
        Path complete = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.writeString(complete, write(settings));
            Files.move(complete, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not write " + file, failure);
        }
        config.load();
    }

    private static String write(UnmodifiableConfig settings) {
        return TomlFormat.instance().createWriter().writeToString(settings);
    }
}
