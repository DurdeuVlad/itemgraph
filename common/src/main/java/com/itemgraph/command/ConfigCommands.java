package com.itemgraph.command;

import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.config.Setting;
import com.itemgraph.config.Setting.Access;
import com.itemgraph.config.Setting.Applies;
import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.ingest.IngestionService;
import com.itemgraph.query.QueryFormatter;
import com.itemgraph.recording.RecordingHistory;
import com.itemgraph.recording.RecordingRules;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** {@code /ig config}: shows and changes the settings that are otherwise in the config files. */
final class ConfigCommands {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigCommands.class);
    private static final int HISTORY_ROWS = 20;

    private ConfigCommands() {}

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("config")
                .requires(source -> ItemGraphPermissions.canUse(source, ItemGraphPermissions.CONFIG))
                .executes(ctx -> list(ctx.getSource()))
                .then(Commands.literal("get").then(key(setting -> setting.access() != Access.HIDDEN)
                        .executes(ConfigCommands::get)))
                .then(Commands.literal("set").then(key(ConfigCommands::isChangeable)
                        .then(Commands.argument("value", StringArgumentType.greedyString())
                                .suggests(ConfigCommands::suggestValues)
                                .executes(ConfigCommands::set))))
                .then(Commands.literal("reset").then(key(ConfigCommands::isChangeable)
                        .executes(ConfigCommands::reset)))
                .then(Commands.literal("add").then(key(Setting::isList)
                        .then(Commands.argument("entry", StringArgumentType.greedyString())
                                .suggests(ConfigCommands::suggestNewEntries)
                                .executes(ctx -> changeEntry(ctx, true)))))
                .then(Commands.literal("remove").then(key(Setting::isList)
                        .then(Commands.argument("entry", StringArgumentType.greedyString())
                                .suggests(ConfigCommands::suggestOwnEntries)
                                .executes(ctx -> changeEntry(ctx, false)))))
                .then(Commands.literal("history").executes(ctx -> history(ctx.getSource())));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> key(Predicate<Setting> offered) {
        return Commands.argument("key", StringArgumentType.word()).suggests((ctx, builder) ->
                SharedSuggestionProvider.suggest(
                        ItemGraphSettings.all().stream().filter(offered).map(Setting::key), builder));
    }

    private static boolean isChangeable(Setting setting) {
        return setting.access() == Access.COMMAND || setting.access() == Access.CONSOLE;
    }

    /** One line per section. Players can hover a setting for its description and click it to change it. */
    private static int list(CommandSourceStack source) {
        reply(source, say("config.header", "[ItemGraph] Settings; changed ones show their default. Details: /ig config get <key>"));
        MutableComponent line = null;
        String section = null;
        try {
            for (Setting setting : ItemGraphSettings.all()) {
                if (setting.access() == Access.HIDDEN) continue;
                if (!setting.section().equals(section)) {
                    if (line != null) reply(source, line);
                    section = setting.section();
                    line = Component.literal(section + ": ").withStyle(ChatFormatting.GOLD);
                } else {
                    line.append(Component.literal(", ").withStyle(ChatFormatting.GRAY));
                }
                line.append(entry(setting));
            }
        } catch (IOException unreadable) {
            return unreadable(source, unreadable);
        }
        reply(source, line);
        return 1;
    }

    private static Component entry(Setting setting) throws IOException {
        Object value = ItemGraphSettings.store().read(setting);
        boolean changed = !value.equals(setting.defaultValue());
        String text = setting.name() + "=" + shown(setting, value);
        if (changed && !setting.isList()) {
            text += " " + ItemGraphLanguage.text("config.default_is", "(default {0})", shown(setting, setting.defaultValue()));
        }
        if (!value.equals(ItemGraphSettings.running(setting))) {
            text += " " + ItemGraphLanguage.text("config.waiting", "(after a restart)");
        }
        String command = !isChangeable(setting) ? "/ig config get " + setting.key()
                : (setting.isList() ? "/ig config add " : "/ig config set ") + setting.key() + " ";
        return Component.literal(text).withStyle(style -> style
                .withColor(changed ? ChatFormatting.YELLOW : ChatFormatting.WHITE)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(
                        setting.key() + "\n" + String.join("\n", setting.comment()))))
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command)));
    }

    private static String shown(Setting setting, Object value) {
        return value instanceof List<?> entries && entries.isEmpty()
                ? ItemGraphLanguage.text("config.nothing", "nothing") : setting.format(value);
    }

    private static int get(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        Setting setting = setting(ctx);
        if (setting == null) return 0;
        String file = ItemGraphSettings.store().fileOf(setting);
        if (setting.access() == Access.HIDDEN) {
            source.sendFailure(say("config.hidden", "[ItemGraph] {0} is only shown and changed in {1}.", setting.key(), file));
            return 0;
        }
        try {
            Object value = ItemGraphSettings.store().read(setting);
            reply(source, say("config.value", "[ItemGraph] {0} = {1}", setting.key(), shown(setting, value)));
            setting.comment().forEach(line -> reply(source, Component.literal("  " + line).withStyle(ChatFormatting.GRAY)));
            if (!value.equals(ItemGraphSettings.running(setting))) {
                reply(source, say("config.running", "  Until the next restart the server still uses {0}.",
                        shown(setting, ItemGraphSettings.running(setting))));
            }
            reply(source, say("config.file", "  Stored in {0}.", file));
            return 1;
        } catch (IOException unreadable) {
            return unreadable(source, unreadable);
        }
    }

    private static int set(CommandContext<CommandSourceStack> ctx) {
        Setting setting = setting(ctx);
        if (setting == null) return 0;
        try {
            return change(ctx.getSource(), setting, setting.parse(StringArgumentType.getString(ctx, "value")));
        } catch (IllegalArgumentException invalid) {
            return refuse(ctx.getSource(), invalid);
        }
    }

    private static int reset(CommandContext<CommandSourceStack> ctx) {
        Setting setting = setting(ctx);
        return setting == null ? 0 : change(ctx.getSource(), setting, setting.defaultValue());
    }

    private static int changeEntry(CommandContext<CommandSourceStack> ctx, boolean add) {
        CommandSourceStack source = ctx.getSource();
        Setting setting = setting(ctx);
        if (setting == null) return 0;
        if (!setting.isList()) {
            source.sendFailure(say("config.no_list", "[ItemGraph] {0} is no list. Use /ig config set {0} <value>.", setting.key()));
            return 0;
        }
        try {
            String entry = setting.entry(StringArgumentType.getString(ctx, "entry"));
            List<String> entries = new ArrayList<>(entries(setting));
            boolean present = entries.stream().anyMatch(entry::equalsIgnoreCase);
            if (add == present) {
                source.sendFailure(add ? say("config.already_listed", "[ItemGraph] {0} already holds {1}.", setting.key(), entry)
                        : say("config.not_listed", "[ItemGraph] {0} does not hold {1}.", setting.key(), entry));
                return 0;
            }
            if (add) {
                entries.add(entry);
            } else {
                entries.removeIf(entry::equalsIgnoreCase);
            }
            int result = change(source, setting, entries);
            if (add && result != 0 && !RecordingRules.isKnown(setting.name(), entry)) {
                reply(source, say("config.unknown_entry",
                        "[ItemGraph] Note: this server knows no {0} right now. The entry works once it exists.", entry)
                        .withStyle(ChatFormatting.YELLOW));
            }
            return result;
        } catch (IllegalArgumentException invalid) {
            return refuse(source, invalid);
        } catch (IOException unreadable) {
            return unreadable(source, unreadable);
        }
    }

    private static int change(CommandSourceStack source, Setting setting, Object value) {
        if (!isChangeable(setting)) {
            source.sendFailure(say("config.file_only", "[ItemGraph] {0} can only be changed in {1}.", setting.key(),
                    ItemGraphSettings.store().fileOf(setting)));
            return 0;
        }
        if (setting.access() == Access.CONSOLE && source.getEntity() != null) {
            source.sendFailure(say("config.console_only",
                    "[ItemGraph] {0} deletes evidence, so only the server console can change it.", setting.key()));
            return 0;
        }
        try {
            ItemGraphSettings.change(setting, value);
        } catch (IllegalArgumentException invalid) {
            return refuse(source, invalid);
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("ItemGraph could not save {}", setting.key(), failure);
            source.sendFailure(say("config.not_saved", "[ItemGraph] {0} was not saved; see the server log.", setting.key()));
            return 0;
        }
        LOGGER.info("{} set {} to {}", source.getTextName(), setting.key(), setting.format(value));
        if (setting.store() == Setting.Store.RECORDING) {
            IngestionService.getInstance().storeRecordingRulesAsync(source.getTextName());
        }
        source.sendSuccess(() -> setting.applies() == Applies.AT_ONCE
                ? say("config.changed_now", "[ItemGraph] {0} = {1}. Saved, applies from now on.", setting.key(), shown(setting, value))
                : say("config.changed_restart", "[ItemGraph] {0} = {1}. Saved, applies after a restart.", setting.key(),
                        shown(setting, value)), !setting.key().equals("exclude.players")); // other operators need not know the names
        return 1;
    }

    private static int history(CommandSourceStack source) {
        return QueryDispatcher.dispatch(source, ItemGraphPermissions.CONFIG, "config history", conn -> {
            List<String> lines = new ArrayList<>();
            for (RecordingHistory.Change change : RecordingHistory.latest(conn, HISTORY_ROWS)) {
                lines.add("  " + ItemGraphLanguage.text("config.history_row", "since {0}, by {1}: {2}",
                        QueryFormatter.formatTime(change.changedAtMs()), change.changedBy(), change.rules().isEmpty()
                                ? ItemGraphLanguage.text("config.history_everything", "everything is recorded") : change.rules()));
            }
            lines.addFirst(lines.isEmpty()
                    ? ItemGraphLanguage.text("config.history_empty", "[ItemGraph] The settings never left anything out.")
                    : ItemGraphLanguage.text("config.history_header", "[ItemGraph] What the settings left out, newest first:"));
            return QueryDispatcher.QueryOutput.found(lines);
        });
    }

    /** What moderators see in {@code /ig status}, or null. Names of players stay with {@code /ig config}. */
    static String statusLine() {
        RecordingRules rules = com.itemgraph.ingest.InternalObservationService.getInstance().recordingRules();
        if (rules.recordsEverything()) {
            return RecordingHistory.hasGaps() ? ItemGraphLanguage.text("status.left_out_earlier",
                    "[ItemGraph] Everything is recorded now, but the settings left events out earlier: /ig config history.") : null;
        }
        List<String> parts = new ArrayList<>(rules.kindsOff());
        for (String list : RecordingRules.LISTS) {
            List<String> entries = rules.excluded(list);
            if (entries.isEmpty()) continue;
            parts.add(list + " " + (list.equals("players") || entries.size() > 5
                    ? "(" + entries.size() + ")" : "(" + String.join(", ", entries) + ")"));
        }
        return ItemGraphLanguage.text("status.left_out", "[ItemGraph] Not recorded, by choice of the server: {0}.",
                String.join(", ", parts));
    }

    private static Setting setting(CommandContext<CommandSourceStack> ctx) {
        String key = StringArgumentType.getString(ctx, "key");
        Setting setting = ItemGraphSettings.find(key);
        if (setting == null) {
            ctx.getSource().sendFailure(say("config.unknown_key",
                    "[ItemGraph] There is no setting {0}. /ig config lists all of them.", key));
        }
        return setting;
    }

    /** For suggestions: after the {@code /ig} redirect the typed key is in the innermost context. */
    private static Setting typedSetting(CommandContext<CommandSourceStack> ctx) {
        return ItemGraphSettings.find(StringArgumentType.getString(ctx.getLastChild(), "key"));
    }

    private static List<String> entries(Setting setting) throws IOException {
        return ((List<?>) ItemGraphSettings.store().read(setting)).stream().map(String::valueOf).toList();
    }

    private static CompletableFuture<Suggestions> suggestValues(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        Setting setting = typedSetting(ctx);
        if (setting == null) return builder.buildFuture();
        if (setting.isList()) return suggestNewEntries(ctx, builder);
        Stream<String> values = switch (setting.key()) {
            case "general.language" -> ItemGraphLanguage.locales().stream();
            case "retention.raw_evidence" -> Stream.of("indefinite", "365", "90");
            case "retention.old_records" -> Stream.of("delete", "archive");
            default -> setting.isSwitch() ? Stream.of("true", "false") : Stream.of(setting.format(setting.defaultValue()));
        };
        return SharedSuggestionProvider.suggest(values, builder);
    }

    private static CompletableFuture<Suggestions> suggestNewEntries(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        Setting setting = typedSetting(ctx);
        if (setting == null || !setting.isList()) return builder.buildFuture();
        var server = ctx.getSource().getServer();
        Registry<?> registry = RecordingRules.registry(setting.name());
        if (registry != null) {
            if (builder.getRemaining().startsWith("#")) {
                return SharedSuggestionProvider.suggest(registry.getTagNames().map(tag -> "#" + tag.location()), builder);
            }
            return SharedSuggestionProvider.suggestResource(registry.keySet(), builder);
        }
        return switch (setting.name()) {
            case "players" -> SharedSuggestionProvider.suggest(server.getPlayerNames(), builder);
            case "worlds" -> SharedSuggestionProvider.suggestResource(server.levelKeys().stream().map(key -> key.location()), builder);
            case "commands" -> SharedSuggestionProvider.suggest(
                    server.getCommands().getDispatcher().getRoot().getChildren().stream().map(node -> node.getName()), builder);
            default -> builder.buildFuture();
        };
    }

    private static CompletableFuture<Suggestions> suggestOwnEntries(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        Setting setting = typedSetting(ctx);
        if (setting == null || !setting.isList()) return builder.buildFuture();
        try {
            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
            entries(setting).stream().filter(entry -> entry.toLowerCase(Locale.ROOT).contains(typed)).forEach(builder::suggest);
        } catch (IOException unreadable) {
            LOGGER.debug("No suggestions for {}", setting.key(), unreadable);
        }
        return builder.buildFuture();
    }

    private static int refuse(CommandSourceStack source, IllegalArgumentException invalid) {
        source.sendFailure(say("config.invalid", "[ItemGraph] Not changed: {0}", invalid.getMessage()));
        return 0;
    }

    private static int unreadable(CommandSourceStack source, IOException failure) {
        LOGGER.error("ItemGraph could not read its settings", failure);
        source.sendFailure(say("config.unreadable", "[ItemGraph] The settings file cannot be read; see the server log."));
        return 0;
    }

    private static MutableComponent say(String key, String english, Object... arguments) {
        return Component.literal(ItemGraphLanguage.text(key, english, arguments));
    }

    private static void reply(CommandSourceStack source, Component line) {
        CommandReplies.send(source, () -> line);
    }
}
