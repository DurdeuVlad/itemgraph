---
title: Coming from GriefLogger
description: Keep your GriefLogger history, and run both or only one.
keywords: [grieflogger, migrate, import, switch, coreprotect, history, block logger]
---

A block logger tells you that somebody opened a chest. ItemGraph follows the item after that. It also records blocks, chat, commands and kills, so you do not need both.

GriefLogger's own database is only read. ItemGraph never changes it.

## Keep both for now

1. Put ItemGraph beside GriefLogger and start the server.
2. That is it. ItemGraph finds GriefLogger, copies its history once, and keeps up with new rows.
3. `/ig status full` shows how the copying went.

## Remove GriefLogger

1. Do the above first, and wait until the history is copied.
2. Stop the server and delete GriefLogger's jar.
3. Keep `config/grieflogger/database.db` until you are sure that everything is there.

## GriefLogger is already gone

If its file `database.db` still exists, in `config/grieflogger/` or in the server folder:

1. Set [`general.grieflogger_integration_enabled`](settings.md#general-grieflogger-integration-enabled) to `true` and restart.
2. If nothing was copied, run `/ig ingest history`.

## What to expect

- **Imported history is weaker.** GriefLogger did not write down everything ItemGraph needs for a trail, so old trails have more gaps.
- **Only its SQLite file.** If your GriefLogger uses MySQL, ItemGraph cannot read that and says so in the log.
- **Tested with** GriefLogger 1.2.10 for Minecraft 1.21.1. Copy your files before you try another version.
- **Your exceptions count.** What you [left out](record-less.md) is not copied either.
