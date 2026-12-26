# GriefLogger Integration

**Audience:** server operators migrating from GriefLogger, and maintainers
checking the read-only boundary. If you only need the migration path, use the
checklist below; the rest of the document is the design and evidence contract.

## Migration checklist

1. Confirm the source version. On Minecraft 1.20.1, GriefLogger `1.2.4` and
   `2.0.0` are tested; a database with other tables is rejected cleanly rather than
   mis-imported.
2. Install the standard ItemGraph jar for the loader — beside GriefLogger or
   after removing it; both work because the SQLite driver is isolated (see
   "Artifact selection and SQLite isolation" below). Start the server once.
3. With GriefLogger still installed, ItemGraph detects it at server start and,
   while `grieflogger_auto_migrate=true` (the default), automatically enables
   the read-only bridge, queues the one-time historical import, and keeps
   polling new rows on the ingestion worker. No config change is required.
4. With GriefLogger already removed, **keep its `database.db` file**
   (GriefLogger 2.0.0 writes it to `config/grieflogger/`, GriefLogger 1.2 to the
   server folder) and enable the bridge:
   Forge `general.grieflogger_integration_enabled=true`,
   Fabric `grieflogger_integration_enabled=true`. The default
   `grieflogger_database_path` value `database.db` finds
   `config/grieflogger/database.db`, or else `database.db` in the server folder; set an explicit path only when the file
   lives elsewhere. Restart, then run `/ig ingest history` if the automatic
   import was not already queued at startup.
5. Verify with `/ig status`: check the source line, the latest import status,
   and imported/opaque row counts. `FAILED` means committed partial data
   exists, not a clean zero-row import. Queries over imported rows need a
   completed sync/import.
6. Rollback note: disabling the bridge keys (`grieflogger_integration_enabled`
   and `grieflogger_auto_migrate`) stops new source reads; already imported
   rows remain in ItemGraph's own database as provenance evidence.

## Purpose

ItemGraph is the standalone product and native-only operation is the default.
GriefLogger's database is used only by the optional read-only migration bridge.
The bridge turns on automatically when the GriefLogger mod is detected
(`grieflogger_auto_migrate=true`) and can also be enabled explicitly for a
retained database file after the mod is removed.

## Supported modes

| GriefLogger installation | ItemGraph behavior |
|---|---|
| Default, GriefLogger absent | ItemGraph records native evidence into its own database. It does not probe `database.db` or perform any GriefLogger database reads. |
| GriefLogger installed alongside | Detected at server start. With `grieflogger_auto_migrate=true` (default) ItemGraph enables the read-only bridge, finds its database, queues the historical import once, and keeps polling new rows on the 60-second ingestion cycle — all without touching GriefLogger's database for writes. Set `grieflogger_auto_migrate=false` to run both mods with the bridge off. |
| Explicit migration mode (GriefLogger removed, file retained) | Set `general.grieflogger_integration_enabled=true` in Forge or `grieflogger_integration_enabled=true` in Fabric and point `grieflogger_database_path` at a retained `database.db` file; the default value already finds it in `config/grieflogger/` or in the server folder. ItemGraph then polls supported `items` and `containers` rows read-only and queues the documented legacy-table import at startup; `/ig ingest history` re-queues it manually. |

When GriefLogger's own settings (`grieflogger-server.yaml` for 2.0.0, `grieflogger.toml` for 1.2) turn MySQL on, its live
rows are in MySQL — ItemGraph cannot read that backend and logs a warning; only
the stale on-disk SQLite file, if present, is imported.

Every released GriefLogger version shares the same 11-table SQLite schema, so
one capability contract accepts all of them; [GriefLogger schema
versions](GRIEFLOGGER_SCHEMA_VERSIONS.md) documents the cross-version evidence
and the discovery/WAL caveats for automatic import.

Native capture, ItemGraph-owned storage, correlation, and native queries work in
either mode. The migration bridge is not needed for normal ItemGraph operation;
legacy-source queries require that source evidence be imported or synchronized.

