package com.itemgraph.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.core.io.ParsingMode;
import com.electronwill.nightconfig.core.utils.UnmodifiableConfigWrapper;
import com.electronwill.nightconfig.toml.TomlFormat;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ConfigFileTypeHandler;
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
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int READ_ATTEMPTS = 100;
    private static final long READ_PAUSE_MS = 10;

    private final Consumer<CommentedConfig> beforeLoading;
    /** The settings of the loaded file, or null while there is none. */
    private volatile CommentedConfig inUse;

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
            inUse = null;
            config.acceptConfig(data);
        }
    }

    /**
     * Uses the settings of a file that changed after it was loaded. Nothing changes while the file is incomplete:
     * something is still writing it, and that causes the next call. A file that stays without any setting gets the
     * settings in use back, because the next start would fill it with defaults.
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
        restoreIfEmpty(file);
    }

    /**
     * Forge saves its copy of the file when a world closes. Its watcher misses a change made of two quick writes, as
     * most editors do, so the copy can be older than the file. Without this the owner's change would be undone.
     * After a mistake in the file the copy holds only what was read before it, so the settings in use are saved
     * instead, and the owner's text is kept beside them.
     */
    public void acceptMissedChange(CommentedFileConfig file) {
        restoreIfEmpty(file);
        try {
            read(file.getNioPath()); // A mistake in the file must not empty the copy.
            file.load();
        } catch (ParsingException mistake) {
            ConfigFileTypeHandler.backUpConfig(file);
            LOGGER.warn("{} can't be read, so the last settings are kept. The file as it was is beside it, ending in -1.toml.bak: {}",
                file.getNioPath().getFileName(), mistake.getMessage());
            synchronized (SafeConfigSpec.class) {
                if (inUse != null) {
                    replaceFile(file, inUse);
                }
            }
        }
    }

    private void restoreIfEmpty(FileConfig file) {
        synchronized (SafeConfigSpec.class) {
            CommentedConfig settings = inUse;
            try {
                if (settings == null || !read(file.getNioPath()).isEmpty()) {
                    return;
                }
            } catch (ParsingException mistake) {
                return; // The owner's text is still there to be repaired.
            }
            LOGGER.warn("{} was emptied. ItemGraph saved the settings in use to it again.", file.getNioPath().getFileName());
            replaceFile(file, settings);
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
            inUse = settings;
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
            inUse = settings;
        }
    }

    /**
     * Forge asks this after it has read a changed file, and writes the defaults if the answer is no. For a file that
     * stays without any setting the answer is yes, because {@link #acceptChange} then restores the settings in use.
     * It is also yes for a file with a mistake, or everything after the mistake would become a default. The settings
     * in use stay, and the owner can repair the file.
     */
    @Override
    public boolean isCorrect(CommentedConfig data) {
        boolean correct = config.isCorrect(data);
        boolean unreadable = false;
        if (data instanceof FileConfig file) {
            for (int attempt = 0; !correct && attempt < READ_ATTEMPTS && pause(); attempt++) {
                try {
                    file.load();
                    unreadable = false;
                    correct = config.isCorrect(data);
                } catch (ParsingException halfWritten) {
                    unreadable = true; // Read it again; a real mistake is still there after the last attempt.
                }
            }
            return correct || (inUse != null && (unreadable || data.isEmpty()));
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
