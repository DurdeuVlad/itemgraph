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
    private static final java.util.Map<String, ForgeConfigSpec.ConfigValue<?>> VALUES = new java.util.HashMap<>();

    /** Connection keys that versions up to 1.0.6 kept in the server config, now always empty there. */
    static final java.util.Map<String, ForgeConfigSpec.ConfigValue<?>> MOVED_KEYS = new java.util.LinkedHashMap<>();

    /** Sent by Forge as raw text to every player who joins, so nothing secret may stay in it. */
    public static final ForgeConfigSpec SPEC = build(Setting.Store.SERVER, BUILDER);

    /** Registered as a COMMON config, which never leaves the server. */
    public static final ForgeConfigSpec CONNECTION_SPEC = build(Setting.Store.DATABASE, new ForgeConfigSpec.Builder().comment(
            "MySQL/MariaDB connection, used only when database_backend in itemgraph-server.toml",
            "is mysql, mariadb, or mysql_mariadb. This file stays on the server. Restart after changing"));

    /** A COMMON config too, because its lists can name players and private worlds. */
    public static final ForgeConfigSpec RECORDING_SPEC = build(Setting.Store.RECORDING, new ForgeConfigSpec.Builder().comment(
            "What ItemGraph records. Everything is recorded by default. This file stays on the server.",
            "Items moved by players are always recorded, unless the item, the player or the world is excluded.",
            "Items made or removed by commands are recorded in any case. /ig status tells moderators what is",
            "left out, and /ig config history since when. What is left out can never be looked up later."));

    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_PATH = value("general.database_path");
    public static final ForgeConfigSpec.ConfigValue<String> LANGUAGE = value("general.language");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_BACKEND = value("general.database_backend");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_HOST = value("general.database_host");
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_PORT = value("general.database_port");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_NAME = value("general.database_name");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_USERNAME = value("general.database_username");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_PASSWORD = value("general.database_password");
    public static final ForgeConfigSpec.ConfigValue<String> DATABASE_SSL_MODE = value("general.database_ssl_mode");
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_CONNECTION_TIMEOUT_MS = value("general.database_connection_timeout_ms");
    public static final ForgeConfigSpec.ConfigValue<Boolean> USE_INDEXES = value("storage.use_indexes");
    public static final ForgeConfigSpec.ConfigValue<Boolean> GRIEFLOGGER_INTEGRATION_ENABLED = value("general.grieflogger_integration_enabled");
    public static final ForgeConfigSpec.ConfigValue<Boolean> GRIEFLOGGER_AUTO_MIGRATE = value("general.grieflogger_auto_migrate");
    public static final ForgeConfigSpec.ConfigValue<String> GRIEFLOGGER_DATABASE_PATH = value("general.grieflogger_database_path");
    public static final ForgeConfigSpec.ConfigValue<Integer> GROUND_BRIDGE_MAX_SECONDS = value("correlation.ground_bridge_max_seconds");
    public static final ForgeConfigSpec.ConfigValue<Integer> MAX_PAGE_SIZE = value("query.max_page_size");
    public static final ForgeConfigSpec.ConfigValue<Boolean> SERVER_SIDE_ONLY = value("operations.server_side_only");
    public static final ForgeConfigSpec.ConfigValue<String> RAW_EVIDENCE_RETENTION = value("retention.raw_evidence");
    public static final ForgeConfigSpec.ConfigValue<Integer> QUEUE_POLL_INTERVAL_MS = value("ingestion.poll_interval_ms");
    public static final ForgeConfigSpec.ConfigValue<Integer> QUEUE_FREQUENCY_TICKS = value("ingestion.queue_frequency_ticks");
    public static final ForgeConfigSpec.ConfigValue<Integer> MAX_BATCH_SIZE = value("ingestion.max_batch_size");
    public static final ForgeConfigSpec.ConfigValue<Integer> DATABASE_HEARTBEAT_INTERVAL_MS = value("operations.database_heartbeat_interval_ms");
    public static final ForgeConfigSpec.ConfigValue<Boolean> CAPTURE_ENABLED = value("capture.enabled");
    public static final ForgeConfigSpec.ConfigValue<Integer> MERGE_AUTOMATION_SECONDS = value("capture.merge_automation_seconds");
    public static final ForgeConfigSpec.ConfigValue<Boolean> AMBIENT_EVENTS = value("capture.ambient_events");

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    /** The Forge side of {@code /ig config}. */
    public static final SettingsStore STORE = new SettingsStore() {
        @Override
        public Object read(Setting setting) {
            return value(setting.key()).get();
        }

        @Override
        public void write(Setting setting, Object newValue) {
            CommentedConfig file = loadedConfig(setting.store().fileName());
            setQuietly(file, value(setting.key()), newValue);
            spec(setting).afterReload();
            writeAtomically(file);
        }

        @Override
        public String fileOf(Setting setting) {
            return (setting.store() == Setting.Store.SERVER ? "<world>/serverconfig/" : "config/") + setting.store().fileName();
        }
    };

    private static ForgeConfigSpec spec(Setting setting) {
        return switch (setting.store()) {
            case SERVER -> SPEC;
            case DATABASE -> CONNECTION_SPEC;
            case RECORDING -> RECORDING_SPEC;
        };
    }

    @SuppressWarnings("unchecked") // the type follows from the default of the setting
    static <T> ForgeConfigSpec.ConfigValue<T> value(String key) {
        return (ForgeConfigSpec.ConfigValue<T>) VALUES.get(key);
    }

    /** Writes the settings of one file in the order of {@link ItemGraphSettings#all()}. */
    private static ForgeConfigSpec build(Setting.Store file, ForgeConfigSpec.Builder builder) {
        String section = null;
        for (Setting setting : ItemGraphSettings.all()) {
            if (setting.store() != file) continue;
            if (!setting.section().equals(section)) {
                if (section != null) builder.pop();
                section = setting.section();
                builder.push(section);
            }
            builder.comment(setting.comment().toArray(String[]::new));
            VALUES.put(setting.key(), define(builder, setting));
            if (setting.key().equals("general.database_backend")) {
                defineMovedKeys();
            }
        }
        builder.pop();
        return builder.build();
    }

    private static ForgeConfigSpec.ConfigValue<?> define(ForgeConfigSpec.Builder builder, Setting setting) {
        String name = setting.name();
        String key = setting.key();
        if (setting.isSwitch()) {
            return defineBoolean(builder, name, key, (Boolean) setting.defaultValue());
        }
        if (setting.isNumber()) {
            return defineInteger(builder, name, key, (Integer) setting.defaultValue(), setting.minimum(), setting.maximum());
        }
        if (setting.isList()) {
            return builder.define(java.util.List.of(name), () -> java.util.List.<String>of(), value -> {
                if (value == null) {
                    return false;
                }
                if (!(value instanceof java.util.List<?> entries) || !entries.stream().allMatch(String.class::isInstance)) {
                    throw new IllegalArgumentException(key + " must be a list of texts in quotes, for example [\"minecraft:stone\"]");
                }
                setting.validate(value);
                return true;
            }, java.util.List.class);
        }
        if (key.equals("general.language")) {
            // A client reads the file of the server it joins and does not have that server's own languages.
            return builder.define(name, (String) setting.defaultValue(), value -> {
                if (!(value instanceof String text)) return false;
                if (!ItemGraphLanguage.isLocaleName(text.trim().toLowerCase(java.util.Locale.ROOT))) {
                    ItemGraphLanguage.validateLocale(text);
                }
                return true;
            });
        }
        return defineString(builder, name, key, (String) setting.defaultValue());
    }

    private static void defineMovedKeys() {
        defineMovedString("database_host");
        defineMovedInteger("database_port", 1, 65_535);
        defineMovedString("database_name");
        defineMovedString("database_username");
        defineMovedString("database_password");
        defineMovedString("database_ssl_mode");
        defineMovedInteger("database_connection_timeout_ms", 250, 120_000);
    }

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
            ForgeConfigSpec.ConfigValue<Object> target = value("general." + moved.getKey());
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

    /** Replaces a file in one step, so no reader ever sees an incomplete one. */
    private static void writeAtomically(CommentedConfig config) {
        java.nio.file.Path file = ((com.electronwill.nightconfig.core.file.FileConfig) config).getNioPath();
        java.nio.file.Path complete = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            java.nio.file.Files.writeString(complete, com.electronwill.nightconfig.toml.TomlFormat.instance()
                    .createWriter().writeToString(config));
            java.nio.file.Files.move(complete, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException("Could not write " + file, failure);
        }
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
