---
title: Report for another moderator
description: Save an incident as a file, hand it over, and check later that nobody changed it.
keywords: [export, evidence, file, json, share, proof, redacted, verify]
---

Stand at the place where it happened. Name the file, then say what belongs in it:

```text
/ig export raid-1 radius.50 time.1h
/ig export raid-1 action.break_block radius.50 time.1h
```

The file is `<world>/itemgraph/exports/raid-1.json`. An existing file is never overwritten. The filters are [the same as in a search](../search.md), and the radius is required.

{{ picture("moderator", "Another moderator can read the case without searching again.", "A player in blue looks down at a book beside shelves, a lantern and a wall map.") }}

## Two kinds of report

| Command | Names, places and raw data |
|---|---|
| `/ig export <file> <filters>` | Blacked out. Fine to show in a public channel. |
| `/ig export full <file> <filters>` | Kept. Only for people you trust, because it shows bases and inventories. Needs operator level 4 or `itemgraph.export.full`. |

One report holds at most 100 records, 100 conclusions drawn from them, and 4 MiB. Use a smaller radius or a shorter time when that is not enough.

## Was the file changed?

Put the file back into the same folder and run:

```text
/ig export verify raid-1
```

It finds records that were changed, moved, removed or added.

!!! warning "What this check cannot do"
    It proves that the file is still in one piece. It does not prove who made it. Somebody who writes a whole new file can also write new check numbers. If it matters, keep your own copy, or the last check number, in a safe place.

To stop a report that is still running, use `/ig export cancel` with the number from its message.
