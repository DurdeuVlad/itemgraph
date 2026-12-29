---
title: Search with filters
description: Narrow a search by player, item, action, time and distance.
keywords: [lookup, filter, radius, time, user, include, exclude, enchantment, date, action]
---

A filter is a name, a dot and a value. Put several behind `/ig lookup`:

```text
/ig lookup user.Bob radius.30 time.2d
/ig lookup action.break_block "include.stone,diamond" radius.50 time.1h
```

The distance is measured from where you stand, so these searches work for players only. Without `radius` you get 10 blocks, or 1024 when you name a player. A [report](guides/report.md) always needs a `radius`. For the server console there is [`/ig lookup near`](#from-the-console).

## The filters

| Filter | Finds | Example |
|---|---|---|
| `radius` | records within so many blocks, up to 1024 | `radius.50` |
| `time` | the last minutes, hours, days or years | `time.30m` `time.12h` `time.7d` `time.1y` |
| `user` | what this player did | `user.Bob` |
| `action` | one kind of event | `action.break_block` |
| `include` | only these items, also inside boxes | `include.diamond` |
| `exclude` | everything but these items | `exclude.cobblestone` |

`include` and `exclude` cannot be used together. Write several values with commas and put quotes around the whole filter. Press Tab for the values that exist.

## Details of an item

These also need `itemgraph.metadata`, which operators have from level 4. Together with the filters above you can use up to 12.

| Filter | Example |
|---|---|
| `name` | `name."Old Reliable"` |
| `enchantment` | `enchantment.minecraft:mending` or `enchantment.minecraft:sharpness:5` |
| `damage` | `damage.4` |
| `trim` | `trim.minecraft:gold/minecraft:sentry` |
| `lore`, `component`, `item`, `fingerprint` | `/ig help lookup metadata` shows how to write them |

They work in `/ig lookup`, `/ig trace item-filtered`, `/ig gui item-filtered` and `/ig export`.

## Exact dates

Times are in UTC and must be written in full, with the thousandths of a second:

```text
/ig lookup include.elytra radius.100 after.2026-12-24T18:00:00.000Z
/ig lookup include.elytra radius.100 between.2026-12-24T18:00:00.000Z,2026-12-24T20:00:00.000Z
```

`before` works the same way.

## More pages

Click the arrows under the answer, or type `/ig page 2`. ItemGraph remembers your last search for 30 minutes.

## From the console

Name the world, the place, the distance and the event. The last two numbers are the lines and the minutes:

```text
ig lookup near minecraft:overworld 120 64 -30 32 BREAK_BLOCK 50 1440
```
