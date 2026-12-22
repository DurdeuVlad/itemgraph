package com.itemgraph.command;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;

import java.util.function.Supplier;

/** Sends the answer to a command the player typed. */
final class CommandReplies {
    private CommandReplies() {
    }

    /**
     * Like {@link CommandSourceStack#sendSuccess}, but the answer also arrives when the game rule
     * {@code sendCommandFeedback} is off. That rule is meant for "Set the time to..." messages; an
     * ItemGraph query has no other result than its answer.
     */
    static void send(CommandSourceStack source, Supplier<Component> answer) {
        boolean[] accepted = {false};
        source.sendSuccess(() -> {
            accepted[0] = true;
            return answer.get();
        }, false);
        // The game asks for the text only when it is going to show it.
        if (!accepted[0] && source.getPlayer() != null) {
            source.sendSystemMessage(answer.get());
        }
    }
}
