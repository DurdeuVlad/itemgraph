package com.itemgraph.config;

import com.itemgraph.config.Setting.Access;
import com.itemgraph.config.Setting.Applies;
import com.itemgraph.config.Setting.Store;
import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.query.QueryLimits;
import com.itemgraph.recording.RecordingRules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Every setting of ItemGraph, in file order, and the values this server run uses. */
public final class ItemGraphSettings {
    public static final int DEFAULT_GROUND_BRIDGE_MAX_SECONDS = 300;
    private static final int NONE = 0;

    private static final List<Setting> ALL = new ArrayList<>();

    static {
        define("general.database_path", "database_path", "itemgraph/itemgraph.db", Applies.AFTER_RESTART, Access.HIDDEN,
                "Path to the ItemGraph SQLite database, relative to the game directory or absolute.");
        define("general.language", "language", ItemGraphLanguage.DEFAULT_LOCALE, NONE, NONE, Store.SERVER, Applies.AT_ONCE,
                Access.COMMAND, ItemGraphLanguage::validateLocale,
                "Language of all ItemGraph texts: en_us, nl_nl, zh_tw, or one you add yourself.",
                "config/itemgraph/lang/<language>.properties replaces single texts or adds a language.");
        define("general.database_backend", "database_backend", "sqlite", Applies.AFTER_RESTART, Access.FILE,
                "ItemGraph storage backend: sqlite, mysql, mariadb, or mysql_mariadb.");
        define("general.grieflogger_integration_enabled", "grieflogger_integration_enabled", false,
                Applies.AFTER_RESTART, Access.COMMAND,
                "Copy rows from a GriefLogger database, which is only read, and allow /ig ingest history.");
        define("general.grieflogger_auto_migrate", "grieflogger_auto_migrate", true, Applies.AFTER_RESTART, Access.COMMAND,
                "When the GriefLogger mod is installed, copy its records without grieflogger_integration_enabled.",
                "Set false to run ItemGraph beside GriefLogger untouched.");
        define("general.grieflogger_database_path", "grieflogger_database_path", "database.db",
                Applies.AFTER_RESTART, Access.HIDDEN,
                "Path to the GriefLogger SQLite database. 'database.db' finds the file GriefLogger writes by itself.");

        define("ingestion.poll_interval_ms", "poll_interval_ms", ItemGraphOperationalSettings.DEFAULT_QUEUE_POLL_INTERVAL_MS,
                10, 5_000, Applies.AFTER_RESTART, Access.COMMAND,
                "Longest idle wait between two looks at the recording queue, in milliseconds.");
        define("ingestion.queue_frequency_ticks", "queue_frequency_ticks",
                ItemGraphOperationalSettings.DEFAULT_QUEUE_FREQUENCY_TICKS, 1, 100, Applies.AFTER_RESTART, Access.COMMAND,
                "Store queued records every this many server ticks.");
        define("ingestion.max_batch_size", "max_batch_size", ItemGraphOperationalSettings.DEFAULT_MAX_BATCH_SIZE,
                1, 1_000, Applies.AFTER_RESTART, Access.COMMAND,
                "Most records stored in one database step.");

        define("capture.enabled", "capture_enabled", true, Applies.AFTER_RESTART, Access.COMMAND,
                "Record new events at all. To leave out single kinds, see " + Store.RECORDING.fileName() + ".");
        define("capture.merge_automation_seconds", "merge_automation_seconds",
                ItemGraphOperationalSettings.DEFAULT_MERGE_AUTOMATION_SECONDS, 0, 3_600, Applies.AT_ONCE, Access.COMMAND,
                "Merge repeated hopper and pipe transfers of the same item at the same container over this many",
                "seconds into one record with the exact total. The first transfer is always stored at once.",
                "0 stores every single transfer, which can grow the database by gigabytes per day.");
        define("capture.ambient_events", "ambient_events", false, Applies.AT_ONCE, Access.COMMAND,
                "Also record every mob spawn and despawn, and fluids flowing into empty space. These move no",
                "items and can add hundreds of thousands of records per day.");

        define("storage.use_indexes", "use_indexes", true, Applies.AFTER_RESTART, Access.COMMAND,
                "Create extra database indexes, which make lookups faster.");
        define("storage.compact_unused_percent", "compact_unused_percent", 0, 0, 90, Applies.AFTER_RESTART, Access.COMMAND,
                "SQLite only: make the database file smaller while the server starts, once at least this percentage of it",
                "is unused. It delays that start, on large files by a minute or more. 0 does it only after /ig compact.");

        define("correlation.ground_bridge_max_seconds", "ground_bridge_max_seconds", DEFAULT_GROUND_BRIDGE_MAX_SECONDS,
                1, 86_400, Applies.AFTER_RESTART, Access.COMMAND,
                "Most seconds between a drop and a pickup for ItemGraph to consider them the same items.",
                "Dropped items disappear after 5 minutes, so a longer time mostly adds wrong candidates.",
                "It lowers the confidence of unclear matches and never makes a match more certain.");

        define("query.max_page_size", "max_page_size", ItemGraphOperationalSettings.DEFAULT_MAX_PAGE_SIZE, 1, 100,
                Applies.AT_ONCE, Access.COMMAND,
                "Most rows any ItemGraph query returns.");
        define("query.default_rows", "default_rows", QueryLimits.DEFAULT_LIMIT, 1, 100, Applies.AT_ONCE, Access.COMMAND,
                "Rows per answer when a command names no limit. query.max_page_size still caps it.");
        define("query.near_radius", "near_radius", 5, 1, 1_024, Applies.AT_ONCE, Access.COMMAND,
                "Blocks that /ig near searches around the player when no number is given.");

        define("operations.server_side_only", "server_side_only", true, Applies.AFTER_RESTART, Access.FILE,
                "ItemGraph works on the server only; false is rejected at startup.");
        define("operations.database_heartbeat_interval_ms", "database_heartbeat_interval_ms",
                ItemGraphOperationalSettings.DEFAULT_DATABASE_HEARTBEAT_INTERVAL_MS, 1_000, 3_600_000,
                Applies.AFTER_RESTART, Access.COMMAND,
                "Check a MySQL/MariaDB connection this often, in milliseconds.");

        define("retention.raw_evidence", "raw_evidence_retention", ItemGraphOperationalSettings.KEEP_FOREVER, NONE, NONE,
                Store.SERVER, Applies.AFTER_RESTART, Access.CONSOLE, ItemGraphOperationalSettings::validateRetention,
                "How long to keep evidence: 'indefinite' (nothing is ever deleted) or a number of days from 7 to 36500.",
                "With a number, older evidence is deleted once a day and cannot be recovered.",
                "By command only from the server console.");
        define("retention.old_records", "old_records", "delete", NONE, NONE, Store.SERVER, Applies.AT_ONCE, Access.CONSOLE,
                ItemGraphSettings::checkOldRecords,
                "What happens to evidence older than retention.raw_evidence: 'delete' removes it for good, 'archive' moves",
                "it into a file that /ig archive restore can bring back. By command only from the server console.");
        define("retention.archive_folder", "archive_folder", "", Applies.AFTER_RESTART, Access.FILE,
                "Folder for archive files. Empty uses the folder 'archives' beside the SQLite database,",
                "or itemgraph/archives with MySQL and MariaDB. Another disk or a backup folder works too.");
        define("retention.restored_hold_days", "restored_hold_days", 14, 1, 3_650, Applies.AT_ONCE, Access.COMMAND,
                "The daily cleanup leaves restored records alone for this many days, so an investigation can finish.");
        define("retention.purge_minimum_days", "purge_minimum_days", 30, 1,
                ItemGraphOperationalSettings.MAX_RETENTION_DAYS, Applies.AFTER_RESTART, Access.FILE,
                "Youngest records, in days, that a player may delete with /ig purge. The console may always use 1.",
                "It keeps a stolen operator account from wiping fresh evidence, so commands cannot change it.");

        connection("host", "127.0.0.1", "MySQL/MariaDB host.");
        connection("port", 3306, 1, 65_535, "MySQL/MariaDB port.");
        connection("name", "itemgraph", "MySQL/MariaDB database name.");
        connection("username", "itemgraph", "MySQL/MariaDB username.");
        connection("password", "", "MySQL/MariaDB password.");
        connection("ssl_mode", "disable", "MySQL/MariaDB TLS mode: disable, trust, verify-ca, or verify-full.");
        connection("connection_timeout_ms", 5_000, 250, 120_000,
                "Connection and socket timeout for MySQL/MariaDB, in milliseconds.");

        record("chat", "Chat messages.");
        record("commands", "Commands that players run, with everything they typed.");
        record("sessions", "Players joining and leaving.");
        record("blocks", "Blocks that players place, break and click.",
                "A broken container is always recorded, because its contents move.");
        record("entities", "Clicks on, hits against and kills of mobs, and thrown or shot projectiles.");
        record("world_changes", "Changes without a player: explosions, pistons, fire, fluids, endermen, falling blocks.");
        record("automation", "Items moved by hoppers, droppers, dispensers and pipes.",
                "Off, a trail ends where a machine takes the item.");
        record("crafting", "Crafting, smelting, trading, enchanting, brewing, anvils and generated loot.",
                "Off, a trail ends where an item is turned into another one.");
        record("item_contents", "What is inside shulker boxes, bundles and other items that carry items.",
                "Off, a trail ends where someone carries an item away inside a box.");

        exclude("items", RecordingRules::cleanIdOrTag, "Items to leave out of every record: ids, #tags, or patterns with *.",
                "Example: minecraft:cobblestone, #minecraft:planks, create:*");
        exclude("blocks", RecordingRules::cleanIdOrTag, "Blocks to leave out when they are placed, broken, clicked or changed.",
                "Example: minecraft:stone, #minecraft:leaves, *_carpet");
        exclude("entities", RecordingRules::cleanIdOrTag, "Mobs and other entities to leave out.",
                "Example: minecraft:zombie, #minecraft:skeletons");
        exclude("commands", RecordingRules::cleanCommand, "Commands to leave out, without the slash. For private ones such as login or msg.",
                "Example: login, register, msg");
        exclude("players", RecordingRules::cleanPlayer, "Players to leave out, by name or UUID. Meant for bots and test accounts.",
                "Example: FarmBot, fake_*");
        exclude("worlds", RecordingRules::cleanId, "Dimensions to leave out completely.",
                "Example: minecraft:the_end, mining:*");
    }