## Artifact selection and SQLite isolation

ItemGraph coexists with GriefLogger on the same server. The reason the pair
used to conflict was the SQLite driver: each mod bundled `org.sqlite.*`,
GriefLogger inside its main mod jar and ItemGraph via Jar-in-Jar (Forge) or
a nested jar (Fabric), so Java module resolution saw the package twice and
aborted startup. ItemGraph now ships `sqlite-jdbc` as an opaque resource at
`META-INF/iglibs/sqlite-jdbc-<version>.jar` and loads it in a private,
platform-parented classloader (`com.itemgraph.db.SqliteJdbc`) — no
`org.sqlite.*` class ever sits on ItemGraph's module or classpath, so nothing
collides with the copy inside the GriefLogger jar. Metadata reflects the
supported pairing: Forge declares GriefLogger `mandatory=false` with
`ordering="AFTER"` (so GriefLogger opens its database before ItemGraph's start-up check;
if its tables do not exist yet, the import waits for them), and Fabric lists it under `suggests`.

The earlier `-grieflogger-compatible` artifacts (which omitted ItemGraph's
SQLite copy and required GriefLogger `1.2.10-1.21.1`) were retired after
`0.4.0-beta.1`; no later release ships them — the standard jar now works in
both layouts.

ItemGraph-owned storage can use SQLite (the default) or MySQL/MariaDB through the
same migration and query contract. Forge exposes `general.database_backend`
and, in `config/itemgraph-database.toml`,
`database_host`, `database_port`, `database_name`, `database_username`,
`database_password`, `database_ssl_mode`, and `database_connection_timeout_ms`, plus
`storage.use_indexes`. Fabric exposes the storage key as `use_indexes` and the
other keys in `config/itemgraph.properties`. `use_indexes=true` is the default
and manages ItemGraph's optional non-unique lookup indexes on startup. Set it
to `false` and restart to remove
those performance indexes; setting it back to `true` and restarting recreates
them. MySQL/MariaDB retain an index when it is the only index supporting a
foreign key, because those engines require the index to enforce the constraint.
Migration-owned unique indexes remain enabled. This setting applies only to
ItemGraph's database and never changes GriefLogger's read-only database.
The SSL mode accepts
`disable`, `trust`, `verify-ca`, or `verify-full`. Use `mysql_mariadb` for the network
backend. The supported CI floor is MySQL 8.0+ and MariaDB 10.11+; the bundled
MariaDB Connector/J 3.5.7 driver is used for both server families. GriefLogger's
source database remains SQLite and read-only regardless of ItemGraph's own backend.
Application connections do not enable RSA public-key retrieval. MySQL deployments
using `caching_sha2_password` must configure `database_ssl_mode=verify-full` (or
`verify-ca` with an explicitly trusted CA) or use a server authentication method
that does not require key retrieval. `trust` encrypts the connection but does not
verify the server identity. The default `disable` mode is plaintext and is intended
only for local loopback development; ItemGraph logs a warning when a non-loopback
host uses it. Configure `verify-full` for production, or `verify-ca` when the
deployment has an explicitly trusted CA and hostname verification is handled
separately.
The CI-only MySQL fixture explicitly enables `allowPublicKeyRetrieval` with dummy
credentials to exercise the disposable service.

This artifact is a temporary bridge while tracked replacement gates remain
open; it is not required when running ItemGraph alone. Its tested scope is
GriefLogger `1.2.4` and `2.0.0` on
Minecraft 1.20.1, on Forge 47 and Fabric. Other GriefLogger versions need a separate
compatibility check before widening this artifact's declared version range.

## Events that both mods record

While both mods run, GriefLogger logs the same chest moves, drops, blocks, chats and logins that
ItemGraph records. Storing both would double every amount, and a drop could no longer be linked to its
pickup. So `NativeCaptureCoverage` decides for each GriefLogger row, in the 60-second sync and in the
history import, whether ItemGraph already has the event:

