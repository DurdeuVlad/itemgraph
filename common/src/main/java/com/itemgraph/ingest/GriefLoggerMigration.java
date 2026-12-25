package com.itemgraph.ingest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Decides how the read-only GriefLogger source activates at server start.
 *
 * <p>Two enable paths exist: the explicit {@code grieflogger_integration_enabled}
 * config flag, and auto-migration when the running GriefLogger mod is detected
 * while {@code grieflogger_auto_migrate} stays enabled (default true). The
 * sentinel {@code grieflogger_database_path} value {@value #LEGACY_DEFAULT_PATH}
 * auto-resolves to where GriefLogger writes: {@code config/grieflogger/database.db}
 * for GriefLogger 2, or {@code database.db} in the server folder for GriefLogger 1.2 on
 * Minecraft 1.20.1. An explicitly configured path is always honored. The source stays strictly read-only in every path.
 */
public final class GriefLoggerMigration {
    public static final String LEGACY_DEFAULT_PATH = "database.db";
    public static final String DEFAULT_SOURCE_RELATIVE = "config/grieflogger/database.db";
    private static final List<String> SERVER_CONFIG_NAMES =
            List.of("grieflogger-server.yaml", "grieflogger-server.toml", "grieflogger.toml");

    private GriefLoggerMigration() {}

    public record Decision(boolean enabled, boolean autoDetected,
                           Path databasePath, boolean liveMySql) {}

    /**
     * @param integrationEnabled explicit config opt-in
     * @param autoMigrateAllowed   {@code grieflogger_auto_migrate} config value
     * @param modDetected          whether the GriefLogger mod is loaded right now
     * @param configuredPath       raw {@code grieflogger_database_path} value
     * @param gameDir              server game directory (resolves relative paths)
     * @param configDir            server config directory
     */
    public static Decision decide(boolean integrationEnabled, boolean autoMigrateAllowed,
                                  boolean modDetected, String configuredPath,
                                  Path gameDir, Path configDir) {
        if (configuredPath == null || configuredPath.isBlank()) {
            throw new IllegalArgumentException("general.grieflogger_database_path must not be blank");
        }
        boolean autoDetected = !integrationEnabled && autoMigrateAllowed && modDetected;
        boolean enabled = integrationEnabled || autoDetected;
        Path databasePath = resolveSourcePath(configuredPath, modDetected, gameDir, configDir);
        boolean liveMySql = modDetected && readsUseMysql(configDir);
        return new Decision(enabled, autoDetected, databasePath, liveMySql);
    }

    /**
     * The default {@value #LEGACY_DEFAULT_PATH} value means "find the GriefLogger
     * database where GriefLogger puts it". GriefLogger 2 writes
     * {@code config/grieflogger/database.db}; GriefLogger 1.2 on Minecraft 1.20.1
     * writes {@code <gamedir>/database.db}. The first of the two that exists is used,
     * also after the mod was removed. If neither exists yet, the running mod decides.
     * An explicit configured path always wins.
     */
    public static Path resolveSourcePath(String configuredPath, boolean modDetected,
                                         Path gameDir, Path configDir) {
        String raw = configuredPath == null || configuredPath.isBlank()
                ? LEGACY_DEFAULT_PATH : configuredPath.trim();
        Path configRelative = configDir.resolve("grieflogger").resolve("database.db");
        if (raw.equals(LEGACY_DEFAULT_PATH)) {
            Path serverFolder = gameDir.resolve(LEGACY_DEFAULT_PATH);
            if (Files.isRegularFile(configRelative)
                    || (modDetected && !Files.isRegularFile(serverFolder))) {
                return configRelative;
            }
            return serverFolder;
        }
        Path path = Path.of(raw);
        return path.isAbsolute() ? path : gameDir.resolve(path);
    }

    /**
     * True when GriefLogger's config declares MySQL as its database: the live source is
     * then a MySQL server ItemGraph cannot open read-only from a file path, so any on-disk
     * SQLite file is stale history only. GriefLogger 1.2 keeps the setting in
     * {@code grieflogger.toml} on Minecraft 1.20.1 and in {@code grieflogger-server.toml} on
     * later versions, GriefLogger 2 in {@code grieflogger-server.yaml}.
     */
    public static boolean readsUseMysql(Path configDir) {
        for (String name : SERVER_CONFIG_NAMES) {
            Path serverConfig = configDir.resolve("grieflogger").resolve(name);
            try {
                if (Files.isRegularFile(serverConfig)) {
                    return declaresMysql(Files.readAllLines(serverConfig));
                }
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }

    /** Reads TOML's {@code useMysql = true} and GriefLogger 2's YAML, which puts the value on its own line. */
    private static boolean declaresMysql(List<String> lines) {
        boolean valueFollows = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("[")) {
                continue;
            }
            if (valueFollows) {
                return trimmed.equalsIgnoreCase("true");
            }
            String[] entry = trimmed.split("[=:]", 2);
            if (entry.length == 2 && entry[0].trim().equalsIgnoreCase("useMysql")) {
                String value = entry[1].trim();
                if (!value.isEmpty()) {
                    return value.equalsIgnoreCase("true");
                }
                valueFollows = true;
            }
        }
        return false;
    }
}
