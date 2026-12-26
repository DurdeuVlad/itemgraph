package com.itemgraph.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ItemGraphConfigTest {

    @Test
    void languageAcceptsOnlyTheSupportedServerSideLocales() {
        com.itemgraph.i18n.ItemGraphLanguage.validateCatalogs();
        assertEquals("nl_nl", com.itemgraph.i18n.ItemGraphLanguage.validateLocale(" NL_NL "));
        assertEquals("zh_tw", com.itemgraph.i18n.ItemGraphLanguage.validateLocale("zh_tw"));
        assertEquals("en_us", com.itemgraph.i18n.ItemGraphLanguage.validateLocale("en_us"));
        IllegalArgumentException invalid = assertThrows(IllegalArgumentException.class,
                () -> com.itemgraph.i18n.ItemGraphLanguage.validateLocale("zh_cn"));
        assertTrue(invalid.getMessage().contains("general.language"));
        assertTrue(invalid.getMessage().contains("en_us, nl_nl, zh_tw"));
    }

    @Test
    void messageCatalogUsesPerKeyEnglishFallbackAndPreservesEvidencePlaceholders() {
        com.itemgraph.command.CommandHelp.initializeMessages();
        com.itemgraph.i18n.ItemGraphLanguage.validateCatalogs();
        assertTrue(com.itemgraph.i18n.ItemGraphLanguage.keyFallbackInventory("nl_nl").isEmpty());
        assertTrue(com.itemgraph.i18n.ItemGraphLanguage.keyFallbackInventory("zh_tw").isEmpty());
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("nl_nl");
        assertEquals("[ItemGraph] Je hebt geen toestemming om dit ItemGraph-commando te gebruiken.",
                com.itemgraph.i18n.ItemGraphLanguage.text("permission.denied",
                        "[ItemGraph] You do not have permission to use this ItemGraph command."));
        assertEquals("evidence#81 itemgraph:diamond 2026-10-05 12:34:56 UTC 4x OBSERVED",
                com.itemgraph.i18n.ItemGraphLanguage.text("missing.audit.key",
                        "evidence#{0} {1} {2} {3}x {4}", 81, "itemgraph:diamond",
                        "2026-10-05 12:34:56 UTC", 4, "OBSERVED"));
        assertEquals("Admin's {topic} item{raw}'s",
                com.itemgraph.i18n.ItemGraphLanguage.text("missing.brace.apostrophe.key",
                        "Admin's {topic} {0}", "item{raw}'s"));
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("zh_tw");
        assertEquals("evidence#81 itemgraph:diamond 2026-10-05 12:34:56 UTC 4x OBSERVED",
                com.itemgraph.i18n.ItemGraphLanguage.text("missing.audit.key",
                        "evidence#{0} {1} {2} {3}x {4}", 81, "itemgraph:diamond",
                        "2026-10-05 12:34:56 UTC", 4, "OBSERVED"));
        com.itemgraph.i18n.ItemGraphLanguage.setLocale("en_us");
    }

    @Test
    void testDefaultValues() {
        assertEquals("itemgraph/itemgraph.db", ItemGraphConfig.DATABASE_PATH.getDefault());
        assertEquals("sqlite", ItemGraphConfig.DATABASE_BACKEND.getDefault());
        assertEquals(3306, ItemGraphConfig.DATABASE_PORT.getDefault());
        assertEquals("itemgraph", ItemGraphConfig.DATABASE_NAME.getDefault());
        assertEquals("itemgraph", ItemGraphConfig.DATABASE_USERNAME.getDefault());
        assertEquals(5_000, ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS.getDefault());
        assertEquals(Boolean.TRUE, ItemGraphConfig.USE_INDEXES.getDefault());
        assertEquals("disable", ItemGraphConfig.DATABASE_SSL_MODE.getDefault());
        assertEquals(Boolean.FALSE, ItemGraphConfig.GRIEFLOGGER_INTEGRATION_ENABLED.getDefault());
        assertEquals("database.db", ItemGraphConfig.GRIEFLOGGER_DATABASE_PATH.getDefault());
        assertEquals(300, ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS.getDefault());
        assertEquals(100, ItemGraphConfig.MAX_PAGE_SIZE.getDefault());
        assertEquals(Boolean.TRUE, ItemGraphConfig.SERVER_SIDE_ONLY.getDefault());
        assertEquals("indefinite", ItemGraphConfig.RAW_EVIDENCE_RETENTION.getDefault());
        assertEquals(250, ItemGraphConfig.QUEUE_POLL_INTERVAL_MS.getDefault());
        assertEquals(20, ItemGraphConfig.QUEUE_FREQUENCY_TICKS.getDefault());
        assertEquals(100, ItemGraphConfig.MAX_BATCH_SIZE.getDefault());
        assertEquals(Boolean.TRUE, ItemGraphConfig.CAPTURE_ENABLED.getDefault());
        assertEquals(300, ItemGraphSettings.DEFAULT_GROUND_BRIDGE_MAX_SECONDS);
    }

    @Test
    void testConfigPaths() {
        assertEquals(List.of("general", "database_path"), ItemGraphConfig.DATABASE_PATH.getPath());
        assertEquals(List.of("general", "database_backend"), ItemGraphConfig.DATABASE_BACKEND.getPath());
        assertEquals(List.of("general", "database_connection_timeout_ms"), ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS.getPath());
        assertEquals(List.of("storage", "use_indexes"), ItemGraphConfig.USE_INDEXES.getPath());
        assertEquals(List.of("general", "grieflogger_integration_enabled"),
                ItemGraphConfig.GRIEFLOGGER_INTEGRATION_ENABLED.getPath());
        assertEquals(List.of("general", "grieflogger_auto_migrate"),
                ItemGraphConfig.GRIEFLOGGER_AUTO_MIGRATE.getPath());
        assertEquals(List.of("general", "grieflogger_database_path"), ItemGraphConfig.GRIEFLOGGER_DATABASE_PATH.getPath());
        assertEquals(List.of("correlation", "ground_bridge_max_seconds"), ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS.getPath());
        assertEquals(List.of("query", "max_page_size"), ItemGraphConfig.MAX_PAGE_SIZE.getPath());
        assertEquals(List.of("operations", "server_side_only"), ItemGraphConfig.SERVER_SIDE_ONLY.getPath());
        assertEquals(List.of("retention", "raw_evidence"), ItemGraphConfig.RAW_EVIDENCE_RETENTION.getPath());
        assertEquals(List.of("ingestion", "poll_interval_ms"), ItemGraphConfig.QUEUE_POLL_INTERVAL_MS.getPath());
        assertEquals(List.of("ingestion", "queue_frequency_ticks"), ItemGraphConfig.QUEUE_FREQUENCY_TICKS.getPath());
        assertEquals(List.of("ingestion", "max_batch_size"), ItemGraphConfig.MAX_BATCH_SIZE.getPath());
        assertEquals(List.of("capture", "enabled"), ItemGraphConfig.CAPTURE_ENABLED.getPath());
    }

    @Test
    void testGroundBridgeMaxSecondsRangeValidation() {
        var spec = specOf(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS);

        // Valid values
        assertTrue(spec.test(300), "Default 300s must be valid");
        assertTrue(spec.test(1), "Lower bound 1s must be valid");
        assertTrue(spec.test(86_400), "Upper bound 86400s (24h) must be valid");

        // Invalid values
        assertRejectedValue(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, 0, "correlation.ground_bridge_max_seconds");
        assertRejectedValue(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, -10, "correlation.ground_bridge_max_seconds");
        assertRejectedValue(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, 86_401, "correlation.ground_bridge_max_seconds");
    }

    @Test
    void rejectsOutOfRangeIntegersBeforeForgeCanNormalizeThem() {
        assertAcceptedRange(ItemGraphConfig.DATABASE_PORT, 1, 65_535);
        assertAcceptedRange(ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS, 250, 120_000);
        assertAcceptedRange(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, 1, 86_400);
        assertAcceptedRange(ItemGraphConfig.MAX_PAGE_SIZE, 1, 100);
        assertAcceptedRange(ItemGraphConfig.QUEUE_POLL_INTERVAL_MS, 10, 5_000);
        assertAcceptedRange(ItemGraphConfig.QUEUE_FREQUENCY_TICKS, 1, 100);
        assertAcceptedRange(ItemGraphConfig.MAX_BATCH_SIZE, 1, 1_000);
        assertAcceptedRange(ItemGraphConfig.DATABASE_HEARTBEAT_INTERVAL_MS, 1_000, 3_600_000);

        assertRejectedValue(ItemGraphConfig.DATABASE_PORT, 0, "general.database_port");
        assertRejectedValue(ItemGraphConfig.DATABASE_PORT, 65_536, "general.database_port");
        assertRejectedValue(ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS, 249, "general.database_connection_timeout_ms");
        assertRejectedValue(ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS, 120_001, "general.database_connection_timeout_ms");
        assertRejectedValue(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, 0, "correlation.ground_bridge_max_seconds");
        assertRejectedValue(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, 86_401, "correlation.ground_bridge_max_seconds");
        assertRejectedValue(ItemGraphConfig.MAX_PAGE_SIZE, 0, "query.max_page_size");
        assertRejectedValue(ItemGraphConfig.MAX_PAGE_SIZE, 101, "query.max_page_size");
        assertRejectedValue(ItemGraphConfig.QUEUE_POLL_INTERVAL_MS, 9, "ingestion.poll_interval_ms");
        assertRejectedValue(ItemGraphConfig.QUEUE_POLL_INTERVAL_MS, 5_001, "ingestion.poll_interval_ms");
        assertRejectedValue(ItemGraphConfig.QUEUE_FREQUENCY_TICKS, 0, "ingestion.queue_frequency_ticks");
        assertRejectedValue(ItemGraphConfig.QUEUE_FREQUENCY_TICKS, 101, "ingestion.queue_frequency_ticks");
        assertRejectedValue(ItemGraphConfig.MAX_BATCH_SIZE, 0, "ingestion.max_batch_size");
        assertRejectedValue(ItemGraphConfig.MAX_BATCH_SIZE, 1_001, "ingestion.max_batch_size");
        assertRejectedValue(ItemGraphConfig.DATABASE_HEARTBEAT_INTERVAL_MS, 999, "operations.database_heartbeat_interval_ms");
        assertRejectedValue(ItemGraphConfig.DATABASE_HEARTBEAT_INTERVAL_MS, 3_600_001,
                "operations.database_heartbeat_interval_ms");
    }

    @Test
    void malformedConfigTypesFailWithTheExactKeyInsteadOfFallingBackToDefaults() {
        assertRejectedValue(ItemGraphConfig.MAX_PAGE_SIZE, "twenty-five", "query.max_page_size");
        assertRejectedValue(ItemGraphConfig.CAPTURE_ENABLED, "enabled", "capture.enabled");
        assertRejectedValue(ItemGraphConfig.USE_INDEXES, "enabled", "storage.use_indexes");
        assertRejectedValue(ItemGraphConfig.SERVER_SIDE_ONLY, "true", "operations.server_side_only");
        assertRejectedValue(ItemGraphConfig.DATABASE_BACKEND, 42, "general.database_backend");
    }

    @Test
    void rejectsBlankDatabasePathBeforeResolvingItToTheGameDirectory() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.resolveDatabasePath("  "));
        assertEquals("general.database_path must not be blank", error.getMessage());
    }

    @Test
    void rejectsBlankGriefLoggerDatabasePathBeforeDatabaseInitialization() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.resolveGriefLoggerDatabasePath("\t"));
        assertEquals("general.grieflogger_database_path must not be blank", error.getMessage());
    }

    @Test
    void blankLegacyPathIsIgnoredInNativeOnlyModeButRejectedWhenOptedIn() {
        assertEquals(DatabaseManager.resolvePath("database.db"),
                ItemGraphConfig.resolveGriefLoggerDatabasePath("  ", false));
        assertEquals(DatabaseManager.resolvePath("database.db"),
                ItemGraphConfig.resolveGriefLoggerDatabasePath("\u0000-invalid-path", false));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.resolveGriefLoggerDatabasePath("  ", true));
        assertEquals("general.grieflogger_database_path must not be blank", error.getMessage());
    }

    @Test
    void networkDatabaseValidationNamesTheInvalidConfigKeyWithoutExposingCredentials() {
        assertNetworkDatabaseError("general.database_host must not be blank",
                "", 3306, "itemgraph", "itemgraph", "secret", "disable");
        assertNetworkDatabaseError("general.database_name must not be blank",
                "localhost", 3306, " ", "itemgraph", "secret", "disable");
        assertNetworkDatabaseError("general.database_username must not be blank",
                "localhost", 3306, "itemgraph", "", "secret", "disable");
        assertNetworkDatabaseError("general.database_ssl_mode must be disable, trust, verify-ca, or verify-full",
                "localhost", 3306, "itemgraph", "itemgraph", "secret", "invalid");

        IllegalArgumentException portError = assertThrows(IllegalArgumentException.class,
                () -> DatabaseSettings.mysqlMariaDb("localhost", 0, "itemgraph", "itemgraph", "secret",
                        5_000, true, "disable"));
        assertEquals("general.database_port must be in [1,65535]", portError.getMessage());

        IllegalArgumentException timeoutError = assertThrows(IllegalArgumentException.class,
                () -> DatabaseSettings.mysqlMariaDb("localhost", 3306, "itemgraph", "itemgraph", "secret",
                        249, true, "disable"));
        assertEquals("general.database_connection_timeout_ms must be in [250,120000] ms",
                timeoutError.getMessage());

        DatabaseSettings settings = DatabaseSettings.mysqlMariaDb("localhost", 3306, "itemgraph", "itemgraph",
                "secret", 5_000, true, "disable");
        assertFalse(settings.toString().contains("secret"), "database settings must redact passwords from toString");
        assertTrue(settings.toString().contains("password=<redacted>"));
    }

    private static void assertNetworkDatabaseError(String expectedMessage, String host, int port,
            String database, String username, String password, String sslMode) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> DatabaseSettings.mysqlMariaDb(host, port, database, username, password,
                        5_000, true, sslMode));
        assertEquals(expectedMessage, error.getMessage());
        assertFalse(error.getMessage().contains(password), "validation errors must not expose the password");
    }

    @Test
    void configValuesRetainForgeTypeMetadata() {
        assertConfigType(String.class, ItemGraphConfig.DATABASE_PATH, ItemGraphConfig.DATABASE_BACKEND,
                ItemGraphConfig.DATABASE_HOST, ItemGraphConfig.DATABASE_NAME, ItemGraphConfig.DATABASE_USERNAME,
                ItemGraphConfig.DATABASE_PASSWORD, ItemGraphConfig.DATABASE_SSL_MODE,
                ItemGraphConfig.GRIEFLOGGER_DATABASE_PATH, ItemGraphConfig.RAW_EVIDENCE_RETENTION);
        assertConfigType(Integer.class, ItemGraphConfig.DATABASE_PORT, ItemGraphConfig.DATABASE_CONNECTION_TIMEOUT_MS,
                ItemGraphConfig.QUEUE_POLL_INTERVAL_MS, ItemGraphConfig.MAX_BATCH_SIZE,
                ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS, ItemGraphConfig.MAX_PAGE_SIZE,
                ItemGraphConfig.DATABASE_HEARTBEAT_INTERVAL_MS);
        assertConfigType(Boolean.class, ItemGraphConfig.USE_INDEXES,
                ItemGraphConfig.CAPTURE_ENABLED, ItemGraphConfig.SERVER_SIDE_ONLY,
                ItemGraphConfig.GRIEFLOGGER_INTEGRATION_ENABLED);
    }

    private static void assertConfigType(Class<?> expected, ForgeConfigSpec.ConfigValue<?>... configValues) {
        for (ForgeConfigSpec.ConfigValue<?> configValue : configValues) {
            assertEquals(expected, specOf(configValue).getClazz(), String.join(".", configValue.getPath()));
        }
    }

    @Test
    void testSpecNotNullAndNotEmpty() {
        assertNotNull(ItemGraphConfig.SPEC);
        assertFalse(ItemGraphConfig.SPEC.isEmpty());
    }

    @Test
    void testNightConfigValidationAndCorrection() {
        CommentedConfig config = CommentedConfig.inMemory();

        // An empty config is not yet correct according to the spec
        assertFalse(ItemGraphConfig.SPEC.isCorrect(config), "Empty config should not be considered correct");

        // correct() should populate all defaults from the spec
        ItemGraphConfig.SPEC.correct(config);
        assertTrue(ItemGraphConfig.SPEC.isCorrect(config), "Config populated by correct() must be correct");
        assertEquals("itemgraph/itemgraph.db", config.get(List.of("general", "database_path")));
        assertEquals("en_us", config.get(List.of("general", "language")));
        assertEquals("database.db", config.get(List.of("general", "grieflogger_database_path")));
        assertEquals(Boolean.FALSE, config.get(List.of("general", "grieflogger_integration_enabled")));
        assertEquals(Boolean.TRUE, config.get(List.of("general", "grieflogger_auto_migrate")));
        assertEquals(300, config.getInt(List.of("correlation", "ground_bridge_max_seconds")));
        assertEquals(100, config.getInt(List.of("query", "max_page_size")));
        assertEquals(Boolean.TRUE, config.get(List.of("operations", "server_side_only")));
        assertEquals("indefinite", config.get(List.of("retention", "raw_evidence")));
        assertEquals(250, config.getInt(List.of("ingestion", "poll_interval_ms")));
        assertEquals(100, config.getInt(List.of("ingestion", "max_batch_size")));
        assertEquals(Boolean.TRUE, config.get(List.of("capture", "enabled")));

        // A client reads the settings of the server it joins, which can use a language of its own.
        config.set(List.of("general", "language"), "fr_fr");
        assertTrue(ItemGraphConfig.SPEC.isCorrect(config));
        config.set(List.of("general", "language"), "no language");
        IllegalArgumentException languageError = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.SPEC.correct(config));
        assertTrue(languageError.getMessage().contains("general.language"));
        assertTrue(languageError.getMessage().contains("en_us, nl_nl, zh_tw"));
        config.set(List.of("general", "language"), "en_us");

        // Setting a valid custom value preserves correctness
        config.set(List.of("correlation", "ground_bridge_max_seconds"), 600);
        assertTrue(ItemGraphConfig.SPEC.isCorrect(config), "Custom in-range value must be correct");

        // Invalid ranges fail before ForgeConfigSpec can normalize them to a bound/default.
        config.set(List.of("correlation", "ground_bridge_max_seconds"), -999);
        IllegalArgumentException underflow = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.SPEC.correct(config));
        assertTrue(underflow.getMessage().contains("correlation.ground_bridge_max_seconds"));
        assertEquals(-999, config.getInt(List.of("correlation", "ground_bridge_max_seconds")),
                "Invalid values must be preserved for the startup validator to reject");

        // Overflow must be rejected too, without replacing the operator's invalid value.
        config.set(List.of("correlation", "ground_bridge_max_seconds"), 100_000);
        IllegalArgumentException overflow = assertThrows(IllegalArgumentException.class,
                () -> ItemGraphConfig.SPEC.correct(config));
        assertTrue(overflow.getMessage().contains("correlation.ground_bridge_max_seconds"));
        assertEquals(100_000, config.getInt(List.of("correlation", "ground_bridge_max_seconds")));
    }

    @Test
    void theServerConfigHoldsNoConnectionDetailsByDefault() {
        CommentedConfig server = CommentedConfig.inMemory();
        ItemGraphConfig.SPEC.correct(server);
        for (String key : List.of("host", "name", "username", "password", "ssl_mode")) {
            assertEquals("", server.get(List.of("general", "database_" + key)), key);
        }
        assertEquals(0, server.getInt(List.of("general", "database_port")));
        assertEquals(0, server.getInt(List.of("general", "database_connection_timeout_ms")));

        // Every connection key of the new file has an emptied counterpart that catches old settings.
        CommentedConfig connection = CommentedConfig.inMemory();
        ItemGraphConfig.CONNECTION_SPEC.correct(connection);
        CommentedConfig keys = connection.get("general");
        assertEquals(keys.valueMap().keySet(), ItemGraphConfig.MOVED_KEYS.keySet());
        server.set(List.of("general", "database_port"), 65_536);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ItemGraphConfig.SPEC.correct(server))
                .getMessage().contains("general.database_port"));
    }

    private static void assertRejectedValue(ForgeConfigSpec.ConfigValue<?> configValue, Object value, String key) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> specOf(configValue).test(value), key + " must reject " + value);
        assertTrue(error.getMessage().contains(key), key + " error should identify the full config key");
    }

    private static void assertAcceptedRange(ForgeConfigSpec.ConfigValue<Integer> configValue, int minimum, int maximum) {
        assertTrue(specOf(configValue).test(minimum), String.join(".", configValue.getPath()) + " minimum");
        assertTrue(specOf(configValue).test(maximum), String.join(".", configValue.getPath()) + " maximum");
    }

    /** Forge 1.20.1 keeps the value specs on the config spec, not on the values. */
    private static ForgeConfigSpec.ValueSpec specOf(ForgeConfigSpec.ConfigValue<?> configValue) {
        ForgeConfigSpec.ValueSpec spec = ItemGraphConfig.CONNECTION_SPEC.get(configValue.getPath());
        return spec != null ? spec : ItemGraphConfig.SPEC.get(configValue.getPath());
    }
}
