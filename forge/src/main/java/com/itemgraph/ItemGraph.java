package com.itemgraph;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.itemgraph.command.ItemGraphCommands;
import com.itemgraph.config.ItemGraphConfig;
import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.config.Setting;
import com.itemgraph.config.SafeConfigSpec;
import com.itemgraph.canon.ItemCanonicalizer;
import com.itemgraph.command.ItemGraphCommands;
import com.itemgraph.core.port.RuntimeInformationPort;
import com.itemgraph.correlation.CorrelationEngine;
import com.itemgraph.db.DatabaseManager;
import com.mojang.logging.LogUtils;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

@Mod(ItemGraph.MOD_ID)
public class ItemGraph {
    public static final String MOD_ID = "itemgraph";
    public static final Logger LOGGER = LogUtils.getLogger();

    // Forge 47 constructs mods through a no-argument constructor; the injected
    // (IEventBus, ModContainer) form only exists from Forge 47.3 on.
    public ItemGraph() {
        LOGGER.info("ItemGraph initializing...");
        ModContainer modContainer = ModLoadingContext.get().getActiveContainer();
        com.itemgraph.i18n.ItemGraphLanguage.setOverrideDirectory(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().resolve("itemgraph").resolve("lang"));
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, ItemGraphConfig.SAFE_SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, ItemGraphConfig.SAFE_CONNECTION_SPEC,
                ItemGraphConfig.CONNECTION_FILE);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, ItemGraphConfig.SAFE_RECORDING_SPEC,
                Setting.Store.RECORDING.fileName());
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();
        modEventBus.addListener((ModConfigEvent.Reloading event) -> onConfigChanged(event));
        modEventBus.addListener((ModConfigEvent.Unloading event) -> onConfigClosing(event));
        RuntimeInformationPort runtimeInformation = new RuntimeInformationPort() {
            @Override
            public String modVersion() {
                return modContainer.getModInfo().getVersion().toString();
            }

            @Override
            public boolean isModLoaded(String modId) {
                return net.minecraftforge.fml.ModList.get().isLoaded(modId);
            }
        };
        ItemGraphCommands.setRuntimeInformation(runtimeInformation);
        ForgeItemGraphPermissions.install();
        com.itemgraph.api.ItemGraphApiLifecycle.setRuntimeInformation(runtimeInformation);

        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        MinecraftForge.EVENT_BUS.addListener(this::onDatapackSync);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStarting);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopped);

        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.ItemEntityEventListener());
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.EntityLifecycleListener());
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.TransformationEventListener());
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.NativeAuditEventListener());
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.NativeItemActionEventListener());

        // Automated transfers (pipes and other IItemHandler callers) are observed by
        // ContainerCapabilityMixin, which wraps the handlers Forge gives vanilla containers.

        // Command-toggled inspector: cancels supported container clicks at HIGHEST
        // priority so the inspection request itself never creates a session watch.
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.command.InspectionListener());
        // Container session listener: binds PlayerContainerEvent open/close to
        // ContainerInteractionTracker watches so player-driven transfers are observed
        // as interval-bounded session net deltas (GUI clicks never traverse IItemHandler).
        MinecraftForge.EVENT_BUS.register(new com.itemgraph.listener.ContainerSessionListener());
    }

    /**
     * Uses the settings of a file that changed while the game runs. A client also gets this event with the
     * settings of a remote server, which have no file and are already in use.
     */
    private static void onConfigChanged(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() instanceof SafeConfigSpec spec
                && event.getConfig().getConfigData() instanceof CommentedFileConfig file) {
            spec.acceptChange(file);
        }
    }

    private static void onConfigClosing(ModConfigEvent.Unloading event) {
        if (event.getConfig().getSpec() instanceof SafeConfigSpec spec
                && event.getConfig().getConfigData() instanceof CommentedFileConfig file) {
            spec.acceptMissedChange(file);
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        ItemGraphCommands.register(event.getDispatcher());
    }

    private void onServerAboutToStart(ServerAboutToStartEvent event) {
        prepareCaptureStartup(event.getServer());
        // Open bounded intake before the server starts loading worlds. In
        // particular, world-generation events can arrive while JDBC setup is
        // still running in the later ServerStarting callback.
        com.itemgraph.ingest.InternalObservationService.getInstance().start();
    }

    private void prepareCaptureStartup(net.minecraft.server.MinecraftServer server) {
        ItemCanonicalizer.setRegistryAccess(server.registryAccess());
        var operationalSettings = ItemGraphConfig.operationalSettings();
        com.itemgraph.command.CommandHelp.initializeMessages();
        com.itemgraph.i18n.ItemGraphLanguage.setLocale(ItemGraphConfig.language());
        operationalSettings.apply();
        startSettings();
        CorrelationEngine.setDefaultWindowSeconds(ItemGraphConfig.GROUND_BRIDGE_MAX_SECONDS.get());
        DatabaseManager.getInstance().prepareSettings(databaseSettings(server));
    }

    private static void startSettings() {
        try {
            ItemGraphSettings.start(ItemGraphConfig.STORE);
        } catch (java.io.IOException unreadable) {
            throw new java.io.UncheckedIOException("Cannot read the ItemGraph settings", unreadable);
        }
    }

    /** The members of a tag in an exclude list can change with a datapack. */
    private void onDatapackSync(net.minecraftforge.event.OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) {
            ItemGraphSettings.applyRecordingRules();
        }
    }

    private static com.itemgraph.db.DatabaseSettings databaseSettings(net.minecraft.server.MinecraftServer server) {
        return ItemGraphConfig.databaseSettings().forServer(server.isDedicatedServer(),
                server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT));
    }

    private void onServerStarting(ServerStartingEvent event) {
        var databaseSettings = databaseSettings(event.getServer());
        boolean griefLoggerDetected = net.minecraftforge.fml.ModList.get().isLoaded("grieflogger");
        var migration = com.itemgraph.ingest.GriefLoggerMigration.decide(
                ItemGraphConfig.griefLoggerIntegrationEnabled(),
                ItemGraphConfig.griefLoggerAutoMigrate(),
                griefLoggerDetected,
                ItemGraphConfig.griefLoggerDatabasePathRaw(),
                net.minecraftforge.fml.loading.FMLPaths.GAMEDIR.get(),
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
        com.itemgraph.db.SqliteJdbc.initialize(
                net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().resolve("itemgraph").resolve("lib"));
        DatabaseManager.getInstance().initialize(databaseSettings);
        com.itemgraph.ingest.IngestionService.getInstance().setAdapter(
                new com.itemgraph.ingest.GriefLoggerAdapter(
                        migration.databasePath(), migration.enabled(), migration.autoDetected()));
        com.itemgraph.ingest.IngestionService.getInstance().start();
        com.itemgraph.api.ItemGraphApiLifecycle.start(event.getServer());
        if (migration.enabled()
                && java.nio.file.Files.isRegularFile(migration.databasePath())) {
            LOGGER.info("GriefLogger source found at {} — queuing read-only historical import; "
                    + "incremental sync follows on the ingestion worker", migration.databasePath());
            com.itemgraph.ingest.IngestionService.getInstance().requestNewHistoryImportAsync();
        }
        if (migration.liveMySql()) {
            LOGGER.warn("GriefLogger is configured with useMysql=true; its live rows are in MySQL, "
                    + "which ItemGraph cannot import. Only the stale on-disk SQLite file at {} is read.",
                    migration.databasePath());
        }
        LOGGER.info("GriefLogger source integration: {}", migration.enabled()
                ? migration.autoDetected()
                    ? "ENABLED (GriefLogger mod detected; read-only auto-migration from "
                        + migration.databasePath() + ")"
                    : "ENABLED (read-only migration sync/import)"
                : griefLoggerDetected
                    ? "DISABLED (GriefLogger present but auto-migration/integration is off in config)"
                    : "DISABLED by default; ItemGraph using native capture and owned storage");
    }

    private void onServerStopping(ServerStoppingEvent event) {
        ItemGraphCommands.clearPageSessions();
        com.itemgraph.api.ItemGraphApiLifecycle.stop(event.getServer());
        com.itemgraph.listener.MenuTransferTracker.closeAll();
        com.itemgraph.listener.ContainerInteractionTracker.getInstance().closeAllSessions();
        com.itemgraph.listener.EnderChestInteractionTracker.getInstance().closeAllSessions();
        com.itemgraph.command.InspectionService.getInstance().clear();
        // Wait for the importer to terminate before closing the database it writes to.
        com.itemgraph.ingest.IngestionService.getInstance().stop();
        // Stop the query worker before closing the database, so an in-flight /ig trace
        // cannot be reading through a connection that is about to disappear. Keep the
        // observation queue and database available through disconnect callbacks that
        // run during orderly server shutdown.
        com.itemgraph.command.QueryDispatcher.shutdown();
    }

    private void onServerStopped(ServerStoppedEvent event) {
        com.itemgraph.listener.ItemEntityEventListener.recordDropsStillInTheAir();
        com.itemgraph.ingest.InternalObservationService.getInstance().stop();
        DatabaseManager.getInstance().close();
    }
}
