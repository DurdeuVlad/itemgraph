package com.itemgraph.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import com.itemgraph.i18n.ItemGraphLanguage;
import net.minecraftforge.common.ForgeConfigSpec;

public class ItemGraphConfig {
    /** File name of {@link #CONNECTION_SPEC} in the config folder. */
    public static final String CONNECTION_FILE = "itemgraph-database.toml";

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    private static final ForgeConfigSpec.Builder CONNECTION_BUILDER = new ForgeConfigSpec.Builder();

    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_PATH;
    public static final ForgeConfigSpec.ConfigValue<String> LANGUAGE;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_BACKEND;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_HOST;
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_PORT;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_NAME;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_USERNAME;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_PASSWORD;
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_SSL_MODE;
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_CONNECTION_TIMEOUT_MS;
    public static final ForgeConfigSpec.ConfigValue<Boolean> USE_INDEXES;
    public static final ForgeConfigSpec.ConfigValue<Boolean> GRIEFLOGGER_INTEGRATION_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<Boolean> GRIEFLOGGER_AUTO_MIGRATE;
    public static final ForgeConfigSpec.ConfigValue<String> GRIEFLOGGER_DATABASE_PATH;
    public static final ForgeConfigSpec.ConfigValue<Integer> GROUND_BRIDGE_MAX_SECONDS;
    public static final ForgeConfigSpec.ConfigValue<Integer> MAX_PAGE_SIZE;
    public static final ForgeConfigSpec.ConfigValue<Boolean> SERVER_SIDE_ONLY;
    public static final ForgeConfigSpec.ConfigValue<String> RAW_EVIDENCE_RETENTION;
    public static final ForgeConfigSpec.ConfigValue<Integer> QUEUE_POLL_INTERVAL_MS;
    public static final ForgeConfigSpec.ConfigValue<Integer> QUEUE_FREQUENCY_TICKS;
    public static final ForgeConfigSpec.ConfigValue<Integer> MAX_BATCH_SIZE;
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_HEARTBEAT_INTERVAL_MS;
    public static final ForgeConfigSpec.ConfigValue<Boolean> CAPTURE_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<Integer> MERGE_AUTOMATION_SECONDS;
    public static final ForgeConfigSpec.ConfigValue<Boolean> AMBIENT_EVENTS;

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** Connection keys that versions up to 1.0.6 kept in the server config, now always empty there. */
    static final java.util.Map<String, ForgeConfigSpec.ConfigValue<?>> MOVED_KEYS = new java.util.LinkedHashMap<>();

    /**
     * Fallback used when the Forge config spec is not loaded (unit tests, or a
     * correlation pass that somehow runs before config load).
     */
    public static final int DEFAULT_GROUND_BRIDGE_MAX_SECONDS = 300;