    private static final Map<String, Setting> BY_KEY =
            ALL.stream().collect(Collectors.toUnmodifiableMap(Setting::key, Function.identity()));

    private static final Map<String, Object> RUNNING = new ConcurrentHashMap<>();
    private static volatile SettingsStore store;

    static {
        useDefaults();
    }

    private ItemGraphSettings() {}

    public static List<Setting> all() {
        return List.copyOf(ALL);
    }

    /** Returns null for an unknown key. */
    public static Setting find(String key) {
        return BY_KEY.get(key.trim().toLowerCase(Locale.ROOT));
    }

    public static Setting get(String key) {
        Setting setting = BY_KEY.get(key);
        if (setting == null) throw new IllegalArgumentException("unknown ItemGraph setting " + key);
        return setting;
    }

    public static SettingsStore store() {
        return store;
    }

    /** The value this server run uses. A changed file or a restart setting can hold another one. */
    public static Object running(Setting setting) {
        return RUNNING.get(setting.key());
    }

    public static String text(String key) {
        return (String) running(get(key));
    }

    public static int number(String key) {
        return (Integer) running(get(key));
    }

    /**
     * Takes over the files at server start, before anything is recorded. The loader applies the settings that
     * need a restart itself.
     */
    public static void start(SettingsStore settingsStore) throws IOException {
        Map<String, Object> values = new java.util.HashMap<>();
        for (Setting setting : ALL) {
            // Logins and paths stay with the loader that opens the database.
            if (setting.access() != Access.HIDDEN) {
                values.put(setting.key(), setting.validate(settingsStore.read(setting)));
            }
        }
        RUNNING.putAll(values);
        store = settingsStore;
        QueryLimits.configureDefaultLimit(number("query.default_rows"));
        applyRecordingRules();
    }

