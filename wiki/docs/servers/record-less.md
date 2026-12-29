---
title: Record less
description: Leave out chat, farms, bots or whole worlds, and know what you give up.
keywords: [privacy, gdpr, chat, exclude, disable, performance, farm, size, login, password]
---

Everything is recorded by default. All of this works at once and without a restart.

## Common wishes

| You want | Type |
|---|---|
| No passwords from `/login` | `/ig config add exclude.commands login` |
| No private messages | `/ig config add exclude.commands msg` |
| No chat | `/ig config set record.chat false` |
| No cobblestone | `/ig config add exclude.items minecraft:cobblestone` |
| No planks of any kind | `/ig config add exclude.items #minecraft:planks` |
| Nothing from one mod | `/ig config add exclude.items create:*` |
| No test accounts | `/ig config add exclude.players FarmBot` |
| Nothing in a mining world | `/ig config add exclude.worlds mining:*` |
| No recording at all for now | `/ig config set capture.enabled false` |

`/msg` has other names, `tell` and `w`. Add each of them. The full list of switches is in [All settings](settings.md#what-is-recorded).

## What you give up

- **It is gone for good.** Turning a switch back on does not bring back what happened in between.
- **Trails can stop.** ItemGraph cannot follow an item that is left out. Without `record.automation`, a trail ends at the first hopper.
- **Old records stay.** Only new events are left out. [Delete old ones](database.md#delete-old-records) yourself.

Chests, drops, pickups and deaths have no switch of their own, because every trail is made of them.

## Your staff can see it

Nobody can hide something by changing a setting in secret. `/ig status` and empty searches say that something is left out, and `/ig config history` shows since when and who did it. `/give`, `/clear` and creative mode items are recorded whatever the switches say. Only a world that is left out takes creative mode items with it.
