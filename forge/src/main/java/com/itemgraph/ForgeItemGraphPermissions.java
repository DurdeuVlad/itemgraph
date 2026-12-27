package com.itemgraph;

import com.itemgraph.command.ItemGraphPermissions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Forge 1.21.1 adapter for ItemGraph's exact named permission nodes. */
public final class ForgeItemGraphPermissions {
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

    private ForgeItemGraphPermissions() {}

    public static void install() {
        MinecraftForge.EVENT_BUS.addListener(ForgeItemGraphPermissions::registerNodes);
        ItemGraphPermissions.setChecker(ForgeItemGraphPermissions::check);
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
        if (source.getEntity() instanceof ServerPlayer player) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(player, node));
        }
        // PermissionAPI only accepts players; console and command blocks retain the vanilla fallback level.
        return source.hasPermission(ItemGraphPermissions.fallbackLevel(name));
    }
}
