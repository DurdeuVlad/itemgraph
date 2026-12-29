---
title: Give items back
description: ItemGraph finds the item. You return it, and the return is on record too.
keywords: [restore, rollback, undo, return, refund, compensate, recover]
---

ItemGraph has no rollback. It reads and never changes your world, so a wrong search can never damage a base.

## Take the item back

1. Follow the item with `/ig trace item` and its name.
2. Click the last place after *Go to*. You stand in front of the chest.
3. Take the item out and hand it over. The player gets the real one back, with its name and enchantments.

## Give a new one

If the item is burned, used or sold, give a new one with the game's own `/give`. The trail tells you how many to give.

Hover over a line to see the name and the item. For a plain stack:

```text
/give Alice minecraft:diamond 64
```

`/give`, `/clear` and items from creative mode are always recorded, whatever the settings say. Another admin can check later what you handed out:

```text
/ig lookup ADMIN_ITEM_COMMAND_EFFECT 50 1440
```

## Repair a destroyed base

That needs a mod or a backup that can put blocks back. ItemGraph can still tell you who did it, including the player who lit the TNT:

```text
/ig near 30
```
