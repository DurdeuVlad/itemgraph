---
title: All commands
description: Every command with what it does and which permission it needs.
keywords: [command, syntax, ig, itemgraph, help, reference, list]
---

`/ig` is short for `/itemgraph`. Press Tab to complete anything. `<x>` is something you fill in, `[x]` can be left out.

Every command needs the permission `itemgraph.command` **and** the one named here. Without a permission mod, operators from level 2 have all of them, except where level 4 is named.

`[lines]` is how many lines you want, up to 100. `[minutes]` is how far back to look: 60 is an hour, 1440 a day, 10080 a week.

## Follow items

| Command | What it does | Permission |
|---|---|---|
| `/ig trace item <item> [lines] [minutes]` | The trail of an item, by its own name or its Minecraft name | `itemgraph.trace` and `itemgraph.audit` |
| `/ig trace player <player> [lines] [minutes]` | Everything a player took, dropped and stored | `itemgraph.trace` and `itemgraph.audit` |
| `/ig trace container [x y z] [lines] [minutes]` | Everything that went in and out of a container. Without numbers, the one you look at | `itemgraph.trace` and `itemgraph.audit` |
| `/ig trace item-filtered <item> <filters>` | A trail narrowed by [details of the item](search.md#details-of-an-item) | `itemgraph.trace`, `itemgraph.audit` and `itemgraph.metadata` (level 4) |
| `/ig gui` | The [menu](menu.md) for the chest you look at, or the item in your hand | `itemgraph.gui` and `itemgraph.audit` |
| `/ig gui item <item> [minutes]` | The menu for an item | `itemgraph.gui` and `itemgraph.audit` |
| `/ig gui player <player> [minutes]` | The menu for a player | `itemgraph.gui` and `itemgraph.audit` |
| `/ig gui container <world> <x> <y> <z> [minutes]` | The menu for a container | `itemgraph.gui` and `itemgraph.audit` |

## Look at a place { #ig-near }

| Command | What it does | Permission |
|---|---|---|
| `/ig near [blocks]` | All records around you, except chat and commands. 5 blocks when you give no number | `itemgraph.command.lookup` and `itemgraph.audit` |
| `/ig inspect [on|off|status]` | [Click blocks](guides/chest.md) to see their history | `itemgraph.command.inspect`, and `itemgraph.audit` to see the history |

## Search all events

| Command | What it does | Permission |
|---|---|---|
| `/ig lookup <event> [lines] [minutes]` | The newest events of one kind, for example `BREAK_BLOCK` | `itemgraph.command.lookup`, for most events also `itemgraph.audit` |
| `/ig lookup player <player> <event> [lines] [minutes]` | The same for one player | `itemgraph.command.lookup`, for most events also `itemgraph.audit` |
| `/ig lookup near <world> <x> <y> <z> <blocks> <event> [lines] [minutes]` | The same around a place. Works from the console | `itemgraph.command.lookup`, for most events also `itemgraph.audit` |
| `/ig lookup <filters>` | [Search with filters](search.md) | `itemgraph.command.lookup`, for most events also `itemgraph.audit` |
| `/ig page <number>` | Another page of your last search | `itemgraph.command.page` and those of the search |

## See the reasons

| Command | What it does | Permission |
|---|---|---|
| `/ig event <number>` | One record with all its details | `itemgraph.event` and `itemgraph.audit` |
| `/ig explain <number>` | Why ItemGraph connected two records | `itemgraph.explain` and `itemgraph.audit` |

You rarely type these. Click a line of a trail instead.

## Reports

| Command | What it does | Permission |
|---|---|---|
| `/ig export <file> <filters>` | Saves an [incident report](guides/report.md) without names and places | `itemgraph.export` and `itemgraph.audit` |
| `/ig export full <file> <filters>` | The same with names and places | `itemgraph.export` and `itemgraph.audit`, also `itemgraph.export.full` (level 4) |
| `/ig export verify <file>` | Checks if a report was changed | `itemgraph.export` and `itemgraph.audit` |
| `/ig export cancel <job>` | Stops a report that is still running | `itemgraph.export` and `itemgraph.audit`, for the job of somebody else `itemgraph.export.full` |

## Run it

| Command | What it does | Permission |
|---|---|---|
| `/ig status [full]` | Is it recording? With `full`, every counter | only `itemgraph.command` |
| `/ig help [topic]` | Help in the game, for example `/ig help trace item` | only `itemgraph.command` |
| `/ig audit` | Checks that the stored records fit together | `itemgraph.audit` |
| `/ig config` | Shows all settings, changed ones in yellow. Click one to change it | `itemgraph.config` (level 4) |
| `/ig config get <setting>` | Explains one setting | `itemgraph.config` (level 4) |
| `/ig config set <setting> <value>` | Changes it | `itemgraph.config` (level 4) |
| `/ig config reset <setting>` | Back to the default | `itemgraph.config` (level 4) |
| `/ig config add <list> <entry>` | Puts something on a list, for example `exclude.commands login` | `itemgraph.config` (level 4) |
| `/ig config remove <list> <entry>` | Takes it off the list | `itemgraph.config` (level 4) |
| `/ig config history` | What was left out by the settings, since when, and who changed it | `itemgraph.config` (level 4) |
| `/ig purge <days> [confirm]` | [Deletes old records](servers/database.md#delete-old-records). Without `confirm` it only counts them | `itemgraph.purge` (level 4) |
| `/ig ingest now` | Copies new rows from [GriefLogger](servers/grieflogger.md) | `itemgraph.ingest` |
| `/ig ingest history` | Copies the whole GriefLogger history | `itemgraph.ingest` and `itemgraph.import` |

The console can use all of them except the ones that need a place in the world: `near`, `inspect`, `gui`, `export` and searches with filters.