    static {
        BUILDER.push("general");
        DATABASE_PATH = defineString(
                BUILDER.comment("Path to ItemGraph SQLite database relative to game directory, or absolute path"),
                "database_path", "general.database_path", "itemgraph/itemgraph.db");
        LANGUAGE = BUILDER.define("language", ItemGraphLanguage.DEFAULT_LOCALE, value -> {
            if (!(value instanceof String text)) return false;
            try {
                ItemGraphLanguage.validateLocale(text);
                return true;
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(invalid.getMessage());
            }
        });

        DATABASE_BACKEND = defineString(BUILDER.comment(
                "ItemGraph storage backend: sqlite, mysql, mariadb, or mysql_mariadb.",
                "The address and login of a MySQL/MariaDB server go in config/" + CONNECTION_FILE),
                "database_backend", "general.database_backend", "sqlite");
        defineMovedString("database_host");
        defineMovedInteger("database_port", 1, 65_535);
        defineMovedString("database_name");
        defineMovedString("database_username");
        defineMovedString("database_password");
        defineMovedString("database_ssl_mode");
        defineMovedInteger("database_connection_timeout_ms", 250, 120_000);

        GRIEFLOGGER_INTEGRATION_ENABLED = defineBoolean(
                BUILDER.comment("Enable optional read-only GriefLogger row sync and explicit historical import; disabled by default"),
                "grieflogger_integration_enabled", "general.grieflogger_integration_enabled", false);
        GRIEFLOGGER_AUTO_MIGRATE = defineBoolean(
                BUILDER.comment("When the GriefLogger mod is installed, enable read-only migration automatically "
                        + "(incremental sync plus a one-time historical import) without requiring "
                        + "grieflogger_integration_enabled; set false to run ItemGraph beside GriefLogger untouched"),
                "grieflogger_auto_migrate", "general.grieflogger_auto_migrate", true);
        GRIEFLOGGER_DATABASE_PATH = defineString(
                BUILDER.comment("Path to GriefLogger SQLite database; the default 'database.db' auto-resolves to "
                        + "config/grieflogger/database.db, or to database.db in the server folder for GriefLogger 1.2"),
                "grieflogger_database_path", "general.grieflogger_database_path", "database.db");

        BUILDER.pop();

        BUILDER.push("ingestion");
        QUEUE_POLL_INTERVAL_MS = defineInteger(
                BUILDER.comment("Maximum idle wait between native queue polls in milliseconds; restart after changing"),
                "poll_interval_ms", "ingestion.poll_interval_ms",
                ItemGraphOperationalSettings.DEFAULT_QUEUE_POLL_INTERVAL_MS, 10, 5_000);
        QUEUE_FREQUENCY_TICKS = defineInteger(
                BUILDER.comment("Flush queued evidence every this many server ticks; default 20 matches GriefLogger queueFrequency"),
                "queue_frequency_ticks", "ingestion.queue_frequency_ticks",
                ItemGraphOperationalSettings.DEFAULT_QUEUE_FREQUENCY_TICKS, 1, 100);
        MAX_BATCH_SIZE = defineInteger(
                BUILDER.comment("Maximum native records drained from each queue in one worker batch; restart after changing"),
                "max_batch_size", "ingestion.max_batch_size",
                ItemGraphOperationalSettings.DEFAULT_MAX_BATCH_SIZE, 1, 1_000);
        BUILDER.pop();

        BUILDER.push("capture");
        CAPTURE_ENABLED = defineBoolean(
                BUILDER.comment("Capture new ItemGraph-native observations and audit events; restart after changing"),
                "enabled", "capture.enabled", true);
        MERGE_AUTOMATION_SECONDS = defineInteger(BUILDER.comment(
                "Merge repeated hopper and pipe transfers of the same item at the same container over this many",
                "seconds into one record with the exact total. The first transfer is always stored at once.",
                "0 stores every single transfer, which can grow the database by gigabytes per day"),
                "merge_automation_seconds", "capture.merge_automation_seconds",
                ItemGraphOperationalSettings.DEFAULT_MERGE_AUTOMATION_SECONDS, 0, 3_600);
        AMBIENT_EVENTS = defineBoolean(BUILDER.comment(
                "Also record every mob spawn and despawn, and fluids flowing into empty space. These move no",
                "items and can add hundreds of thousands of records per day; restart after changing"),
                "ambient_events", "capture.ambient_events", false);
        BUILDER.pop();

        BUILDER.push("storage");
        USE_INDEXES = defineBoolean(
                BUILDER.comment("Create optional non-unique ItemGraph storage indexes for faster lookups; restart after changing"),
                "use_indexes", "storage.use_indexes", true);
        BUILDER.pop();

        BUILDER.push("correlation");
        GROUND_BRIDGE_MAX_SECONDS = defineInteger(BUILDER.comment(
                        "Maximum number of seconds between a player dropping an item and another player",
                        "picking it up for ItemGraph to consider the two events as one ground bridge.",
                        "Default 300s (5 minutes): long enough to cover a realistic pickup delay (a player",
                        "walking back for a dropped stack, a death-drop being collected by a teammate),",
                        "short enough that unrelated items of the same type at the same block hours apart",
                        "are never matched. Dropped item entities despawn after 5 minutes of real time by",
                        "default in Minecraft, so a longer window mostly buys false positives. Raising it",
                        "widens the candidate set and therefore lowers confidence on ambiguous matches;",
                        "it does not make matches more certain."),
                "ground_bridge_max_seconds", "correlation.ground_bridge_max_seconds",
                DEFAULT_GROUND_BRIDGE_MAX_SECONDS, 1, 86_400);
        BUILDER.pop();

        BUILDER.push("query");
        MAX_PAGE_SIZE = defineInteger(
                BUILDER.comment("Maximum rows returned by any ItemGraph query; restart the server after changing"),
                "max_page_size", "query.max_page_size", ItemGraphOperationalSettings.DEFAULT_MAX_PAGE_SIZE, 1, 100);
        BUILDER.pop();

        BUILDER.push("operations");
        SERVER_SIDE_ONLY = defineBoolean(
                BUILDER.comment("ItemGraph only operates on the server; false is rejected at startup"),
                "server_side_only", "operations.server_side_only", true);
        DATABASE_HEARTBEAT_INTERVAL_MS = defineInteger(BUILDER.comment(
                "Validate the network database connection at this interval on the ItemGraph worker; restart after changing"),
                "database_heartbeat_interval_ms", "operations.database_heartbeat_interval_ms",
                ItemGraphOperationalSettings.DEFAULT_DATABASE_HEARTBEAT_INTERVAL_MS, 1_000, 3_600_000);
        BUILDER.pop();

        BUILDER.push("retention");
        RAW_EVIDENCE_RETENTION = defineString(BUILDER.comment(
                "How long to keep evidence: 'indefinite' (default, nothing is ever deleted) or a number of days from 7 to 36500. With a number, older evidence is deleted once a day and cannot be recovered"),
                "raw_evidence", "retention.raw_evidence", "indefinite");
        BUILDER.pop();
    }

