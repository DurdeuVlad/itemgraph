package com.itemgraph.config;

import java.io.IOException;

/** Where a loader keeps the settings. Used on the server thread only. */
public interface SettingsStore {
    /** The value in the file, which may have been edited since the server started. */
    Object read(Setting setting) throws IOException;

    /** Saves one value and leaves the rest of the file as it is. */
    void write(Setting setting, Object value) throws IOException;

    /** The file as an admin finds it, for example {@code config/itemgraph-server.toml}. */
    String fileOf(Setting setting);
}
