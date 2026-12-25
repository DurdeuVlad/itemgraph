package com.itemgraph.command;

import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandRepliesTest {
    private static final Component ANSWER = Component.literal("answer");

    @BeforeAll
    static void bootstrap() {
        if (LoadingModList.get() == null) LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void playersGetTheAnswerAlsoWhenCommandFeedbackIsOff() {
        CommandSourceStack source = source(false, mock(ServerPlayer.class));
        CommandReplies.send(source, () -> ANSWER);
        verify(source).sendSystemMessage(ANSWER);
    }

    @Test
    void theAnswerIsNotSentTwice() {
        CommandSourceStack source = source(true, mock(ServerPlayer.class));
        CommandReplies.send(source, () -> ANSWER);
        verify(source, never()).sendSystemMessage(any());
    }

    @Test
    void commandBlocksStayQuietWhenTheyDoNotWantOutput() {
        CommandSourceStack source = source(false, null);
        CommandReplies.send(source, () -> ANSWER);
        verify(source, never()).sendSystemMessage(any());
    }

    /** Like the game, the mock asks for the text only when it shows it. */
    private static CommandSourceStack source(boolean feedback, ServerPlayer player) {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getPlayer()).thenReturn(player);
        doAnswer(call -> feedback ? call.<Supplier<Component>>getArgument(0).get() : null)
                .when(source).sendSuccess(any(), eq(false));
        return source;
    }
}
