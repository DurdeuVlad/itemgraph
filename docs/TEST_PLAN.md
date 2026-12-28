# Test Plan

**Audience:** contributors verifying a change and maintainers reviewing
evidence. Sections dated like `(2026-10-01)` are executed-run records — read
them as evidence, not as living documentation. The undated sections are the
standing contract.

## How to run the suite

```text
./gradlew build                          # all modules, unit tests, boundary verifiers, jar checks
./gradlew :neoforge:runGameTestServer    # NeoForge in-game GameTests
./gradlew :fabric:runGameTest            # Fabric in-game GameTests
python3 tools/validate_admin_ux_docs.py  # docs/help/permission-contract alignment
python3 tools/validate_grieflogger_profile.py  # compatibility registry vs. pinned profile
```

The sections below are organized roughly chronologically by milestone; the
[core correctness tests](#core-correctness-tests) and [invariants](#invariants)
are the standing behavioral contract, and [measured local performance
profile](#measured-local-performance-profile) is the enforced performance
boundary. Use the headings to jump to a feature's proof rather than reading
front-to-back.

## Locale startup and message checks

Focused unit checks validate supported locale normalization, reject `zh_cn` and
unknown values with a `general.language` diagnostic, verify server-owned Dutch
messages, exercise per-key English fallback, and check that formatted item/evidence
identifiers, timestamps, quantities, and evidence-class values remain exact
across locale selection. NeoForge and Fabric startup paths apply the selected
locale before database initialization. An isolated no-network live server test
and a full audit of every user-visible message surface remain batch-end checks.

## Settings and recording rules (2026-12-26)

Unit tests cover each switch against every event type of the taxonomy, every list, the files of both loaders, and
the GriefLogger import. `ConfigCommandGameTests` runs `/ig config` against real registries and files.

A player bot repeated it on real servers with the built 1.1.0 files: NeoForge 21.1.248, and Fabric Loader 0.16.10 with
Fabric API 0.116.19. It chatted, ran `/login`, broke a block, filled a chest and a hopper, crafted, killed a pig, and moved a piston,
first with the defaults, then with all switches off, then with lists. Checked in the database after each round: only the
chosen events were missing. Also checked: settings, own texts, and rules after a restart; tab completion; refused values and
logins; the `itemgraph.config` node with LuckPerms 5.4.150; and that GriefLogger 1.2.10 does not bring back what was left out.
The bot found that tab completion of values failed after `/ig` (it worked after `/itemgraph`); a GameTest now covers both.

## Items inside shulker boxes and bundles (1.2.0)

`FilledContainerConformanceFixture` runs on both loaders: a player breaks a shulker box with a named stack and a filled
bundle, picks it up, and places it elsewhere. The trail of each item inside must have every step once, a lookup by the
item's name must find the pickup of the box, and no break may end in an unresolved drop. A box placed in creative mode must
not take items from the player.

`ItemContentsTest` covers what counts as inside, limits, storage, filling in older records, and the setting.
`ItemContentQueriesTest` covers amounts, order, page limits, and filters.

## Archiving, restoring, and compaction (after 1.2.0)

Automatic, on SQLite, MySQL, and MariaDB (`EvidenceArchiveTest`):

- Every row of every evidence table is compared before the archive and after the restore, also in an empty database.
- The archive and the restore are stopped after every possible step and resumed as at a server start.
- A damaged, shortened, changed, or foreign file is refused before the first change, and a full disk deletes nothing.
- Records that a newer link still needs stay in the database, and restored records are held for the configured days.

`LargeHistoryLookupTest` reads the database's own query plans: lookups at a place must use indexes, and a busy place must
still answer completely.

On a real server, once per release that touches this area:

1. Fill a copy of a large history, run `/ig archive 90 confirm`, and kill the process (`kill -9`) while it removes
   records. Start the server again and wait for the archive to finish.
2. Run `/ig archive restore <name> confirm`, kill the process halfway, and start again.
3. Compare a dump of every evidence table with the dump from before step 1. They must be equal.
4. Run `/ig compact`, restart, and check that the file is smaller and `PRAGMA integrity_check` says `ok`.

On 2026-12-27 this passed on NeoForge and Fabric 1.21.1 and on Forge and Fabric 1.20.1 with 1.3 million records on SQLite.
No record was gone or different. Only links that ItemGraph found meanwhile were new.

## Server stop with players online (after 1.2.0)

Two players throw items, or move them between chests, while the server gets `stop`. Afterwards, for each player:
items taken minus items given in the records must equal what the saved player file holds. Repeat it five times.

On 2026-12-27 this found that an item still in the air had no record. After the fix, five stops on Fabric 1.21.1 matched
exactly. On NeoForge 1.21.1 nine of ten players matched. The tenth had a stack on the mouse cursor, and Minecraft itself lost
it: it saves the players first and then disconnects only some of them, so that stack is neither in the player file nor in
the world.

## Objective

ItemGraph must be reliable enough for moderation disputes.

Testing should focus on correctness, explainability, quantity conservation, temporal ordering, persistence, and performance.

## Test environments

- unit tests
- integration tests where feasible
- staging server controlled scenarios

## Issue #55 world-cause capture conformance

NeoForge and Fabric GameTests use the shared
`ExplosionWorldEventConformanceFixture`, `PistonWorldEventConformanceFixture`,
and `EnvironmentalWorldEventConformanceFixture` against ItemGraph's own database. The
successful case requires a confirmed before/after block-state delta, dimension
and block endpoint, one stable cause ID shared across affected blocks, unique
ItemGraph evidence IDs, and `quantity=NONE`. The actor is the source player for
explosions (`ExplosionActorConformanceFixture` covers TNT, end crystals, ownerless
TNT and creepers) and unknown for the rest. A no-block-effect
explosion must leave no confirmed-change row. Partial snapshot coverage must
emit `WORLD_EFFECT_UNRESOLVED` with `WORLD_EFFECT_PARTIAL`. No game-thread code
may perform database queries or load chunks to complete the snapshot.
The partial case builds a bounded snapshot from one loaded, one distant,
unloaded, and one invalid candidate so the unresolved-row writer and its coverage counts are
deterministic; it does not simulate a native explosion exceeding the candidate
or row caps.

The piston fixture triggers a real powered extension and a blocked extension.
It checks the world result, persisted source/destination state deltas, unique
evidence IDs, one cause ID shared across changed positions, actor absence, and
`quantity=NONE`. Confirmed `PISTON_BLOCK_MOVE` rows require a real state delta
and `DIRECT_STATE_DELTA` reliability. The blocked fixture persists
`PISTON_BLOCK_ATTEMPT` with `UNCHANGED` and `GAME_CALLBACK_ATTEMPT` reliability,
without before/after state fields. The exceptional fixture simulates a throw after one sampled block
changes and verifies that the confirmed delta links to a
`WORLD_EFFECT_UNRESOLVED` row with reason `WORLD_EFFECT_PARTIAL` and
`callback_exception_count=1`. NeoForge cancellation semantics remain
result-only unless the event source reports cancellation explicitly.

**Two-loader runtime result (2026-10-03):** `:common:verifySharedLoaderBoundary`,
`:neoforge:test`, `:fabric:test`, `:fabric:compileGametestJava`,
`:neoforge:runGameTestServer`, and `:fabric:runGameTest` all passed in one
consolidated run. Each isolated runtime loaded ItemGraph 0.3.2, Minecraft 1.21.1,
and its own loader without GriefLogger; all seven required GameTests passed on
each loader. The fixtures cover confirmed, no-effect, partial-coverage, and
over-cap explosion snapshots; piston extension and blocked results; fluid
spread; fire block changes; Enderman block take/place; and falling-block source
and landing states. It also simulates a thrown fluid callback after a block
delta and a falling-block source removal before an entity return; both must
persist an observed delta linked to an unresolved row, and the falling source
must not invent an entity UUID. A separate early falling-block throw must emit
only an unresolved row without a source-removal claim. The environmental fixture removes continuing
fire/fluid effects before the queue throughput probe. Fixture reads wait for
durable rows at unique world coordinates because earlier queued events may
become durable later. These results verify the named vanilla capture paths
without GriefLogger.
Issue #55 still has broader replay/conservation, privacy, and incident-export
acceptance to complete; this run does not close the issue.

Never use production as the primary test environment.

## Stalled JDBC shutdown and pending-evidence recovery

- `InternalObservationServiceTest.stalledJdbcShutdownReturnsAndRecoversTheAcceptedEvent`
  blocks an audit insert while ignoring interruption, verifies shutdown returns
  within the 10-second worker wait plus the 5-second recovery-writer wait and margin, verifies the in-flight event is
  present in ItemGraph's recovery file, then reopens SQLite and proves the event
  appears exactly once and the recovery file is removed only after commit.
- `InternalObservationServiceTest.replayAfterCommittedBatchLostAcknowledgementDoesNotDuplicateEvidence`
  commits an observation to SQLite, throws after `Connection.commit()` to simulate
  a lost acknowledgement, replays the immutable record, and verifies one durable
  row for observations, transformations, and audit events.
- `InternalObservationServiceTest.failedRecoveryLoadClosesAdmissionAndPreservesOriginalFile`
  starts with a malformed primary recovery file and an already-accepted event,
  verifies later submissions are rejected and counted, then verifies recovery
  saves the accepted event to the adjacent `.overflow` file without changing the
  malformed original. After the primary file is repaired, restart replays the
  overflow event once and removes that file only after commit.
- `InternalObservationServiceTest.startupRecoveryIoRunsOffCallerAndPersistsSavedEventsBeforeNewEvents`
  holds the recovery-file lock while `start()` returns, then submits a new event
  and verifies the saved event persists first.
- `InternalObservationServiceTest.producerRacingCorruptRecoveryIsEitherDurablyPreservedOrRejected`
  holds the queue lock to force a producer that passed its first gate check to
  race failed recovery; the event must either be durably written to overflow or
  rejected and counted.
- `InternalObservationServiceTest.observationBatchIsRejectedAtomicallyWhenRecoveredQueueExceedsProducerLimit`
  restores a queue at the recovery capacity and verifies a later observation
  batch is wholly rejected and fully counted, with no partial enqueue.
- `InternalObservationServiceTest.failedTransformationBatchIsSpooledAndReplayedAfterDatabaseReturns`
  covers a definite failure before transaction start and confirms transformation
  recovery uses the same path.
- `PendingEvidenceSpoolTest` round-trips observations, transformations, audit
  events, canonical components, raw byte payloads, and supersession positions;
  it also verifies malformed files are preserved and the shutdown caller returns
  within its deadline when the recovery-file worker simulates an interrupt-ignoring
  filesystem stall.
- `DatabaseManagerTest.jdbcCloseThatIgnoresInterruptCannotHoldServerShutdown`
  holds `Connection.close()` past its bound and verifies database state is marked
  closed while the daemon cleanup worker finishes later.
- This test injects the stall locally; it does not claim that every JDBC vendor
  has identical interruption or close behavior. The recovery file is ItemGraph
  owned and does not read or modify a GriefLogger database.

## Local NeoForge operations check (2026-09-30)

- Runtime: Minecraft 1.21.1, NeoForge 21.1.248, ItemGraph 0.3.2, Java 21;
  no other mods and no GriefLogger.
- A fresh local server on loopback port 25688 started with a separate temporary
  game directory and SQLite database. Startup upgraded that database from schema
  V17 to V18 and logged the GriefLogger integration as disabled. The server was
  stopped and the listener was verified closed.
- `InternalObservationServiceTest.workerPersistsConcurrentQueueLoadWithoutDuplicateOrLostRows`
  submits 2,000 observations from eight producer threads to the bounded worker,
  then checks that SQLite contains exactly 2,000 rows and 2,000 distinct durable
  `ingest_event_uuid` values.
- `./gradlew.bat :neoforge:test :fabric:test --no-daemon --max-workers=1 --rerun-tasks`
  passed: NeoForge 394 tests (0 failures, 3 skipped) and Fabric 29 tests
  (0 failures, 0 skipped). The skipped cases require local MySQL/MariaDB service
  variables; CI provisions both database services.
- This validates local SQLite queue persistence and worker startup. It does not
  measure tick-time impact from real player events, compare GriefLogger's queue
  scheduler, or validate a live MySQL/MariaDB endpoint.

## Native queue wakeup and isolated NeoForge load check (2026-10-01)

- `InternalObservationServiceTest.auditQueueWakeDoesNotPersistBeforeConfiguredServerTickCadence`
  verifies producer wakeups do not bypass the configured flush cadence: with a
  two-tick test cadence, the row stays absent after tick 1 and persists after
  tick 2. `ItemGraphOperationalSettingsTest.legacyOperationsOverloadRetainsTheTwentyTickDefault`
  verifies the compatibility overload retains the production default.
- `OperationalLoadGameTests.nativeAuditQueueBurstPersistsOnWorkerWithoutBlockingServerThread`
  runs on a fresh local NeoForge 21.1.248 / Minecraft 1.21.1 GameTest server with
  ItemGraph 0.3.2 and no GriefLogger. It queues 8,000 native audit events in 20
  server-thread batches of 400, checks every batch remains below 50 ms, then
  allows 20 seconds of wall-clock worker time before checking counters and the
  SQLite ledger. The latest 2026-10-01 run logged a 20-tick flush cadence,
  accepted and durably persisted all 8,000, dropped 0, ended with 0 queued
  records, measured 47.234698 ms total enqueue time, and measured 7.694 ms for
  the slowest server-thread batch. Peak queue depth was 6,815 of 10,000 audit
  queue slots. All three NeoForge GameTests passed.
- Fabric's `OperationalQueueGameTests.endServerTickFlushPersistsAcceptedAuditEvents`
  uses `GameTestHelper.runAtTickTime` to poll once per configured queue cadence
  and reads the ledger at most once early when the global persisted counter
  delta reaches the probe size, then again at the 10-second wall-clock deadline
  if needed. A queue drop triggers one immediate ledger read and failure. Its
  GameTest tick timeout is 300,000 ticks, providing headroom for the worker
  window; tick
  timeout and worker deadline use separate clocks, so extreme tick acceleration
  can still end the test first.
  It checks 32 matching durable rows, the persisted counter delta, zero drops,
  and reports queue depth plus callback/cadence details on failure. A single
  class-level end-tick callback avoids accumulating global listeners across
  repeated test runs. An earlier local run on 2026-10-01 failed the former
  225-logical-tick polling probe after 32 end-tick callbacks but before any
  matching rows became durable. After the revision, the grouped local run on
  2026-10-02 passed all three Fabric GameTests and Fabric unit tests; the queue
  probe saw all 32 rows and completed after its early ledger check. A first
  revision using `CompletableFuture.delayedExecutor` plus `server.execute` did
  persist the rows but left the GameTest in its running batch, so it was stopped
  and replaced with native `GameTestHelper.runAtTickTime` scheduling.
- The same temporary game directory was restarted against the same SQLite
  database. NeoForge reopened schema version 20, persisted the next 8,000 events
  with 0 drops and an empty queue, and a read-only SQLite check found exactly
  80,000 total probe rows. This verifies restart durability for the probe
  ledger; the probe rows were preserved.
- The development-only GameTest is in NeoForge `src/main/java`; NeoForge jar
  tasks exclude the GameTest package. It writes uniquely numbered probe rows to
  the isolated temporary SQLite database so a second server start can verify
  persistence without clearing or modifying prior evidence.
- These are controlled server-thread queue checks, not a realistic player-action
  replay or a GriefLogger throughput comparison. They do not establish a
  universal tick budget. The disposable MySQL/MariaDB heartbeat checks run in CI.

## Operational config lifecycle matrix (2026-10-01)

- A fresh temporary NeoForge 21.1.248 / Minecraft 1.21.1 server and a fresh
  temporary Fabric Loader 0.16.9 / Minecraft 1.21.1 server each ran ItemGraph
  0.3.2 on loopback only. EULA acceptance, RCON credentials, configs, worlds,
  logs, and SQLite databases stayed inside their respective temporary
  directories. Neither server had GriefLogger installed or player workload.
- Both servers started with `idlePollMs=250`, `maxBatchSize=100`,
  `networkHeartbeatMs=30000`, and `captureEnabled=true`. Their ItemGraph config
  files were changed to 550 ms, 250 rows, 60,000 ms, and `false`; `query.max_page_size`
  was set to 25. Running `/reload` left the worker controls at the original
  values, confirming that these server settings are startup snapshots.
- Each server then shut down cleanly and restarted against the same temporary
  config and database. NeoForge loaded `idlePollMs=550`, `maxBatchSize=250`,
  `networkHeartbeatMs=60000`, `captureEnabled=false`; Fabric loaded the same
  values. Both opened ItemGraph schema version 20. The queue remained empty and
  no records were dropped. After `/ig status` exposed effective settings, the
  follow-up live run verified `maxPageSize=25`, `databaseConnectionTimeoutMs=5000`,
  and `useIndexes=true` on both loaders.
- This verifies representative worker, capture, query-cap, and status settings
  across startup, `/reload`, and restart. It does not cover every invalid config
  field or compare queue cadence with GriefLogger; both remain outside this
  runtime matrix.

## NeoForge invalid server-config startup check (2026-10-01)

- `python tools/test_neoforge_invalid_config_startup.py` creates a fresh
  separate temporary NeoForge GameTest directories for
  `query.max_page_size=101`, `general.database_port=65536`, and an empty
  `general.database_path`, `general.grieflogger_database_path`, and an
  unsupported `general.database_backend`.
- Every probe requires the exact key and rejection reason in the startup exception,
  a failed GameTest server task, no ItemGraph database initialization, and the
  original invalid setting unchanged after NeoForge fills missing config
  defaults. This catches
  the prior behavior where NeoForge rewrote `database_port=0` to `1`.
- The 2026-10-01 isolated run met those conditions for all five settings. The Windows
  Gradle batch launcher returned process code 0 despite logging `BUILD FAILED`,
  so the script validates task output and the pre-database failure point rather
  than relying on that wrapper exit code.
- The unsupported-backend probe uses a JDBC URL containing a marker credential
  and requires that marker to be absent from startup output.
- `DatabaseManagerTest.failedNetworkDatabaseDiagnosticsDoNotExposeEndpointsOrCredentials`
  and `DialectConnectionTest` check SQLState-only failures for initial and
  independent connections, connection methods, statements, result sets, and
  metadata result sets. Raw driver messages and cause chains are not retained.
- `FabricItemGraphConfigTest.validatesEveryNumericConfigRangeBeforeApplyingBackendSpecificSettings`
  uses temporary `itemgraph.properties` files to accept both boundaries and
  reject underflow, overflow, and non-integer input for all seven integer
  settings. Database port and timeout are validated even with the default
  SQLite backend. The local Fabric test run passed on 2026-10-01.

## Compatibility profile gate

Run `python tools/validate_grieflogger_profile.py` from the repository root.
The check is read-only and must pass before any M8 parity issue is marked
complete. It verifies the pinned GriefLogger 26.2 commit, all 18 audited source
actions, all 11 source tables, the canonical source-profile SHA-256, source-file
citations, parity-document references, and milestone issue references. CI also
reads the nine M8 issue records through the read-only GitHub API and verifies
their milestone and acceptance-criteria sections.

## Core correctness tests

### Simple transfer

```text
Chest A -> Player
```

Expected:

- two observations or equivalent direct evidence
- one high-confidence inferred edge
- explainable evidence IDs

### Chest -> player -> chest

```text
Chest A -> Alice -> Chest B
```

Expected:

- monotonic timestamps
- correct intermediate node
- no fabricated movement

### Drop -> pickup

```text
Alice -> Ground -> Bob
```

Where item entity identity is available, correlation should become stronger. A ground row is
created only after the ItemEntity is confirmed in the level and reaches a resting state
(on-ground, near-zero movement, removal, or TTL expiry), so the drop endpoint is the
entity's rest position — the same GROUND node a same-position pickup records (issue #166,
both loaders). A canceled toss is UNKNOWN-destination evidence and a canceled death drop
has no ground endpoint.

### Cross-source copies

Seed one physical five-item drop and pickup as both `ITEMGRAPH_INTERNAL` and `GRIEFLOGGER`
rows with shared unique ItemEntity UUIDs:

- exactly one active five-item inferred edge is allowed;
- the edge evidence cites all four raw source rows, including when the GriefLogger copy
  arrives after an edge has already been inferred;
- the corroborating rows never contribute extra capacity.

Repeat with compatible signatures but no shared entity UUID. Both events must be
`SOURCE_AMBIGUOUS`, with no inferred allocation. A canceled ItemGraph drop attempt that
conflicts with a GriefLogger ground-drop row must also remain ambiguous. A pre-V11
duplicate-edge fixture must retain its old edge/allocation rows as superseded while
rebuilding active capacity from one canonical source group.

### Container session interval

A viewer opens a container at total 10, the total changes to 7, and the viewer closes:
`REMOVE_ITEM 3` has `timestamp_ms` and `timestamp_end_ms`, and query output identifies it as a
session net delta. A 10 → 5 → 10 withdraw-and-return before close emits no net row; this is a
known coverage limit, not evidence that no interaction occurred.

A player shift-clicks a sword into a chest above a hopper and keeps the chest open until the
hopper has taken the sword and a cobblestone: exactly one `ADD_ITEM 1` sword names the player,
and no row names the player for the cobblestone (`DrainedDepositConformanceFixture`, both loaders).
A viewer who touches nothing while a hopper, dropper, hopper minecart, dispenser, or furnace changes
the open container gets no row.

### Stack split

```text
Alice receives 64 iron
Alice deposits 20 iron into Chest B
Alice retains 44
```

Expected:

- no need for per-ingot UUIDs
- conservation respected

### Stack merge

```text
Chest A -> Alice: 20 iron
Chest B -> Alice: 30 iron
Alice -> Chest C: 50 iron
```

Expected:

- valid quantity-flow reconstruction
- no forced individual lineage

### Named item

Use a distinct named armor piece.

Expected:

- metadata-aware matching
- higher confidence than type-only match

### Rename

```text
"Old Helmet" -> anvil -> "Old Reliable"
```

Expected:

- transformation preserved where event coverage allows

### Metadata change

Examples:

- damage changes
- trim applied
- enchantment applied

Expected:

- transformation or compatible state transition, not false unrelated identity

### Ambiguity

Two identical items move near the same time.

Expected:

- multiple plausible candidates or ambiguous state
- no fake certainty

### Impossible ordering

Destination observation precedes source.

Expected:

- edge rejected

### Missing event

One half of a transfer is absent.

Expected:

- unresolved observation
- no invented destination/source

### Duplicate ingestion

Same GriefLogger event imported twice.

Expected:

- exactly one canonical source observation

### Restart persistence

Create evidence, restart staging, query again.

Expected:

- data preserved
- checkpoints preserved
- no duplication

## Armor stand incident test

Controlled scenario:

1. Place named armor on an armor stand.
2. Remove one piece.
3. Move it through player inventory.
4. Store it in a chest.
5. Trace it.

Expected:

- armor-stand event captured if supported
- path reconstructed

## Entity interaction cross-loader query/output test (2026-10-01)

NeoForge `EntityInteractionGameTests.serverInteractPacketPersistsEntityAttemptAndArmorStandOutcome`
and Fabric `EntityInteractionGameTests.serverInteractPacketPersistsEntityAttemptAndArmorStandOutcome`
send the same cow and armor-stand interaction packets through each loader's server
handler. After the worker flushes, both tests read `ig_audit_events` through the
shared `AuditEventQueryService` using a read-only connection and assert matching
actor UUID/name, dimension, exact block position, entity subject, timestamp presence,
target UUID, held-stack details, event counts, and `QueryFormatter` console output.
The database is also inspected directly to ensure one cow attempt, two armor-stand
packet attempts, two `interact_at` completions, and one direct inherited `Entity.interact`
unresolved result persist without duplicate method-result rows. Each loader snapshots every
`ig_observations` column in stable `id` order through a read-only connection before
dispatch and asserts that the complete encoded row set is unchanged after the replay.

This is isolated server GameTest evidence using a mock player and direct invocation
of the server interaction handler. The shared conformance fixture checks the
same event-type multiset and formatter contract in both loader runs; it invokes
`QueryFormatter` directly rather than dispatching `/ig lookup`. It does not cover
real client transport, a full Minecraft server restart, or live canceled/repeated
interactions. The persistence restart fixture for an `INTERACT_ENTITY_DENIED` event is
`InternalObservationServiceTest.entityInteractionOutcomeSurvivesDatabaseRestartWithoutQuantityObservation`.

## Entity interaction differential and conservation oracle (2026-10-01)

The differential baseline is intentionally split by source authority:

| Baseline/replay | Expected and observed result | Comparison conclusion |
| --- | --- | --- |
| Exact GriefLogger `1.2.10-1.21.1` release fixture and checksum-verified NeoForge jar | No `INTERACT_ENTITY` action ID or entity-interaction writer exists in the published jar. | Published-binary parity for entity clicks is absent; ItemGraph must not claim it. |
| Pinned GriefLogger `26.2` source at commit `d315098b3f37317a5cddfbd75086f4f912f16a83` | Its armor-stand return hook emits `INTERACT_ENTITY` only for `SUCCESS` or `SUCCESS_SERVER`. The source is inspected but is not loaded or executed as a test dependency. | This is a newer source reference, not the `1.2.10-1.21.1` release contract. |
| ItemGraph `1.21.1` NeoForge and Fabric isolated GameTests | A cow produces one callback-only attempt. Armor-stand boot equip and empty-hand unequip packets each preserve one attempt and one handled `interact_at` result. Separately, each test invokes inherited `ArmorStand.interact` directly, asserts its `PASS` return, and expects one `INTERACT_ENTITY_UNRESOLVED` row with `method=interact`; that direct invocation is the method-hook check and is not counted as a packet replay. Both loader runs assert the same target support, held-stack identity/count, normalized query fields, and formatted output. | Attempts and method results are ItemGraph extensions; `EntityInteractionEvidence` does not claim the newer source has the same attempt/result schema. |
| ItemGraph quantity-flow ledger before/after those clicks | Both loader tests snapshot every `ig_observations` column in stable `id` order through a read-only connection before packet dispatch and require the complete encoded row set to be identical after the audit worker flush. | The replay neither adds nor mutates quantity rows; result events describe method return values only. |

This is a source-and-runtime differential report, not an executable GriefLogger
side-by-side test: the published artifact has no entity-interaction writer, and
the pinned 26.2 source was not loaded into either replay. The compatibility
registry therefore keeps this mapping unresolved against the release and labels
the richer behavior as an ItemGraph extension. The NeoForge and Fabric runs are
local isolated server GameTests with mock players and direct server-handler
dispatch, as directed by the operator; they are not live-client transport tests.
The mock fixture establishes the world states directly, then posts one NeoForge
`EntityPlaceEvent`/`RightClickBlock` or invokes Fabric's registered
`UseBlockCallback` and Fabric's placement capture handler with a simulated
before/after state. This exercises the production
listener and durable audit queue without double-dispatching hooks from both a
mock packet and an explicit callback. It verifies listener persistence, not the
real-client placement or packet transport path.

The current GameTest exports eight persisted item-flow rows, one transformation,
and sixteen audit events only after its durable read-only assertions pass. It
pins each audit action to its expected namespaced subject, and pins block placement,
block interaction, and kill positions relative to the template origin. Its
`BREAK_BLOCK` report row is restricted to the successful source-water pickup at
the fixture position; the separate synthetic water-source/lava-result guard
probe remains a unit assertion and is excluded because GriefLogger cannot
produce it through a real bucket pickup.
`ItemGraphReplayReportFixture` queries `ig_observations`,
`ig_item_transformations`, and allowlisted `ig_audit_events` columns through
`DatabaseManager.openReadOnlyConnection()`;
the artifact contains profile-normalized action identities, fixture-relative
coordinates, namespaced subjects, and replay actor aliases, with no player
UUIDs, names, database row IDs, audit detail, or raw payloads. CI validates
separate native-only Fabric and NeoForge reports and uploads only the normalized
JSON. This export validates covered events, report shape, redaction, and database
invariants; it does not establish live GriefLogger runtime equivalence. Staging
soak and rollback rehearsal are
separate M10 operator/release gates. The raw schema-v5 report also contains an
`AuditService.audit` summary from one read-only transaction snapshot over the
complete isolated GameTest
database. Every active edge must have SOURCE and DESTINATION allocation sums
equal to its amount, linked evidence with matching fingerprints, actions, and
actor endpoints, and no unsupported allocation roles; every observation must
remain within its quantity capacity. Edge time bounds must equal the source and
destination observation timestamps in forward order. Both the fixture and CI
normalizer require zero allocation, edge-time, positivity, orphan, endpoint,
and lifecycle violations. The normalized schema-v6 comparison report retains
this count-only summary without database IDs or violation details. Comparator
fixtures verify that profile-linked native extensions remain visible with an
issue URL and stable reason while passing the difference gate; unlinked field
mismatches, including quantity changes, remain failures.

For each loader, `tools/itemgraph_feature_coverage.py` emits a redacted sidecar
for every compatibility-registry action and all eleven exact-release database
table families. It records exact-release writer dispositions and replay counts
separately from table-family dispositions. Reference tables are represented by
native evidence fields; `usernames` maps to the native UUID-keyed
`ig_player_name_history` index populated from `PLAYER_JOIN` evidence. The report
omits raw name-history values and UUIDs; its username category count is the
number of normalized `PLAYER_JOIN` events, not distinct name-history rows.
`not-observed-in-replay` means the current selected scenario did not exercise
an action/category; it does not establish missing implementation. Table-family
counts are event signals, not GriefLogger source row counts, distinct reference
values, or proof of schema equivalence.

### Native-only release-contract replay, #31 (2026-10-04)

- Ran `:neoforge:test :neoforge:runGameTestServer :fabric:test
  :fabric:runGameTest` with `ITEMGRAPH_DIFFERENTIAL_REPORT_DIR` set to the
  ignored `build/local-replay-report` directory. The NeoForge GameTest server
  used Minecraft 1.21.1, NeoForge 21.1.248, Java 21, and ItemGraph 0.3.2 only;
  the Fabric server also ran the same native-only fixture. Neither loader
  required a GriefLogger JAR or database. The combined Gradle run passed.
- Each loader emitted 25 persisted native events. The profile-pinned normalizer
  and coverage reporter accepted both reports: 20 of 28 registry actions were
  observed, all six release event-table families were represented, four of five
  reference-table families were represented, and `users` was actor-reference
  only. The full Gradle result included 510 NeoForge unit tests, 6 NeoForge
  GameTests, 75 Fabric unit tests, and 7 Fabric GameTests. Python normalizer,
  coverage, and differential-report suites passed 63 tests.
- Observed action categories include join/quit, chat, command attempt, item
  add/remove/drop/pickup/throw/shoot/consume/break, craft, block break/place/
  interaction, kill, and entity interaction outcomes. Chat and command rows are
  separate from the six action-event tables. Reports omit player names and
  UUIDs, chat/command text, audit detail, database row IDs, and absolute
  coordinates. Both reports passed queue, persistence-accounting,
  temporal-order, quantity-conservation, privacy, and whole-database integrity
  checks with zero violations.
- The eight registry actions without replay rows are classified: denied entity
  interaction is an ItemGraph extension tracked by #75; `SMELT`,
  `ANVIL_RENAME`, and `ANVIL_REPAIR` are transformation coverage tracked by
  #57; `HOPPER_INSERT` and `HOPPER_EXTRACT` are automation extensions tracked
  by #34; `ADD_ITEM_ENDER` and `REMOVE_ITEM_ENDER` have no writer in exact
  release 1.2.10-1.21.1 and are documented under #76. The compatibility
  registry and coverage sidecar assign each row its owner issue and writer
  disposition. No exact-release no-writer action is treated as implemented
  parity.
- For the added chat, player-quit, consume, durability-break, and craft rows,
  the GameTest invokes the same server-side capture methods used by the native
  callbacks. The fixture proves those methods persist correctly through ItemGraph's
  durable path; it does not independently prove loader callback delivery for
  each of those scenarios. The report makes no connected-client or live
  GriefLogger claim.
- This proves native-only startup and the listed replay/report invariants; it
  does not establish live GriefLogger runtime equivalence, GUI/client
  transport, or complete command acceptance for #24. Independent adversarial
  review and the remaining cross-loader report review are required before #31
  can close.

### Current release-contract classifications (#31)

For each loader, `tools/itemgraph_feature_coverage.py` also emits a separate
schema-v2 redacted sidecar for every compatibility-registry action. It records
the exact-release writer disposition, ItemGraph implementation classification,
profile source table, and count found in the selected replay. The sidecar
explicitly separates a feature absent from a replay from an action that the
verified release has no writer for; unobserved actions were tracked under #31
(closed 2026-10-05). It also emits unresolved rows for issues #136, #137,
#138, and #140 (all closed 2026-10-05), plus
five durability categories. Exact 1.2.10-1.21.1 fixture facts remain separate
from pinned 26.2 source-only research: the fixture confirms the REMOVE_ITEM
BreakContainerEvent writer class for both loaders but not its timing details;
it does not record locale inventory, named permission nodes, rich history-chat
payloads, or queue/transaction/recovery semantics. Durable ItemGraph unit-test
references are evidence outside this replay and do not close these issues. The
validator rejects missing, duplicated, malformed, misclassified, or extra
requirement fields (including privacy data) and verifies the pinned profile and
fixture hashes. Open acceptance stays unresolved pending issue-specific proof.

### M8 milestone batch, 2026-10-05

- Ran `:neoforge:test :neoforge:runGameTestServer :fabric:test
  :fabric:runGameTest` on Minecraft 1.21.1 with Java 21 and ItemGraph 0.3.2;
  no GriefLogger JAR or database was loaded. NeoForge unit tests: 546 total,
  zero failures/errors, six skipped; all seven required GameTests passed.
  Fabric unit tests: 86 total, zero failures/errors, two skipped. The Fabric
  GameTest manifest was updated to register #140's `ContainerBreakGameTests`;
  the rerun then passed all eight required tests.
- The coverage, differential-report, and container-break-report Python suites
  passed 53, 11, and 11 tests respectively. The NeoForge and Fabric normalized
  native-only reports each contain 25 events, classify all 28 registry actions
  and 11 release table families, and report zero unobserved table families.
  Each sidecar has 20 observed actions and eight unobserved actions. The
  separate container-break reports passed redaction and conservation validation
  for both loaders.
- Three registry actions have no writer in the exact release profile:
  `INTERACT_ENTITY` has no 1.2.10 release action ID/writer and is kept as a
  pinned-source-only extension; `ADD_ITEM_ENDER` and `REMOVE_ITEM_ENDER` have
  exact enum IDs but no writer. These are distinct from the eight actions not
  exercised by the selected replay. Requirements #136, #137, #138, #140, and
  five durability categories remain explicitly unresolved in the reports until
  their acceptance and PR checks pass. No connected-client, production, or
  distributable-jar test was part of this batch.
- explanation available

## Coffer/modded inventory test

Reproduce the server's actual coffer inventory behavior.

Scenarios:

- move item into coffer
- remove item
- client display glitch if reproducible
- query server-side evidence

Goal:

Verify that ItemGraph reports authoritative inventory evidence independent of client rendering.

## Performance tests

Budgets measured on real servers, with player bots and third-party mods, are in [performance](PERFORMANCE.md) together with
the commands that repeat them. This section covers the synthetic probes of the automatic checks. Older
paragraphs below that call staging budgets open describe the state before those measurements.

CI integration tests and GameTests emit redacted performance JSON under
`ITEMGRAPH_PERFORMANCE_REPORT_DIR`. `tools/validate_itemgraph_performance_report.py`
checks the pinned report schema, loader/backend identity, exact durable row
counts, queue accounting, unresolved component-payload decode failures, and
existing server-thread submission ceilings. The unresolved-payload metric counts
every failed serialized `DataComponentPatch` decode, including negative-cache
hits; it does not represent every unresolved observation or graph event.
`tools/test_validate_itemgraph_performance_report.py` covers malformed schemas,
rejection accounting, and the complete artifact set. CI uploads the validated
`itemgraph-performance-reports` artifact for 14 days.

The fifteen-report set covers NeoForge SQLite burst (8,000 events), Fabric SQLite
flush (32 events), NeoForge and Fabric each against disposable MySQL and MariaDB
(512 synthetic events, 20 concurrent raw-JDBC ledger lookups, and 20 registered
`/ig lookup radius.20` command queries per backend),
plus one-second live tick-hook idle samples for NeoForge and Fabric against
SQLite, and worker-only idle samples against MySQL and MariaDB. All idle reports
compare durable `ig_observations`, `ig_audit_events`, and
`ig_item_transformations` row counts before and after the sample, assert zero
accepted, persisted, rejected, queued, queried, correlated, or heartbeat work,
and record heap snapshots at the sample boundary.
Network-backend samples do not represent live server ticks. These are CI
baselines, not production memory budgets.
NeoForge shutdown saturation (10,000 accepted audit events, one explicitly
rejected over-capacity submission, worker-owned bounded drain, and exact durable
row verification), and a cross-loader SQLite correlation workload (500 accepted
observations, five passes over 50 drop/pickup pairs each, and 250 quantity-
conserving inferred edges). The correlation reports verify durable source rows,
finalized observations, edge totals, and source/destination allocation totals.
The network probes require both raw-JDBC and registered command-query overlap
with event submissions and include labeled synthetic automation and
modded-inventory events. The command workload runs Brigadier parsing, the shared
`ItemGraphCommands` lookup handler, JDBC query dispatch, and queued result
delivery with mocked Minecraft server/player objects. It returns matching
synthetic audit rows and reports redacted completion, failure, overlap, total,
maximum, and p95 dispatch-to-callback latency. This measures the application
lookup path on disposable CI databases; it does not measure live-client delivery,
real server tick impact, or third-party adapter behavior. Adapter-specific load
and staging-derived latency/memory budgets remain open; CI timings are measurements,
not production budgets.

The performance reports snapshot process-wide metrics. Each queue GameTest now
stops and drains the prior worker, clears its counters, and restarts it before
measuring; each GameTest has its own batch. Each report records the loader
runtime's `grieflogger_runtime_state`: loader GameTests query the loader and
assert absence, while NeoForge JUnit probes without an initialized mod list
record `unavailable`. The validator requires `absent` for GameTest reports,
rejects `present` everywhere, and permits `unavailable` only for those
NeoForge JUnit scenarios. Reports use schema version 3 for the explicit
three-state provenance.
The validator requires the enqueue sample count to equal this scenario's
attempted-event count, and each network
report's query sample count to equal its 20 raw-JDBC plus 20 registered command
lookups. It requires all 20 command callbacks to complete successfully and at
least one callback to finish while submissions continue. Correlation reports
must contain exactly five successful passes and the expected durable quantity
allocations. This catches metrics accidentally carried in from another test.
Reports still contain one CI run per scenario; their latency and heap fields are
diagnostic rather than statistical regression baselines. `heap_used_bytes` is a
point-in-time snapshot, not peak memory or allocation rate. The latency histogram
reports coarse upper-bound buckets, so it cannot support narrow p95 regression
gates.

Native-only startup must be tested with a valid GriefLogger-compatible SQLite
file named `database.db` present in the game directory while
`grieflogger_integration_enabled=false`. Verify the ItemGraph server reaches
`Done`, native event rows persist to ItemGraph's own database, and no GriefLogger
database connection is opened. Repeat with the setting `true` to verify the
read-only migration path while source write attempts still fail.

Two redacted CI artifacts show why those limits matter. Runs
[36944915206](https://github.com/DurdeuVlad/itemgraph/actions/runs/36944915206)
and [37011138142](https://github.com/DurdeuVlad/itemgraph/actions/runs/37011138142)
used the same pinned 8,000-event NeoForge burst, but the reported slowest
server-thread batch was 12.85 ms and 20.40 ms, respectively. Their NeoForge
MySQL query average was 30.82 ms and 42.04 ms, with histogram p95 upper bounds
of 50 ms and 100 ms. The first artifact also counted 8,025 enqueue samples for
8,000 events in the NeoForge queue report and 36 for 32 events in the Fabric
queue report; these mismatches exposed cross-test metric contamination. The
GameTests and validator now isolate and reject that condition.

GitHub documents each standard hosted runner job as a new virtual machine
(public `ubuntu-latest`: 4 CPUs and 16 GB RAM; [runner reference](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)),
so consecutive CI runs do not share a calibrated machine. [Google Benchmark's
guide](https://github.com/google/benchmark/blob/main/docs/user_guide.md) uses
warmups, repeated runs, and random interleaving, with [statistical
comparison](https://github.com/google/benchmark/blob/main/docs/tools.md) to
separate performance change from machine noise. [OpenJDK JMH](https://github.com/openjdk/jmh)
recommends a standalone harness setup for more reliable JVM measurements. These
practices support repeated, environment-matched staging runs for ItemGraph.
They do not supply ItemGraph's production budgets. Until those measurements
exist, CI gates the established 50 ms server-thread submission ceiling, exact
queue bounds, durability/loss accounting, and report-shape/workload invariants.
The separate five-second application command-query cancellation deadline is not
a measured command-latency budget; the CI fixture uses a 30-second callback
completion wait. CI does not invent persistence, correlation, query, or memory
budgets.

### Consolidated local validation (2026-10-02)

- One Gradle invocation ran `:neoforge:test`, `:neoforge:runGameTestServer`,
  `:fabric:test`, and `:fabric:runGameTest`. It completed successfully. NeoForge
  and Fabric each passed all 3 required GameTests. The NeoForge probe accepted
  8,000 events, measured a 9.299 ms slowest 400-event submission batch, peaked
  at 7,900 queued events, and verified exactly 8,000 matching durable rows,
  zero drops, and an empty queue. Fabric verified exactly 32 matching durable
  rows after its end-tick flush. NeoForge used a fresh temporary GameTest
  directory through `-PitemgraphGameTestDirectory`; the default project path is
  unchanged.
- `python -B tools/test_validate_itemgraph_performance_report.py` passed all 12
  validator cases, including rejection of a missing queue-depth measurement;
  `git diff --check` passed. Local GameTests did not write performance JSON
  because `ITEMGRAPH_PERFORMANCE_REPORT_DIR` was unset. Both network backend
  integration tests compiled and were skipped by their GitHub Actions-only
  guard. CI artifact upload and MySQL/MariaDB performance reports therefore
  remain unverified locally.
- These runs use ItemGraph 0.3.2 and build no distributable mod jar. They are
  isolated SQLite checks and do not establish staging latency or memory budgets.

### Consolidated local validation (2026-10-03)

- `:neoforge:test :neoforge:runGameTestServer :fabric:test :fabric:runGameTest`
  completed successfully without packaging a distributable mod JAR. JUnit XML
  reports 471 NeoForge tests and 67 Fabric tests, with zero failures/errors;
  six NeoForge and two Fabric tests were skipped. The four MySQL/MariaDB
  performance probes are intentionally GitHub Actions-only, so their registered
  command path still requires the next hosted CI run for runtime evidence.
- `python -B tools/test_validate_itemgraph_performance_report.py` passed all 28
  cases, including the registered command callback count, overlap, and latency
  invariants; `git diff --check` passed. The command report records aggregates
  only, with no player identity or evidence detail.

### Measured local performance profile

- Environment: Windows 11 x64, OpenJDK 21.0.12.1, Minecraft 1.21.1,
  NeoForge 21.1.248, ItemGraph only, and a fresh temporary SQLite database and
  GameTest directory for every sample. GriefLogger was absent.
- Five separate `:neoforge:runGameTestServer` runs passed all four registered
  GameTests. The 8,000-event burst persisted exactly 8,000 rows with zero drops
  on each run. The slowest measured server-thread producer batch ranged from
  3.95 ms to 5.39 ms; the existing 50 ms guard passed each run.
- Five separate
  `:neoforge:test --tests com.itemgraph.ingest.InternalObservationServiceTest.saturatedQueueDrainsOnWorkerDuringShutdownAndReportsExplicitRejection`
  executions were forced with `--rerun-tasks` so Gradle did not reuse a cached
  test result. Each accepted 10,000 audit records, rejected one extra record,
  persisted all 10,000 accepted rows, and emptied the queue. Measured graceful
  drain times were 626, 627, 650, 647, and 666 ms; batches remained capped at
  100 records.
- The shutdown report is a single elapsed-time sample per run, not a worst-case
  driver-stall test. The 1,000 ms CI threshold is a regression budget for this
  exact healthy SQLite fixture, derived from the 666 ms maximum observed across
  five local repetitions and checked against hosted CI. It does not bound a
  stalled database operation or establish production/staging latency or memory
  budgets. The server continues waiting for active writes to finish to preserve
  accepted evidence.

Measure:

- event ingestion rate
- queue depth
- DB write latency
- CPU impact
- trace query duration
- worst-case bounded query duration
- memory usage

Test with realistic server event volumes.

## Invariants

### Quantity

Without creation/transformation:

```text
attributed_outgoing <= available_compatible_incoming
```

### Time

A path must be non-decreasing in time.

### Evidence

Every inferred edge references at least one source observation and should normally reference the observations it correlates.

### Source integrity

GriefLogger database remains unchanged by ItemGraph tests.

## Acceptance criteria for MVP

The MVP is accepted when staging can demonstrate:

### Named item path

```text
Chest A
 -> Player A
 -> Ground
 -> Player B
 -> Chest B
```

with:

- timestamps
- raw observations
- inferred edges
- confidence
- `/ig explain`

### Quantity flow

A stack split/merge scenario with no per-item UUIDs and correct conservation.

## Automated coverage for M5 and M6 issue #8

Run with `./gradlew test` (or `java -classpath "gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain test`). All suites use a real SQLite file in a JUnit `@TempDir` with the real migrations applied — no mocked database, because a projection that drops a row on a LEFT-vs-INNER join mistake is exactly the class of bug these tests exist to catch.

| Suite | Covers |
| --- | --- |
| `ItemEntityTrackerTest` | in-memory entity tracking: drop/pickup links, unique-only spatial/time matches, ambiguity rejection, expiry, and counters |
| `ItemEntityCorrelationTest` | authoritative ItemEntity UUID correlation boost to 0.9990 and continuity citation (1 test) |
| `PlayerAndContainerTraceTest` | player/container traces, fingerprint resolution, and transformation lineage (4 tests) |
| `AuditServiceTest` | observation capacity, exact per-edge SOURCE/DESTINATION sums, evidence/action/fingerprint/endpoint linkage, unsupported-role and backwards-time rejection, non-positive quantities, orphaned allocations, invalid endpoints, correlation status, source-group consistency, and invalid edge-state detection (10 tests) |
| `QuantityFlowTest` | stack splits/merges, partial transfers, windows, capacity limits, competing candidates, idempotency, restart continuity, and rollback atomicity (19 tests) |
| `TransformationEventListenerTest` | anvil rename/repair, crafting matrix fallback, smelting, client guards, and empty-stack handling (12 tests) |
| `EntityInteractionEvidenceTest` | Armor stand method outcomes, target UUID, actor/position/dimension, and client-side suppression; interaction attempts are queried separately from completed results |
| `InternalObservationServiceTest` | bounded queue/backpressure, native-capture overflow retention/exhaustion and worker persistence after primary-queue saturation, concurrent enqueue/stop admission race, 2,000-record worker persistence, shutdown flush, confirmed-loss and unknown-commit accounting, persistence, endpoint mapping, canceled-drop provenance, fingerprint dedup, UUID projection collision preservation, paired-ledger remapping, post-commit lost-ack replay idempotency for all three native ledgers, and failed network heartbeat accounting |
| `LegacyObservationArchiveTest` | migrations V3–V5 copy source identifiers and raw payload bytes before clearing obsolete active observation rows |
| `QueryDispatcherTest` | text/data async marshalling, entity-less RCON delivery and interrupt restoration, delivery-time permission checks, inline shutdown guards, read-only connections, bounded-queue rejection, failure callbacks, active SQLite interruption, pre-statement cancellation, server-thread RCON acknowledgement, and wrapper-free RCON errors (40 tests; the count in earlier revisions of this line tracked the suite at the time) |
| `ItemGraphCommandsHelpTest`, `FabricItemGraphCommandsParityTest` | provider-absent level-2 fallback on each loader; root plus lookup grants for a level-1 user; explicit denials for inspect, page, trace, event, explain, audit, GUI, ingest, and import; help topic exposes exact lookup delegation nodes |
| `QueryDispatcherTest` | named trace permission is revoked after query submission and before server-thread delivery; level-1 lookup without audit permission cannot run a broad/protected query or reveal rows/has-next metadata; entity-less off-thread delivery drops results and actions when audit permission is revoked during the wait |
| `FlowBrowserMenuTest`, `InspectionListenerTest`, `FabricNativeAuditEventListenerTest` | explicit GUI denial blocks menu navigation and closes the menu; explicit inspect denial clears inspection mode and prevents lookup on both loaders |
| `ItemGraphConfigTest` | default values, config paths and metadata, strict NeoForge type/range rejection, and NightConfig default correction without clamping invalid supplied values (8 tests) |
| `ItemGraphOperationalSettingsTest`, `ItemGraphConfigTest`, `FabricItemGraphConfigTest`, `QueryLimitsTest`, `TraceQueryServiceTest.configuredPageCapConstrainsSqlBackedTracePages` | fail-closed operational bounds and policies, both-loader defaults/custom values, Fabric config re-read creates the next startup snapshot, NeoForge worker guard against live setting changes and application after worker stop, atomic rejection without changing the query cap, capture controls, query cap on command and SQL-backed GUI pages, queue idle poll/batch/flush-tick/heartbeat settings, and retention invariants |
| `FabricItemGraphPageDispatchTest` | executed `/ig page` and `/itemgraph page` failures for missing, malformed, and expired explicit sessions; expired-session owner-map cleanup; cross-player token denial without invalidating the owner's session; and permission-level-2 enforcement on both roots |
| `LegacyObservationArchiveTest`, `InternalObservationServiceTest.failedTransformationBatchIsRetainedAndShutdownLossIsCounted` | V3–V5 preserve legacy raw observation payloads before active-projection resets; transformation retries remain bounded and shutdown loss is counted |
| `ItemGraphStatusSecurityTest` | `/ig status` reports SQLite or MySQL/MariaDB backend and schema while redacting database paths, raw driver errors, and sentinel network host/database/user/password values |
| `QueryFormatterTest` | forensic labels, confidence/time formatting, session and queue-recovery intervals, source-group labels, trace limits, audit reports, and errors (16 tests) |
| `ItemEntityEventListenerTest` | successful-spawn-only ground drops, canceled toss/death evidence, pickup quantity, partial-pickup handling, empty/null guards (10 tests) |
| `CorrelationEngineTest` | ground bridging/scoring, cross-source confirmed/ambiguous groups, canceled-source conflicts, legacy edge supersession, temporal ordering, and MVP chain (24 tests) |
| `ItemCanonicalizerTest` | fingerprint determinism and DataComponent decoding (Phase 3) |
| `NodeManagerTest` | node identity resolution (Phase 4) |
| `GriefLoggerAdapterTest`, `IngestionServiceTest` | read-only ingestion, checkpoints, flow direction, worker termination before stop returns, and concurrent shared-connection transaction isolation (5 + 11 tests) |
| `GriefLoggerHistoricalImporterTest` | all 11 source tables and all 18 action IDs, including recognized/table-invalid IDs, oversized 64-bit and non-integral malformed IDs, and malformed component-byte retention; unresolved projection has zero quantity/null subject with consistent reasons; source-byte immutability; supported-schema rejection; independent-writer concurrency; durable failed-run counts; per-table checkpoints; and idempotent replay |
| `DatabaseManagerTest` | migrations V1–V14, interval/group/edge-state schema, API source/external-key schema, historical import provenance/checkpoints, dedup constraints, read-only query connection, and independent writer configuration |
| `EventQueryServiceTest` | found/not-found, dangling references rendering as "no such row", OBSERVED labelling |
| `ExplainQueryServiceTest` | evidence resolved back to observation detail, no cross-edge evidence leakage, unjustifiable edges reported, evidence cap, and SQL NULL confidence rejection (8 tests) |
| `TraceQueryServiceTest` | OBSERVED/INFERRED merge order, session intervals, limit capping, exact dimension/coordinates and player labels, ambiguous node/fingerprint/numeric-ID candidates, target-ID pinning, and bidirectional tie-safe cursor pages (20 tests) |
| `ContainerCapabilityWrapperTest` | capability action labels, UNKNOWN caller/endpoints, open-session reconciliation, and queue rejection recovery (9 tests) |
| `ContainerInteractionTrackerTest`, `ContainerSessionListenerTest` | net deltas of a player's clicks, hoppers and machines that work between clicks, changes without a click confirmed by the player's inventory, one row per clicking viewer, ambiguity, timestamp intervals, capability-credit subtraction, and zero-net limitation |
| `V9InternalObservationDedupTest`, `V10InternalDedupEntityUuidTest` | partial-index, UUID, destination-sensitive dedup, NULL-UUID preservation, and V11 idempotence (5 + 6 tests) |
| `ItemEntityEventListenerPartialPickupTest` | pending-pickup resolution: emit on reduced count, drop on removal/expiry, keep while unchanged |
| `ItemEntityEventListenerTest` pending-drop cases (NeoForge), `FabricNativeAuditEventListenerTest` pending-drop cases (Fabric) | settle-position drop endpoints on both loaders (issue #166): airborne entities wait for rest, removed entities confirm at last known position, TTL expiry emits at fallback position, a pickup overtaking a pending drop emits it at the shared pickup position, and a requeued entity UUID leaves `DROP_UNRESOLVED`/`DEATH_DROP_UNRESOLVED` with `pending_entity_reused` |
| `FlowBrowserMenuTest` | vanilla six-row menu type, compact resolved-menu titles, textual provenance/confidence/evidence labels, numbered nine-row chat companion with UTC timestamps and safe identity fallbacks, every click category rejected or handled as navigation/detail only, and permission recheck |
| `ItemGraphCommandsGuiTest` | `/ig gui` item/player/container and `/ig inspect` command shape, explicit dimension argument, quoted `"id:<id>"` parsing, and stale empty-cursor handling (3 tests) |
| `InspectionServiceTest`, `InspectionListenerTest`, `ItemGraphCommandsInspectTest`, `FabricNativeAuditEventListenerTest` | per-player inspect state, deterministic command forms, permission denial, block-history fallback, exact Container-to-flow-browser routing on both loaders, browser-queue rejection fallback, NeoForge logout and Fabric disconnect handlers, and canceled-click isolation from session tracking |
| `ItemGraphCommandsHelpTest` | bare-root overview, every help topic, invalid-topic diagnostics, permission denial, registered-path/help synchronization, literal/player/item/dimension suggestions, published filter examples under both roots, aliases and bounds, value completion, page-session expiry, and vanilla `ClientboundCommandsPacket` command-tree encode/decode (expanded in #24) |
| `FabricItemGraphCommandsParityTest` | Fabric-side command registration, all published lookup examples under both roots, filter aliases and bounds, action/user/item value suggestions, duplicate/conflicting/over-limit-filter completion limits, permission denial, invalid pages, inspect/page syntax, and vanilla `ClientboundCommandsPacket` command-tree encode/decode |
| `LookupPageSessionPolicyTest`, `FabricItemGraphPageDispatchTest`, `QueryDispatcherNoResultTest`, `QueryFormatterTest` | page expiry boundary and offset limits; generated Previous/Next commands retain the page-session UUID; exact-multiple row counts do not emit an empty next page; generic asynchronous failure delivery; empty unified-evidence message formatting; real Fabric filtered lookup against an empty ItemGraph database returns the documented message on the server thread. |
| `ItemGraphCommandsHelpTest`, `ItemGraphPageSessionSecurityTest`, `InspectionListenerTest` | NeoForge black-box rejection of another player's copied lookup-page token; page-session ownership and explicit cleanup; NeoForge inspection logout cleanup. `NativeAuditEventListenerTest.playerLogoutClearsItsPageSessionAndRecordsQuit` and `FabricNativeAuditEventListenerTest.disconnectHandlerClearsOnlyThatPlayersStateAndRecordsPlayerQuit` invoke the audit handlers directly. Fabric inspection logout cleanup is tested by `InspectionListenerTest.logoutClearsOnlyThatPlayersInspectionMode`. Loader callback/event-bus registration remains source-inspected; these tests do not prove socket disconnect transport. Command roots remain exactly `/itemgraph` and `/ig` |
| `ItemGraphApiTest` | service-issued `SourceHandle`, registration idempotency/spoof rejection, deduplication, endpoint/field validation, malformed-map/custom-name validation, metadata predicate validation including malformed enchantment keys, PREVIEW_3, absolute time windows, stale-source/database/shutdown outcomes, coordinate-less external inventories, stable opaque block and portable endpoint IDs, committed exact-quantity automation persistence and observed trace readback, simulation/rollback/rejection suppression, same-ID bounded queue-full retry and exhaustion, concurrent submissions against a saturated 128-entry retry queue with visible `QUEUE_FULL`, opaque evidence refs, ambiguity, player-coordinate suppression, limit/window conversion, canonical separator-forgery resistance, provenance, explanation/supporting evidence, and lifecycle |
| `FabricTransferStorageAdapterTest` | native Fabric `Transaction` commit, outer rollback, nested rollback, exact full and partial insertion/extraction quantities, rejected transfer suppression, bounded whole-transaction overflow suppression, and UNKNOWN opposite endpoint attribution |
| `NeoForgeItemHandlerAdapterTest` | capability wrapper delegation, simulated and rejected insert suppression, exact full and partial insert and extract deltas, block and portable inventory endpoint identity, slot identity, and UNKNOWN opposite endpoint attribution |
| `HopperTransferCaptureTest` | shared hopper capture: extraction/insertion pairs conserve quantity; unchanged inventories emit nothing; double chests are covered |
| `RoutineTransferMergerTest` | first transfer stored at once, repeats summed exactly per container and item, window expiry, stream bound, drain at stop |
| `CorrelationEngineTest` (item entity cases) | an item that moved to another block is linked by entity UUID; an earlier identical drop cannot take another drop's pickup |
| `VanillaAutomationGameTests` / `VanillaDispenserConformanceFixture` | Both loaders power vanilla dispensers and droppers, then read back the one accepted default-behavior item-entity row with exact source block, ground destination, item, amount, and entity UUID |
| `VanillaAutomationGameTests` / `VanillaHopperConformanceFixture` | Both loaders run a real chest-to-hopper transfer, verify source and hopper inventory state, then read back the paired exact net deltas with UNKNOWN remote endpoints and conserved quantity |
| `AutomationAdapterGameTests` / `AutomationAdapterConformanceFixture` | Both loaders replay a seven-item nether star stack through their native opt-in adapter from portable storage into a placed shulker-like storage endpoint. Fabric uses `ItemStorage.SIDED` and nested `Transaction`; NeoForge uses the placed block's `Capabilities.ItemHandler.BLOCK`. The fixture checks 7 = 4 + 3 conservation and reads two persisted endpoint deltas with exact quantities, slot policy, item fingerprint, and endpoint identity. The 2026-10-02 grouped loader run passed this replay on both loaders. These fixtures use vanilla/API storage and do not establish compatibility with a particular third-party backpack or capability mod. |
| `V12PreviewApiSourcesAndExternalNodesTest` | `ig_api_sources`, `ig_nodes.external_key`, unique external identity, and coordinate-less `EXTERNAL_INVENTORY` schema (3 tests) |
| Issue #44 evidence-state coverage | Disposed observations, unknown endpoints, malformed components, ambiguous source groups, competing inferred candidates, exact state filters, zero quantity impact, PREVIEW_2 negotiation, GUI formatting, and incident-bundle references |

Latest full loader test run after merging the #34 adapter stack onto the updated main: **592 NeoForge tests (0 failures, 6 skipped) and 97 Fabric tests (0 failures, 2 skipped)** (`:neoforge:test :fabric:test`, local post-merge run); the NeoForge-embedded GameTest batch reported all 12 required tests passed. The skipped unit tests require local MySQL/MariaDB services; hosted CI provides those endpoints and the standalone cross-loader GameTest/replay gates. The Issue #34 adapter replay moves seven nether stars from portable storage into a placed shulker through each loader's native adapter, checks 7 = 4 + 3 conservation, and reads both persisted endpoint deltas back. The test fixtures use a Fabric `SingleStackStorage` and NeoForge `ItemStackHandler` for portable inventory; they do not include a third-party backpack implementation. The replay checks source and destination IDs, opaque coordinate redaction, item ID, amount, slot policy, and absence of player ownership. Hopper snapshots reject overflowing slot counts before inventory iteration and suppress the entire delta pair when a previously observed container cannot be read again.

## M8 issue #24: command semantics and page ownership

- The official [lookup command](https://daqem.com/projects/grieflogger/wiki/inspecting-lookup/lookup-command), [filter reference](https://daqem.com/projects/grieflogger/wiki/inspecting-lookup/filters), [page reference](https://daqem.com/projects/grieflogger/wiki/inspecting-lookup/pages), and [inspect reference](https://daqem.com/projects/grieflogger/wiki/inspecting-lookup/inspect-command) define the documented command contract. The published pages require radius and permission level 2; the pinned 26.2 source accepts a no-radius lookup. ItemGraph follows the published operator-safety requirement and records the source discrepancy in `docs/GRIEFLOGGER_PARITY.md`.
- `ItemGraphCommandsHelpTest.allPublishedLookupExamplesParseForBothItemGraphRoots` and `FabricItemGraphCommandsParityTest.allPublishedLookupExamplesParseForBothItemGraphRootsOnFabric` check all 15 published lookup examples through both `/ig` and `/itemgraph`. Each example asserts complete Brigadier parsing, retention of the `lookupFilters` argument, and normalized `AuditLookupFilters` action IDs, player names, item registry IDs, radius, and time window against a fixed clock. Separate tests verify aliases, comma values, required radius, the 12-filter cap, metadata and absolute-time filters, suggestions, permissions, invalid pages, and inspect/page syntax. Existing query tests cover deterministic empty-result errors and previous/next action generation.
- `ItemGraphCommandsInspectTest.inspectCommandTogglesAndExplicitFormsAreDeterministic` and `FabricItemGraphCommandsParityTest.inspectCommandExecutesBothRootsWithDeterministicStateAndMessagesOnFabric` now execute the same toggle, explicit `on`/`off`, and `status` sequence through both roots on both loaders. They assert player-scoped state and exact success receipts (nine on NeoForge since the `ig inspect on`-from-disabled disable-hint assertion was added; seven on Fabric). Both permission-denial tests verify denied callers cannot change state or emit a success receipt, and assert the command body does not send a failure message when Brigadier rejects permission. Dispatcher tests still do not prove vanilla-client transport.
- `CommandPacketGameTests.inspectCommandsExecuteFromClientPacketsAndPersistAttempts` in both loader GameTest suites sends `ServerboundChatCommandPacket` instances through the server's `handleChatCommand` handler for `itemgraph inspect on`, `ig inspect status`, and `ig inspect off`. It checks permission-level-2 execution, enabled/status/disabled state transitions, exactly one durable `COMMAND_ATTEMPT` row per command with player attribution and timestamp, and an unchanged snapshot of each `ig_observations` cell's JDBC value and Java type. The shared fixture queries ItemGraph's database read-only after the audit watermark. The test uses an embedded mock player and calls the packet handler directly; it proves packet-handler-to-audit persistence on each loader, not socket transport, rendered client output, or GriefLogger differential behavior.
- The command packet GameTest's outer timeout is 4,000 ticks on both loaders. Its persistence probe retains a 10-second wall-clock deadline; this avoids a fast headless server reaching the tick limit before the asynchronous durability deadline can report success or failure. Hosted CI initially exposed the old 400-tick limit in Fabric; both loader GameTests passed after aligning the limits.
- `ItemGraphCommandsHelpTest.vanillaCommandTreePacketCodecRoundTripsBothCommandRoots` and `FabricItemGraphCommandsParityTest.vanillaCommandTreePacketCodecRoundTripsBothCommandRootsOnFabric` encode and decode the complete registered command tree with Minecraft 1.21.1's `ClientboundCommandsPacket.STREAM_CODEC`. Each asserts the `/ig` redirect targets `/itemgraph`, the lookup/page/inspect children survive decode, `/gl` and `/grieflogger` stay absent, and the packet is fully consumed. This catches unsupported Brigadier argument serializers in both loader test suites, but does not prove a live server/client connection or rendered output.
- `ItemGraphCommandsHelpTest.malformedLookupFiltersReturnExactFailuresOnBothRootsAndForms` and `FabricItemGraphCommandsParityTest.malformedLookupFiltersReturnExactFailuresOnBothRootsAndFormsOnFabric` execute invalid lookups through both roots and both direct/`lookup filters` forms on each loader. They assert exact failure output for missing radius, malformed and invalid radius, unknown and duplicate filters, include/exclude conflict, and a 13-token lookup. The filter parser accepts up to 12 tokens and classifies observed, inferred, ambiguous, and unresolved evidence before bounded source reads. Because the command returns the parser failure before database dispatch, these tests distinguish validation feedback from database errors.
- `pageSessionTokensAreIsolatedByPlayerAndExplicitlyClearable` executes the page command with another level-2 player holding a copied UUID token and expects `No active lookup page session`; `ItemGraphPageSessionSecurityTest` runs the same player-keyed session lookup and cleanup contract in the Fabric suite. Page lifetime and offset boundaries remain covered by `LookupPageSessionPolicyTest` and the NeoForge command tests.
- Prior connected-player loopback replays exercised generic and filtered `/ig lookup` results, and the 2026-09-30 connected-player test verified the server delivered its serializable command tree. The new packet-codec tests verify the same tree can round-trip through the vanilla packet codec; mock-player packet GameTests add server handler and durable-audit evidence. None fills the published-command vanilla-client replay requirement. These observations are recorded above in the native-only replay section. The client did not run the full 15-example matrix; that matrix is parser-tested in both loader suites.
- No `/gl` or `/grieflogger` root is registered. The shared roots preserve ItemGraph's observed/inferred/ambiguous/unresolved labels, evidence references, and privacy checks.

## M6 issue #8: vanilla flow browser verification

Automated coverage includes `TraceQueryServiceTest` forward and reverse keyset pages across
same-timestamp observations, transformations, and inferred edges; exact player and
explicit-dimension container resolution, duplicate-target ambiguity, and ID-pinned continuation;
`QueryDispatcherTest` read-only off-thread page delivery; and
`FlowBrowserMenuTest` rejection of item-moving click types and permission loss. Run these
with `./gradlew test`.

A GriefLogger-present protocol-client staging pass was run on 2026-09-25 on
`E:\Github2\itemgraph\run` with `./gradlew runServer`, NeoForge 21.1.248, Minecraft
1.21.1, GriefLogger 1.2.10 enabled, and Mineflayer 4.39.0 client `IGBotGui`. The ignored
driver `run/livebot/ig_gui_staging.js` passed **12/12 checks**:

- `/ig gui item stone` opened `minecraft:generic_9x6`; its ambiguous text match presented
  `minecraft:stone` fingerprint 103 and `minecraft:cobblestone` fingerprint 102. Selecting
  fingerprint 103 pinned the resolved target and displayed 45 timeline entries.
- Next-page and previous-page clicks opened a distinct page 2 and restored the exact page-1
  top-inventory signature.
- An observation entry opened its evidence detail view.
- Raw 1.21.1 `window_click` packets for right-click, shift-click, number-key swap, clone,
  throw-one, throw-stack, pickup-all, player-inventory left/right/shift/number clicks,
  outside-window click, and left/right drag sequences were sent. A full server resync showed
  no change to the 54 display slots, the player inventory, or the client cursor.
- `/ig gui item netherite_boots` presented both fingerprint candidates; selecting
  fingerprint 100 opened its timeline, including inferred-edge and observed-transformation
  detail views.
- `/ig gui player PlayerA` presented both duplicate `PlayerA` nodes; selecting node 1 opened
  the resolved player timeline.
- `/ig gui container minecraft:overworld -39 112 -8` opened a resolved 45-entry flow page.
- The same mutation-click set was replayed against the container browser without changing
  display slots, player inventory, or cursor state.

GriefLogger was enabled and wrote its own additive staging telemetry during this authorized
live pass. `run/database.db` changed from SHA-256
`50be0d7c234f1327eb9df2ff594c842e8499467a6ba5c6c100d40fd975fae594` to
`239b57f9317493b791b59993a53e46faafe0229759667a33174074e838b055fa`; representative counts
changed from `commands=0`, `sessions=45`, `users=12`, `items=25` to `commands=7`,
`sessions=51`, `users=13`, `items=26`. ItemGraph's own database changed from 2,793
observations / 10 fingerprints / 44 nodes to 2,795 / 11 / 46.

Mineflayer is a real protocol client, not the Mojang vanilla graphical client. Therefore that
run verifies the vanilla `GENERIC_9x6` server protocol and read-only click handling with
GriefLogger present, but it is not visual-client proof. The earlier V11 startup smoke is not
GUI verification and the V11 live-movement scenario remains unverified.

A graphical MC Pilot pass was then run on 2026-09-25 using the source-built MC Pilot CLI at
commit `87b9da4` (upstream `0.15.0`; the published npm package could not resolve an upstream
`workspace:*` dependency with npm 11). It launched real Minecraft 1.21.1 NeoForge client
`itemgraph-gui` (`neoforge-21.1.235`, non-headless) against staging `127.0.0.1:26417`.
Screenshots were captured under the ignored directory `run/mcpilot-screenshots/`.

GriefLogger-present visual checks:

- `/ig gui item stone` rendered the vanilla six-row chest screen, `minecraft:stone`
  fingerprint 103 and `minecraft:cobblestone` fingerprint 102 candidates, page metadata, and
  the unchanged player inventory (`8 dirt`, `2 wheat seeds`, `1 sugar cane`).
- Selecting fingerprint 103 rendered a 45-entry timeline; next-page displayed `Page 2` and
  previous-page restored `Page 1`.
- `/ig gui item netherite_boots` rendered both raw and named fingerprints; selecting raw
  fingerprint 100 rendered observed, inferred (`conf=0.9990`), and transformation entries.
  Observation detail `#65`, inference-edge detail `#8` (including its warning and two
  supporting observations), and transformation detail `#1` rendered correctly.
- `/ig gui player PlayerA` rendered duplicate nodes `PLAYER node#1` and `PLAYER node#100`;
  selecting node 1 opened the player timeline.
- `/ig gui container minecraft:overworld -39 112 -8` rendered node `node#109` and a 45-entry
  timeline.
- `/ig gui item definitely_not_an_item` rendered the explicit `No matching target` state.
- Real-client mutation attempts covered right-click, middle-click, shift-left/right,
  hotbar-key swap, player-inventory click/shift-click/hotbar-key swap, left/right GUI drag,
  `q` throw, outside-window click, player-inventory double-click pickup-all, raw mouse drag,
  and number-key input. After server resync, display contents, player inventory, and cursor
  remained unchanged. A raw drag beginning on an occupied entry intentionally invoked the
  allowed left-click detail action; follow-up raw drag/key checks from empty slots left the
  view unchanged.
- `deop IGBotGui` while a browser was open invalidated and closed the GUI; a subsequent click
  returned `GUI_NOT_OPEN` rather than navigating.
- No ItemGraph error/exception appeared in `run/logs/latest.log`. Client disconnect produced
  only the expected Netty `Connection reset` log.
- GriefLogger wrote its own normal staging telemetry. `run/database.db` SHA-256 changed from
  `239b57f9317493b791b59993a53e46faafe0229759667a33174074e838b055fa` to
  `f5b98321c4231bfd7d7e833e6c6d59e9687f6cb6ed2b9034afba4f114f0a34dc`; representative counts
  changed to `commands=14`, `sessions=52`, `users=13`, `items=26`. ItemGraph's database showed
  2,798 observations, 13 fingerprints, and 49 nodes after the two client sessions.

For the GriefLogger-absent pass, `run/mods/grieflogger-1.2.10-1.21.1-neoforge.jar` was
temporarily moved to `run/mods.disabled/` and restored afterward. Startup showed only
Architectury, ItemGraph, Minecraft, NeoForge, and SuperMartijn642 Config Library, and logged
`GriefLogger integration: DISABLED`. The same real MC Pilot client then passed item
candidate selection, page forward/back, player-node candidates, container timeline,
observation detail, and representative right/shift/inventory/`q` mutation rejection checks.
The preserved GriefLogger jar SHA-256 remained
`ed26d5ad6f3c6cf0425a3b55aa41f84a61197f030d78be5b70eae2a71b7c6e89`, and
`run/database.db` remained `f5b98321c4231bfd7d7e833e6c6d59e9687f6cb6ed2b9034afba4f114f0a34dc`
with no WAL/SHM sidecar. Both runs restored `server-ip=` and left no server or client listener
running.

## M6 issue #10: command-toggled inspector verification

Automated coverage now includes `InspectionServiceTest`, `InspectionListenerTest`, and
`ItemGraphCommandsInspectTest`: UUID-scoped state, bare toggle and deterministic
`on`/`off`/`status`, permission denial, supported-container cancellation, inactive and
unsupported clicks, browser-queue rejection fallback, logout cleanup, and isolation from
`ContainerSessionListener` pending clicks. `./gradlew clean build` passed **270 tests, 0
failures, 0 skipped** on 2026-09-25.

A GriefLogger-present graphical staging pass ran on `E:\Github2\itemgraph\run` with
`./gradlew runServer`, NeoForge 21.1.248, Minecraft 1.21.1, GriefLogger
`1.2.10-1.21.1-neoforge`, and the real non-headless MC Pilot NeoForge 1.21.1 client
`itemgraph-gui` (`neoforge-21.1.235`). Fixtures were placed at `minecraft:overworld`
`(-48..-45, 64, -23)`: chest, hopper, furnace, and a crafting table as the non-`Container`
control. Screenshots were captured under the ignored directory `run/mcpilot-screenshots/`.

Observed checks:

- With inspection off, ordinary vanilla screens opened: chest `minecraft:generic_9x3`
  (`26-off-chest.png`), hopper `minecraft:hopper` (`24-off-hopper.png`), and furnace
  `minecraft:furnace` (`25-off-furnace.png`).
- With inspection on, the unsupported crafting table still opened `minecraft:crafting`
  (`20-inspect-unsupported-crafting.png`).
- With inspection on, chest, hopper, and furnace each opened the read-only
  `minecraft:generic_9x6` ItemGraph browser with exact-coordinate titles
  `[-48, 64, -23]`, `[-47, 64, -23]`, and `[-46, 64, -23]` (`21-23`, then non-empty
  `28-30` screenshots).
- `/ig inspect` toggled enabled→disabled; `/ig inspect status` reported without changing
  state; repeated `/ig inspect on` and `/ig inspect off` were idempotent. Event output used
  the deterministic enabled/disabled messages rather than changing state implicitly.
- After fixtures were populated via server-side test commands (`dirt×5`, `wheat_seeds×3`,
  `sugar_cane×1`), inspection clicks opened only ItemGraph's browser. `data get block`
  returned the same item/count/slot triple afterward, and the held `dirt×8` stack stayed
  unchanged.
- `deop IGBotGui` while inspection was enabled cleared the mode on the next click: the
  chest opened vanilla `minecraft:generic_9x3`, `/ig inspect status` was rejected as a
  permission-gated command, and after re-op status reported disabled
  (`27-deopped-chest-vanilla.png`). *Note (#173): under current semantics the
  revocation-detecting click itself is consumed with an "inspection disabled —
  permission revoked" notice; the vanilla chest opens on the following click.*
- Reconnect cleanup was verified by enabling inspection, running `client reconnect`, and
  receiving `Container inspection is disabled` from `/ig inspect status` after rejoin.
- Server-stop cleanup was verified by enabling inspection, stopping with RCON `stop`,
  restarting `./gradlew runServer`, reconnecting, and receiving
  `Container inspection is disabled`.
- ItemGraph's read-only database inspection showed `ig_observations=2798`,
  `ADD_ITEM`/`REMOVE_ITEM` count `26`, and `max(id)=2798` before and after the inspection
  browser opens; the menu did not create a container-transfer observation.
- GriefLogger wrote its own normal staging telemetry while enabled. `run/database.db`
  SHA-256 changed from `f5b98321c4231bfd7d7e833e6c6d59e9687f6cb6ed2b9034afba4f114f0a34dc`
  to `1f47bd0ff5b28c45ad2d4faba735aeb07d38e8e4b619bb5b9dac9fd695f6f388`; the GriefLogger
  jar remained `ed26d5ad6f3c6cf0425a3b55aa41f84a61197f030d78be5b70eae2a71b7c6e89`.
- After verification, `server-ip=` was restored to blank, and no staging server, RCON, or
  MC Pilot client listener remained.

This is a real rendered-client check through MC Pilot, not an unmodified Mojang launcher
client. It verifies the server-authoritative interaction and vanilla `GENERIC_9x6` screen
path on a graphical NeoForge 1.21.1 client. The earlier V11 live-movement scenario remains
unverified for the reason recorded above.

## M7 issue #12: preview API and consumer fixture

Automated coverage includes `ItemGraphApiTest`, `V12PreviewApiSourcesAndExternalNodesTest`,
`NodeManagerTest` external-identity cases, `ItemCanonicalizerTest`, and
`DatabaseManagerTest` schema-version assertions. The API tests use isolated temporary
ItemGraph databases, not `run/database.db`, and cover source registration/spoof rejection,
`PERSISTED`/`DUPLICATE`, endpoint and payload validation, queue/shutdown/database status
mapping, coordinate-less `EXTERNAL_INVENTORY` identity, opaque evidence URIs, ambiguity,
limits/relative windows, inferred explanations/supporting evidence, and service lifecycle.
`./gradlew clean build` must remain green before delivery.

`examples/api-consumer` is a separate NeoForge 1.21.1 subproject. It uses a
`compileOnly` local-file dependency on `build/libs/itemgraph-${rootProject.mod_version}.jar`—the
built main JAR, not source project internals—and `run/mods/itemgraph-api-consumer-0.1.0.jar`
was produced by
`./gradlew :examples:api-consumer:build`. Its `neoforge.mods.toml` declares an `itemgraph`
runtime dependency. On `ServerStartedEvent` it registers `itemgraph_api_consumer`,
submits stable source event `1`, then calls `traceItem(ItemQuery.itemId("minecraft:diamond"),
QueryOptions.defaults())`.

Dedicated staging loopback `127.0.0.1:26417` results:

- With GriefLogger present, `run/logs/latest.log` showed migration V12 applying from
  schema 11 and `ItemGraph API fixture completed: PERSISTED / query=AMBIGUOUS`. The
  ItemGraph database persisted `ig_api_sources` row
  `itemgraph_api_consumer|ItemGraph API Consumer Example|1` and observation source
  `EXTERNAL_API:itemgraph_api_consumer`, `source_event_id=1`, `TRANSFER_ITEM`. `AMBIGUOUS`
  is expected because staging has multiple `minecraft:diamond` fingerprint candidates.
- With `grieflogger-1.2.10-1.21.1-neoforge.jar` temporarily parked outside `run/mods`,
  ItemGraph started standalone and logged `GriefLogger integration: DISABLED`; the same
  stable source event returned `DUPLICATE / query=AMBIGUOUS`, proving persisted dedup and
  query behavior without GriefLogger. The GriefLogger JAR was restored and
  `run/database.db` remained SHA-256 `f5b98321c4231bfd7d7e833e6c6d59e9687f6cb6ed2b9034afba4f114f0a34dc`.
- No API consumer code called `server.execute`, JDBC, GriefLogger classes, or ItemGraph
  internals; lifecycle shutdown ran on `ServerStoppingEvent`.

## Historical live server results (pre-V11 staging `run/`)

The rows below document the earlier schema-V10 staging build. They are retained as historical
evidence, not as verification of V11 source groups, canceled-spawn handling, interval output,
or queue-rejection recovery. A separate V11 staging run must record those cases before this
repair is merge-ready. These historical runs used staging only and treated GriefLogger as
read-only; production was not used.

| Scenario | Expected | Observed rows |
| --- | --- | --- |
| Single-viewer chest withdraw (10 cobble) | one `REMOVE_ITEM` container→player | id 633: `REMOVE_ITEM` 10, correct endpoints |
| Single-viewer deposit (10 cobble) | one `ADD_ITEM` player→container | id 644: `ADD_ITEM` 10 |
| Two viewers on merged double chest, one withdraws 5 | one ambiguous row, no fabricated target | id 803: `REMOVE_ITEM` 5, target NULL, `raw_data.ambiguousActorCandidates` = both players |
| Withdraw 3 while hopper drains same chest (V10) | residual attribution only | historical id 905: `REMOVE_ITEM` 3 to player; 72 legacy `HOPPER_EXTRACT` rows → UNKNOWN |
| Real dev client shift-click 20 cobble (V10) | session net delta row | historical id 2560: `REMOVE_ITEM` 20 → player Dev; no interval field in V10 |
| Toss + re-pickup 10 cobble | DROP + PICKUP linked by entity uuid | ids 2764/2765: `DROP_ITEM`/`PICKUP_ITEM` 10, same `item_entity_uuid` |
| Partial pickup (1 of 10 fits) | `PICKUP_ITEM` amount 1 | id 2774: amount 1, `raw_data.detection=pre_post_pairing` |
| `/kill` with 3 item types in inventory | `DEATH_DROP` per stack | ids 2778–2780: diamond 7, iron 12, emerald 3, distinct entity uuids |
| Boot without GriefLogger jar | clean DISABLED, internal persistence | `GriefLogger integration: DISABLED` + `database initialized successfully`; ids 2787–2792 persisted |

Comparative note: for the same sessions GriefLogger attributed 10 units for the 5-item
dual-viewer move (one row per viewer) and misattributed hopper churn to the player;
ItemGraph kept quantity conservation in both cases.

## V11 staging startup smoke test (loopback)

On `E:\\Github2\\itemgraph\\run`, `./gradlew runServer` bound to `127.0.0.1:26417`
after temporarily setting `server-ip=127.0.0.1`. Startup applied schema V11 successfully;
`/run/itemgraph/itemgraph.db` read-only inspection after stop showed schema version 11,
2,793 observations, 0 source groups, 52 match checks, 10 active edges, and the V11
`timestamp_end_ms`/destination-sensitive index. The original blank `server-ip` was restored,
and no ItemGraph staging Java process remained.

No player movement scenarios were run with GriefLogger enabled: its startup logged database
preparation, so I stopped before Mineflayer actions that could create GriefLogger rows. The
GriefLogger `run/database.db` mtime remained 2026-09-20 18:10:47 UTC and no WAL/SHM sidecar
was present after stop, but no pre-start hash was captured; this is not a hash-verified
no-write claim. Standalone live movement scenarios remain blocked until GriefLogger can be
isolated without modifying its existing database.

## GriefLogger-compatible artifact smoke test (isolated RustiCraft clone) — superseded

> Superseded: the `-grieflogger-compatible` artifacts were retired after
> `0.4.0-beta.1`. Coexistence is now native — the standard jar isolates its
> SQLite driver under `META-INF/iglibs/` and declares GriefLogger
> `optional`/`AFTER` (NeoForge) or `suggests` (Fabric). This section is
> retained as the historical record of the 0.3.x coexistence variant and no
> longer describes a shipping artifact.

On 2026-09-28, `java -classpath gradle/wrapper/gradle-wrapper.jar
org.gradle.wrapper.GradleWrapperMain clean build verifyGriefLoggerCompatibleJar`
completed successfully on Java 21.0.12. The build created
`build/libs/itemgraph-0.3.0-grieflogger-compatible.jar`; the verification task
confirmed that it has no SQLite classes/JarJar metadata, requires GriefLogger
`1.2.10-1.21.1`, and that the standard JAR still bundles SQLite and keeps
GriefLogger optional.

The built compatibility artifact was run in the isolated copy
`run/rusticraft-itemgraph-smoke-20260928`, with GriefLogger
`1.2.10-1.21.1-neoforge.jar`, Minecraft 1.21.1, NeoForge 21.1.248, and a fresh
world `itemgraph-smoke-world` bound only to `127.0.0.1:27991`. The server reached
`Done (17.953s)`, ItemGraph applied schema migrations through V12 and initialized
its own database, and GriefLogger was detected as enabled. The original failing
ItemGraph JAR was preserved outside `mods` as
`mods-repro/itemgraph-0.3.0-conflicting.jar`; the source clone's world and GriefLogger
database were not copied or accessed. This startup smoke establishes that the module
resolution crash is gone. The isolated folder had no GriefLogger database schema,
so this run does not verify event ingestion against the source clone's existing DB.

## SQLite and MySQL/MariaDB storage contract

The shared `DialectSqlTest` covers the deterministic rewrites for identity
columns, text/blob types, idempotent indexes, SQLite `PRAGMA table_info`, and
upserts. `MariaDbDialectIntegrationTest` is skipped locally unless endpoints
are supplied, then runs the same migration and basic evidence contract against
each configured server. The background-worker network heartbeat and closed
connection recovery are checked separately against both servers. CI provisions
MariaDB 10.11 on port 3306 and MySQL 8.0 on port 3307 with the following
environment variables. The MySQL heartbeat test uses `sslMode=trust` with the
ephemeral CI endpoint so MySQL 8's `caching_sha2_password` exchange uses TLS
instead of enabling unauthenticated RSA public-key retrieval. This mode does
not verify the server certificate or hostname; it is test-only and is not a
recommended production TLS policy.

```text
ITEMGRAPH_TEST_MARIADB_URL=jdbc:mariadb://127.0.0.1:3306/itemgraph
ITEMGRAPH_TEST_MYSQL_URL=jdbc:mariadb://127.0.0.1:3307/itemgraph?allowPublicKeyRetrieval=true
```

The public-key retrieval option is CI-only for the disposable MySQL service. ItemGraph
application connections leave it disabled; production MySQL authentication must use
verified TLS or a server authentication method that does not require RSA key retrieval.

The test verifies clean schema setup, a second idempotent migration pass,
translated `INSERT IGNORE`, generated-column dedup support, and translated
`ON CONFLICT ... excluded.column` upserts. It does not access the GriefLogger
source database; that adapter remains a separate SQLite read-only path.

## Native GriefLogger parity slice (source verification)

The current source-level verification runs without producing a release artifact:

- `./gradlew.bat :neoforge:test --tests com.itemgraph.ingest.InternalObservationServiceTest --tests com.itemgraph.listener.NativeAuditEventListenerTest --tests com.itemgraph.listener.NativeItemActionEventListenerTest --tests com.itemgraph.query.AuditEventQueryServiceTest --rerun-tasks --no-daemon`
- `./gradlew.bat :neoforge:test --tests com.itemgraph.command.ItemGraphCommandsHelpTest --tests com.itemgraph.query.AuditEventQueryServiceTest --rerun-tasks --no-daemon`
- `./gradlew.bat :fabric:compileJava --no-daemon`

These checks cover V13 audit persistence, cancellation filtering, shutdown-loss
accounting, defensive raw-data copying, opaque-detail formatting, location/radius
filters, stable page offsets, native item-action wiring, Ender session delta
conservation, and the Fabric callback adapter. The 2026-09-29 GriefLogger-absent Fabric replay in the isolated
`C:\Users\User\itemgraph-staging-replay` checkout exercised join/quit, chat,
commands, block actions, entity kills, containers, consume, durability break,
throw, shoot, projectile, and hopper events through the real server. After clean
shutdown, the isolated SQLite database contained rows for every exercised event,
and the bot received results from both generic and filtered `/ig lookup` commands.
The same staging checkout persisted `CRAFT`, `SMELT`, and `ANVIL_RENAME` rows,
and `/ig inspect on` opened a read-only `minecraft:generic_9x6` flow browser for
the populated chest. Those craft/smelt rows predate #162 and are historical
evidence only; current capture stores unresolved output evidence without lineage.
The remaining cutover work is the documented migration and retention procedure;
no production change is authorized by this test.

The 2026-09-30 NeoForge staging startup additionally ran `:neoforge:runServer`
with the shared `common` and `core` source sets attached to the ModDev run. It
loaded the NeoForge mixin configuration, applied migration v16, reached `Done`,
and shut down without a mod-loading or mixin error. A connected-player replay
then performed one snowball throw and one bow shot. Read-only SQLite inspection
found one durable `THROW_ITEM` and one `SHOOT_ITEM` observation, one accepted
spawn audit row for each, non-null source event IDs on all four rows, and zero
duplicate source-event groups. Fabric passed the identical replay and query on
port 27993; NeoForge used port 27994. These replays are staging evidence only.

## M8 issue #76: Ender action writer determination and session deltas

- `python tools/validate_grieflogger_release_fixture.py --check-remote` downloads
  the pinned Fabric and NeoForge 1.2.10-1.21.1 jars, verifies their recorded
  hashes, and scans every classfile to prove Ender action symbols occur only in
  `ItemAction.class`.
- `python tools/validate_grieflogger_profile.py` checks the
  `unsupported-no-writer` status, stable reason code, evidence issue, and the
  separately labeled `ITEMGRAPH_INTERNAL` session-delta extension.
- `EnderChestInteractionTrackerTest` checks duplicate menu opens, reconnect
  sessions, signed partial-transfer counts, unchanged sessions, and opaque
  component redaction. It also rejects a multi-fingerprint delta batch, verifies
  the complete session remains retryable, and then accepts the batch once.
  `orderlyShutdownRetriesQueueRejectedSessionBeforeClearingIt` verifies shutdown
  retries a rejected batch and clears the session only after acceptance.
  The shared shutdown retry deadline is five seconds total across all player
  sessions; `shutdownQueueRetryBudgetIsSharedAcrossAllSessions` checks it does
  not multiply by the number of sessions.
  `InternalObservationService.submitAll` and worker batch requeues share the
  producer lock; `atomicObservationBatchCannotBePartiallyAcceptedDuringWorkerRequeue`
  races both producers with one free queue slot and verifies no partial batch
  enqueue. `InternalObservationServiceTest`
  `enderSessionDeltaRemainsQueryableAfterDatabaseRestart` verifies one durable
  player-owned endpoint and amount after restart, with no duplicate row and no
  fingerprint in raw data. `ItemGraphCommandsHelpTest` checks an unprivileged
  caller is denied at the command root.
- The GriefLogger release database is never opened by these checks. The
  determination uses checksum-verified published jars and the pinned source
  audit; no source rows are read or mutated.
- Run `./gradlew.bat :neoforge:test :neoforge:runGameTestServer :fabric:test
  :fabric:runGameTest` for loader unit and GameTest coverage. The no-writer
  result does not claim transaction-level cross-loader GriefLogger replay.

## M8 issue #27: canonical action IDs and exact-release writers

- `python tools/validate_grieflogger_profile.py` requires all 18 pinned 26.2
  source action enum names, enum classes, IDs, loader support, evidence and
  quantity contracts, and exact-release writer status to agree with the
  compatibility registry. `python tools/test_grieflogger_validators.py`
  rejects boolean/float IDs, non-integer fixture schema versions, and duplicate
  JSON object keys even when a modified fixture has a freshly recomputed digest.
- `python tools/validate_grieflogger_release_fixture.py --check-remote`
  downloads the official Fabric and NeoForge 1.2.10-1.21.1 artifacts, verifies
  SHA-1/SHA-256/SHA-512 and class counts, then checks each action's executable enum-field accesses against the pinned
  class list. The expected matrix is in
  `docs/grieflogger-fixtures/1.2.10-1.21.1.json`.
- Regressions require `INTERACT_BLOCK` to remain an exact-release
  main-hand-attempt mapping, `INTERACT_ENTITY` to remain absent from the exact
  release action catalog with its native behavior labeled as an extension,
  and the Ender action constants to remain enum-only with their stable
  no-writer reason.
- These are source/binary mapping checks; they do not replace the full
  ItemGraph-only loader conformance matrix owned by #31.
- The paired NeoForge and Fabric `EntityInteractionGameTests` also perform an
  actual server-side water-bucket use against a source block. The shared
  `BucketPickupConformanceFixture` requires one durable `BREAK_BLOCK` audit row
  with `minecraft:water` at the source coordinates and verifies that no
  non-projectile quantity observation was created for that test player. This
  mirrors the pinned GriefLogger `MixinBucketItem` behavior without attributing
  the water source or returned bucket as a quantity transfer. It also verifies
  that an empty pickup result writes no row and that a mismatched water source
  with a lava-bucket result records `minecraft:lava`, proving the item content
  is the recorded fluid source for modded pickup results.
- The paired NeoForge and Fabric `EntityInteractionGameTests` also exercise
  projectile capture through the real `Projectile.shootFromRotation` mixin and
  accepted-spawn `ServerLevel.addFreshEntity` hook. The shared
  `ProjectileConformanceFixture` reads ItemGraph's SQLite database read-only and
  requires exactly one durable amount-1 `THROW_ITEM` snowball row and one
  `SHOOT_ITEM` arrow row, each from the mock player's node to `UNKNOWN` with a
  non-null `source_event_id`. Their `THROW_ITEM`/`SHOOT_ITEM` audit projections
  must reuse those event IDs; two `PROJECTILE_SPAWN_ACCEPTED` rows must have
  distinct IDs and no `quantity=` claim. Accepted-spawn action, `subject_id`
  and raw projectile identifier must map to the expected snowball or arrow.
  The fixture compares all prior raw
  quantity rows byte-for-byte and rejects any additional quantity row for the
  test player. This
  exercises the production server hooks and persistence boundary but not a real
  client socket, GriefLogger-present differential replay, or bow-ammunition
  consumption semantics.
- The paired NeoForge and Fabric `EntityInteractionGameTests` also exercise
  container and ground item movement. Each test seeds 2 dirt in the player's
  inventory and 3 cobblestone in a chest, uses server-side `QUICK_MOVE` chest
  menu clicks to deposit the dirt and withdraw the cobblestone, and asserts both
  inventory and chest counts after each transfer. It then removes 4 diamonds
  from the player's inventory, drops them, picks up the same `ItemEntity`, and
  asserts the inventory receives all 4 back. `ItemMovementConformanceFixture`
  opens SQLite read-only and requires exactly four new rows: `ADD_ITEM` (player to container),
  `REMOVE_ITEM` (container to player), `DROP_ITEM` (player to ground), and
  `PICKUP_ITEM` (ground to player). An unfiltered observation query also
  requires these to be the replay player's only four new quantity rows, all
  `ITEMGRAPH_INTERNAL`. The fixture checks item IDs, amounts, canonical
  fingerprints, player ownership, exact container coordinates and dimension,
  session net-delta raw markers and non-negative intervals, distinct drop and
  pickup event identities, and the exact spawned entity UUID and fingerprint
  across the drop/pickup pair. Ground endpoints must stay in the same dimension
  and within one block. The native replay differs by one block in pickup Y
  (Fabric=1, NeoForge=2). The fixtures use loader-specific event hooks:
  NeoForge's patched two-argument `Player.drop(ItemStack, boolean)` fires
  `ItemTossEvent` through `CommonHooks.onPlayerTossEvent`; its three-argument
  overload bypasses that hook. Fabric's accepted-entity capture uses the
  three-argument `ServerPlayer.drop` path. NeoForge floors pickup coordinates
  in its pickup listener; Fabric captures the entity position at `playerTouch`
  return. These capture rules do not prove the cause of the one-block report
  delta: `NodeManager` floors ground endpoints for both loaders, and normalized
  reports omit sub-block coordinates. The fixture-level cause remains
  unverified. A probe using NeoForge's three-argument overload omitted
  `DROP_ITEM`, confirming that it is not a valid substitute for NeoForge's
  toss-event path. The test compares the full prior quantity-row snapshot to
  ensure the replay did not mutate earlier evidence. The mock-player GameTests verify both loader
  persistence paths but do not establish client transport or GriefLogger-present
  differential parity. The other exact-release item writers and full #27
  replay remain outstanding.

## M8 issue #26: exact block/container inspector and immutable supersession

Automated checks currently cover the shared query and both loader adapters:

- `UnifiedEvidenceQueryServiceTest.exactInspectorTimelineMergesSourcesAndPagesWithoutAdjacentPositionBleed` verifies global page order across audit, observation, and transformation tables; duplicate multi-cell targets; exact dimension/position filtering; and container-endpoint selection when the player endpoint is stored elsewhere.
- `InternalObservationServiceTest.blockRemovalLinksEarlierInteractionsWithoutDeletingRawEvidence` verifies native interaction retention, two-cell door supersession, imported GriefLogger row supersession, retry idempotency, reason/evidence IDs in ordinary lookup, and active inspector filtering.
- The same internal observation test uses a 616-code-point imported source key, including non-BMP characters, to prove supersession stores the full key and uses a code-point-safe indexed prefix. It also checks that a case-variant key recorded after a break stays active. `MariaDbDialectIntegrationTest` checks the V19 MySQL/MariaDB columns use `LONGTEXT` for the source key and a fixed 64-character digest for the primary key.
- NeoForge `InspectionListenerTest` and Fabric `FabricNativeAuditEventListenerTest` verify per-player and permission behavior, accepted-query cancellation, queue-rejection gameplay fallback, and shared unified-history dispatch.
- The same loader adapter suites verify right-click parity: off-hand clicks are ignored; a main-hand click on an ordinary block inspects the adjacent clicked-face position; recognized functional blocks and modded `Container` block entities inspect their clicked structure. Queue rejection preserves vanilla behavior. The maintainer skipped visible-client clicks, so client transport and rendered inspector output remain unverified.

On 2026-09-30, the development server started in a fresh temporary directory with
`eula=true`, bound only to `127.0.0.1:25575`, and loaded only ItemGraph 0.3.2,
Minecraft 1.21.1, and NeoForge 21.1.248. Startup reached `Done`; ItemGraph opened
its isolated SQLite database and reported schema version 19. A read-only database
check confirmed both V19 supersession tables and zero audit/supersession rows.
This verifies dedicated-server loading and migration only. It does not satisfy the
player interaction, queue saturation, conservation, or live supersession matrix.

The implementation follows the observed GriefLogger cleanup behavior at the presentation boundary while keeping evidence immutable: GriefLogger removes old interaction rows after an interactable block/door break; ItemGraph records `BLOCK_REMOVED_AT_TARGET` links in its own schema V19 tables and retains the native row, imported projection, and immutable provenance. Source reference: [`RemoveBlockInteractionsEvent`](https://github.com/DAQEM/GriefLogger/blob/d315098b3f37317a5cddfbd75086f4f912f16a83/common/src/main/java/com/daqem/grieflogger/event/block/RemoveBlockInteractionsEvent.java) and [`RemoveDoorInteractionsEvent`](https://github.com/DAQEM/GriefLogger/blob/d315098b3f37317a5cddfbd75086f4f912f16a83/common/src/main/java/com/daqem/grieflogger/event/block/RemoveDoorInteractionsEvent.java).

**Visible-client matrix status:** skipped under the maintainer's instruction at the time (later superseded by authorized local MCPilot testing; see issue #153). No connected-client clicks were run for ordinary/function blocks, single/double chests, doors, empty/missing history, block removal, door removal, repeated clicks, or query-queue saturation. Issue #26 is closed, but this client evidence remains unverified; its closure is not proof that the matrix ran. Automated adapter/query tests and the dedicated-server startup/migration smoke above remain the available evidence. No production or staging instance is involved.

## M8 issue #75: entity interaction outcomes

Automated tests cover these server-side boundaries:

- `EntityInteractionEvidenceTest` verifies consuming results become `INTERACT_ENTITY_COMPLETED`, `FAIL` becomes `INTERACT_ENTITY_DENIED`, the fallback `Entity.interact` `PASS` becomes `INTERACT_ENTITY_UNRESOLVED` because later entity-use steps may still run; the intermediate `ArmorStand.interactAt` `PASS` does not create a second method-result row, missing target UUIDs are omitted, attempt metadata contains only held item ID/count/fingerprint, non-armor targets are rejected by the armor-stand result recorder, and client-side calls do not emit evidence.
- `NativeAuditEventListenerTest` verifies the NeoForge armor-stand specific callback records one normalized attempt, canceled specific and generic callbacks are retained, canceled non-armor specifics are retained, missing target UUIDs are omitted, and the non-canceled generic armor-stand event path does not duplicate the attempt. It also verifies a canceled `AttackEntityEvent` persists one `ATTACK_ENTITY_DENIED` row attributed to `INSPECTION_MODE` when the inspection listener canceled it or to `LOADER_CALLBACK_CANCELED` otherwise, and that an uncanceled attack records nothing.
- `InspectionListenerTest` verifies the NeoForge `AttackEntityEvent` consume path: the attack is canceled and resynced while inspection is enabled or inside the consumed-packet marker window after revocation cleared the mode, and passes through untouched while inspection is off.
- `FabricNativeAuditEventListenerTest` verifies `handleEntityAttack` returns `FAIL`, resyncs the denied entity, and persists one `ATTACK_ENTITY_DENIED` row (`callback=attack_entity`, `reason=INSPECTION_MODE` or `INSPECTION_WINDOW`) under the same enabled-or-marker rule, and `PASS`es without evidence while inspection is off. No aggregate decorator wraps `AttackEntityCallback`, so the listener is the single denial recorder.
- `FabricNativeAuditEventListenerTest` verifies Fabric attempt detail uses the target UUID when available, hand, target type, position, held item metadata, and completion coverage fields. `FabricUseEntityCallbackAuditTest` verifies aggregate callback order and one final non-`PASS` result when an earlier callback short-circuits before ItemGraph or a later callback returns a handled result after ItemGraph returns `PASS`.
- NeoForge `:neoforge:runGameTestServer` and Fabric `:fabric:runGameTest` run equivalent isolated server GameTests with the ItemGraph loader integration enabled. Each creates a mock server player, records the full read-only `ig_observations` row snapshot, sends `ServerboundInteractPacket` instances through `ServerGamePacketListenerImpl.handleInteract` for an unsupported cow and an armor stand, equips diamond boots, then removes them with an empty hand. Each test separately calls inherited `ArmorStand.interact` directly and checks its `PASS` result to exercise the method return hook; that call is not attributed to a packet. Each test then enables inspection for a fourth mock player, sends `ServerboundInteractPacket.createAttackPacket` at the armor stand through the real server packet handler, asserts the stand survives undamaged, and requires exactly one `ATTACK_ENTITY_DENIED` row carrying `reason=INSPECTION_MODE` for that inspector. Each test verifies the resulting armor-stand equipment state, stops and joins the ItemGraph worker to flush pending writes, opens ItemGraph's audit database read-only, and requires one cow attempt plus exactly two armor-stand packet attempts, two handled `interactAt` results, and one unresolved direct `interact` method result, with no duplicate rows. It requires every `ig_observations` row and column to remain identical before and after. The tests assert held-stack details and hand on attempts, `target_support=callback_only` plus `target_support_reason=ENTITY_CLASS_UNSUPPORTED_FOR_RESULT` for cow evidence, and `target_support=armor_stand_method_result` for armor-stand evidence. The shared fixture verifies the same normalized query rows and formatter output in both loader runs. NeoForge test classes and structure data are excluded from both NeoForge jar tasks; Fabric tests use Loom's separate `gametest` source set and test mod. CI runs both server GameTests beside both loader unit suites without packaging distributable mod jars. This validates both local packet-to-callback-to-durable-ledger paths and the direct return-hook boundary; it does not validate a live client's socket transport.
- `InternalObservationServiceTest.entityInteractionOutcomeSurvivesDatabaseRestartWithoutQuantityObservation` submits the denied result through the bounded audit queue, calls `stop()` without starting a worker (covering its synchronous shutdown-flush path), closes and reopens the ItemGraph SQLite database, verifies the immutable row and held fingerprint remain queryable, and asserts that no `ig_observations` quantity row was written. This does not cover worker-thread interrupt/join or a server restart.
- `V20UnverifiedArmorStandInteractionEvidenceTest` upgrades a simulated v19 database, retains raw legacy callbacks with an unresolved disposition, supersedes linked active edges, exposes the retained evidence as unresolved in trace and lookup without allocating it into current flow, keeps `/ig event` explicit, remains idempotent, and leaves `/ig audit` healthy. The MariaDB/MySQL contract seeds equivalent legacy evidence for hosted CI.

**Runtime boundary:** the operator asked to skip visible-client clicks. Both local loader GameTests directly invoke the actual server packet handler with embedded mock players and verify armor-stand equip/unequip attempt and result rows. No real client connection, whole-server restart, or live denied/canceled/repeated interaction sequence was run. Denied/canceled handling, missing target UUID behavior, and restart persistence are covered by cross-loader unit/database tests, not by packet-level GameTests. MariaDB/MySQL integration cases passed in hosted CI; local endpoints remain unconfigured. The exact 1.21.1 GriefLogger release artifact has no entity-interaction writer; the pinned 26.2 source records a successful armor-stand interaction without held-item data. ItemGraph makes no item-transfer or equipment-slot claim from these method results.

## M9 issue #35: shared event taxonomy

`EventTaxonomyTest` checks stable unique IDs per evidence surface, complete
evidence/reliability/endpoint/quantity/actor/privacy/loader/owner fields,
reason-code uniqueness, version shape, and unknown-ID behavior. It also checks
the legacy unified-lookup aliases (including the `interact_block` mapping),
that each shared query choice is implemented or historical-queryable on both
loaders, and that implemented #55 definitions match their writers and planned
#56–#57 definitions do not claim runtime support.
They validate the shared taxonomy contract; they do not prove loader event capture,
database persistence of new event families, or runtime parity. #162 additionally
requires focused fixtures proving result-only craft/smelt rows preserve observed
output metadata, carry the unresolved reason and event ID, and never appear as
trace hops. The consolidated M9 acceptance pass must persist and replay both
`CRAFT_OUTPUT_UNRESOLVED` and `SMELT_OUTPUT_UNRESOLVED` on NeoForge and Fabric,
then assert neither event creates a trace hop. Those checks belong to the child
issue fixtures and the consolidated M9 acceptance pass.

# Issue #33 administrative item capture batch

The concentrated #33 validation batch covers both loader mixin configs and the
shared capture service in one paired GameTest run:

- NeoForge and Fabric live GameTests execute permission-denied `/give`, nested
  `/execute ... give`, nested `/execute as` with an entity different from the
  original player issuer, and `/item ... from block` source-copy commands,
  partial and zero-match `/clear`, invalid-item `/item`,
  `/item replace entity`, changed and unchanged creative inventory slots,
  creative block placement and destruction, accepted negative-slot creative drops, and
  accepted `/give` overflow;
- each live fixture verifies the persisted source and destination node types,
  exact signed quantities, distinct successful/failed outcomes, attempt/effect
  mutation-ID linkage, explicit `staff_private` payloads, and sanitized command
  payloads after the local evidence queues drain;
- `/item replace` snapshots the selected entity equipment slot and stores its
  exact canonical item delta;
- `/item modify` records a component transformation with the exact before/after
  fingerprints, unchanged quantity, and shared attempt mutation ID; repeating
  the same modifier with a positive command result and no new delta is recorded
  as unresolved;
- `/clear` includes crafting-grid slots in its before/after snapshot and records
  the exact signed removal when a crafting slot matches;
- a `/give` target snapshot above the 128-target bound and a failed inventory
  snapshot each produce unresolved outcomes, preserve accepted overflow as exact
  `ADMIN_ITEM_CREATE` ground observations with item IDs, quantities, fingerprints,
  and entity UUIDs; the exact returned `/give` entity is not duplicated as
  `DROP_ITEM`, while same-player equal-stack reentrant drops and unrelated
  players' drops remain ordinary `DROP_ITEM` observations on Fabric. A rejected
  or canceled overflow entity must retain item ID, quantity, fingerprint, and
  entity UUID in `ADMIN_ITEM_COMMAND_UNRESOLVED` evidence for every recipient;
  rejected outputs are kept in a bounded ordered list, and a canceled same-player
  entity that is not identical to the wrapped `/give` return is replayed as
  separate `DROP_CANCELLED` evidence rather than attached to the command;
- replacing three diamonds with four iron ingots by creative packet records a
  three-item removal and four-item creation sharing one mutation ID, with no
  inferred transformation; replacing an occupied slot with `/item replace` uses
  the same separate-delta contract, while `/item modify` alone emits the explicit
  transformation;
- creative inventory evidence records `cause=creative_inventory_packet` and
  `cause_status=undifferentiated`; it does not guess clone versus pick-block;
- `/item replace block` records the exact created quantity at the selected
  container slot, `/item ... from block/entity` records the copied-from endpoint
  and exact source stack without decrementing it, while `/item replace` on a
  non-player entity emits a private unresolved before/after record with that
  entity's UUID and explicit `empty=true` state when the prior slot was empty;
- nested `/execute as` keeps the original issuer in `actor_uuid` and
  `actor_name`, then records a differing effective actor in separate execution
  context fields;
- explicit level-zero permission denial and a nested non-item `/execute run`
  command remain distinct from successful item mutations; the invalid-item
  command retains its attempt and failed outcome without a quantity delta; unit
  coverage checks direct namespaced root recognition and privacy filtering;
- accepted overflow and negative-slot creative drops each produce one
  `UNKNOWN -> GROUND` observation and no duplicate `DROP_ITEM` observation;
- a shared `mutation_event_id` links each attempt, its quantity deltas, and its
  completion outcome; every completion also references the attempt event ID;
- Fabric and NeoForge mixin JSON each names every issue #33 injection class.

The shared fixture verifies that creative block placement is observed on both
loaders and that creative block destruction produces one persisted
`CREATIVE_BLOCK_RESULT` with `confirmed_success` on both loaders. The event
stores `player_inventory_quantity_delta=0`: vanilla creative placement leaves
the held stack unchanged and creative destruction does not drop the block, so
the world mutation is audit evidence and does not create an item-flow quantity
row. Placement results are emitted after the changed block state is confirmed;
Fabric and NeoForge compare bounded before/after states after `BlockItem.place`
returns. NeoForge's cancellable `BlockEvent.EntityPlaceEvent` cannot by itself
establish completion. Both adapters use the same predicate and ignore same-block
state changes such as slab merging; the shared fixture checks this case. Each
placement call keeps its own before-state map, including nested modded calls.
If placement throws after changing a block, that cell is preserved as
`CREATIVE_BLOCK_UNRESOLVED`. Exceptions after the break callback are
`CREATIVE_BLOCK_UNRESOLVED`. Fabric obtains the break result from
`PlayerBlockBreakEvents.AFTER`. NeoForge's `BlockEvent.BreakEvent` is a
pre-mutation callback, so a narrowly scoped `ServerPlayerGameMode.destroyBlock`
wrapper pairs the callback with the vanilla return value. Fabric's test mod
descriptor registers the admin fixture explicitly so CI executes it.

The current capture wrappers preserve vanilla return values and original
exceptions if ItemGraph fails while recording the result. This behavior is
guarded by `finishCurrentSafely` and `failCurrentSafely`; no injected failure
GameTest currently proves the post-mutation capture-failure path. Creative
placement records the placed block observed after the placement callback. The
server-side creative slot packet does not distinguish clone or pick-block from
other slot updates; both loaders therefore record the exact slot delta with
`cause_status=undifferentiated`, without claiming which client action caused it.
This source limitation is explicit in the evidence and does not weaken quantity
capture.

Run the loader test suites and GameTest suites once after the whole #33
implementation batch, then run the full M9 CI matrix after milestone work is
complete. Do not build distributable artifacts unless the mod version is bumped.

## M11 admin-first UX validation (final milestone batch complete)

- `InspectionListenerTest.containerRightClickRoutesToFlowBrowserAndKeepsExactDimensionAndPosition`
  and `FabricNativeAuditEventListenerTest.containerRightClickRoutesToFlowBrowserAndKeepsExactDimensionAndPosition`
  verify that Container block entities take the flow-browser route and preserve their
  clicked position and dimension. The paired `bothDoubleChestHalvesOpenTheCanonicalFlowBrowserTarget`
  tests verify either half resolves to the canonical anchor used by capture. Their
  `rejectedContainerFlowQueryPreservesVanillaContainerInteraction` counterparts verify
  that queue rejection does not silently switch to a block-history query. Existing
  non-container inspection tests continue to cover block-history behavior.
- `ItemGraphCommandsHelpTest.helpListsEveryRegisteredCommandPath` (the registered-path
  assertion in the current suite) checks `lookup near`, `lookup page`, `lookup player`,
  `lookup filters`, and `lookup provenance` help topics. Both loader suites parse the
  short read-only quick-start commands and the shared
  `docs/test-evidence/m9-admin-ux/quick-start-command-corpus.txt` against their registered
  Brigadier trees. The broad corpus is syntax-only test input: parsing does not execute
  commands or verify permissions, stored IDs, capture state, query results, or safety.
- `ItemGraphCommandsHelpTest.lookupOnlyGrantCannotReachSensitiveEventAliasesOrSavedPages`
  attempts direct, coordinate, and filtered queries for sensitive location/lifecycle data
  without `itemgraph.audit`, then checks protected pages retain the audit grant.
  `sensitiveLookupAliasesAndBroadFiltersRetainAuditPermissionAcrossPages` verifies audit
  event privacy comes from the `AUDIT_EVENT` taxonomy surface while unified filters also
  include sensitive observation/transformation surfaces (`THROW_ITEM` is the regression
  case). Fabric runs the same direct/near/filter denial cases through its shared command
  registration. The help tests check the source-prefixed observation-ID route and exact
  lookup, GUI, page, trace, and explain grants.
- Before issue #145 expanded M11, the #142/#143 implementation had a grouped baseline.
  The final milestone-end batch, after all three issues were implemented, ran:
  `./gradlew :neoforge:test :neoforge:runGameTestServer :fabric:test :fabric:runGameTest`.
  It completed successfully. NeoForge unit tests: 518 total, 0 failures, 0 errors, 6 skipped;
  all 6 required NeoForge GameTests passed. Fabric unit tests: 78 total, 0 failures, 0 errors,
  2 skipped; all 7 required Fabric GameTests passed. XML test reports independently confirm
  the unit-test totals and failure/error/skip counts.
- Focused help validation passed after the final help edits:
  `./gradlew :neoforge:test --tests com.itemgraph.command.ItemGraphCommandsHelpTest`.
  The help suite checks the task-first overview, exhaustive command catalog, detailed topics,
  suggestions, and executable examples. `python tools\validate_admin_ux_docs.py` and
  `git diff --check` passed.
- Isolated live-client replay used a fresh NeoForge 1.21.1 development server from the M11
  worktree, bound to loopback port 25575, with ItemGraph and no other mods. The EULA was
  accepted for this temporary test only. Both MCPilot clients were configured with `mute=true`.
  `/ig help` returned question-based task routes, exact first commands, topic-help links,
  permission level 2, the evidence-status caveat, and the Admin Quick Start link.
  `/ig help commands` returned grouped command paths and distinguished documented
  configuration/API surfaces from commands. A separate non-operator received Minecraft's
  unknown-command response for `/ig help`, confirming that the permission-gated root is
  unavailable to that player.
- For inspector routing, the test created a chest at `minecraft:overworld (0,64,0)` and
  populated it with five diamonds using server commands. With `/ig inspect on`, a right-click
  opened `ItemGraph: container #2` rather than the vanilla chest inventory. Its tooltip named
  the exact dimension, position, node, and time window; the item row was labeled
  `[OBSERVED] 5x minecraft:diamond`. The MCPilot `gui snapshot` reply for slot 0 was
  `type=minecraft:diamond`, `count=1`, `displayName=[OBSERVED] 5x minecraft:diamond`;
  the displayed item is a one-count menu token carrying the five-item observed label. Selecting
  it opened `Observation #1`. The screenshots show the location/window tooltip and selection
  screen; the slot label is preserved here from the live MCPilot response because it is not
  legible in the screenshots. This confirms click routing, read-only browser, location
  disclosure, and selection path; the command-created fixture does not validate ordinary
  player-transfer attribution or completeness.
- Screenshots: [task-first help overview](test-evidence/m11-admin-first-ux/task-first-help-overview.png),
  [container flow browser](test-evidence/m11-admin-first-ux/container-inspection.png), and
  [selected observation](test-evidence/m11-admin-first-ux/container-flow-selection.png). The
  catalog chat capture is [here](test-evidence/m11-admin-first-ux/command-catalog-chat.png).
  Full chat history and GUI slot snapshots were also checked through MCPilot.
- The user explicitly authorized this connected-client replay; the earlier decision to skip
  live clicks for #26 does not apply. No production server, distributable mod JAR, version bump,
  or publication was involved. Independent adversarial review caught a furnace/container route
  mismatch in the feature map; the guide now routes furnaces to the flow browser, and the docs
  validator checks the two routes in separate table rows. The reviewer rechecked the correction
  and found no remaining P1/P2 issue. PR checks on the final pushed head remain required before
  merge.
- The first CI run on the M11 PR failed one pre-existing NeoForge test:
  `QueryDispatcherTest.testDispatchDataDropsInlineCallbackWhenServerExecutorRunsOffThread`.
  Its query returned immediately, allowing the future to complete before `dispatchData`
  registered its completion handler; the inline executor then ran on the test/server thread,
  a valid synchronous path that the test incorrectly rejected. The test now blocks the query
  on a latch until `dispatchData` returns, then releases it in `finally`, making the intended
  off-thread inline-executor case deterministic. The focused test passed, and the complete
  NeoForge/Fabric unit and GameTest batch passed again after this test-only correction. No
  production code changed for this CI fix; a new CI run on the corrected commit is pending.

## M8 issues #138 and #146: structured chat and scannable flow rows

- `QueryDispatcherTest.structuredChatHoverAddsBoundedSafeFieldsWithoutChangingVisibleFormatterText`
  and `FabricItemGraphPageDispatchTest.fabricChatBoundaryPreservesVisibleQueryLineAndUsesStructuredSafeHoverFields`
  cover unchanged visible `QueryFormatter` output, typed hover fields, UTC time, canonical fingerprint hash,
  field bounds, and omission of NBT/component payloads on both loaders.
- `QueryDispatcherTest.resultLocationTokenIsPlayerScopedOneUseAndRechecksOriginPermission`
  covers cross-player replay rejection, permission revocation at click time, and one-use teleport action.
  `locationActionRejectsMissingDimensionAndNonFiniteCoordinates` covers invalid dimension and non-finite
  target rejection, while click handling rejects dimensions not loaded by the server.
- `FlowBrowserMenuTest.pageCompanionLabelsObservedInferredAndUnresolvedRowsWithoutExposingRawMetadata`
  and `pageCompanionKeepsAmbiguousTransformationAndUnresolvedStatesDistinct` cover observed, inferred,
  ambiguous source-group, recorded transformation type, missing fingerprint, unresolved target/empty page,
  UTC labels, and preservation of resolver candidate ten on its own nine-row page.
- The M8 milestone-end loader batch and both loader GameTest suites passed on 2026-10-05; see
  “M8 milestone batch, 2026-10-05” above. The earlier M11 connected-client replay documented
  above covers the older menu path, not this new chat companion. A refreshed 2026-10-05
  connected-client capture for #146 is recorded below; #146 closed on
  2026-10-05 after PR CI and review. The operator's earlier decision to skip
  live clicks for #26 was later superseded by authorized local MCPilot testing
  (see #153).
## M8 issue #140: contents of player-broken containers

Both loader GameTest suites run `ContainerBreakConformanceFixture` through the
real `ServerPlayerGameMode.destroyBlock` path. It breaks an empty single chest, a
separate single chest with exactly one five-item stack, a populated single chest
with all 27 slots occupied (including component variants), and one half of a
double chest with different contents in each half. It also cancels a real break
through each loader's cancellation hook. Read-only database assertions require
one completed parent per successful break, one unresolved drop-link row only for
each nonempty chest snapshot (a shulker box has its own test above), one
`REMOVE_ITEM` row per non-empty slot, exact slot/count/fingerprint provenance,
the broken container as source, `UNKNOWN` as destination, and a stable
`break_event_id` link to the matching standard `BREAK_BLOCK` row. The double-
chest assertion verifies that breaking one half does not count the surviving
half's contents. A successful container break with no authoritative actor must
persist one `CONTAINER_BREAK_UNRESOLVED` row with null player columns, stable
`CONTAINER_BREAK_ACTOR_UNAVAILABLE` reason, and `actor_status=UNKNOWN`. Its
redacted report case carries only a hashed evidence reference, relative fixture
position, stable reason, and UNKNOWN actor status; it has no player alias or
parent link. The redacted conformance report proves four player-attributed break
cases, one actor-unavailable unresolved case, three nonempty drop-link outcomes,
29 slot rows, and conservation of 386 source items.
Empty-container assertions reject a drop-link reason in the completion payload and
a separate `CONTAINER_BREAK_UNRESOLVED` row. Taxonomy and formatter tests require the
unresolved event actor to be `UNKNOWN` and display `(actor unavailable)` when both
player ID and name are absent; a present player name remains visible.
The same live-server fixture breaks an ordinary sign block entity and asserts
that it creates no container-break audit event or item-content observation; the
canceled chest also creates no contents event.

`InternalObservationServiceTest` verifies that an audit-queue capacity failure
rejects the related parent and item rows as one batch, and injects a second-slot
write failure to prove the completion summary and first slot row roll back in the
same transaction. `PendingEvidenceSpoolTest` round-trips nested related slot rows
as one retry unit. `DESTROYED_CONTAINER` maps to `CONTAINER -> UNKNOWN` without
creating a player item endpoint. Producer retries use stable parent, break, and
per-slot event IDs; persisted queue retries retain the same immutable record and
are covered by idempotency tests.

The adapters deliberately do not link the container snapshot to emitted ground
entities: the available 1.21.1 callbacks do not establish per-stack identity.
For a nonempty snapshot the parent row records `drop_link_status=UNRESOLVED`, and a
linked unresolved audit row records the stable reason code. An empty snapshot has no
item-drop relation and records neither field nor unresolved drop-link row.
Fabric obtains the successful-result boundary from `PlayerBlockBreakEvents.AFTER` and
completes the record when `destroyBlock` returns;
NeoForge uses the narrow `ServerPlayerGameMode.destroyBlock` wrapper because its
`BlockEvent.BreakEvent` runs before mutation. The complete M8 loader and GameTest
batch passed on 2026-10-05; see the milestone batch above. No GriefLogger jar or
database was loaded. PR CI remains required for issue acceptance; distributable jar
tasks remain excluded until an explicit mod-version bump.

## M12 admin-first UX batch — 2026-10-05

The focused command-help suite passed after the five-message root overview and
`/ig help guide` topic were finalized:

```powershell
.\gradlew.bat :neoforge:test --tests com.itemgraph.command.ItemGraphCommandsHelpTest
```

The end-of-milestone cross-loader batch then passed with 632 reported tests, zero
failures/errors, and 8 skipped tests (NeoForge: 546 tests, 0 failures/errors, 6
skipped; Fabric: 86 tests, 0 failures/errors, 2 skipped):

```powershell
.\gradlew.bat :neoforge:test :fabric:test --no-daemon --max-workers=1 --rerun-tasks
```

Fabric reported all 8 required GameTests passed; the NeoForge GameTest task also
completed successfully. `python tools/validate_admin_ux_docs.py` and
`git diff --check` passed. Independent UX review corrected an overbroad CurseForge
claim about per-topic permission details; the README and local listing now direct
admins to `/ig help permissions` for the complete node matrix.

The connected-client check used MC Pilot client `itemgraph-qa-1.21.1-neoforge`
against a fresh temporary NeoForge 21.1.248 / Minecraft 1.21.1 dev server on
`127.0.0.1:25575`, with ItemGraph 0.3.2 as the only gameplay mod and native
GriefLogger integration disabled. Bare `/ig` rendered all five overview messages
at once in open chat. MC Pilot reported a 427×240 logical viewport at device scale
factor 2 (854×480 effective). Screenshot: [help overview in open chat](test-evidence/m12-admin-first-ux/help-overview-open-chat.png).
The QA client had every Minecraft sound category, including music, at `0.0` and
its MC Pilot `mute` flag enabled. The isolated server, world, and database were
under the temporary QA directory; the loopback server was stopped after capture
and the client disconnected. No production service, GriefLogger jar/database,
external listing, version bump, or distributable ItemGraph jar was used.

This proves #149's root-help layout and the M12 documentation/help contracts. A
separate connected-client capture for #146 is recorded below. The explicit skip
of #26 live clicks is unchanged. M12 issue acceptance and merge remain tied to
PR review/merge and the unresolved M8 evidence above.

## M8 issue #146: flow-browser numbered companion replay — 2026-10-05

The fresh temporary NeoForge 21.1.248 / Minecraft 1.21.1 server ran ItemGraph
0.3.2 as its only gameplay mod on `127.0.0.1:25575`; GriefLogger integration was
disabled. MC Pilot client `itemgraph-qa-1.21.1-neoforge` used the existing muted
profile. In the disposable world, `/give @s minecraft:diamond 3` and a second
`/give @s minecraft:diamond 2` produced two `ADMIN_ITEM_CREATE` observations.
Two drops produced `DROP_ITEM` observations for the same canonical diamond
fingerprint. `/ig gui item "id:1"` opened `ItemGraph: item #1` with four matching
rows. Its numbered companion showed `OBSERVED`, safe `minecraft:diamond`
identity, each `ADMIN_ITEM_CREATE` or `DROP_ITEM` kind, and UTC time.

Evidence is paired: [menu page with four matching rows](test-evidence/m8-flow-browser/page-1-menu.png)
and [the page's four numbered chat companion lines](test-evidence/m8-flow-browser/page-1-companion.png).
The MC Pilot viewport was 427×240 logical pixels at device scale factor 2
(854×480 effective, default GUI scale). Selecting slot 1 opened `Observation #1`;
MC Pilot's post-resynchronization state showed the row slot and cursor empty. The
checked-in detail screenshot proves the detail page opened; it does not show the
transient cursor state. No raw component payload, unrelated player, or remote
inventory was present in the companion. The no-client-mod vanilla menu remained
read-only after the click.

This supplements `FlowBrowserMenuTest`'s cross-loader observed, inferred,
ambiguous-source-group, transformation, missing-fingerprint, unresolved-state,
page-boundary, and item-movement rejection assertions. The isolated server,
world, and database were in the temporary QA directory; the server was stopped
after capture and the client disconnected. No production server or GriefLogger jar/database was used. #146 closed
on 2026-10-05 after PR CI and review of the attached screenshots.

