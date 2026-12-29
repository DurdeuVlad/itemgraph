---
title: Questions and problems
description: No results, no permission, status messages, lag and privacy.
keywords: [help, problem, error, not working, empty, nothing found, lag, tps, permission denied, status, action, crash]
---

## My search finds nothing

Go through these in order:

1. **`/ig status`** says if it is recording at all.
2. **Was ItemGraph installed before it happened?** It knows nothing older.
3. **Search wider.** Leave out the two numbers at the end, or take a larger radius.
4. **Name in quotes?** `"Old Reliable"` and `"Bob123"` need them.
5. **Right world?** `/ig near` only sees the world you are in.
6. **Left out on purpose?** `/ig status` says *Not recorded, by choice of the server* when the owner excluded something.

An empty answer is never proof that nothing happened.

## Status shows a problem

| Message | What to do |
|---|---|
| Recording is on and no problems are reported | Nothing. |
| Native capture is off | Set [`capture.enabled`](servers/settings.md#capture-enabled) to `true`. |
| Check database settings and logs | ItemGraph has no connection to its database. Check the login if you use MySQL. Do not delete any files. |
| Wait for recovery loading | The server crashed or stopped early, and ItemGraph is saving what was still waiting. Try again in a minute. |
| Preserve recovery files and logs | The waiting records could not be read. Keep the files that the server log names and [write to us](https://github.com/DurdeuVlad/itemgraph/issues). |
| Evidence was rejected or lost | Some records are missing, so an empty search means less than usual. The server log says why. |
| Check startup errors | The recorder did not start. Look at the first ItemGraph error in the log. |

## "Unknown command" or no permission

Every command needs **two** permissions: `itemgraph.command` and its own. Commands you may not use are not even shown. See [Permissions](servers/permissions.md).

## Does it slow down my server?

Searches and writing happen beside the game, not in it. Hoppers that repeat the same transfer are written as one record. If your farms move a lot of items that nobody would ever search for, [leave those out](servers/record-less.md).

## How big does the database get?

It depends on how much happens on your server, and it grows as long as you keep everything. You can [delete old records](servers/database.md#delete-old-records) by hand or every day.

## Do players know?

They do not see ItemGraph. It stores chat, commands and places by default, so tell your players what you record, and [leave out](servers/record-less.md) what you do not need. In some countries you have to.

## Does it store passwords?

If players log in with a command such as `/login`, that command is recorded with everything they type. Do this first:

```text
/ig config add exclude.commands login
/ig config add exclude.commands register
```

## Can players look up their own items?

Not in a safe way. A trail shows the chests and names of other people. Give these commands only to staff.

## Can it put blocks back?

No. See [Give items back](guides/give-back.md).

## Singleplayer?

Works. Each world has its own history in its own folder. Cheats have to be on for the commands.