1. **Item movements in a capture session.** `ig_capture_sessions` (schema 26) holds one row per server run in which
   ItemGraph recorded. A run ends with the last event ItemGraph stored, so the time after a crash is
   not claimed. Rows of `items` and `containers` inside a run, with a tolerance of 5 seconds, are
   left out.
2. **Same event.** Older versions stored no sessions. There a movement is left out only if
   ItemGraph's own record exists: same player, action, item and amount within 1 second. A chest
   visit is compared by the time the chest was closed, and GriefLogger may split its amount into stacks.
   Blocks, chats, commands and logins always need such a record, because ItemGraph does not record
   all of them. ItemGraph on Fabric before 1.0.5 recorded block placement only for creative players,
   so GriefLogger's rows of older survival placements stay.

Every other row is kept, also from before ItemGraph was installed, from days without it, and from servers
that turned native capture off. `/ig status full` counts the rows left out as `griefLoggerRowsSkipped`.

`GriefLoggerDuplicateCleanup` applies the same rules once to records that older versions stored twice.
The copies move to `ig_legacy_observation_evidence` with archive version 26, links and ambiguous
groups that used them are removed, and the correlation pass works those links out again from
ItemGraph's own records. Imported original rows in `ig_grieflogger_rows` stay; only their lines in the
lookup go.

At server start the history is imported only if GriefLogger holds an event that neither an earlier
import nor ItemGraph has. `/ig ingest history` always runs an import. The first import stores the
whole history. Later ones add only the rows after the last one that was read, which
`ig_source_checkpoints` keeps per table as `grieflogger_history:<table>`. The lookup reads the first
import, `grieflogger_history_snapshot_run`, and everything added since. If another GriefLogger database
takes the place of the old one, its whole history is imported and shown instead.

## What the settings leave out

