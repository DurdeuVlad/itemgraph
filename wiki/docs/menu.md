---
title: The chest menu
description: Browse a trail with the mouse, in a normal chest window.
keywords: [gui, menu, window, browse, inventory, click]
---

```text
/ig gui
```

This opens the history of the chest you look at. If you look at no chest, it takes the item in your hand. You can also name what you want:

```text
/ig gui item diamond_sword
/ig gui player Bob
/ig gui container minecraft:overworld -153 64 291
/ig gui item diamond_sword 1440
```

A number at the end is the time in minutes. 1440 is one day.

{{ shot("11-menu", "Each slot is one step. The numbers in the chat belong to the slots.") }}

## How to use it

- **The newest step comes first.** *Next* goes back in time. A page has up to nine steps.
- **Hover** over a slot for the amount, time, players and places.
- **Click** a slot for its details, and *Back* to return.
- **A box as the picture** means the item made this step inside a [shulker box or bundle](guides/boxes.md).
- **Several items fit?** Then the first page is a choice. Click the right one.

It is a window to look at. You cannot take anything out or put anything in.

The menu needs `itemgraph.gui` and `itemgraph.audit`. Right clicking a chest in [inspect mode](guides/chest.md) opens the same menu.