    static {
        CONNECTION_BUILDER.comment("MySQL/MariaDB connection, used only when database_backend in itemgraph-server.toml",
                "is mysql, mariadb, or mysql_mariadb. This file stays on the server. Restart after changing").push("general");
        DATABASE_HOST = defineString(CONNECTION_BUILDER.comment("MySQL/MariaDB host"),
                "database_host", "general.database_host", "127.0.0.1");
        DATABASE_PORT = defineInteger(CONNECTION_BUILDER.comment("MySQL/MariaDB port"),
                "database_port", "general.database_port", 3306, 1, 65_535);
        DATABASE_NAME = defineString(CONNECTION_BUILDER.comment("MySQL/MariaDB database name"),
                "database_name", "general.database_name", "itemgraph");
        DATABASE_USERNAME = defineString(CONNECTION_BUILDER.comment("MySQL/MariaDB username"),
                "database_username", "general.database_username", "itemgraph");
        DATABASE_PASSWORD = defineString(CONNECTION_BUILDER.comment("MySQL/MariaDB password"),
                "database_password", "general.database_password", "");
        DATABASE_SSL_MODE = defineString(
                CONNECTION_BUILDER.comment("MySQL/MariaDB TLS mode: disable, trust, verify-ca, or verify-full"),
                "database_ssl_mode", "general.database_ssl_mode", "disable");
        DATABASE_CONNECTION_TIMEOUT_MS = defineInteger(
                CONNECTION_BUILDER.comment("Connection and socket timeout for MySQL/MariaDB in milliseconds"),
                "database_connection_timeout_ms", "general.database_connection_timeout_ms", 5_000, 250, 120_000);
        CONNECTION_BUILDER.pop();
    }

    /** Sent by Forge as raw text to every player who joins, so nothing secret may stay in it. */
    public static final ForgeConfigSpec SPEC = BUILDER.build();

    /** Registered as a COMMON config, which never leaves the server. */
    public static final ForgeConfigSpec CONNECTION_SPEC = CONNECTION_BUILDER.build();

    private static ForgeConfigSpec.Builder movedKey() {
        return BUILDER.comment("Moved to config/" + CONNECTION_FILE + ". Do not enter it here: players receive this file when they join");
    }

    private static void defineMovedString(String path) {
        MOVED_KEYS.put(path, defineString(movedKey(), path, "general." + path, ""));
    }

    private static void defineMovedInteger(String path, int minimum, int maximum) {
        String key = "general." + path;
        MOVED_KEYS.put(path, movedKey().define(java.util.List.of(path), () -> 0, value -> value != null
                && (Integer.valueOf(0).equals(value) || isIntegerInRange(value, key, minimum, maximum)), Integer.class));
    }

