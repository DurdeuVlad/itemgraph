# ItemGraph configuration reference

**Audience:** server operators. Every key below has its Forge TOML path,
Fabric properties key, default, accepted range, and reload requirement in the
tables; the prose sections explain the behavior behind groups of keys.

**Most servers need no configuration at all.** The defaults use a local SQLite file, record
everything that ItemGraph supports, and keep it until you ask for a cleanup. Change a setting to
record less, to reword what players and staff read, or to use another database.

There are two ways to change a setting:

- **By command:** [`/ig config`](#change-settings-by-command) saves the change to the file. Settings
  marked "At once by command" in the tables apply immediately, the others after a restart.
- **In the files:** stop the server, edit, and start it. ItemGraph reads its files only while the server
  starts, and `/reload` does not read them again.

| File | Holds |
| --- | --- |
| Forge `<world>/serverconfig/itemgraph-server.toml` | General settings of this world |
| Forge `config/itemgraph-recording.toml` | What is recorded: the `record` switches and the `exclude` lists |
| Forge `config/itemgraph-database.toml` | The MySQL or MariaDB login |
| Fabric `config/itemgraph.properties` | All of the above |
| `config/itemgraph/lang/<language>.properties` | Your own wording of any ItemGraph text, see [Your own texts](#your-own-texts) |

Modpack makers can ship the `config/` files in the pack. The Forge server file belongs in `defaultconfigs/`, from where
Forge copies it into new worlds. Missing settings are added with their defaults at the first start.

Invalid ItemGraph operational settings fail server startup with the key and
accepted value or range in the error. Forge validates the original TOML
value and fails startup on invalid types or ranges; it does not clamp invalid
database or correlation settings into a different accepted value.
Network database validation names the corresponding `general.*` key and never
includes the configured password in its error message. Network database logs
and connection-failure diagnostics omit the host, database name, username,
password, and raw JDBC exception text. SQL failures retain only the SQL state;
initialization logs also identify the selected backend.

## MySQL and MariaDB login on Forge

Forge sends the text of `itemgraph-server.toml` to every player who joins. The address and login of a
network database therefore have their own file, `config/itemgraph-database.toml`, which stays on the
server. It is created with the default values at the first start. Edit it while the server is stopped.
The table below marks its keys with "database file".

Versions up to 1.0.6 kept the login in `itemgraph-server.toml`. ItemGraph moves it to the new file at
the next start and empties the old keys. **Change the password of that database user**, because players
who joined before the update received the old one.

Leave the old keys empty. ItemGraph moves whatever is entered there at the next start at the latest, or
removes it if `config/itemgraph-database.toml` already has a different connection. Forge may keep a backup of the
old file with the old password beside it (`itemgraph-server-1.toml.bak`); it is not sent to players.

Fabric keeps everything in `config/itemgraph.properties`, which was never sent to players.

## Change settings by command

`/ig config` needs `itemgraph.config`, which falls back to operator level 4. It also works from the server
console. Command blocks and functions have level 2 and cannot use it.

| Command | Effect |
| --- | --- |
| `/ig config` | Lists all settings. Changed ones are yellow and show their default. Hover one for its description, click it to change it |
| `/ig config get <key>` | Explains one setting, with its range, its default, and its file |
| `/ig config set <key> <value>` | Changes a setting |
| `/ig config reset <key>` | Goes back to the default |
| `/ig config add <key> <entry>`, `/ig config remove <key> <entry>` | Changes one entry of a list |
| `/ig config history` | Shows what the settings left out, since when, and who changed it |

Keys are the Forge names on both loaders, for example `query.default_rows`. Some settings are out of
reach on purpose:

- Database logins and paths are never shown or changed by command.
- `general.database_backend`, `operations.server_side_only`, and `retention.purge_minimum_days` can be
  read by command, but changed only in the file.
- `retention.raw_evidence` and `retention.old_records` decide if evidence is deleted, so only the server console can
  change them. `retention.archive_folder` can be changed only in the file.

## Choose what is recorded

Everything is recorded by default. These settings are in Forge's `itemgraph-recording.toml` and in Fabric's
`itemgraph.properties`, and `/ig config` changes them at once.

| Switch | Fabric key | Default | Records |
| --- | --- | --- | --- |
| `record.chat` | `record_chat` | `true` | Chat messages |
| `record.commands` | `record_commands` | `true` | Commands that players run, with everything they typed |
| `record.sessions` | `record_sessions` | `true` | Players joining and leaving |
| `record.blocks` | `record_blocks` | `true` | Blocks that players place, break, and click. A broken container is always recorded, because its contents move |
| `record.entities` | `record_entities` | `true` | Clicks on, hits against, and kills of mobs, and thrown or shot projectiles |
| `record.world_changes` | `record_world_changes` | `true` | Changes without a player: explosions, pistons, fire, fluids, Endermen, falling blocks |
| `record.automation` | `record_automation` | `true` | Items moved by hoppers, droppers, dispensers, and pipes. Off, a trail ends where a machine takes the item |
| `record.crafting` | `record_crafting` | `true` | Crafting, smelting, trading, enchanting, brewing, anvils, and generated loot. Off, a trail ends where an item is turned into another one |
| `record.item_contents` | `record_item_contents` | `true` | What is inside shulker boxes, bundles, and other items that carry items. Off, a trail ends where someone carries an item away inside a box. Turned on again, the steps of the boxes themselves are filled in at the next start |

Chests, drops, pickups, and deaths have no switch, because every trail is built from them. To stop all
recording, use `capture.enabled`.

| List | Fabric key | Leaves out | Example |
| --- | --- | --- | --- |
| `exclude.items` | `exclude_items` | Items, in every kind of record | `minecraft:cobblestone`, `#minecraft:planks`, `create:*` |
| `exclude.blocks` | `exclude_blocks` | Blocks that are placed, broken, clicked, or changed | `minecraft:stone`, `*_carpet` |
| `exclude.entities` | `exclude_entities` | Mobs and other entities | `minecraft:zombie`, `#minecraft:skeletons` |
| `exclude.commands` | `exclude_commands` | Commands, by their first word without the slash | `login`, `register`, `msg` |
| `exclude.players` | `exclude_players` | Players, by name or UUID. Meant for bots and test accounts | `FarmBot`, `fake_*` |
| `exclude.worlds` | `exclude_worlds` | Whole dimensions | `minecraft:the_end`, `mining:*` |

All lists are empty by default. An entry is an ID, a `#tag` (items, blocks, and entities), or a pattern
where `*` stands for any text. On Fabric, separate entries with commas. If players log in with a
command such as `/login` on your server, add it to `exclude.commands`. Otherwise ItemGraph stores the passwords they type.

Before you leave something out, know what it means for an investigation:

- **It is gone for good.** Turning a switch back on does not bring back what happened in between.
- **Trails can end.** With an item excluded, ItemGraph cannot follow it at all.
- **Old records stay.** Only new events are left out. `/ig purge` deletes old ones.
- **GriefLogger rows follow the same rules** when ItemGraph [copies them](GRIEFLOGGER_INTEGRATION.md).
- **Staff item commands are always recorded**, such as `/give`, `/clear`, and creative mode items. Neither a
  switch nor a list hides them, except creative mode items in an excluded world.
- **Staff can see it.** `/ig status`, empty searches, and `/ig config history` say that something is left out.
  Excluded player names appear only in `/ig config`.

## Common storage and capture settings

| ItemGraph setting | Forge TOML path | Fabric properties key | Type / default | Accepted values | Reload |
|---|---|---|---|---|---|
| Server message language | `general.language` | `language` | string / `en_us` | `en_us`, `nl_nl`, `zh_tw`, or [a language you add](#your-own-texts) | At once by command |
| SQLite path | `general.database_path` | `database_path` | string / `itemgraph/itemgraph.db` | Non-empty path; relative paths resolve from the game directory. Singleplayer and LAN worlds ignore it and use `<world>/itemgraph/itemgraph.db` | Restart |
| Storage backend | `general.database_backend` | `database_backend` | string / `sqlite` | `sqlite`, `mysql`, `mariadb`, `mysql_mariadb` | Restart |
| Network DB host | `general.database_host` (database file) | `database_host` | string / `127.0.0.1` | Required and non-blank for MySQL/MariaDB | Restart |
| Network DB port | `general.database_port` (database file) | `database_port` | integer / `3306` | `[1,65535]` | Restart |
| Network DB name | `general.database_name` (database file) | `database_name` | string / `itemgraph` | Required and non-blank for MySQL/MariaDB | Restart |
| Network DB username | `general.database_username` (database file) | `database_username` | string / `itemgraph` | Required and non-blank for MySQL/MariaDB | Restart |
| Network DB password | `general.database_password` (database file) | `database_password` | string / empty | Any string; never shown by `/ig status` | Restart |
| Network DB TLS mode | `general.database_ssl_mode` (database file) | `database_ssl_mode` | string / `disable` | `disable`, `trust`, `verify-ca`, `verify-full` | Restart |
| Network DB timeout | `general.database_connection_timeout_ms` (database file) | `database_connection_timeout_ms` | integer / `5000` | `[250,120000]` milliseconds | Restart |
| Optional indexes | `storage.use_indexes` | `use_indexes` | boolean / `true` | `true` or `false`; migration-owned unique and required foreign-key indexes remain | Restart |
| Shrink the database file by itself | `storage.compact_unused_percent` | `compact_unused_percent` | integer / `0` | `[0,90]`. SQLite only. At a start, once at least this percentage of the file is unused, ItemGraph makes the file smaller first. That start takes longer, on large files by a minute or more. `0` does it only after `/ig compact` | Restart |
| GriefLogger source integration | `general.grieflogger_integration_enabled` | `grieflogger_integration_enabled` | boolean / `false` | `false` keeps native-only operation and does not probe a source database (unless auto-migration below detects the mod); `true` enables read-only migration sync/import | Restart |
| GriefLogger auto-migration | `general.grieflogger_auto_migrate` | `grieflogger_auto_migrate` | boolean / `true` | When the GriefLogger mod is detected at server start, `true` enables the read-only bridge, finds its database (see the next row), and queues the historical import; `false` leaves coexistence untouched | Restart |
| GriefLogger source path | `general.grieflogger_database_path` | `grieflogger_database_path` | string / `database.db` | The default `database.db` finds `config/grieflogger/database.db` (GriefLogger 2.0.0) or else `database.db` in the server folder (GriefLogger 1.2); set an explicit path otherwise; source remains read-only | Restart |
| Ground bridge window | `correlation.ground_bridge_max_seconds` | `ground_bridge_max_seconds` | integer / `300` | `[1,86400]` seconds. The most time between a drop and a pickup for ItemGraph to consider them the same items. A longer window mostly adds unclear candidates; it never makes a match more certain | Restart |

## Operations and forensic retention

| ItemGraph setting | Forge TOML path | Fabric properties key | Type / default | Accepted values | Reload |
|---|---|---|---|---|---|
| Query page cap | `query.max_page_size` | `max_page_size` | integer / `100` (`10` in configs written before 1.0.0) | `[1,100]`; the most rows a command may ask for with its `[limit]`; applies to command query rows and trace/browser pages, subject to the GUI's separate 45-slot ceiling | At once by command |
| Rows without a limit | `query.default_rows` | `default_rows` | integer / `10` | `[1,100]`; rows per answer when a command names no `[limit]`. The page cap still applies | At once by command |
| Radius of `/ig near` | `query.near_radius` | `near_radius` | integer / `5` | `[1,1024]` blocks around the player when `/ig near` gets no number | At once by command |
| Server-only operation | `operations.server_side_only` | `server_side_only` | boolean / `true` | `true`; `false` fails startup because client operation is unsupported | Restart |
| Queue idle poll interval | `ingestion.poll_interval_ms` | `poll_interval_ms` | integer / `250` | `[10,5000]` milliseconds; worker's maximum wait while all three native queues are empty | Restart |
| Queue flush cadence | `ingestion.queue_frequency_ticks` | `queue_frequency_ticks` | integer / `20` | `[1,100]` server ticks between scheduled evidence flushes; default and range match GriefLogger `queueFrequency` | Restart |
| Maximum batch size | `ingestion.max_batch_size` | `max_batch_size` | integer / `100` | `[1,1000]` records drained per queue per worker pass | Restart |
| Network database keepalive | `operations.database_heartbeat_interval_ms` | `database_heartbeat_interval_ms` | integer / `30000` | `[1000,3600000]` milliseconds; best-effort validation of the shared MySQL/MariaDB connection on the ItemGraph worker; SQLite does not send heartbeats | Restart |
| Native capture | `capture.enabled` | `capture_enabled` | boolean / `true` | `true` or `false`; false suppresses new ItemGraph-native records and does not change the separately configured GriefLogger migration bridge | Restart |
| Merge automation transfers | `capture.merge_automation_seconds` | `merge_automation_seconds` | integer / `60` | `[0,3600]` seconds. The first hopper or capability transfer of an item is stored at once; identical repeats within this window become one row with the exact total quantity, transfer count, and start and end time. `0` stores every transfer as its own row | At once by command |
| Ambient events | `capture.ambient_events` | `ambient_events` | boolean / `false` | `true` also records every mob spawn and despawn (`ENTITY_SPAWN`, `ENTITY_DESPAWN`) and fluids flowing into air or another fluid. They move no items and can add hundreds of thousands of records per day. Kills, item entities, projectiles, and fluids that wash away a block are always recorded | At once by command |
| Raw evidence retention | `retention.raw_evidence` | `raw_evidence_retention` | string / `indefinite` | `indefinite` keeps everything. A number of days in `[7,36500]`, for example `"90"`, deletes older evidence once a day, for good | Restart |
| What happens to old records | `retention.old_records` | `old_records` | string / `delete` | `delete` removes records older than `retention.raw_evidence` for good; `archive` moves them into a file that `/ig archive restore` brings back | At once, console only |
| Archive folder | `retention.archive_folder` | `archive_folder` | string / empty | Empty uses `archives` beside the SQLite database, or `itemgraph/archives` in the server folder with MySQL and MariaDB. Any folder works, also on another disk | Restart, file only |
| Hold for restored records | `retention.restored_hold_days` | `restored_hold_days` | integer / `14` | `[1,3650]` days in which the daily cleanup leaves restored records alone, so an investigation can finish | At once by command |
| Purge minimum | `retention.purge_minimum_days` | `purge_minimum_days` | integer / `30` | `[1,36500]` days. The youngest records that a player may delete with `/ig purge`; the console may always go down to 1. It keeps a stolen operator account from wiping fresh evidence | Restart, file only |

### Your own texts

Every text that ItemGraph sends can be reworded without code, and you can add a language.

1. Create `config/itemgraph/lang/en_us.properties`, or use the name of the language your server is set to.
2. Copy the lines you want to change from the
   [bundled file](../common/src/main/resources/assets/itemgraph/lang/en_us.properties) and edit the part after `=`.
   Keep placeholders such as `{0}`. Save the file as UTF-8.
3. Run `/ig config set general.language en_us`, or restart.

Lines you leave out keep the bundled text, so an update never breaks your file. ItemGraph skips a line whose
placeholders do not fit, and says so in the server log. A file with a new name, such as `de_de.properties`,
adds that language: set `general.language` to `de_de`, and missing lines appear in English.

`general.language` is validated before `DatabaseManager.initialize`; an unknown language stops the start
with an error that names the setting. ItemGraph resolves message text on the server and sends literal components,
so vanilla clients do not need ItemGraph or language files. The bundled languages are `en_us`, `nl_nl`, and `zh_tw`.
`zh_cn` is present only in the pinned GriefLogger 26.2 source research, not in ItemGraph. The exact GriefLogger
1.2.10-1.21.1 release fixture has no locale inventory, so no exact-release locale compatibility claim is made.

Localization coverage is deliberately partial (recorded scope). All 362 catalog
keys are present and validated in each of `en_us`, `nl_nl`, and `zh_tw`, but the
nine `source.<sha256>` hover/action-label keys (Evidence, Item, Canonical metadata
fingerprint, Event, UTC time, Origin, Destination, Previous, Next) and the five-line
command overview are the only translated `sourceText` phrases: the 36 `/ig help`
topic bodies and the permission recipes resolve to their English source
strings under `nl_nl`/`zh_tw`. This is intentional — fallback stays readable
English and clients need no assets. `ItemGraphLanguage.sourceFallbackInventory`
returns the exact untranslated phrase set if coverage is ever extended; the
`journeys` and `permissions` topics are the natural first
candidates.

### Keep the database small

A busy server writes for months, and old records are rarely needed. You have three choices:

| You want to | Do this | Old records are |
| --- | --- | --- |
| Keep everything at hand | Nothing, this is the default | In the database |
| Keep everything, but in a small file | `/ig archive`, or set `retention.old_records` to `archive` | In archive files, a tenth of the size or less |
| Forget them | `/ig purge`, or leave `retention.old_records` on `delete` | Gone for good |

To let old records go by themselves, enter this in the server console and restart:

```text
ig config set retention.old_records archive
ig config set retention.raw_evidence 90
```

Every day, ItemGraph then moves records older than 90 days into an archive file. Keep this order: with the lines the other way
round, a cleanup in between would delete the records.

### Archiving and restoring old evidence

| Command | Effect |
| --- | --- |
| `/ig archive <days>` | Shows how many records are older. Changes nothing |
| `/ig archive <days> confirm` | Moves them out of the database into one file |
| `/ig archive`, `/ig archive list` | Lists the archives, and says where their records are |
| `/ig archive restore <name>` | Checks the file, and shows how many of its records are missing in the database. Changes nothing |
| `/ig archive restore <name> confirm` | Brings them back |

These commands need `itemgraph.archive` (level 4 when unset). A player can only archive records older than
`retention.purge_minimum_days`. The server keeps running; the work is done in small steps in the background.

**What to expect.** Lookups and traces search the database, not the files. While records are only in a file, empty
answers and `/ig status` say so and point to `/ig archive`. Restored records have the same event and link numbers as
before, so an old `/ig explain` line in a ticket works again. The file stays after a restore.

**The files** are named after the date and end in `.jsonl.gz`. They are compressed text with one JSON value per
line, readable without ItemGraph. They hold player names, coordinates, and chat unredacted: keep them as private as the
database, and include them in your backups. Each file also holds the items and places its records name, so if the database is
lost, you can put the file into the archive folder of a server with a new, empty one and restore it there. Restoring into a
database that already uses the same numbers for other records is refused.

**If something goes wrong,** nothing is lost:

- Records leave the database only after the finished file was read back from the disk and its SHA-256 hash matched.
- After a crash or a stop in the middle, the next start goes on where it was.
- A file that was changed, cut off, or belongs to another database is refused before anything is written.
- With too little disk space the archive is given up, and the database stays as it was.

### Making the SQLite file smaller

Deleted and archived records leave empty room inside the database file. New records use that room first, so the file
stops growing, but it does not shrink by itself. `/ig status full` shows the size and how much of it is unused.

`/ig compact` gives the room back to the disk **at the next server start**, before anyone joins, because it needs the file for
itself. It needs free disk space of twice the size of the remaining records. To do it without asking, set
`storage.compact_unused_percent`, for example to `50`. If the disk is too full or the step fails, the database stays as it was and
the server starts normally.

MySQL and MariaDB reuse freed space themselves. Giving it back to the disk needs their own `OPTIMIZE TABLE`,
which can block writes for minutes, so ItemGraph leaves it to the database administrator.

### Deleting old evidence

ItemGraph never deletes raw observations or audit events on its own. An admin can ask for
it in two ways:

- Set `retention.raw_evidence` to a number of days, with `retention.old_records` on `delete`. The cleanup then runs once a day.
- Run `/ig purge <days>` to see how many records are older, then `/ig purge <days> confirm`
  to delete them. It needs `itemgraph.purge` (level 4 when unset). A player can only delete
  records older than `retention.purge_minimum_days` (30 by default); the server console can go down to 1 day.

Deleted evidence cannot be recovered, so make a backup first. The cleanup works in small
steps on a background thread. A record is kept while a newer inferred link still cites it.
Imported GriefLogger copies and the item and location dictionaries also stay. Every run is
recorded in `ig_retention_runs`, and `/ig status`, traces, and empty lookups say which dates
were deleted. To shrink the SQLite file afterwards, see [above](#making-the-sqlite-file-smaller).

During legacy upgrades, migrations V3–V5 retain the old observation columns, raw
payloads, and referenced fingerprint values in `ig_legacy_observation_evidence` before clearing rows with obsolete
endpoint semantics from the active `ig_observations` projection. The archive is
not included in current graph queries; it remains available for forensic review.
The V17 migration creates the archive table for databases already at schema
version 16. It cannot recover rows erased by V3–V5 before this preservation fix.
V18 adds nullable, unique queue-event UUID columns to the observation,
transformation, and audit ledgers. New queued records carry one UUID across
retries; existing records remain readable with a null UUID.
Keep database backups under the server operator's backup policy. `/ig export` never deletes a record.

## Bounded queue behavior

Each of the three native ingestion queues is bounded to 10,000 entries. A
Queue submission wakes the ItemGraph worker but does not access the database or
block the Minecraft server thread. The worker flushes on the configured
`queue_frequency_ticks` callback at server end tick, matching GriefLogger's
`queueFrequency` tick-based schedule. It drains at most `max_batch_size` records
from each queue per worker pass; if a backlog remains, additional bounded passes
continue on the worker until the queues are empty. `poll_interval_ms` is only the
maximum idle wait used for worker housekeeping and database heartbeat deadlines.
A failed transformation write is retried through its bounded queue with backoff.
If the queue fills while re-queuing, or a producer submits after shutdown closes
admission, the dropped count is incremented and the server log reports evidence
loss. Shutdown waits up to 5 seconds for each database worker, interrupts it,
then waits up to 5 more seconds. If the internal evidence worker remains blocked,
ItemGraph snapshots its queued and in-flight observations, transformations, and
audit events into `itemgraph-pending-evidence.json` beside the SQLite database
(or under `./itemgraph/` for a network database). Snapshot serialization and
file I/O run on a daemon writer; the lifecycle callback waits at most 5 seconds
for it. The writer uses a temporary file, forces it to disk, and atomically
replaces the recovery file where the filesystem supports it. JDBC connection
close also has a 1-second deadline. If the recovery-file write misses its
deadline or fails, ItemGraph logs a critical error and counts the outstanding
records as at risk; the daemon may finish a late write only if the process stays
alive and the filesystem returns. The callback does not wait indefinitely on
JDBC, file I/O, or connection close.

### Pending-evidence recovery

On the next start, ItemGraph replays the recovery file on its evidence worker,
not on the loader lifecycle callback. New evidence remains bounded in the
normal queues while recovery runs; recovered records are placed ahead of those
new records before persistence. A malformed or unsupported file is preserved,
then intake closes and any records accepted during validation are saved in the
adjacent `.overflow` file. Intake stays closed until the primary recovery file
is repaired.
`ingest_event_uuid` keeps replay idempotent when a commit succeeded but the JDBC
acknowledgement was lost. The file remains until every recovered record has a
confirmed database commit, then ItemGraph removes it. Recovery files are limited to 256 MiB; a larger
existing file is preserved and capture remains disabled. If recovery encounters
already-accepted events while that primary file cannot be read, ItemGraph
preserves them in the adjacent `itemgraph-pending-evidence.json.overflow` file
without replacing the primary file. Both files replay after the primary recovery
file is repaired; ItemGraph removes them only after every record commits. If a
shutdown snapshot cannot be written within the size limit or because storage
fails, ItemGraph logs a critical error and reports the outstanding count as at risk.

For the healthy local SQLite saturation profile, five isolated Forge runs drained a
full 10,000-event audit queue in 626–666 ms. CI enforces a 1,000 ms regression
budget for that exact workload (`max_batch_size=100`, one explicit over-capacity
rejection, all accepted rows durable). This is a deterministic fixture budget,
not a production latency claim or a shutdown timeout. The measured profile and limits are in
the [performance test plan](TEST_PLAN.md#measured-local-performance-profile).
Failures before transaction start and failures followed by confirmed rollback count as
definite loss. If commit and rollback both leave the durable result uncertain, ItemGraph
increments the separate persistence-outcome-unknown count. `database_connection_timeout_ms`
limits connection establishment, not an already-running write.

GriefLogger's `helloFrequency` is a database connection keepalive, not a status
message. ItemGraph maps it to `operations.database_heartbeat_interval_ms` and
uses JDBC `Connection.isValid(5)` from the background ItemGraph worker for
MySQL/MariaDB. The default 30,000 ms matches GriefLogger's documented 600 ticks.
The worker shortens its idle poll to meet the configured interval, but a slow
batch write or retry can delay a heartbeat because both use the same worker and
connection. Failed validation invalidates the connection; the next heartbeat
retries initialization. SQLite does not need a network heartbeat. Network
database heartbeat behavior is covered by the CI integration tests against
disposable MariaDB and MySQL services. Local SQLite tests do not exercise that
network path.

## Operational metrics

`/itemgraph status` (alias `/ig status`) reports aggregate enqueue, persistence,
query, and correlation counts, failures, and bounded p95 latency upper bounds. It
also reports queue peak/rejected-item totals, persisted item and batch totals,
unresolved component-payload decode failures, decode-failure cache insertion/hit
totals, and current JVM heap use. The unresolved-payload counter includes every
failed decode encounter, including repeats returned from the negative cache; it
does not count other unresolved evidence classes. These counters contain no item
payloads, player names, UUIDs, coordinates, or database credentials. They reset
when the ingestion service starts. See the [performance test plan](TEST_PLAN.md#performance-test-plan)
for the exact CI workloads and enforced fixture limits, and [performance](PERFORMANCE.md) for what ItemGraph
costs on a real server and the budgets it must keep.

CI stores redacted JSON reports for the Forge SQLite 8,000-event burst, the
Fabric SQLite 32-event tick-flush probe, Forge and Fabric network probes
against disposable MySQL and MariaDB services, and a Forge shutdown
saturation probe. Each network probe submits 512 synthetic audit events and runs
20 read-only ledger count queries across four workers, requiring at least one
query to overlap the remaining submission window. The shutdown probe accepts
10,000 audit events, explicitly rejects the next event, then verifies all
accepted rows reached SQLite through worker-owned batches before shutdown
returns. No database operation runs in the loader lifecycle callback.

The Forge and Fabric server-thread submission limits remain 50 ms per probe
and are enforced by CI. These are operational safeguards, not staging-derived
production budgets. CI exercises the registered `/ig lookup` handler against
disposable MySQL and MariaDB databases with mocked server/player objects. The budgets for real servers, with player
bots and third-party mods, are in [performance](PERFORMANCE.md). The queue
remains capped at 10,000 entries per queue, flush cadence remains 1–100 ticks,
and SQL batches remain capped at 1,000 records.

## Secret-safe status

`/ig status` reports the active backend identifier, ItemGraph schema version,
effective query page cap, database connection timeout, index policy, and queue
idle poll, flush tick cadence, and batch size. It omits database paths, hosts,
usernames, passwords, and raw exception text. Connection diagnostics with
private endpoint details remain in the server log.
Candidate-resolution queries and `/ig explain` evidence retain their stricter
fixed internal caps; `max_page_size` does not raise those forensic safety bounds.
`capture_enabled=false` suppresses native listener records only. Public ItemGraph
API submissions and read-only GriefLogger ingestion continue.
