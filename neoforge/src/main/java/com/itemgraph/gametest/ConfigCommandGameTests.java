package com.itemgraph.gametest;

import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.ingest.InternalObservationService;
import com.itemgraph.recording.RecordingRules;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.util.List;

/** {@code /ig config} against the real config files and registries. It ends with the settings it found. */
@GameTestHolder("itemgraph")
@PrefixGameTestTemplate(false)
public final class ConfigCommandGameTests {
    private ConfigCommandGameTests() { }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "zz_itemgraph_config_commands")
    public static void settingsChangeByCommandAreSavedAndUnderstandTags(GameTestHelper helper) throws IOException {
        StringBuilder answers = new StringBuilder();
        CommandSourceStack console = helper.getLevel().getServer().createCommandSourceStack().withSource(new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                answers.append(message.getString()).append('\n');
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        });
        try {
            helper.assertTrue(run(helper, console, "ig config") == 1, "the list failed: " + answers);
            helper.assertTrue(!answers.toString().contains("password"), "the list names a login: " + answers);

            for (String root : List.of("ig", "itemgraph")) {
                helper.assertTrue(suggestions(helper, console, root + " config add exclude.items #minecraft:pl")
                        .contains("#minecraft:planks"), "/" + root + " offers no tags");
                helper.assertTrue(suggestions(helper, console, root + " config set record.chat ").contains("false"),
                        "/" + root + " offers no values");
            }

            run(helper, console, "ig config add exclude.items #minecraft:decorated_pot_sherds");
            run(helper, console, "ig config set record.chat false");
            RecordingRules rules = InternalObservationService.getInstance().recordingRules();
            helper.assertFalse(rules.keepsItem(null, null, "minecraft:overworld", "minecraft:angler_pottery_sherd"), "a tag member is still recorded: " + answers);
            helper.assertTrue(rules.keepsItem(null, null, "minecraft:overworld", "minecraft:brick"), "an item outside the tag is left out");
            helper.assertTrue(List.of("#minecraft:decorated_pot_sherds").equals(saved("exclude.items"))
                    && Boolean.FALSE.equals(saved("record.chat")), "the file does not hold the changes");

            helper.assertTrue(run(helper, console, "ig config set query.near_radius 5000") == 0, "a value out of range was taken");
            helper.assertTrue(run(helper, console, "ig config set general.database_password x") == 0, "a login was settable");
            helper.assertTrue(run(helper, console, "ig config set retention.purge_minimum_days 1") == 0,
                    "the purge minimum was settable");
            helper.assertTrue(run(helper, console.withEntity(helper.makeMockPlayer(net.minecraft.world.level.GameType.CREATIVE)),
                    "ig config set retention.raw_evidence 7") == 0, "a player could turn on deletion");

            run(helper, console, "ig config remove exclude.items #minecraft:decorated_pot_sherds");
            run(helper, console, "ig config reset record.chat");
            helper.assertTrue(InternalObservationService.getInstance().recordingRules().recordsEverything(),
                    "the settings did not come back: " + answers);
        } finally {
            ItemGraphSettings.change(ItemGraphSettings.get("exclude.items"), List.of());
            ItemGraphSettings.change(ItemGraphSettings.get("record.chat"), true);
        }
        helper.succeed();
    }

    private static Object saved(String key) throws IOException {
        return ItemGraphSettings.store().read(ItemGraphSettings.get(key));
    }

    private static List<String> suggestions(GameTestHelper helper, CommandSourceStack source, String typed) {
        var dispatcher = helper.getLevel().getServer().getCommands().getDispatcher();
        return dispatcher.getCompletionSuggestions(dispatcher.parse(typed, source)).join().getList().stream()
                .map(Suggestion::getText).toList();
    }

    private static int run(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
        } catch (CommandSyntaxException invalid) {
            helper.fail("/" + command + ": " + invalid.getMessage());
            return 0;
        }
    }
}
