---
title: Read the answer
description: What each kind of line means, how sure it is, and how to see the reasons.
keywords: [observed, inferred, ambiguous, unresolved, confidence, explain, evidence, proof, guess, sure, partly unknown]
---

ItemGraph keeps what it saw apart from what it worked out. Nothing in between is hidden from you.

## Four kinds of answers

<div class="labels" markdown="1">
<section markdown="1">
{{ label("OBSERVED") }}

The game reported it and ItemGraph wrote it down. In a trail these lines have **no tag**.
</section>
<section markdown="1">
{{ label("INFERRED") }}

ItemGraph connected two records by fixed rules. The line says `[inferred, confidence 0.9990]`. Nobody saw this step itself.
</section>
<section markdown="1">
{{ label("AMBIGUOUS") }}

Several answers fit. You get all of them, and ItemGraph does not choose. The line says `[ambiguous]`.
</section>
<section markdown="1">
{{ label("UNRESOLVED") }}

Something happened, but where it came from or where it went is not known. The line says `[partly unknown]`.
</section>
</div>

## An example

{{ chat("/ig trace player Bob",
"[ItemGraph] Trail of player Bob, oldest first:",
"1m ago: Bob -> unknown, 1x tnt [partly unknown]",
"1m ago: container -153 64 291 -> Bob, 1x 'Excalibur'",
"1m ago: Bob -> ground -400 111 167, 1x 'Excalibur'",
"1m ago: Bob -> Alice, 1x 'Excalibur' [inferred, confidence 0.9990]",
"Lines without a tag were directly observed. Hover for details, click for evidence.",
"[ItemGraph] Go to: [-153 64 291] [-400 111 167]") }}

Bob took the sword out of the chest: recorded. He threw it on the ground: recorded. That it went from Bob to Alice is a conclusion from two records, the drop and the pickup.

## What the confidence number means

It is a score from fixed rules, not a chance in percent. The same records always give the same number.

| Number | When |
|---|---|
| `0.9990` | The very same dropped item was picked up. The game gives each item on the ground its own number, and it matched. |
| up to `0.95` | The drop and the pickup fit in item, amount, place and time, but the number on the ground is missing. |
| lower | More time went by, or other drops and pickups nearby fit too. |

A trail never makes items out of nothing. If 10 diamonds went into a chest, ItemGraph does not connect 20 that came out to them.

## Ask why

Click a purple line, or type its number:

```text
/ig explain 8
```

You see from whom, to whom, how much, the time between both records, the reason in words, and every record it rests on. Click one of those to see the record itself, or type `/ig event` and its number.

{{ shot("06-evidence", "Hover over a line for time, item, places and how sure it is.") }}

## Before you ban somebody

- **Look for the plain line.** `container -> Bob` without a tag is Bob taking something. That is enough to ask him about it.
- **No result does not mean that nothing happened.** Perhaps ItemGraph was not installed yet, the owner [left this out](servers/record-less.md), or you searched the wrong time or world.
- **A name is not an identity.** Anybody can call a sword Excalibur. Compare enchantments and damage in the hover box.
