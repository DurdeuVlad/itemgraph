# CurseForge Publishing Guide & Brand Assets

This document is a local draft for a future ItemGraph CurseForge listing. Verify every
version-specific asset and feature claim against the approved release before publishing.
Editing this draft does not publish or authorize changes to the external CurseForge page.

---

## 1. Asset Checklist & File Paths

| Asset | File Path | Dimensions | CurseForge Field | Notes |
|---|---|---|---|---|
| **Project Avatar (Logo)** | [`docs/branding/curseforge_avatar_512.png`](curseforge_avatar_512.png) | 512 × 512 | **Project Logo** | Three chests joined in a triangle graph with a diamond, 32×32 pixel art, made by [`generate_logo.py`](generate_logo.py). Also available in 1024×1024 at [`docs/branding/curseforge_avatar_1024.png`](curseforge_avatar_1024.png). |
| **Header Banner** | [`docs/branding/curseforge_banner.png`](curseforge_banner.png) | 1024 × 256 | **Project Description Header** | Includes title "ItemGraph", tagline, and slate graph motifs. Embed at top of Description. |
| **In-Game Icon** | `common/src/main/resources/itemgraph_icon.png` | 256 × 256 | Bundled in Jar | Same art as the project logo. `neoforge.mods.toml` and `fabric.mod.json` both reference `itemgraph_icon.png`. |
| **Release Jar** | `itemgraph-<version>-neoforge.jar` | Jar File | **File Upload** | Upload only the approved release artifact for the target game and loader. Do not use a stale local build path. |

---

## 2. Project Metadata

- **Project Name**: `ItemGraph`
- **Primary Tagline / Short Description**:
  > *Follow any item on your server: chest to player, player to ground, and into the next chest. Shows who had it, when, and how sure that is. Server-side only.*
- **Primary Category**: `Server Utility`
- **Secondary Categories**: `Utility & QoL`, `Management & Hosting`
- **Loaders**: NeoForge (primary) and Fabric (supported)
- **Environment**:
  - **Server**: Required
  - **Client**: Unsupported / Optional (Server-Side only)
- **License**: MIT (or project default)
- **Source Code URL**: `https://github.com/DurdeuVlad/itemgraph`
- **Issue Tracker URL**: `https://github.com/DurdeuVlad/itemgraph/issues`

---

## 3. Gallery

Six plain in-game screenshots, in [`docs/promo/gallery`](../promo/gallery). `gallery.json` holds
their order, titles and descriptions. They were taken with the 1.0.0 release jar on a NeoForge
server, in a plains village (seed `5155476450437551523`).

---

## 4. Full Project Description (Ready to Paste into CurseForge)

````markdown
![ItemGraph Banner](https://raw.githubusercontent.com/DurdeuVlad/itemgraph/main/docs/branding/curseforge_banner.png)

**Who took my diamonds, and where are they now?** ItemGraph records how items move on your server and shows you the trail: chest to player, player to ground, ground to the next player, and into the next chest.

Block loggers tell you that somebody opened a chest. ItemGraph follows the item after that.

- **Server-side only.** Players join with an unmodified client. It also works in singleplayer and LAN worlds.
- **NeoForge and Fabric 1.21.1.** No other mod is required.
- **Modpacks: free to include.** Tested beside 192 other mods.

## See it work

Type `/ig trace item bread` and read the trail:

```
[ItemGraph] Trail of bread, oldest first:
3m ago: container 2 120 0 -> Alice, 12x
2m ago: Alice -> ground 0 120 1, 12x
2m ago: Alice -> Bob, 12x [inferred, confidence 0.9990]
2m ago: ground 0 120 1 -> Bob, 12x
1m ago: Bob -> container 8 120 4, 12x
```

Hover a line for the exact time and item, or click it for the evidence behind it.

## Four commands to start with

| Question | Command |
| --- | --- |
| What happened here? | `/ig near`, or `/ig inspect on` and click a block |
| Where did an item go? | `/ig trace item` and its name |
| What did a player move? | `/ig trace player` and their name |
| Is everything recording? | `/ig status` |

`/ig help journeys` walks you through a full investigation. `/ig gui` shows the same trails in a chest-style menu.

## What it records

- Chests, barrels, shulker boxes, ender chests, chest minecarts, chest boats, and storage screens of other mods
- Items inside shulker boxes and bundles: the trail goes on when someone breaks a full box and carries it off
- Drops, pickups, and deaths, and what hoppers, droppers, and dispensers move
- Broken and placed blocks, explosions, pistons, fire, Endermen, and falling blocks
- Crafting, smelting, anvils, trades, enchanting, brewing, and smithing
- Kills, chat, commands, joins, and staff use of `/give`, `/clear`, and creative mode

## It tells you what it knows and what it guesses

Every line that was not seen directly says so: `inferred`, `ambiguous`, or `partly unknown`. `/ig explain` shows why two events were linked. ItemGraph never invents items: if ten went in, it will not tell you twenty came out.

## Made to run for years

- All searches run in the background, off the server tick.
- History is kept until you say otherwise. `/ig archive` moves old records into small files and brings them back when you need them. `/ig purge` deletes them for good.
- SQLite works out of the box. MySQL and MariaDB are supported.
- Separate permissions for LuckPerms and other permission mods: `itemgraph.command` for the basics, and nodes such as `itemgraph.gui` for each tool. Operators have access unless an explicit permission-provider denial says otherwise. `/ig help permissions` explains access nodes.
- Moving from GriefLogger? ItemGraph imports its history and never changes the original.

## Make it your own

Everything works without setup. If you want it different, no code is needed:

- `/ig config` shows and changes the settings in game, with tab completion and an explanation for each.
- Turn off what you do not need: chat, commands, joins, blocks, entities, world changes, automation, crafting, or what is inside carried boxes.
- Leave out items, blocks, entities, commands, players, or whole worlds: `/ig config add exclude.items #minecraft:planks`.
- Reword any message or add your own language in `config/itemgraph/lang/`.
- Modpacks can ship all of it as config files. `/ig config history` tells staff what was left out and since when.

## Good to know

- Backpacks and other storage without a fixed place in the world are not recorded.
- ItemGraph shows what happened. It does not roll the world back.
- English, Dutch, and Traditional Chinese.

[Admin quick start](https://github.com/DurdeuVlad/itemgraph/blob/main/docs/ADMIN_QUICK_START.md) | [Configuration](https://github.com/DurdeuVlad/itemgraph/blob/main/docs/CONFIGURATION.md) | [Report a problem](https://github.com/DurdeuVlad/itemgraph/issues)

***

Found a bug, or have an idea for this mod? Tell us in the [Dwurdy Workshop Discord](https://discord.gg/JEEffxDDMW), where we maintain it. Developers, testers, 3D modellers and 2D artists are welcome, and any help is appreciated.

We also maintain: [Create: Contour](https://www.curseforge.com/minecraft/mc-mods/create-contour), [Dawnmine](https://www.curseforge.com/minecraft/mc-mods/dawnmine), [Dungeon World](https://www.curseforge.com/minecraft/mc-mods/dungeon-world), [Dwurdy Sharks](https://www.curseforge.com/minecraft/mc-mods/dwurdy-sharks), [Gatehouse](https://www.curseforge.com/minecraft/mc-mods/gatehousemc), [HeapHammer](https://www.curseforge.com/minecraft/mc-mods/heaphammer), [Lifepath](https://www.curseforge.com/minecraft/mc-mods/lifepath), [StoryNPCs](https://www.curseforge.com/minecraft/mc-mods/storynpcs), [Straja](https://www.curseforge.com/minecraft/mc-mods/straja).
````
