---
title: Find a stolen item
description: From the empty chest to the chest where the item is now.
keywords: [theft, thief, steal, missing, sword, lost item, trace item, find, rollback]
---

{{ trail(("chest","The chest","where it was"),("bob","Bob","took it out"),("ground","The ground","he threw it"),("alice","Alice","picked it up","from Bob"),("chest","A chest","where it is now")) }}

<div class="steps4" markdown="1">
{{ picture("trail-1-chest", "1. Bob takes the sword out of the chest.", "Bob wears a grey hood and red scarf as he lifts a turquoise sword beside an open wooden chest.") }}
{{ picture("trail-2-drop", "2. He throws it on the ground.", "The sword floats just above the dirt path in front of Bob, with a lantern behind him.") }}
{{ picture("trail-3-pickup", "3. Alice picks it up.", "A brown-haired player in green looks down at the dropped sword. Bob has his back to her.") }}
{{ picture("trail-4-hidden", "4. It ends in a chest behind a wall.", "A gap reveals a wooden chest in the corner of an underground room lit by one torch.") }}
</div>

## Search for the item

Use the name you gave the item, or its Minecraft name:

```text
/ig trace item Excalibur
/ig trace item "Old Reliable"
/ig trace item diamond_sword
```

A name with a space, or one that ends in a number, needs quotes.

The answer has 10 lines. Ask for more, and for a time, by adding two numbers. This shows up to 50 steps from the last 1440 minutes, which is one day:

```text
/ig trace item diamond_sword 50 1440
```

{{ shot("02-trail", "The trail of a named sword: Bob, Alice, Leo, then a chest and the hoppers under it.") }}

## Too many swords?

A named or enchanted item is easy to follow, because few items look the same. Plain items are harder. If the name fits several kinds of item, ItemGraph lists them with a number and does not choose for you. Pick one:

```text
/ig trace item "id:123"
```

You can also search by what makes the item special:

```text
/ig trace item-filtered diamond_sword enchantment.minecraft:sharpness:5
/ig trace item-filtered diamond_sword name."Old Reliable" time.2d
```

These need the permission `itemgraph.metadata`, which operators have from level 4. More of them are in [Search with filters](../search.md#details-of-an-item).

!!! note "Two swords can look the same"
    ItemGraph compares everything the game knows about an item: name, enchantments, damage, trim. Two swords that are the same in all of it cannot be told apart. The trail follows items *like this one*, and usually time and place make clear which one it was.

## Go to the end of the trail

The last line is where the item was seen last. Click its place after *Go to* and you stand in front of it.

{{ shot("04-hidden", "The end of this trail: a vault under the floor.", "A stone room under the ground with chests, barrels and gold blocks") }}

{{ shot("05-found", "The same sword with the same enchantments.", "An open chest with the sword Excalibur, Sharpness V and Looting III") }}

## The trail stops too early?

| The last line says | What it means |
|---|---|
| `-> ground` | Nobody picked it up. It may still lie there, or it disappeared after five minutes. |
| `-> unknown` | It left the player in a way ItemGraph did not see, for example into the storage of [a mod it cannot look into](../records.md#storage-of-other-mods). |
| a player | They still have it, in their inventory. |
| `inside red_shulker_box` | It is in a box. See [Items inside shulker boxes](boxes.md). |

Next: [read the answer](../evidence.md) before you ban anybody, then [give the items back](give-back.md).
