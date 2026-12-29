---
title: For modpack makers
description: You may include it. How to ship your own settings.
keywords: [modpack, pack, include, license, defaults, defaultconfigs, singleplayer]
---

You may include ItemGraph in any modpack, without asking.

It adds no blocks, items or recipes, and players who join do not need it. In singleplayer each world gets its own history.

## Ship your own settings

Put any of these files into your pack with only the lines you want to change. Everything else is added with its default at the first start.

| Loader | Files |
|---|---|
| NeoForge 1.21.1 | `config/itemgraph-server.toml` and `config/itemgraph-recording.toml` |
| Forge 1.20.1 | `defaultconfigs/itemgraph-server.toml` |
| Fabric | `config/itemgraph.properties` |

A good start for a pack with large farms and machines:

```toml
[exclude]
items = ["minecraft:cobblestone", "minecraft:cobbled_deepslate"]
```

On Fabric:

```properties
exclude_items=minecraft:cobblestone,minecraft:cobbled_deepslate
```

Do not turn off `record.automation` to save space. Hoppers that repeat the same transfer already become one record, and without it every trail ends at the first machine.

## Your own words

Your pack can bring its own texts in `config/itemgraph/lang/en_us.properties`. See [Your own texts](../servers/settings.md#your-own-texts).

## Storage mods

Read [which storage of other mods it can see](../records.md#storage-of-other-mods) before you promise it to server owners. Backpacks are the main gap.