    /**
     * Moves connection details that an owner entered in the server config, where versions up to 1.0.6 kept them,
     * to {@link #CONNECTION_SPEC} and empties them in the server config. A connection that is already set up in
     * the new file wins. Throws if a file cannot be written, which stops the server instead of leaving the
     * password in a file that players receive.
     *
     * @return true if the server config held anything
     */
    public static synchronized boolean moveConnectionOutOfServerConfig() {
        var entered = new java.util.LinkedHashMap<ForgeConfigSpec.ConfigValue<Object>, Object>();
        boolean conflict = false;
        boolean changed = false;
        for (var moved : MOVED_KEYS.entrySet()) {
            Object old = moved.getValue().get();
            if (old.equals(moved.getValue().getDefault())) {
                continue;
            }
            ForgeConfigSpec.ConfigValue<Object> target = connectionValue(moved.getKey());
            entered.put(target, old);
            changed |= !old.equals(target.get());
            conflict |= !old.equals(target.get()) && !target.get().equals(target.getDefault());
        }
        if (entered.isEmpty()) {
            return false;
        }
        boolean hadPassword = !MOVED_KEYS.get("database_password").get().equals("");
        if (changed && !conflict) {
            CommentedConfig connection = loadedConfig(CONNECTION_FILE);
            entered.forEach((target, value) -> setQuietly(connection, target, value));
            CONNECTION_SPEC.afterReload();
            writeAtomically(connection);
        }
        CommentedConfig server = loadedConfig("itemgraph-server.toml");
        for (var moved : MOVED_KEYS.values()) {
            setQuietly(server, moved, moved.getDefault());
        }
        SPEC.afterReload();
        SPEC.save();

        if (conflict) {
            LOGGER.warn("Ignored and removed the MySQL/MariaDB connection settings in itemgraph-server.toml: "
                    + "config/{} already has its own. Change the connection there.", CONNECTION_FILE);
        } else if (changed) {
            LOGGER.info("Moved the MySQL/MariaDB connection settings from itemgraph-server.toml to config/{}.",
                    CONNECTION_FILE);
        }
        if (hadPassword && (changed || conflict)) {
            LOGGER.warn("itemgraph-server.toml contained a database password. Forge sends that file to every player "
                    + "who joins, so change the password of that database user and enter the new one in config/{}.",
                    CONNECTION_FILE);
        }
        return true;
    }

    private static CommentedConfig loadedConfig(String fileName) {
        return net.minecraftforge.fml.config.ConfigTracker.INSTANCE.fileMap().get(fileName).getConfigData();
    }

    /**
     * ConfigValue.set rewrites the whole file for every single value. Forge's file watcher could read a half
     * written file meanwhile and reset it to defaults, so the section is changed in memory and saved once.
     */
    private static void setQuietly(CommentedConfig file, ForgeConfigSpec.ConfigValue<?> value, Object content) {
        CommentedConfig section = file.get(value.getPath().subList(0, value.getPath().size() - 1));
        section.set(value.getPath().get(value.getPath().size() - 1), content);
    }

    /** Replaces the connection file in one step, so no reader ever sees an incomplete password file. */
    private static void writeAtomically(CommentedConfig connection) {
        java.nio.file.Path file = ((com.electronwill.nightconfig.core.file.FileConfig) connection).getNioPath();
        java.nio.file.Path complete = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            java.nio.file.Files.writeString(complete, com.electronwill.nightconfig.toml.TomlFormat.instance()
                    .createWriter().writeToString(connection));
            java.nio.file.Files.move(complete, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException("Could not write " + file, failure);
        }
    }

    @SuppressWarnings("unchecked") // each pair is declared with the same type
    private static ForgeConfigSpec.ConfigValue<Object> connectionValue(String path) {
        return (ForgeConfigSpec.ConfigValue<Object>) (Object) switch (path) {
            case "database_host" -> DATABASE_HOST;
            case "database_port" -> DATABASE_PORT;
            case "database_name" -> DATABASE_NAME;
            case "database_username" -> DATABASE_USERNAME;
            case "database_password" -> DATABASE_PASSWORD;
            case "database_ssl_mode" -> DATABASE_SSL_MODE;
            case "database_connection_timeout_ms" -> DATABASE_CONNECTION_TIMEOUT_MS;
            default -> throw new IllegalArgumentException(path);
        };
    }

    private static ForgeConfigSpec.ConfigValue<String> defineString(ForgeConfigSpec.Builder builder, String path,
            String key, String defaultValue) {
        return builder.define(java.util.List.of(path), () -> defaultValue, value -> {
            if (value == null) {
                return false;
            }
            if (!(value instanceof String)) {
                throw invalidType(key, "string", value);
            }
            return true;
        }, String.class);
    }

    private static ForgeConfigSpec.ConfigValue<Boolean> defineBoolean(ForgeConfigSpec.Builder builder, String path,
            String key, boolean defaultValue) {
        return builder.define(java.util.List.of(path), () -> defaultValue, value -> {
            if (value == null) {
                return false;
            }
            if (!(value instanceof Boolean)) {
                throw invalidType(key, "boolean", value);
            }
            return true;
        }, Boolean.class);
    }

