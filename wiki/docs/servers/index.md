---
title: Install it
description: One file on the server, nothing for the players.
keywords: [install, setup, download, requirements, fabric api, forge, neoforge, update, java]
---

1. Download the file for your server from [CurseForge](https://www.curseforge.com/minecraft/mc-mods/itemgraph). It ends in `-neoforge.jar`, `-fabric.jar` or `-forge.jar`.
2. Stop the server and put the file into its `mods` folder.
3. Start the server and run `/ig status`.

ItemGraph now records everything into one file on the server and keeps it.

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

[Your first search](../start.md) takes five minutes.

## Update

Stop the server, replace the file, start it. The history stays, and new settings are added with their defaults. An older version cannot use the same database again, so copy the folder `itemgraph` first if you may want to go back.

## Remove

Stop the server and delete the file. Your world does not change. Delete the folder `itemgraph` too if you do not need the history.