The [`record.*` switches and `exclude.*` lists](CONFIGURATION.md#choose-what-is-recorded) also apply to rows from
GriefLogger. Otherwise GriefLogger would bring back what the owner left out. A left-out row is not copied, and turning a
setting back on does not copy it later. Rows that were copied before stay, and so do
GriefLogger's name tables (players, worlds, and materials), which hold no events. GriefLogger's own database is never changed.

## Integration principle

```text
ItemGraph               = standalone native evidence, reconstruction, and graph inference
GriefLogger bridge      = opt-in, read-only legacy migration source; disabled by default
```

GriefLogger must always be treated as read-only. Installing GriefLogger does not enable
the bridge. The source path is not checked while migration mode is disabled. When enabled, ingestion skips gracefully with
no log spam if the database is absent.

### Historical item data

Minecraft 1.20.1 keeps item data in one NBT tag. GriefLogger 2.0.0 stores it as compressed NBT.
GriefLogger 1.2 stores it as text in ASCII, which replaces every other character, such as accents
in item names, with `?`. ItemGraph reads both; it cannot bring the replaced characters back, so
such an item gets another fingerprint than the live item. A blob in
neither form cannot be decoded. ItemGraph preserves the original blob and continues ingestion with
an opaque SHA-256 fingerprint for that row, so distinct undecodable payloads do not
collapse into one item-ID fingerprint. Component-level distinctions remain
unresolved until the blob can be decoded. These expected
historical compatibility failures are recorded at DEBUG level with the raw hash; the
same raw hash is decoded and diagnosed once while its entry remains in the bounded
registry-aware cache, so repeated source rows do not produce log or codec spam. The
cache is cleared when the server supplies a new registry context, allowing a retry
after the compatible modpack is restored.

## Reconnaissance checklist

Before coding the integration, inspect the actual staging installation and record:

- GriefLogger mod version
- Minecraft version
- Forge version
- database engine
- database file/path
- relevant tables
- primary keys
- timestamp representation
- player/user tables
- material/item tables
- container event tables
- pickup/drop tables
- NBT/component representation
- indexes
- schema versioning behavior

Do not rely solely on online documentation if the installed version differs.

## Verified Coverage Matrix

| Event | GriefLogger coverage | Metadata quality | ItemGraph hook status |
|---|---|---:|---|
| Container add | Native (`containers` table, action 1) | Canonical components | Reused from GriefLogger; without it, `ContainerSessionListener` emits an interval-bounded `ADD_ITEM` session net delta between open/close. A zero-net withdraw-and-return is not represented. |
| Container remove | Native (`containers` table, action 0) | Canonical components | Reused from GriefLogger; without it, session net delta emits `REMOVE_ITEM`; not click-time history. |
| Capability-mediated transfer | None | N/A | `ContainerCapabilityWrapper` emits `CAPABILITY_INSERT`/`CAPABILITY_EXTRACT` with caller and remote endpoint UNKNOWN; the cause is not asserted as hopper/automation. |
| Player pickup | Native (`items` table, action 3) | Canonical components | Reused + supplemented with `ItemEntity` UUID only when the spatial/time match is unique |
| Player drop | Native (`items` table, action 2) | Canonical components | Ground row emitted only after the ItemEntity is confirmed in the level; canceled toss is `DROP_CANCELLED` to UNKNOWN |
| Crafting | None | N/A | Implemented: `ItemCraftedEvent` |
| Smelting | None | N/A | Implemented: `ItemSmeltedEvent` |
| Armor stand interaction | No writer in the exact 1.2.10-1.21.1 release; pinned 26.2 source writes a completed interaction | `INTERACT_ENTITY` | ItemGraph records consuming results from the `ArmorStand.interactAt` override and inherited `Entity.interact` fallback as `INTERACT_ENTITY_COMPLETED`, `FAIL` as `INTERACT_ENTITY_DENIED`, and fallback-method `PASS` as `INTERACT_ENTITY_UNRESOLVED`. Forge callback cancellation is retained as denied/canceled evidence. Fabric wraps the aggregate `UseEntityCallback` invoker and records its final non-`PASS` result once, including short-circuits before or after ItemGraph's listener. Runtime player-interaction replay remains unverified. Attempts retain held item ID, count, and canonical fingerprint hash only. These results do not establish an item transfer. |
| Anvil rename / repair | None | N/A | Implemented: `AnvilRepairEvent` |
| Player ground bridge | Inferred across events | Canonical fingerprints | Implemented: `CorrelationEngine` (300s window) |

## Safe database access

The GriefLogger connection must be read-only wherever the database driver supports it.

Forbidden operations:

- `INSERT`
- `UPDATE`
- `DELETE`
- `ALTER`
- `DROP`
- schema migration
- repair
- vacuum/compaction that writes to DB
- index creation
- trigger creation

ItemGraph should maintain its own import checkpoint.

Example concept:

```text
source = grief_logger
last_seen_event_id = 918221
last_seen_timestamp = ...
```

## Incremental ingestion

The historical importer is an explicit operator-triggered pass; it does not run
on every 60-second item/container ingestion tick. `GriefLoggerHistoricalImporter`
reads all eleven pinned 26.2 tables through the read-only adapter and writes only
ItemGraph-owned `ig_grieflogger_*` tables.

Preferred behavior:

1. Compute the source file SHA-256 and deterministic schema fingerprint.
2. Read each present table in bounded batches, using a primary-key source key or
   deterministic payload-hash/ordinal identity; SQLite `rowid` is retained as
   provenance when available but is not treated as a durable identity.
3. Preserve every row as canonical JSON plus original binary fields and explicit
   unresolved reasons for opaque payloads or unknown action IDs.
4. Validate the supported GriefLogger core schema before creating an import run;
   an unrelated readable SQLite file is rejected instead of being reported as a
   complete import with eleven missing tables.
5. Use an independent ItemGraph writer connection, commit bounded row batches and
   table boundaries, and advance checkpoints only after successful persistence so
   live observation queues are not blocked by the historical scan.
6. Re-running the same source is idempotent through the source-hash/table/key
   primary key; a failed source snapshot can resume without writing the source.

If a later table fails after earlier batches were committed, the run is marked
`FAILED` with the durable table and row counts plus the failed table's committed
partial report. The status record therefore cannot claim zero imported rows while
the provenance ledger already contains committed data.

The import report records missing tables, source/schema fingerprints, row counts,
opaque counts, checkpoint keys, and completion status in
`ig_grieflogger_import_runs` and `ig_grieflogger_import_checkpoints`.

### Normalized historical lookup

Migration v15 adds the rebuildable `ig_grieflogger_lookup` projection. Migration
v16 adds a unique `(source_type, source_event_id)` index to `ig_audit_events` so
native events with durable producer identities are retry-safe. Rows from
`items`, `containers`, `blocks`, `sessions`, `chats`, and `commands` are normalized
while the source connection is open read-only. The projection preserves the source
table and stable source key, original action ID, timestamp, actor UUID/name, level
and coordinates, material/entity subject, quantity, and an evidence class. A
historical username row is selected by UUID and the latest username timestamp at or
before the event, so a rename does not rewrite earlier evidence. Opaque component
bytes remain in `ig_grieflogger_rows`; the projection stores their SHA-256 and marks
the row `UNRESOLVED` with an explicit reason.

`UnifiedEvidenceQueryService.findFiltered` merges these normalized rows with native
audit, observations, and transformations. Reference and identity tables have no
event location, so they are available only through the exact
`source_sha256`/`table_name`/`source_key` method
`findHistoricalProvenance`; those rows are labeled `PROVENANCE_ONLY` and never
contribute item quantity. When multiple immutable source snapshots exist, the
bounded timeline uses the latest completed snapshot; exact provenance lookup can
still open any earlier snapshot by its source hash.

## Source identity

Imported observations should preserve:

- source system
- source table/event type
- source row ID
- original timestamp
- source player identity
- original coordinates
- original item data

A unique constraint over source + source-event ID prevents replay of one producer's row. It
does not establish that a GriefLogger row and an ItemGraph row describe the same physical
event. Cross-source equivalence requires a unique shared `item_entity_uuid` plus matching
action family, fingerprint, amount, actor, and timestamps within 250 ms. Both source rows stay
stored and are cited by the inferred edge; only one canonical row contributes capacity.
Compatible rows without a unique shared entity identity are marked ambiguous and withheld from
allocation. ItemGraph's derived source-group tables and edge-state corrections never write to
the GriefLogger database.

## Schema drift

The integration layer must fail safely if GriefLogger changes its schema.

Do not silently reinterpret incompatible columns.

Preferred behavior:

- identify supported schema/version
- log clear incompatibility
- disable affected ingestion
- keep ItemGraph server functional where possible
- never attempt automatic mutation of GriefLogger

## Direct hooks vs GriefLogger reuse

Only add ItemGraph hooks when they provide evidence GriefLogger does not already capture with sufficient fidelity.

Examples of potentially valuable missing hooks:

- armor stand method results from the `ArmorStand.interactAt` override and inherited `Entity.interact` fallback, plus canceled callbacks on both loaders (interaction evidence only; equipment movement remains unobserved). Fabric captures the final aggregate callback result, but live player-interaction replay remains unverified
- unusual modded inventory transitions
- player-inventory-only events
- custom coffer behavior
- item entity UUID correlation
- inventory transitions hidden from ordinary container logs

The actual list must be based on staging evidence.

## Failure modes

ItemGraph should survive:

- GriefLogger database temporarily locked
- database unavailable during startup
- malformed historical row
- unsupported source schema
- duplicate row ingestion
- partial import
- ItemGraph restart mid-import

The source must remain untouched in every case.
