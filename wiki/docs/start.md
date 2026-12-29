---
title: Your first search
description: Five minutes to see ItemGraph work, with one item and one chest.
keywords: [tutorial, begin, test, try, quick start, how to use]
---

You need operator rights, or the [permissions of an investigator](servers/permissions.md#investigator).

## 1. Check that it records

```text
/ig status
```

The first line should say **Recording is on and no problems are reported.** Another line there tells you what to do, and [Questions and problems](faq.md#status-shows-a-problem) explains each one.

ItemGraph knows only what happened since it was installed. It cannot find a theft from last week if you installed it today. The one exception is [history from GriefLogger](servers/grieflogger.md).

## 2. Move an item

Put a few bread in a chest. Take them out, throw them on the ground, pick them up again and put them in another chest. This is what a thief does, only faster.

## 3. Ask for the trail

```text
/ig trace item bread
```

{{ chat("/ig trace item bread",
"[ItemGraph] Trail of bread, oldest first:",
"3m ago: container 2 120 0 -> Alice, 12x",
"2m ago: Alice -> ground 0 120 1, 12x",
"2m ago: Alice -> Bob, 12x [inferred, confidence 0.9990]",
"2m ago: ground 0 120 1 -> Bob, 12x",
"1m ago: Bob -> container 8 120 4, 12x") }}

Read it line by line. Alice took 12 bread from the chest at 2 120 0 and threw them on the ground. Bob picked them up and put them in the chest at 8 120 4. The purple line is ItemGraph's own conclusion that Alice's bread went to Bob.

- **Hover** over a line for the exact time and item.
- **Click** a line for the evidence behind it.
- **Click a place** after *Go to* to be moved there. The link works once and for two minutes.

## 4. Pick the search for your case

| You know | Start with |
|---|---|
| the item | [Find a stolen item](guides/stolen-item.md) |
| the chest | [Who touched this chest?](guides/chest.md) |
| the player | [What did this player take?](guides/player.md) |
| only the place | `/ig near` or `/ig near 20` |

In the game, `/ig help` shows the same four on one screen. Click one to use it.

{{ shot("12-help", "/ig help fits on one screen.", "The chat shows four questions with their commands") }}
