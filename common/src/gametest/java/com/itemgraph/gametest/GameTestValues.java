package com.itemgraph.gametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.commands.arguments.ArgumentSignatures;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.util.BitSet;
import java.util.Objects;
import java.util.UUID;

/** Value assertions and packet shapes that GameTests only gained after Minecraft 1.20.1. */
public final class GameTestValues {
    private GameTestValues() { }

    public static <T> void assertValueEqual(GameTestHelper helper, T first, T second, String message) {
        if (!Objects.equals(first, second)) {
            throw new GameTestAssertException("Expected " + message + " to be " + first + ", but was " + second);
        }
    }

    /** An unsigned command packet, as a client sends it for a command without message arguments. */
    public static ServerboundChatCommandPacket commandPacket(String command) {
        return new ServerboundChatCommandPacket(command, Instant.now(), 0L, ArgumentSignatures.EMPTY,
                new LastSeenMessages.Update(0, new BitSet()));
    }

    /**
     * Joins a creative mock player whose connection has an in-memory channel. The 1.20.1
     * {@code GameTestHelper.makeMockServerPlayerInLevel} opens no channel, and loaders use
     * the channel while the player joins.
     */
    public static ServerPlayer mockServerPlayerInLevel(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer player = new CreativeMockPlayer(server, helper.getLevel(),
                new GameProfile(UUID.randomUUID(), "test-mock-player"));
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player);
        return player;
    }

    /**
     * Not an anonymous class: CI compiles against Minecraft's own class files, where every
     * parameter of this constructor is named {@code o}, and javac copies those names into an
     * anonymous class's constructor.
     */
    private static final class CreativeMockPlayer extends ServerPlayer {
        CreativeMockPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
            super(server, level, profile);
        }

        @Override public boolean isSpectator() { return false; }
        @Override public boolean isCreative() { return true; }
    }
}
