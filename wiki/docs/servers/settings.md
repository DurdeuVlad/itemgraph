---
title: All settings
description: Every setting with its default, and where to change it.
keywords: [config, configuration, toml, properties, options, file, default]
---

You do not have to change anything. If you want to, there are two ways.

**In the game or the console.** `/ig config` lists all settings. Click one to change it, or type it:

```text
/ig config set query.default_rows 20
/ig config reset query.default_rows
```

The answer says if it works at once or after a restart.

**In the files.** Stop the server first. ItemGraph reads them only when it starts, `/reload` does nothing here.

| File | What is in it |
|---|---|
| NeoForge `config/itemgraph-server.toml` | Everything that is not in the next two |
| NeoForge `config/itemgraph-recording.toml` | What is recorded and what is left out |
| NeoForge `config/itemgraph-database.toml` | The login for MySQL or MariaDB |
| Fabric `config/itemgraph.properties` | Everything |
| `config/itemgraph/lang/<language>.properties` | [Your own texts](#your-own-texts) |

On NeoForge, a copy of `itemgraph-server.toml` in `<world>/serverconfig/` wins for that world.

The names below are those of NeoForge. In `/ig config` they are the same on Fabric. In the Fabric file they have the name given after *Fabric*. For Forge on 1.20.1 see [Minecraft 1.20.1](1.20.1.md).

## What is recorded

{{ settings("record") }}

## What is left out

All lists are empty at first. An entry is an ID, a `#tag` for items, blocks and entities, or a pattern with `*`.

```text
/ig config add exclude.items create:*
/ig config remove exclude.items create:*
```

{{ settings("exclude") }}

## Searching

{{ settings("search") }}

## Recording

{{ settings("capture") }}

## How long records are kept

{{ settings("keep") }}

## Database

{{ settings("database") }}

## GriefLogger

{{ settings("grieflogger") }}

## Inner workings

Nobody needs to change these on a normal server.

{{ settings("inside") }}

{{ check_settings() }}

## Your own texts

Every message can be reworded, and you can add a language.

1. Create `config/itemgraph/lang/en_us.properties`, or use the name of the language your server is set to.
2. Copy the lines you want to change from [the file with all texts](https://github.com/DurdeuVlad/itemgraph/blob/main/common/src/main/resources/assets/itemgraph/lang/en_us.properties) and change what comes after `=`. Leave `{0}` and `{1}` in, ItemGraph puts names and numbers there.
3. Save it as UTF-8 and run `/ig config set general.language en_us`.

Lines you leave out keep their normal text. A new file such as `de_de.properties` adds that language.
