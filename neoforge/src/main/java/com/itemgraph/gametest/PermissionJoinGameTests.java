package com.itemgraph.gametest;

import com.itemgraph.command.ItemGraphPermissions;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.handler.IPermissionHandler;
import net.neoforged.neoforge.server.permission.nodes.PermissionDynamicContext;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Joins a player while a permission mod is active that, like LuckPerms, knows players only from the login event on. */
@GameTestHolder("itemgraph")
@PrefixGameTestTemplate(false)
public final class PermissionJoinGameTests {
    private PermissionJoinGameTests() { }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "zz_itemgraph_permission_join")
    public static void playerWithGrantJoinsAndGetsTheCommand(GameTestHelper helper) {
        joinWith(helper, true, player -> {
            helper.assertTrue(canUseRoot(player), "a player with the grant must be able to use /itemgraph");
            helper.assertTrue(commandLists(player) == 2, "the command list must be sent again after the login, was sent "
                    + commandLists(player) + " times");
        });
    }

    @GameTest(templateNamespace = "itemgraph", template = "empty", batch = "zz_itemgraph_permission_join")
    public static void playerWithoutGrantJoinsWithOneCommandList(GameTestHelper helper) {
        joinWith(helper, false, player -> {
            helper.assertFalse(canUseRoot(player), "a player without the grant must not get /itemgraph");
            helper.assertTrue(commandLists(player) == 1, "an unchanged command list must not be sent again, was sent "
                    + commandLists(player) + " times");
        });
    }

    @SuppressWarnings("removal")
    private static void joinWith(GameTestHelper helper, boolean granted, Consumer<ServerPlayer> assertions) {
        MinecraftServer server = helper.getLevel().getServer();
        LateHandler handler = new LateHandler(PermissionAPI.getRegisteredNodes(), granted);
        Consumer<PlayerEvent.PlayerLoggedInEvent> load = event -> handler.loaded.add(event.getEntity().getUUID());
        IPermissionHandler previous = swapHandler(handler);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, PlayerEvent.PlayerLoggedInEvent.class, load);
        ServerPlayer player = null;
        try {
            player = helper.makeMockServerPlayerInLevel();
            assertions.accept(player);
        } finally {
            NeoForge.EVENT_BUS.unregister(load);
            swapHandler(previous);
            if (player != null) {
                server.getPlayerList().remove(player);
            }
        }
        helper.succeed();
    }

    private static boolean canUseRoot(ServerPlayer player) {
        return player.server.getCommands().getDispatcher().getRoot().getChild("itemgraph")
                .canUse(player.createCommandSourceStack());
    }

    private static long commandLists(ServerPlayer player) {
        EmbeddedChannel channel = (EmbeddedChannel) player.connection.getConnection().channel();
        channel.runPendingTasks();
        return channel.outboundMessages().stream().filter(ClientboundCommandsPacket.class::isInstance).count();
    }

    private static IPermissionHandler swapHandler(IPermissionHandler handler) {
        try {
            Field active = PermissionAPI.class.getDeclaredField("activeHandler");
            active.setAccessible(true);
            IPermissionHandler previous = (IPermissionHandler) active.get(null);
            active.set(null, handler);
            return previous;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("NeoForge's active permission handler is not where this test expects it", e);
        }
    }

    /** Fails for players it has not loaded, as LuckPerms does. */
    private static final class LateHandler implements IPermissionHandler {
        private final Set<PermissionNode<?>> nodes;
        private final boolean granted;
        private final Set<UUID> loaded = new HashSet<>();

        private LateHandler(java.util.Collection<PermissionNode<?>> nodes, boolean granted) {
            this.nodes = Set.copyOf(nodes);
            this.granted = granted;
        }

        @Override
        public ResourceLocation getIdentifier() {
            return ResourceLocation.fromNamespaceAndPath("itemgraph", "late_handler");
        }

        @Override
        public Set<PermissionNode<?>> getRegisteredNodes() {
            return nodes;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getPermission(ServerPlayer player, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            if (!loaded.contains(player.getUUID())) {
                throw new IllegalStateException("Capability has not been initialised");
            }
            return granted && node.getNodeName().equals(ItemGraphPermissions.COMMAND)
                    ? (T) Boolean.TRUE
                    : node.getDefaultResolver().resolve(player, player.getUUID(), context);
        }

        @Override
        public <T> T getOfflinePermission(UUID player, PermissionNode<T> node, PermissionDynamicContext<?>... context) {
            return node.getDefaultResolver().resolve(null, player, context);
        }
    }
}