    private static ForgeConfigSpec.ConfigValue<Integer> defineInteger(ForgeConfigSpec.Builder builder, String path,
            String key, int defaultValue, int minimum, int maximum) {
        return builder.define(java.util.List.of(path), () -> defaultValue, value -> {
            if (value == null) {
                return false;
            }
            return isIntegerInRange(value, key, minimum, maximum);
        }, Integer.class);
    }

    private static boolean isIntegerInRange(Object value, String key, int minimum, int maximum) {
        if (!(value instanceof Integer integer)) {
            throw invalidType(key, "integer", value);
        }
        if (integer < minimum || integer > maximum) {
            throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum
                    + ", got: " + integer);
        }
        return true;
    }

    private static IllegalArgumentException invalidType(String key, String expected, Object actual) {
        return new IllegalArgumentException(key + " must be a " + expected + ", got: "
                + (actual == null ? "null" : actual.getClass().getSimpleName()));
    }

    /** Builds validated storage settings without exposing the password in logs. */
    public static DatabaseSettings databaseSettings() {
        String backend = DATABASE_BACKEND.get().trim().toLowerCase(java.util.Locale.ROOT);
        return switch (backend) {
            case "sqlite" -> DatabaseSettings.sqlite(resolveDatabasePath(DATABASE_PATH.get()), USE_INDEXES.get());
            case "mysql", "mariadb", "mysql_mariadb" -> DatabaseSettings.mysqlMariaDb(
                    DATABASE_HOST.get(), DATABASE_PORT.get(), DATABASE_NAME.get(),
                    DATABASE_USERNAME.get(), DATABASE_PASSWORD.get(),
                    DATABASE_CONNECTION_TIMEOUT_MS.get(), USE_INDEXES.get(), DATABASE_SSL_MODE.get());
            default -> throw new IllegalArgumentException(
                    "general.database_backend must be sqlite, mysql, mariadb, or mysql_mariadb");
        };
    }

    public static java.nio.file.Path griefLoggerDatabasePath() {
        return resolveGriefLoggerDatabasePath(GRIEFLOGGER_DATABASE_PATH.get(), GRIEFLOGGER_INTEGRATION_ENABLED.get());
    }

    /** Raw configured value; the migration decision resolves the default sentinel itself. */
    public static String griefLoggerDatabasePathRaw() {
        return GRIEFLOGGER_DATABASE_PATH.get();
    }

    public static boolean griefLoggerIntegrationEnabled() {
        return GRIEFLOGGER_INTEGRATION_ENABLED.get();
    }

    public static boolean griefLoggerAutoMigrate() {
        return GRIEFLOGGER_AUTO_MIGRATE.get();
    }

    public static String language() {
        return ItemGraphLanguage.validateLocale(LANGUAGE.get());
    }

    static java.nio.file.Path resolveDatabasePath(String path) {
        return resolveConfiguredPath(path, "general.database_path");
    }

    static java.nio.file.Path resolveGriefLoggerDatabasePath(String path) {
        return resolveConfiguredPath(path, "general.grieflogger_database_path");
    }

    static java.nio.file.Path resolveGriefLoggerDatabasePath(String path, boolean integrationEnabled) {
        if (!integrationEnabled) {
            return DatabaseManager.resolvePath("database.db");
        }
        return resolveGriefLoggerDatabasePath(path);
    }

    private static java.nio.file.Path resolveConfiguredPath(String path, String configKey) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException(configKey + " must not be blank");
        }
        return DatabaseManager.resolvePath(path);
    }

    /** Validates controls whose invalid values must fail startup rather than be clamped. */
    public static ItemGraphOperationalSettings operationalSettings() {
        return new ItemGraphOperationalSettings(MAX_PAGE_SIZE.get(), SERVER_SIDE_ONLY.get(),
                QUEUE_POLL_INTERVAL_MS.get(), QUEUE_FREQUENCY_TICKS.get(), MAX_BATCH_SIZE.get(),
                DATABASE_HEARTBEAT_INTERVAL_MS.get(), CAPTURE_ENABLED.get(),
                RAW_EVIDENCE_RETENTION.get(), MERGE_AUTOMATION_SECONDS.get(), AMBIENT_EVENTS.get());
    }
}
