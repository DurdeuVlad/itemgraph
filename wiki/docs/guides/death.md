---
title: Items lost by dying
description: Somebody died and the items are gone. See who picked them up.
keywords: [death, died, grave, nether, lava, despawn, drop, lost inventory]
---

{{ trail(("alice","Alice","died"),("nether","The ground","her items dropped"),("leo","Leo","picked them up","from Alice"),("chest","A chest","put them away")) }}

Items that fall when a player dies are recorded like every other drop. Follow the player first:

```text
/ig trace player Alice 50 1440
```

Look for the lines with `Alice -> ground` at the time of the death. Then follow one of the items, best one with a name or enchantments:

```text
/ig trace item Excalibur
```

{{ shot("09-lost", "Died in the Nether. The sword was picked up by somebody else and the trail goes on.", "A player with a diamond sword on the back runs past a ghast in the Nether") }}

## What it can and cannot tell you

| Question | Answer |
|---|---|
| Which items fell, and where? | Yes. |
| Who picked them up? | Yes, when a player did. |
| Did they burn in lava or disappear after five minutes? | You see that they fell and that nobody picked them up. |
| Who killed the player? | No. A trail is about items, not about fights. |

A mod that puts the items of a dead player into a grave can take them before they fall. Then the trail ends at the player.