    /** Back to the published defaults, without a file. */
    public static void useDefaults() {
        ALL.forEach(setting -> RUNNING.put(setting.key(), setting.defaultValue()));
        store = null;
    }

    /** Saves a value and, unless it needs a restart, applies it. */
    public static void change(Setting setting, Object value) throws IOException {
        Object valid = setting.validate(value);
        store.write(setting, valid);
        if (setting.applies() == Applies.AFTER_RESTART) {
            return;
        }
        RUNNING.put(setting.key(), valid);
        InternalObservationService recorder = InternalObservationService.getInstance();
        switch (setting.key()) {
            case "general.language" -> ItemGraphLanguage.setLocale((String) valid);
            case "capture.merge_automation_seconds" -> recorder.configureTransferMerging((Integer) valid);
            case "capture.ambient_events" -> recorder.configureAmbientEvents((Boolean) valid);
            case "query.max_page_size" -> QueryLimits.configureMaxPageSize((Integer) valid);
            case "query.default_rows" -> QueryLimits.configureDefaultLimit((Integer) valid);
            case "query.near_radius", "retention.old_records", "retention.restored_hold_days" -> { } // read when needed
            default -> applyRecordingRules();
        }
    }

    /** Also needed after a datapack reload, because tags can have other members then. */
    public static void applyRecordingRules() {
        InternalObservationService.getInstance().configureRecording(RecordingRules.of(RUNNING));
    }

