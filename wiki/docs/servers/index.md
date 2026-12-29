---
title: Install it
description: One file on the server, nothing for the players.
keywords: [install, setup, download, requirements, fabric api, forge, neoforge, update, java]
---

1. Download the file for your server from [CurseForge](https://www.curseforge.com/minecraft/mc-mods/itemgraph). It ends in `-neoforge.jar`, `-fabric.jar` or `-forge.jar`.
2. Stop the server and put the file into its `mods` folder.
3. Start the server and run `/ig status`.

That is all. Without any setting changed, ItemGraph records everything into one file on the server and keeps it.

| | Minecraft 1.21.1 | Minecraft 1.20.1 |
|---|---|---|
| Loaders | NeoForge, Fabric | Forge, Fabric, NeoForge 47.1 |
| Java | 21 | 17 |
| On Fabric you also need | Fabric API | Fabric API |
| Players need | nothing | nothing |

## The three things to do first

**1. Hide login commands.** Only if your players type a password:

```text
/ig config add exclude.commands login
```

**2. Give your moderators access.** Operators from level 2 can use it at once. For everybody else, see [Permissions](permissions.md).

**3. Include it in your backup.** The history is in the folder `itemgraph` of the server. More in [Database and backups](database.md).

## Try it

Follow [Your first search](../start.md) with one chest. It takes five minutes, and afterwards you know that it records.

## Update

Stop the server, replace the file, start it. The history stays, and new settings are added with their defaults. Do not go back to an older version with the same database. Make a copy of the folder `itemgraph` first if you might want to.

## Remove

Stop the server and delete the file. ItemGraph adds no blocks and no items, so your world does not miss anything. Delete the folder `itemgraph` too if you do not need the history.
