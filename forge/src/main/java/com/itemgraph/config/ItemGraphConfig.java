package com.itemgraph.config;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import com.itemgraph.i18n.ItemGraphLanguage;
import net.minecraftforge.common.ForgeConfigSpec;

public class ItemGraphConfig {
    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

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
                "ItemGraph storage backend: sqlite, mysql, mariadb, or mysql_mariadb"),
                "database_backend", "general.database_backend", "sqlite");
        DATABASE_HOST = defineString(BUILDER.comment("MySQL/MariaDB host; ignored when database_backend=sqlite"),
                "database_host", "general.database_host", "127.0.0.1");
        DATABASE_PORT = defineInteger(BUILDER.comment("MySQL/MariaDB port; ignored when database_backend=sqlite"),
                "database_port", "general.database_port", 3306, 1, 65_535);
        DATABASE_NAME = defineString(BUILDER.comment("MySQL/MariaDB database name; ignored when database_backend=sqlite"),
                "database_name", "general.database_name", "itemgraph");
        DATABASE_USERNAME = defineString(BUILDER.comment("MySQL/MariaDB username; ignored when database_backend=sqlite"),
                "database_username", "general.database_username", "itemgraph");
        DATABASE_PASSWORD = defineString(BUILDER.comment("MySQL/MariaDB password; ignored when database_backend=sqlite"),
                "database_password", "general.database_password", "");
        DATABASE_SSL_MODE = defineString(
                BUILDER.comment("MySQL/MariaDB TLS mode: disable, trust, verify-ca, or verify-full"),
                "database_ssl_mode", "general.database_ssl_mode", "disable");
        DATABASE_CONNECTION_TIMEOUT_MS = defineInteger(
                BUILDER.comment("Connection and socket timeout for MySQL/MariaDB in milliseconds"),
                "database_connection_timeout_ms", "general.database_connection_timeout_ms", 5_000, 250, 120_000);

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

    public static final ForgeConfigSpec SPEC = BUILDER.build();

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
            if (!(value instanceof Integer integer)) {
                throw invalidType(key, "integer", value);
            }
            if (integer < minimum || integer > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum
                        + ", got: " + integer);
            }
            return true;
        }, Integer.class);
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
