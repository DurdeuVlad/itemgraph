# ItemGraph

**Trace item movement through time.**

ItemGraph is a server-side Minecraft moderation and forensic analysis mod for
**Forge and Fabric 1.20.1**. It answers the question ordinary grief loggers
cannot: *given the recorded evidence, how did this item plausibly move from one
place to another?*

Players do not need the mod on their clients. ItemGraph records native server
evidence into its own database — plausible item-type and stack-quantity
movement across players, supported vanilla containers, and ground/entity
observations over time, plus a native audit ledger for non-item events — and
builds an explainable temporal item-flow graph from it.

This is the Minecraft 1.20.1 line. The line for NeoForge and Fabric 1.21.1 is on the
[`main` branch](https://github.com/DurdeuVlad/itemgraph/tree/main); what differs is listed in
[Minecraft 1.20.1 notes](docs/MINECRAFT_1.20.1.md).

**New here?** Start with the [admin quick start](docs/ADMIN_QUICK_START.md) —
it maps common incident questions to the exact command that answers each one.

## What ItemGraph proves — and what it never claims

ItemGraph keeps four kinds of results strictly separate, on every line of
output and in every stored row:

| Label | Meaning |
| --- | --- |
| `OBSERVED` | A specific event or inventory delta was directly recorded. |
| `INFERRED` | ItemGraph linked observations under deterministic temporal, quantity, metadata, endpoint, and candidate rules. An explanation, not a direct observation. |
| `AMBIGUOUS` | Multiple targets or candidate flows fit. The candidates are shown; nothing is silently picked. |
| `UNRESOLVED` | The event is known, but its cause, destination, or relationship cannot be safely claimed. |

Two rules follow from this:

- ItemGraph reconstructs **item type / metadata / quantity** flow. It does
  **not** assign a permanent UUID to every physical item, and a matching
  fingerprint never proves two stacks are the same physical item.
- Unless creation, destruction, or transformation evidence exists, inferred
  flow must conserve quantity. Every inferred edge links back to the exact
  evidence IDs and deterministic scoring factors behind it — ask
  `/ig explain <edgeId>`.

An empty query result means no matching stored row exists. It does not prove
nothing happened; the [coverage limits](docs/FEATURE_PARITY_INVENTORY.md) list
event families that are not yet captured.

ItemGraph records vanilla hopper, dispenser, and dropper movement on both loaders, and
what a player moves through a storage screen: vanilla containers, chest minecarts and
boats, and blocks or entities of other mods that use a standard storage screen.
Other mods can opt into exact transfer evidence through the Fabric Transfer API or
Forge `IItemHandler` adapter documented in [the Java API guide](docs/API.md).
Portable inventories must provide a stable opaque inventory ID. Arbitrary third-party
inventory calls are not globally intercepted; the owning mod must integrate the adapter.

## Install

Releases ship exactly two files. Pick the one matching the server's loader —
Forge is the primary loader and Fabric is also supported.

- `itemgraph-1.20.1-<version>-forge.jar` for Forge 47.1.10 or newer, and for NeoForge 47.1
- `itemgraph-1.20.1-<version>-fabric.jar` for Fabric Loader 0.16.10 or newer with Fabric API 0.92.0 or newer

Place the jar in the server's `mods/` folder and restart. ItemGraph targets
Minecraft **1.20.1** on dedicated servers. Both versions also work in singleplayer and LAN
worlds, where each world keeps its own history.

ItemGraph **replaces** GriefLogger and can also run beside it. The SQLite
driver is embedded at `META-INF/iglibs/` and loaded in a private classloader,
so it never collides with the `org.sqlite.*` copy inside the GriefLogger jar —
Forge marks GriefLogger `optional`/`AFTER`, Fabric lists it under
`suggests`. When the GriefLogger mod is detected at server start, ItemGraph
automatically migrates its history read-only (see the migration steps below);
set `grieflogger_auto_migrate=false` to run both mods untouched. The
`0.4.0-beta.1` release published two `-grieflogger-compatible` jars as the
final coexistence artifacts; they are deprecated and no later release ships
them.

**ItemGraph runs independently of GriefLogger.** Native capture, storage,
reconstruction, and native queries require neither the GriefLogger jar nor its
database. Fabric and Forge use loader-specific event adapters over the same
ItemGraph ledger. Native replacement coverage is tracked in
[GriefLogger replacement parity](docs/GRIEFLOGGER_PARITY.md).

## Migrate a server that runs GriefLogger

A read-only migration bridge imports legacy evidence. It turns on
automatically when the GriefLogger mod is detected (`grieflogger_auto_migrate`
defaults to `true`) and can also be enabled explicitly for a retained database
file.

1. Install the standard ItemGraph jar for the loader — beside GriefLogger or
   after removing it. If GriefLogger is removed, **keep its `database.db`
   file**. GriefLogger 2.0.0 keeps it in `config/grieflogger/`, GriefLogger 1.2 in the
   server folder.
2. With GriefLogger still installed: restart; ItemGraph detects the mod,
   finds its database in either place, queues the
   historical import, and keeps polling new rows — no config change needed.
3. With GriefLogger already removed: set Forge
   `general.grieflogger_integration_enabled=true` or Fabric
   `grieflogger_integration_enabled=true`; the default
   `grieflogger_database_path` already finds
   `config/grieflogger/database.db`, or else `database.db` in the server folder. Restart — the import is queued at startup,
   or run `/ig ingest history` manually.
4. The source database stays read-only; ItemGraph writes imported rows and
   reports only to its own database. `/ig status` shows the source state and
   import progress.

GriefLogger `1.2.4` and `2.0.0` for Minecraft 1.20.1 are the tested import sources; a
database with other tables is rejected cleanly rather than mis-imported. GriefLogger 1.2
saves item data as plain ASCII, so accents and other special characters in item names were
already replaced by `?` in its database. Queries over imported
legacy rows require a completed source sync/import. Full procedure:
[GriefLogger integration](docs/GRIEFLOGGER_INTEGRATION.md).

## Configure storage

ItemGraph-owned storage defaults to **SQLite** — most servers need no database
configuration at all. The full key, default, range, and restart matrix is in
the [configuration reference](docs/CONFIGURATION.md); the essentials:

| Goal | Setting |
| --- | --- |
| MySQL/MariaDB instead of SQLite | `database_backend=mysql_mariadb` plus `database_host`, `database_port`, `database_name`, `database_username`, `database_password`, `database_ssl_mode`, `database_connection_timeout_ms` |
| TLS to MySQL/MariaDB | `database_ssl_mode=verify-full` for production (use `verify-ca` with an explicitly trusted CA); `verify-full`/`verify-ca` are required for MySQL `caching_sha2_password`. `disable` is intended for a server authentication method that does not require RSA key retrieval, keeps database traffic plaintext, and warns when used with a non-loopback host |
| Optional non-unique lookup indexes | Enabled by default. Set Forge `storage.use_indexes=false` or Fabric `use_indexes=false` and restart to drop them; set `true` and restart to recreate. Required unique indexes stay for deduplication; MySQL/MariaDB also retain an index when it alone supports a foreign key |
| Record less | `record.*` switches and `exclude.*` lists, see [Customize](#customize-without-code) |
| Query page size | Output defaults to ten rows (`query.default_rows`); `[limit]` asks for more, up to `query.max_page_size`/`max_page_size` (range 1–100) |

Forge's database connection keys are under `general` in
`config/itemgraph-database.toml`; the index setting is
under `storage` in its server TOML. Evidence is kept forever by
default. When the database gets too big, [`/ig archive`](docs/CONFIGURATION.md#keep-the-database-small) moves old
records into small files and brings them back when you need them, and a
[retention setting or `/ig purge`](docs/CONFIGURATION.md#deleting-old-evidence)
deletes them. Legacy V3–V5 topology
resets preserve old observation rows and their raw payloads in
`ig_legacy_observation_evidence`; those superseded rows remain available for
forensic review and are excluded from current graph queries.

## Customize without code

The defaults record everything that ItemGraph supports. Server owners and modpack makers can change that in the
config files, or in game with `/ig config` (level 4 when unset, tab completion included):

```text
/ig config set record.chat false
/ig config add exclude.commands login
/ig config add exclude.items #minecraft:planks
/ig config set query.default_rows 20
/ig config reset record.chat
```

- **What is recorded:** switches for chat, commands, joins, blocks, entities, world changes, automation, and crafting, and
  lists of items, blocks, entities, commands, players, and worlds to leave out.
- **How it answers:** rows per answer, the radius of `/ig near`, and the language.
- **What it says:** reword any text or add a language in `config/itemgraph/lang/`.
- **How long it keeps records,** if old ones are deleted or moved into files, and how fresh a record a player may delete.

Every setting with its file, default, and range is in the [configuration reference](docs/CONFIGURATION.md). To see
what the settings left out and since when, run `/ig config history`. How ItemGraph rates its own certainty is fixed on
purpose: a confidence of 0.9 means the same on every server.

## Verify ItemGraph is working

```text
/ig status full
/ig audit
```

`/ig status` starts with an `ACTION` line — a safe next step when a
database/capture stop is reported, or a warning that no stop was reported
(capture coverage is still unproven). `captureState=ACTIVE` confirms the
capture path is open; it does not prove every event type is supported.
`/ig audit` checks stored-data invariants off-thread. Before trusting an empty
search, confirm capture was active and the event type is supported — the
[admin quick start](docs/ADMIN_QUICK_START.md) has the full status-field table.

Native ItemGraph event capture starts automatically when enabled in config.

## Commands

`/itemgraph` and `/ig` are the same root. Every command requires
`itemgraph.command` plus its exact leaf nodes where listed. Unset named
permissions fall back to vanilla permission level 2; permission providers can
delegate each sensitive surface by exact node, nodes do not inherit through
dotted names, and an explicit permission-provider denial overrides operator
status.
Run `/ig help permissions` for the exact access nodes; the full contract is in
[Security and permissions](docs/SECURITY_AND_PERMISSIONS.md).

```text
/ig help [topic]
/ig help permissions
/ig near [blocks]
/ig status [full]
/ig audit
/ig export <filename> <filters>
/ig export full <filename> <filters>
/ig export verify <filename>
/ig export cancel <jobId>
/ig purge <days> [confirm]
/ig archive [list|<days> [confirm]]
/ig archive restore <name> [confirm]
/ig compact
/ig config [get|set|reset|add|remove|history]
/ig ingest now
/ig ingest history
/ig event   <observationId>
/ig explain <edgeId>
/ig lookup <eventType> [limit] [sinceMinutes]
/ig lookup near <dimension> <x> <y> <z> <radius> <eventType> [limit] [sinceMinutes]
/ig lookup player <playerName> <eventType> [limit] [sinceMinutes]
/ig lookup page <page> <eventType> [limit] [sinceMinutes]
/ig lookup action.<value> [user.<value>] [include.<value>] [exclude.<value>] [time.<value>] radius.<value>
/ig lookup provenance <sourceSha256> <table> <sourceKey> [limit]
/ig page <page> [session]
/ig trace item <query> [limit] [sinceMinutes]
/ig trace item-filtered <query> <metadata/time filters>
/ig trace player <playerName> [limit] [sinceMinutes]
/ig trace container <x> <y> <z> [limit] [sinceMinutes]
/ig gui item <query> [sinceMinutes]
/ig gui item-filtered <query> <metadata/time filters>
/ig gui player <playerName> [sinceMinutes]
/ig gui container <dimension> <x> <y> <z> [sinceMinutes]
/ig inspect [on|off|status]
```

What each one is for:

- `/ig help`: bare `/itemgraph` or `/ig` shows a short task-first overview. `/ig help commands` is a compact task hub that points to detailed topics; `/ig help <topic>` provides exact routes, syntax, and examples where applicable. Unknown topics suggest the closest matches and point to `/ig help commands`.
- `/ig audit`: performs off-thread verification of database invariants (conservation, positivity, relational graph integrity, and allocation state consistency).
- `/ig trace item`: accepts numeric fingerprint IDs, item registry names, or custom item names. A full name wins over items that only contain it. Quotes are only needed when the name ends in a number (for example, `/ig gui item "Sword 2"`); use `/ig gui item "id:123"` to force an exact fingerprint ID when a bare numeric query is ambiguous. Shows supported chronological lineage, including anvil transformations. Items inside shulker boxes, bundles, and other items that carry items are followed too: the row then names the box, as in `64x inside red_shulker_box`. Craft/smelt outputs with unobserved inputs remain unresolved audit events and do not create trace edges.
- `/ig trace item-filtered` and `/ig gui item-filtered`: narrow an item to an exact variant (custom name, damage, enchantment, lore, trim, or any component) and an exact UTC time range. These filters also work in `/ig lookup`. They need `itemgraph.metadata`, which falls back to level 4 when unset.
- `/ig export`: saves an incident as a file you can hand to another moderator. Names, coordinates, and raw data are redacted unless you use `/ig export full`. `/ig export verify` detects any later edit. See [incident bundle format and limits](docs/INCIDENT_BUNDLES.md).
- `/ig archive`: moves records older than a number of days into a compressed file, and brings them back with their old numbers. The daily cleanup can do it by itself. It needs `itemgraph.archive`, which falls back to level 4 when unset. See [keep the database small](docs/CONFIGURATION.md#keep-the-database-small).
- `/ig compact`: gives the room of deleted and archived records back to the disk at the next start (SQLite).
- `/ig config`: shows and changes the settings, and says for each change if it needs a restart. It needs `itemgraph.config`, which falls back to level 4 when unset.
- `/ig trace player`: shows all movements involving a player across inventories, ground drops/pickups, containers, and armor stands.
- `/ig trace container`: reconstructs item ingress and egress for a container at coordinates `(x, y, z)`.
- `/ig event`, `/ig explain`, and `/ig trace`: preserve their stable visible text and provide bounded hover fields for evidence class, safe item identity, canonical fingerprint hash, event kind, UTC time, and recorded endpoints. Recorded spatial endpoints include a player-only, one-use `[Go to ...]` link; it rechecks the originating query permissions when clicked and works only while that dimension is loaded.
- `/ig gui`: opens item/player/container timelines in a vanilla six-row chest menu. Without an argument it opens the container you look at, or the item in your main hand. Each page has at most nine entries. A numbered chat companion identifies each row by evidence class, safe item identity, event kind, and UTC time when available; row numbers match menu slots. Hover text and icons add detail. In a selected detail page, hover each paper icon to read its field; use the page controls and Back button to navigate. Ambiguous targets require candidate selection; missing identities have an explicit fallback. The command and every menu action require `itemgraph.command`, `itemgraph.gui`, and `itemgraph.audit`; see [Security and permissions](docs/SECURITY_AND_PERMISSIONS.md). The menu uses no custom client screen or packet and rejects inventory-movement actions.
- `/ig inspect`: toggles per-player inspection mode. Left-clicking a block shows that block's paginated audit history in chat. Right-clicking a block entity that implements `Container` opens the read-only flow browser instead of the normal container GUI. Double chests clicked on either half resolve to the same canonical anchor used when their contents are recorded. Other right-clicks show paginated block history; ordinary blocks select the block on the clicked face. A click is consumed when its read-only request is accepted and when the request is denied for a missing grant — denied inspection clicks must not break or toggle blocks — while transient rejections and rejected container right-clicks preserve vanilla interaction. `on`, `off`, and `status` are deterministic forms. The command and each inspection click require `itemgraph.command.inspect`; an inspection click on a container also requires `itemgraph.gui`. Permission loss disables inspection mode, tells the player why, and consumes the click that detected it. Consumption covers the click's whole packet set — the block use, the off-hand `useItemOn`, the item-use twin packet, entity right-clicks (`interact`/`interactAt`, denied and recorded as `INTERACT_ENTITY_DENIED` evidence), and entity left-clicks (attacks, denied and recorded as `ATTACK_ENTITY_DENIED` evidence) — so held or off-hand items, armor stands, shears, milk buckets, and name tags are never used on the inspected scene and no predicted hit can damage it, even on the revocation-detecting click; inspection does not record an inspection click as a transfer.
- `/ig lookup`: a level-1 lookup-only moderator needs both `itemgraph.command` and `itemgraph.command.lookup`. Add `itemgraph.command.page` for `/ig page` and clickable page controls. Provider denies override operator level 2; unset nodes use the level-2 fallback. Use `/ig help permissions` for the other nodes.
- `/ig lookup` and `/ig lookup filters` return native or unified evidence, depending on the syntax. Historical reads are asynchronous and read-only. Native event capture runs automatically when enabled in config. `/ig ingest now` optionally syncs from a configured GriefLogger source; `/ig ingest history` is a separate read-only import from that source. Full argument table and output format: [Query model](docs/QUERY_MODEL.md).

## Reading a trace result

Every result line is labeled with its evidence class — never once at the top,
so a paste of the output cannot silently upgrade inference to observation:

```text
[OBSERVED] CONTAINER 10,64,10 -> AlphaA : 1x at 2026-09-16 14:31:08 UTC (observation#8812 REMOVE_ITEM)
[OBSERVED] AlphaA -> GROUND 20,64,20 : 1x at 2026-09-16 14:31:18 UTC (observation#8813 DROP_ITEM)
[INFERRED conf=0.9990] AlphaA -> BetaB : 1x at 2026-09-16 14:31:18 UTC (edge#9931 inferred transfer spanning 1m0s)
[OBSERVED] GROUND 20,64,20 -> BetaB : 1x at 2026-09-16 14:32:18 UTC (observation#8814 PICKUP_ITEM)
```

A confidence value is a deterministic score computed from documented evidence
factors — not a calibrated probability that the history is true. `/ig explain`
shows the factors and candidate counts behind a link.

## How it thinks

ItemGraph models item history as a **directed temporal multigraph**.

- **Nodes** represent inventories or locations capable of holding items.
- **Observed events** record direct evidence.
- **Inferred edges** connect compatible observations into plausible item flow.
- **Time** is a first-class constraint: later evidence cannot explain an earlier event.
- **Quantity** is conserved unless creation, destruction, or transformation evidence exists.
- **Confidence** is explicit and explainable.

```text
Chest A --14:31, 1x named helmet--> Alice
Alice   --14:52, 1x named helmet--> Ground
Ground  --14:52, 1x named helmet--> Bob
Bob     --15:08, 1x named helmet--> Chest B
```

```text
Minecraft / Mod hooks / (optional) GriefLogger source
               |
               v
        Raw observations
               |
               v
        Evidence storage
               |
               v
    Correlation / inference engine
               |
               v
         Item Flow Graph
               |
               v
       Query + explanation UI
```

When the optional migration bridge is enabled, confirmed cross-source copies
preserve both raw rows but contribute one quantity capacity; uncertain matches
remain ambiguous. Container GUI observations are session net deltas with
explicit time bounds, not click history, and generic `IItemHandler` rows keep
caller/cause identity `UNKNOWN`.

Existing grief and audit loggers answer *who removed items from this chest* or
*what was broken here*. ItemGraph adds the reconstruction layer: *given all
available evidence, how did this named armor piece plausibly move from one
inventory to another over the last two days?*

The first useful vertical slice (the MVP contract) should:

1. Capture native ItemGraph evidence without requiring another mod.
2. Optionally import legacy GriefLogger history read-only during migration.
3. Canonicalize an item fingerprint.
4. Represent inventories as graph nodes.
5. Represent raw observations separately from inferred movement.
6. Reconstruct a simple item path through time.
7. Trace a distinctive named item.
8. Trace ordinary stack quantity flow.
9. Explain why an inferred edge exists.
10. Persist across restarts.
11. Demonstrate the feature safely on staging.

## Server message language

Server messages can use `en_us`, `nl_nl`, or `zh_tw` through Forge
`general.language` or Fabric `language`, or a language and wording
[of your own](docs/CONFIGURATION.md#your-own-texts). Text is rendered server-side for
vanilla clients; missing keys fall back to English. Help entry text and
navigation labels have translated entries; the other source phrases
currently use the explicit English fallback inventory, including detailed help
topics. The exact GriefLogger `1.2.10-1.21.1` locale inventory is unknown;
supported ItemGraph locales are based on pinned 26.2 source config research
only.

## Preview integration API

Trusted server mods can use `com.itemgraph.api` `PREVIEW_3` to register their own source
identity, submit bounded raw observations, and run asynchronous item/player/container
queries. The API is shipped in this JAR, uses a service-issued `SourceHandle`, and returns
immutable DTOs plus opaque evidence URIs—not JDBC, schema IDs, mutable Minecraft state, or
caller-provided inference. A compiling Forge fixture lives in `examples/api-consumer`.
The complete boundary and authorization rules are in [Preview integration API](docs/API.md).

## Project identity

- **Name:** ItemGraph
- **Mod ID:** `itemgraph`
- **Primary command:** `/itemgraph`
- **Alias:** `/ig`
- **Platforms:** Fabric, Forge
- **Target Minecraft version:** 1.20.1
- **Primary deployment model:** dedicated server; singleplayer and LAN worlds also work
- **Preview integration API:** `com.itemgraph.api` `PREVIEW_3` in the main JAR
- **Changelog:** [`CHANGELOG.md`](CHANGELOG.md)
- **Tagline:** *Trace item movement through time.*

## Documentation

For server admins and moderators:

- [Admin quick start](docs/ADMIN_QUICK_START.md) — incident question → exact command
- [Query model](docs/QUERY_MODEL.md) — full command and filter reference
- [Security and permissions](docs/SECURITY_AND_PERMISSIONS.md) — exact permission nodes
- [Configuration reference](docs/CONFIGURATION.md) — every config key
- [Minecraft 1.20.1 notes](docs/MINECRAFT_1.20.1.md): what differs from the 1.21.1 line
- [GriefLogger integration](docs/GRIEFLOGGER_INTEGRATION.md) — read-only history import
- [ItemGraph event taxonomy](docs/EVENT_TAXONOMY.md) — captured event types

For integrators and contributors:

- [Preview integration API](docs/API.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Evidence model](docs/EVIDENCE_MODEL.md)
- [Test plan](docs/TEST_PLAN.md)
- [Implementation plan](docs/IMPLEMENTATION_PLAN.md)
- [Documentation writing contract](docs/WRITING.md)

Records and project state:

- [Business and intended value](Business.md)
- [Decision log](Decision.md)
- [Milestones](Milestones.md)
- [Complete GriefLogger and ItemGraph feature comparison](docs/FEATURE_PARITY_INVENTORY.md)
- [GriefLogger schema versions](docs/GRIEFLOGGER_SCHEMA_VERSIONS.md)
- [GriefLogger source audit](docs/GRIEFLOGGER_SOURCE_AUDIT.md)
- [GriefLogger replacement parity](docs/GRIEFLOGGER_PARITY.md)
- [UX audit](docs/UX_AUDIT.md)
- [Branding](docs/BRANDING.md)
- [Collaboration policy](Collaboration.md)
- [Open-source policy](OSS.md)
- [Contributing](CONTRIBUTING.md)
- [Security policy](SECURITY.md)
- [Code of conduct](CODE_OF_CONDUCT.md)
- [MIT license](LICENSE)

## Open-source project

ItemGraph is developed in the open under the MIT License. External
contributions use forks and pull requests. The configured non-publishing CI
workflow runs on pull requests and pushes to `ver/1.20.1`; release publishing remains
a maintainer-only tag operation and never exposes release credentials to fork
contributors.

Read CONTRIBUTING.md before opening a pull request. Report security issues
privately using SECURITY.md.

## Development rule

**Production must never be used as the development environment.**

All discovery, schema inspection, testing, database exploration, and early implementation must happen on staging.

> Evidence first. Inference second. Confidence explicit. Every conclusion traceable.
