---
title: Database and backups
description: Where the history is, how to save it, how to shrink it, and how to use MySQL.
keywords: [sqlite, mysql, mariadb, backup, storage, size, purge, delete, cleanup, vacuum, itemgraph.db]
---

## Where it is

| | File |
|---|---|
| Server | `itemgraph/itemgraph.db` in the server folder |
| Singleplayer and LAN | `<world>/itemgraph/itemgraph.db` |

It is one SQLite file. For most servers that is all you need.

## Back it up

Copy the whole folder `itemgraph` while the server is stopped. If your backup runs while the server is on, take all files in the folder together, also the ones that end in `-wal` and `-shm`. The newest records are in there.

## Delete old records { #delete-old-records }

Nothing is deleted unless you ask for it. First see how much is older than 90 days, then delete it:

```text
/ig purge 90
/ig purge 90 confirm
```

To do that every day by itself, type this **in the server console**, then restart:

```text
ig config set retention.raw_evidence 90
```

Deleted records cannot be brought back, so make a backup first. In the game, 30 days is the least you can enter. That way a stolen operator account cannot wipe what happened today. The console can go down to 1.

Later searches tell your staff which dates were deleted.

**The file does not get smaller?** That is normal. The free space is used again, so it stops growing. To shrink the file itself, stop the server and run this with the program `sqlite3`:

```text
sqlite3 itemgraph/itemgraph.db "VACUUM;"
```

## Use MySQL or MariaDB

Worth it if your host gives you a database, or if the server folder has little space.

1. Make an empty database and a user who may do everything in it.
2. Stop the server.
3. Enter the login.
    - NeoForge and Forge: `config/itemgraph-database.toml`
    - Fabric: `config/itemgraph.properties`
4. Set [`general.database_backend`](settings.md#general-database-backend) to `mysql_mariadb`. On NeoForge that is in `config/itemgraph-server.toml`.
5. Start the server and run `/ig status`.

If the database is on another machine, set [`general.database_ssl_mode`](settings.md#general-database-ssl-mode) to `verify-full`. Without it, everything travels unencrypted.

The history in the SQLite file is not copied over. The new database starts empty.

!!! warning "Did you use MySQL with version 1.0.6 or older on NeoForge?"
    Those versions kept the login in `itemgraph-server.toml`, a file that NeoForge sends to every player who joins. ItemGraph moves it to its own file by itself. **Change the password of that database user**, because players may have received the old one.
