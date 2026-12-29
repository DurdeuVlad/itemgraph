---
title: What did this player take?
description: Everything one player took, dropped, received and stored.
keywords: [player, suspect, thief, trace player, chat, commands, login, alt]
---

## Follow the player

```text
/ig trace player Bob
/ig trace player Bob 100 1440
```

The second line asks for up to 100 steps from the last day. Write the name exactly as the player has it. A name that ends in a number needs quotes: `"Bob123"`.

{{ shot("07-thief", "Bob used TNT, took Excalibur out of a chest and passed it on.") }}

`Bob -> unknown` with `[partly unknown]` means the item left Bob, but no record says where it went. TNT that was placed and exploded looks like this.

## Not only items

Other things a player did are in the lookup. Name the player, then the kind of event:

```text
/ig lookup player Bob BREAK_BLOCK 50 1440
/ig lookup player Bob COMMAND_ATTEMPT 50 1440
/ig lookup player Bob CHAT_MESSAGE 50 60
/ig lookup player Bob KILL_ENTITY 50 1440
```

Press Tab after the name to see every kind of event. [What it records](../records.md) has the useful ones.

## What Bob did at one place

Stand there and filter by player and distance:

```text
/ig lookup user.Bob radius.30 time.2d
```

## Be fair

Moving items is what everybody does all day. Before you act, check these three:

1. **Did Bob take it out of a chest that is not his?** Look at the place in the line.
2. **Is the line plain or purple?** A purple line is a conclusion. [Read the answer](../evidence.md) shows how to see its reasons.
3. **Is it still there?** Perhaps Bob only moved it to the next chest.
