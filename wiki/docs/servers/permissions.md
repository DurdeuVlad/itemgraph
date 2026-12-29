---
title: Permissions
description: Who may use what, with lines to copy for LuckPerms.
keywords: [luckperms, permission, node, moderator, helper, op, operator, level, rank, group, access]
---

Without a permission mod, operators from level 2 can use everything except a few commands for level 4. With one, such as LuckPerms, you choose for each group.

Three rules explain nearly every "no permission":

1. **Two are needed.** Every command needs `itemgraph.command` and its own permission.
2. **Private records need one more.** Whatever shows chests, places, chat or commands also needs `itemgraph.audit`.
3. **Each one stands alone.** `itemgraph.command` does not include `itemgraph.command.lookup`. A permission set to `false` is denied, even for operators.

## Copy one of these

Replace `moderator` with the name of your group.

### Inspector

Clicks blocks and chests to see their history. Good for new helpers.

```text
/lp group moderator permission set itemgraph.command true
/lp group moderator permission set itemgraph.command.inspect true
/lp group moderator permission set itemgraph.gui true
/lp group moderator permission set itemgraph.audit true
```

### Investigator

Finds stolen items. Add these to the four above:

```text
/lp group moderator permission set itemgraph.trace true
/lp group moderator permission set itemgraph.event true
/lp group moderator permission set itemgraph.explain true
/lp group moderator permission set itemgraph.command.lookup true
/lp group moderator permission set itemgraph.command.page true
/lp group moderator permission set itemgraph.export true
```

### Head of staff

Also searches by enchantments and exports reports with names:

```text
/lp group headmod permission set itemgraph.metadata true
/lp group headmod permission set itemgraph.export.full true
```

## All permissions

<div class="nodes" markdown="1">

| Permission | Allows | Without a permission mod |
|---|---|---|
| `itemgraph.command` | `/ig`, help and status. Needed for everything | level 2 |
| `itemgraph.audit` | Seeing private records. Needed for most searches | level 2 |
| `itemgraph.trace` | `/ig trace` | level 2 |
| `itemgraph.gui` | `/ig gui` and the menu in inspect mode | level 2 |
| `itemgraph.command.inspect` | `/ig inspect` | level 2 |
| `itemgraph.command.lookup` | `/ig lookup` and `/ig near` | level 2 |
| `itemgraph.command.page` | More pages of a search | level 2 |
| `itemgraph.event` | Details of one record | level 2 |
| `itemgraph.explain` | Reasons for a conclusion | level 2 |
| `itemgraph.export` | Reports without names | level 2 |
| `itemgraph.ingest` | `/ig ingest now` | level 2 |
| `itemgraph.import` | `/ig ingest history`, together with the one above | level 2 |
| `itemgraph.metadata` | Filters by name, enchantment and other details | level 4 |
| `itemgraph.export.full` | Reports with names and places | level 4 |
| `itemgraph.config` | Changing settings | level 4 |
| `itemgraph.purge` | Deleting old records | level 4 |

</div>

!!! warning "Give these two only to people you trust with the server"
    Somebody with `itemgraph.config` can stop the recording. Somebody with `itemgraph.purge` can delete history. Both leave a mark: `/ig config history` shows who changed what is recorded, and in the game nobody can delete records younger than 30 days.

## Which LuckPerms file?

On **NeoForge 1.21.1** use LuckPerms **5.4.150**, although its file is marked for 1.21.4. Version 5.4.140 throws every player out with *Invalid player data*, with or without ItemGraph. On Fabric any permission mod that supports the Fabric Permissions API works, and LuckPerms does.
