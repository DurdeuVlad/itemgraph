package com.itemgraph;

import com.itemgraph.command.ItemGraphPermissions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** NeoForge 1.21.1 adapter for ItemGraph's exact named permission nodes. */
public final class NeoForgeItemGraphPermissions {
    private static final List<PermissionNode<Boolean>> NODES = List.of(
            node(ItemGraphPermissions.COMMAND),
            node(ItemGraphPermissions.LOOKUP),
            node(ItemGraphPermissions.INSPECT),
            node(ItemGraphPermissions.PAGE),
            node(ItemGraphPermissions.TRACE),
            node(ItemGraphPermissions.EVENT),
            node(ItemGraphPermissions.EXPLAIN),
            node(ItemGraphPermissions.AUDIT),
            node(ItemGraphPermissions.GUI),
            node(ItemGraphPermissions.INGEST),
            node(ItemGraphPermissions.IMPORT),
            node(ItemGraphPermissions.METADATA),
            node(ItemGraphPermissions.EXPORT),
            node(ItemGraphPermissions.EXPORT_FULL),
            node(ItemGraphPermissions.PURGE),
            node(ItemGraphPermissions.ARCHIVE),
            node(ItemGraphPermissions.CONFIG));
    private static final Map<String, PermissionNode<Boolean>> BY_NAME = NODES.stream()
            .collect(Collectors.toUnmodifiableMap(PermissionNode::getNodeName, Function.identity()));

    private NeoForgeItemGraphPermissions() {}

    public static void install() {
        NeoForge.EVENT_BUS.addListener(NeoForgeItemGraphPermissions::registerNodes);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, NeoForgeItemGraphPermissions::onPlayerLoggedIn);
        ItemGraphPermissions.setChecker(NeoForgeItemGraphPermissions::check);
    }

    private static void registerNodes(PermissionGatherEvent.Nodes event) {
        event.addNodes(NODES.toArray(PermissionNode<?>[]::new));
    }

    private static PermissionNode<Boolean> node(String name) {
        return new PermissionNode<>("itemgraph", name.substring("itemgraph.".length()), PermissionTypes.BOOLEAN,
                (player, playerId, context) -> player != null
                        && player.createCommandSourceStack().hasPermission(ItemGraphPermissions.fallbackLevel(name)));
    }

    private static boolean check(CommandSourceStack source, String name) {
        PermissionNode<Boolean> node = BY_NAME.get(name);
        if (node == null) {
            return false;
        }
        if (source.getEntity() instanceof ServerPlayer player && !isJoining(player)) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(player, node));
        }
        // PermissionAPI only accepts players; console and command blocks retain the vanilla fallback level.
        return source.hasPermission(ItemGraphPermissions.fallbackLevel(name));
    }

    /**
     * Whether the server is still placing this player. It sends the first command list before the login
     * event, and a permission mod may load the player only in that event: LuckPerms 5.4.140 throws when asked earlier,
     * and the exception drops the player. A respawning player stays in the player list, unlike in the
     * level, so {@code isAddedToLevel()} would wrongly take the node away after a death.
     */
    private static boolean isJoining(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        return server != null && server.getPlayerList().getPlayer(player.getUUID()) == null;
    }

    /** Corrects the first command list, which only knew operator levels, once the real answers are known. */
    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        CommandSourceStack source = player.createCommandSourceStack();
        boolean firstListWasWrong = NODES.stream().map(PermissionNode::getNodeName)
                .anyMatch(name -> check(source, name) != source.hasPermission(ItemGraphPermissions.fallbackLevel(name)));
        if (firstListWasWrong) {
            player.server.getCommands().sendCommands(player);
        }
    }
}
