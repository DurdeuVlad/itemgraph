---
title: Items inside shulker boxes
description: A thief who puts everything in a shulker box or a bundle does not get away with it.
keywords: [shulker, bundle, backpack, box, inside, hidden, container item]
---

{{ trail(("chest","Your chest","64 diamonds"),("bob","Bob","took them"),("box","A red box","put them inside"),("ground","The ground","broke the box"),("alice","Alice","carries the box")) }}

{{ picture("shulker", "A sword in a shulker box is still found by its own name.", "A diamond sword peeks out of one corner of the box under the turned red lid.") }}

Search for the item, not for the box:

```text
/ig trace item diamond
```

Steps that the diamonds made in a box say so, for example `64x inside red_shulker_box`. In the [menu](../menu.md) those steps have the box as their picture.

Searching for the box shows what it held:

```text
/ig trace item red_shulker_box
```

Filters look inside boxes too. This finds everybody who picked up diamonds within 50 blocks, loose or in a box:

```text
/ig lookup include.diamond radius.50 time.1d
```

It works for shulker boxes, bundles, a bundle inside a box, and every item of another mod that carries items the way the game itself does.

## What it cannot see

- **Backpacks** that keep their items somewhere else than in the item itself.
- **A box broken by an explosion or a piston.** No record says that the items left. The next time somebody picks the box up, they are there again.
- **More than 256 different items in one box.** No box of the game comes near that.

Since version 1.2.0. Boxes that were recorded before the update are filled in after the first start. An owner can turn it off with [`record.item_contents`](../servers/settings.md#record-item-contents).
