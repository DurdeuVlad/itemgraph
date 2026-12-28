package com.itemgraph.command;

import com.itemgraph.config.ItemGraphOperationalSettings;
import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.db.DatabaseCompaction;
import com.itemgraph.db.DatabaseManager;
import com.itemgraph.db.DatabaseSettings;
import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.ingest.IngestionService;
import com.itemgraph.query.QueryFormatter;
import com.itemgraph.retention.EvidenceArchive;
import com.itemgraph.retention.EvidenceCleanup;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** {@code /ig archive} moves old evidence into files and back; {@code /ig compact} makes the database file smaller. */
final class ArchiveCommands {
    private static final int LISTED = 15;

    private ArchiveCommands() { }

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("archive").requires(source -> ItemGraphPermissions.canUse(source, ItemGraphPermissions.ARCHIVE))
                .executes(ctx -> list(ctx.getSource()))
                .then(Commands.literal("list").executes(ctx -> list(ctx.getSource())))
                .then(Commands.literal("restore")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests(ArchiveCommands::suggestNames)
                                .executes(ctx -> restore(ctx, false))
                                .then(Commands.literal("confirm").executes(ctx -> restore(ctx, true)))))
                .then(Commands.argument("days", IntegerArgumentType.integer(1, ItemGraphOperationalSettings.MAX_RETENTION_DAYS))
                        .executes(ctx -> archive(ctx, false))
                        .then(Commands.literal("confirm").executes(ctx -> archive(ctx, true))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> buildCompact() {
        return Commands.literal("compact").requires(source -> ItemGraphPermissions.canUse(source, ItemGraphPermissions.ARCHIVE))
                .executes(ctx -> compact(ctx.getSource()));
    }

    private static int archive(CommandContext<CommandSourceStack> ctx, boolean confirmed) {
        CommandSourceStack source = ctx.getSource();
        int days = IntegerArgumentType.getInteger(ctx, "days");
        int minimumDays = ItemGraphSettings.number("retention.purge_minimum_days");
        if (source.getEntity() != null && days < minimumDays) {
            return fail(source, say("archive.too_recent",
                    "[ItemGraph] In game, only records older than {0} days can be archived. Use the server console for newer ones.",
                    String.valueOf(minimumDays)));
        }
        long cutoffMs = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days);
        String cutoff = QueryFormatter.formatTime(cutoffMs);
        if (!confirmed) {
            return QueryDispatcher.dispatch(source, ItemGraphPermissions.ARCHIVE, "archive", conn ->
                    QueryDispatcher.QueryOutput.found(List.of(ItemGraphLanguage.text("archive.preview",
                            "[ItemGraph] {0} records are older than {1}. To move them into an archive file, run /ig archive {2} confirm.",
                            EvidenceCleanup.count(conn, cutoffMs), cutoff, String.valueOf(days)))));
        }
        String requestedBy = source.getTextName();
        return start(source, "archive requested by " + requestedBy,
                (archive, cleanup, keepGoing) -> archive.archive(Long.MIN_VALUE, cutoffMs, requestedBy, keepGoing),
                result -> {
                    if (!result.complete()) {
                        fail(source, say("archive.stopped", "[ItemGraph] The server stopped first. Nothing is lost: /ig archive shows the state."));
                    } else if (result.name() == null) {
                        source.sendSuccess(() -> say("archive.nothing", "[ItemGraph] No records are older than {0}.", cutoff), false);
                    } else {
                        source.sendSuccess(() -> say("archive.done",
                                "[ItemGraph] Moved {0} records older than {1} into archive {2} ({3}). To bring them back: /ig archive restore {2}",
                                result.records(), cutoff, result.name(), size(result.bytes())), true);
                    }
                },
                say("archive.queued", "[ItemGraph] Moving records older than {0} into an archive file in the background.", cutoff));
    }

    private static int restore(CommandContext<CommandSourceStack> ctx, boolean confirmed) {
        CommandSourceStack source = ctx.getSource();
        String name = StringArgumentType.getString(ctx, "name");
        if (!confirmed) {
            return ArchiveCommands.<EvidenceArchive.Check>start(source, "check of archive " + name,
                    (archive, cleanup, keepGoing) -> archive.check(name),
                    check -> source.sendSuccess(() -> check.missing() == 0
                            ? say("archive.all_here", "[ItemGraph] Archive {0} is intact. All of its {1} records are in the database.",
                                    name, check.records())
                            : say("archive.restore_preview",
                                    "[ItemGraph] Archive {0} is intact. {1} of its {2} records are not in the database. To bring them back, run /ig archive restore {0} confirm.",
                                    name, check.missing(), check.records()), false),
                    say("archive.checking", "[ItemGraph] Checking archive {0} in the background.", name));
        }
        String requestedBy = source.getTextName();
        return ArchiveCommands.<EvidenceArchive.Result>start(source, "restore of archive " + name + " requested by " + requestedBy,
                (archive, cleanup, keepGoing) -> archive.restore(name, requestedBy, keepGoing),
                result -> {
                    if (!result.complete()) {
                        fail(source, say("archive.restore_stopped", "[ItemGraph] The server stopped first. The next start goes on."));
                        return;
                    }
                    source.sendSuccess(() -> say("archive.restored",
                            "[ItemGraph] Restored {0} records from archive {1}. The daily cleanup leaves them alone for {2} days. The file stays.",
                            result.records(), name, String.valueOf(ItemGraphSettings.number("retention.restored_hold_days"))), true);
                },
                say("archive.restoring", "[ItemGraph] Restoring archive {0} in the background.", name));
    }

    private static <T> int start(CommandSourceStack source, String description, IngestionService.RetentionJob<T> job,
                                 Consumer<T> whenDone, Component started) {
        var server = source.getServer();
        boolean queued = IngestionService.getInstance().requestRetentionJob(description, job, (T result, Throwable failure) ->
                server.execute(() -> {
                    if (failure == null) {
                        whenDone.accept(result);
                    } else {
                        fail(source, say("archive.failed", "[ItemGraph] Not done: {0}. Details are in the server log.",
                                reason(failure)));
                    }
                }));
        if (!queued) {
            return fail(source, say("archive.not_queued",
                    "[ItemGraph] Not started: another cleanup or archive is still running, or ItemGraph is stopped."));
        }
        source.sendSuccess(() -> started, true);
        return 1;
    }

    /** Own messages are safe to show; those of a driver or the system can hold paths and hosts. */
    private static String reason(Throwable failure) {
        boolean own = failure instanceof EvidenceArchive.ArchiveConflict
                || failure.getClass() == IOException.class && failure.getMessage() != null;
        return own ? failure.getMessage() : ItemGraphLanguage.text("archive.unknown_reason", "the file or the database cannot be used");
    }

    private static int list(CommandSourceStack source) {
        EvidenceArchive archive = IngestionService.getInstance().archive();
        return QueryDispatcher.dispatch(source, ItemGraphPermissions.ARCHIVE, "archive list", conn -> {
            List<EvidenceArchive.Entry> entries = EvidenceArchive.list(conn);
            List<String> files = archive.fileNames();
            Set<String> known = new HashSet<>();
            List<String> lines = new ArrayList<>();
            for (EvidenceArchive.Entry entry : entries) {
                known.add(entry.name());
                if (lines.size() >= LISTED) continue;
                lines.add("  " + entry.name() + ": " + ItemGraphLanguage.text("archive.row", "{0} records before {1}, {2}, by {3}: {4}",
                        entry.records(), QueryFormatter.formatTime(entry.cutoffMs()), size(entry.bytes()), entry.requestedBy(),
                        files.contains(entry.name()) || entry.state() == EvidenceArchive.State.WRITING ? state(entry.state())
                                : ItemGraphLanguage.text("archive.file_missing", "THE FILE IS MISSING")));
            }
            for (String file : files) {
                if (known.contains(file) || lines.size() >= LISTED) continue;
                lines.add("  " + file + ": " + ItemGraphLanguage.text("archive.unknown_file", "a file this database does not know"));
            }
            lines.add(0, lines.isEmpty()
                    ? ItemGraphLanguage.text("archive.none", "[ItemGraph] There are no archives. /ig archive <days> moves old records into a file.")
                    : ItemGraphLanguage.text("archive.header", "[ItemGraph] {0} archives, newest first:",
                            entries.size() + files.stream().filter(file -> !known.contains(file)).count()));
            return QueryDispatcher.QueryOutput.found(lines);
        });
    }

    private static String state(EvidenceArchive.State state) {
        return switch (state) {
            case WRITING -> ItemGraphLanguage.text("archive.state.writing", "being written");
            case MOVING -> ItemGraphLanguage.text("archive.state.moving", "records are being moved out of the database");
            case ARCHIVED -> ItemGraphLanguage.text("archive.state.archived", "only in the file");
            case RESTORING -> ItemGraphLanguage.text("archive.state.restoring", "being restored");
            case RESTORED -> ItemGraphLanguage.text("archive.state.restored", "restored into the database");
        };
    }

    private static int compact(CommandSourceStack source) {
        DatabaseManager database = DatabaseManager.getInstance();
        DatabaseSettings settings = database.getSettings();
        if (settings != null && settings.isNetworkBackend()) {
            return fail(source, say("compact.network",
                    "[ItemGraph] MySQL and MariaDB reuse freed space themselves. Only their own OPTIMIZE TABLE gives it back to the disk."));
        }
        String requestedBy = source.getTextName();
        return ArchiveCommands.<DatabaseCompaction.Space>start(source, "compaction request", (archive, cleanup, keepGoing) -> {
            Connection connection = database.getConnection();
            DatabaseCompaction.request(connection, requestedBy);
            synchronized (connection) {
                return DatabaseCompaction.space(connection, settings);
            }
        }, space -> source.sendSuccess(() -> say("compact.requested",
                "[ItemGraph] The next server start makes the database file smaller. It has {0}, of which {1} are unused. The server is down a little longer that time.",
                size(space.fileBytes()), size(space.unusedBytes())), true),
                say("compact.looking", "[ItemGraph] Looking at the database file."));
    }

    /** One line of {@code /ig status full}. */
    static String storageLine(Connection connection, DatabaseSettings settings) throws SQLException {
        DatabaseCompaction.Space space = DatabaseCompaction.space(connection, settings);
        String activity = EvidenceArchive.activity();
        return "[ItemGraph] DIAGNOSTIC storage: archives=" + EvidenceArchive.list(connection).size()
                + " now=" + (activity.isEmpty() ? "idle" : "\"" + activity + "\"")
                + (space == null ? "" : " fileBytes=" + space.fileBytes() + " unusedBytes=" + space.unusedBytes()
                + " walBytes=" + space.logBytes() + " compactAtNextStart=" + DatabaseCompaction.isRequested(connection));
    }

    private static CompletableFuture<Suggestions> suggestNames(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(IngestionService.getInstance().archive().fileNames(), builder);
    }

    private static String size(long bytes) {
        return bytes < 1_048_576 ? Math.max(1, bytes / 1024) + " KB" : DatabaseCompaction.megabytes(bytes) + " MB";
    }

    private static int fail(CommandSourceStack source, Component message) {
        source.sendFailure(message);
        return 0;
    }

    private static Component say(String key, String english, Object... arguments) {
        return Component.literal(ItemGraphLanguage.text(key, english, arguments));
    }
}
