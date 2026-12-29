---
title: What it records
description: Everything ItemGraph writes down, the names to search for, and what it cannot see.
keywords: [events, event types, coverage, hopper, create, modded storage, tnt, explosion, mobs, crafting, chat, limits]
---

Everything on this page is on by default, and starts when ItemGraph is installed.

## Items

- Taking out of and putting into chests, barrels, furnaces, shulker boxes, ender chests, and minecarts and boats with a chest
- Dropping, picking up, and dying
- Hoppers, droppers and dispensers
- Crafting, smelting, trading, enchanting, brewing, anvils, smithing tables, grindstones and loot
- What is [inside shulker boxes and bundles](guides/boxes.md)
- Items from `/give`, `/clear` and creative mode. Nobody can turn this off

{{ picture("hopper", "Hoppers move items without a player. Each move is recorded.", "A diamond sword hangs above the square opening of a hopper on a stone floor.") }}

## Everything else

These are the names for [`/ig lookup`](commands.md#search-all-events):

| Event | When |
|---|---|
| `PLACE_BLOCK` `BREAK_BLOCK` | A player placed or broke a block |
| `INTERACT_BLOCK_ATTEMPT` | A player clicked a block, for example a door or a chest |
| `CONTAINER_BREAK_COMPLETED` | A container was broken with items in it |
| `EXPLOSION_BLOCK_CHANGE` | An explosion destroyed a block |
| `FIRE_BLOCK_CHANGE` `FLUID_BLOCK_CHANGE` | Fire, water or lava changed a block |
| `PISTON_BLOCK_MOVE` `ENDERMAN_BLOCK_MOVE` `FALLING_BLOCK_CHANGE` | A piston, an Enderman or gravity moved a block |
| `KILL_ENTITY` | A player killed a mob or a player |
| `THROW_ITEM` `SHOOT_ITEM` | Somebody threw or shot something |
| `PLAYER_JOIN` `PLAYER_QUIT` | Joining and leaving |
| `CHAT_MESSAGE` `COMMAND_ATTEMPT` | Chat and commands, with everything that was typed |
| `ADMIN_ITEM_COMMAND_EFFECT` | `/give`, `/clear` and similar changed an inventory |

Press Tab after `/ig lookup` for the full list.

!!! note "Who lit the TNT?"
    ItemGraph names the player who lit it, also when that TNT set off more TNT, and the player who hit an end crystal. TNT lit by redstone, beds and creepers have no player in the record.

{{ picture("explosion", "A chest is blown up. The record names the block, the time and, for TNT lit by hand, the player.", "A detached chest lid, a sword and other items lie below a lit TNT block at the grassy rim.") }}

## Storage of other mods

| Storage | What you see |
|---|---|
| A block of a mod that opens a normal storage window | Everything a player moves by hand |
| Storage that works in its own way | What the player's own inventory shows: it went in, or it came out |
| Pipes and machines on NeoForge that use the game's own chests and furnaces | That the items left or arrived, but not which machine moved them |
| Pipes and storage of other mods on Fabric | Not recorded. Hoppers are |
| Backpacks | Not what is inside |

Two cases stay open with storage that works in its own way: two players who change it at the same moment in opposite directions, and items thrown out of its window onto the ground.

## Not recorded

- Anything before ItemGraph was installed, except [imported GriefLogger history](servers/grieflogger.md)
- Who killed whom as part of a trail. Trails are about items
- Every mob that spawns or disappears, unless you turn on [`capture.ambient_events`](servers/settings.md#capture-ambient-events)
- What the owner [left out](servers/record-less.md)
