---
title: ItemGraph Wiki
description: Find out where an item went on your Minecraft server, who had it, and how sure that is.
keywords: [home, start, stolen, theft, grief, logger, rollback]
template: home.html
---

## What do you want to know?

<div class="ask" markdown="0">
<a class="card" href="guides/stolen-item/"><b>Where did my item go?</b><code>/ig trace item diamond_sword</code><span>Every chest and every player that had it, oldest first.</span></a>
<a class="card" href="guides/chest/"><b>Who touched this chest?</b><code>/ig inspect on</code><span>Then click the chest. Works for any block.</span></a>
<a class="card" href="guides/player/"><b>What did this player take?</b><code>/ig trace player Bob</code><span>Everything Bob took, dropped and stored.</span></a>
<a class="card" href="commands/#ig-near"><b>What happened right here?</b><code>/ig near 20</code><span>All records within 20 blocks of you, newest first.</span></a>
</div>

## Three things people ask first

<div class="answers" markdown="1">
<div class="answer" markdown="1">

### Do my players need the mod?

No. Only the server has it. Players join with the game as it is, and they do not see that ItemGraph is there. It also works in singleplayer and in LAN worlds.

[Install it](servers/index.md)

</div>
<div class="answer" markdown="1">

### Can it give the items back?

No. ItemGraph finds things, it never changes your world. The trail tells you which chest to open and how many items to give back.

[Give items back](guides/give-back.md)

</div>
<div class="answer" markdown="1">

### Can it be wrong?

It never hides a guess. A step it saw is a plain line. A step it worked out says `inferred` and tells you why. If several answers fit, you get all of them.

[Read the answer](evidence.md)

</div>
</div>

## What it looks like in the game

<div class="shots" markdown="1">

{{ shot("02-trail", "/ig trace item and the name of the sword. Click a place at the bottom to go there.", "The chat lists eleven steps of the sword Excalibur, from one chest to another") }}

{{ shot("11-menu", "/ig gui item shows the same trail in a chest menu, without any client mod.", "A chest menu with swords in it, and a hover box with the times and players of one step") }}

</div>
