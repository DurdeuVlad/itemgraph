---
title: Who touched this chest?
description: Turn on inspect mode and click a block to see its history.
keywords: [inspect, click, block history, container, who opened, broke, door, button]
---

## Click it

{{ picture("inspect", "Point at a chest and click. The answer comes in the chat or in a menu.", "An empty hand appears at the lower right, facing a wooden chest stacked on a dark metal hopper.") }}

```text
/ig inspect on
```

| Click | What you get |
|---|---|
| left click a block | Its history in the chat: who placed, broke or used it |
| right click a chest, barrel, furnace or other container | A menu with everything that went in and out |
| right click a button, door or lever | Its history |
| right click any other block | The history of the space in front of that side, for example a chest that is gone |

While inspect mode is on, your clicks do not change the world. Nothing breaks and nothing opens for real. Turn it off with `/ig inspect off`. It also ends when you log out.

{{ shot("08-inspect", "One left click on the chest: Bob took a diamond sword out of it five minutes ago.") }}

Both halves of a double chest give the same answer.

## Without going there

Give the three numbers of the chest, from the F3 screen or from another trail:

```text
/ig trace container -153 64 291
/ig trace container -153 64 291 50 1440
```

The second line asks for up to 50 steps from the last day.

If you stand in front of the chest and look at it, `/ig trace container` is enough. `/ig gui container` opens the same in a [menu](../menu.md).

## The chest is broken or gone

The records stay. Search with the numbers of the place where it was. A chest that was broken shows which items were in it at that moment:

```text
/ig trace container -153 64 291 50
```

That says which items fell out, but not by itself who got each of them. For that, follow one of the items with `/ig trace item`.