    private static String checkOldRecords(String value) {
        String cleaned = value.trim().toLowerCase(Locale.ROOT);
        if (!cleaned.equals("delete") && !cleaned.equals("archive")) {
            throw new IllegalArgumentException("retention.old_records must be 'delete' or 'archive'");
        }
        return cleaned;
    }

    private static void define(String key, String fabricKey, Object defaultValue, int minimum, int maximum, Store file,
                               Applies applies, Access access, Function<String, String> check, String... description) {
        ALL.add(new Setting(key, fabricKey, file, defaultValue, minimum, maximum, applies, access, check,
                List.of(description)));
    }

    private static void define(String key, String fabricKey, Object defaultValue, Applies applies, Access access,
                               String... description) {
        define(key, fabricKey, defaultValue, NONE, NONE, Store.SERVER, applies, access, Function.identity(), description);
    }

    private static void define(String key, String fabricKey, int defaultValue, int minimum, int maximum, Applies applies,
                               Access access, String... description) {
        define(key, fabricKey, defaultValue, minimum, maximum, Store.SERVER, applies, access, Function.identity(),
                description);
    }

    private static void connection(String name, String defaultValue, String description) {
        define("general.database_" + name, "database_" + name, defaultValue, NONE, NONE, Store.DATABASE,
                Applies.AFTER_RESTART, Access.HIDDEN, Function.identity(), description);
    }

    private static void connection(String name, int defaultValue, int minimum, int maximum, String description) {
        define("general.database_" + name, "database_" + name, defaultValue, minimum, maximum, Store.DATABASE,
                Applies.AFTER_RESTART, Access.HIDDEN, Function.identity(), description);
    }

    private static void record(String name, String... description) {
        define("record." + name, "record_" + name, true, NONE, NONE, Store.RECORDING, Applies.AT_ONCE, Access.COMMAND,
                Function.identity(), description);
    }

    private static void exclude(String name, Function<String, String> check, String... description) {
        define("exclude." + name, "exclude_" + name, List.of(), NONE, NONE, Store.RECORDING, Applies.AT_ONCE,
                Access.COMMAND, check, description);
    }
}
