# Query Model

**Audience:** moderators and server admins. This is the command reference; for
task-first recipes start with the [admin quick start](ADMIN_QUICK_START.md).

## Goals

The ItemGraph query interface should let moderators answer:

- Where did this item type move?
- What happened to this named item?
- What item flow involved this player?
- What happened around this container?
- Why does ItemGraph think two observations are connected?

The interface must be useful without dumping thousands of events into chat.

## How to read this document

- [Implemented surface](#implemented-surface-phases-610) is the exact command
  grammar accepted today — nothing outside it parses.
- [Arguments](#arguments) defines each placeholder once.
- [Query design notes](#query-design-notes) documents per-command behavior;
  entries explicitly labelled **Implemented** are live, and filters shown
  without that label are design ideas.
- [Time filters](#time-filters), [item matching modes](#item-matching-modes),
  and [result representation](#result-representation) each list what is and is
  not implemented — the "not implemented" lists are boundaries, not plans.

A first incident usually follows this shape:

```text
/ig status                                   # confirm capture is active
/ig trace item "minecraft:netherite_helmet" 20 1440   # follow one item type
/ig event 8812                               # open one observation's detail
/ig explain 9931                             # open one inferred edge's reasons
```

An empty result only means no stored row matched — check capture start time,
event support, dimension, time range, and permissions before treating it as
evidence that nothing happened. The `event`/`explain` arguments are the
`observation#`/`edge#` IDs printed inside the query output.

## Command root

```text
/itemgraph
```

Alias:

```text
/ig
```

## Implemented surface (Phases 6–10)

Everything below this heading and above "Not yet implemented" is live.

```text
/ig help [topic]
/ig status
/ig audit
/ig ingest now
/ig ingest history
/ig event   <observationId>
/ig explain <edgeId>
/ig trace item <query> [limit] [sinceMinutes]
/ig trace item-filtered <query> <metadata/time filters> (needs itemgraph.metadata)
/ig trace player <playerName> [limit] [sinceMinutes]
/ig trace container <x> <y> <z> [limit] [sinceMinutes]
/ig gui item <query> [sinceMinutes]
/ig gui item-filtered <query> <metadata/time filters> (needs itemgraph.metadata)
/ig gui player <playerName> [sinceMinutes]
/ig gui container <dimension> <x> <y> <z> [sinceMinutes]
/ig inspect [on|off|status]
/ig lookup <eventType> [limit] [sinceMinutes]
/ig lookup near <dimension> <x> <y> <z> <radius> <eventType> [limit] [sinceMinutes]
/ig lookup player <playerName> <eventType> [limit] [sinceMinutes]
/ig lookup page <page> <eventType> [limit] [sinceMinutes]
/ig lookup action.<value> [user.<value>] [include.<value>] [exclude.<value>] [time.<value>] radius.<value>
/ig lookup filters <name.value> ... (maximum 12 filters)
/ig near [blocks]                            # same as /ig lookup filters radius.<blocks>; default query.near_radius (5)
/ig lookup provenance <sourceSha256> <table> <sourceKey> [limit]
/ig page <page> [session]
/ig config [get|set|reset|add|remove|history]  # settings; see CONFIGURATION.md
```

`/itemgraph` is the full root; `/ig` is a redirect to the same node, so every form works
under either name. Bare `/itemgraph` and bare `/ig` show a short task-first command
overview. `/ig help commands` is a compact task hub pointing to detailed topics, and
`/ig help <topic>` shows exact routes and one detailed topic; an unknown topic fails with up to five
closest topic suggestions and a pointer to `/ig help commands`. The root requires `itemgraph.command`; each command checks its named leaf permission
and, for protected evidence, `itemgraph.audit` as listed in
`docs/SECURITY_AND_PERMISSIONS.md`. When a permission provider has no explicit decision,
ItemGraph falls back to vanilla permission level 2. An explicit provider denial blocks
the command even for an operator.

### Arguments

| Argument | Type | Default | Notes |
| --- | --- | --- | --- |
| `topic` | string | overview | one live help topic; use `/ig help commands` to choose a task family, then `/ig help <topic>` for exact paths and syntax |
| `observationId` | long ≥ 1 | — | `ig_observations.id` |
| `edgeId` | long ≥ 1 | — | `ig_inferred_edges.id` |
| `query` | string | — | registry ID, custom-name text, numeric fingerprint candidate, or quoted `"id:<fingerprintId>"`; suggests registered item IDs |
| `playerName` | string | — | exact stored player label; suggests online players but does not imply a stored observation exists |
| `fingerprintId` | long ≥ 1 | — | `ig_item_fingerprints.id`; reached through `"id:<fingerprintId>"` or a candidate list |
| `limit` | int ≥ 1 | 20 | hops returned; **capped at 100** |
| `sinceMinutes` | long ≥ 1 | unbounded | window is `[now - sinceMinutes, now]`, inclusive; GUI keeps the resolved window constant across pages |
| `dimension` | resource location | — | required for `/ig gui container`; matches `ig_nodes.level_id` exactly; suggests loaded levels |
| `x`, `y`, `z` | int | — | block coordinates for `/ig trace container` and `/ig gui container` |
| `filter` | `name.value` token | — | `/ig lookup filters` accepts action, user, include, exclude, relative or absolute time, state, item metadata, and required radius; at most 12 tokens. Item metadata predicates require permission level 4. |

Absolute time tokens use UTC ISO-8601 instants with exactly three fractional digits:
`after.2026-10-02T12:34:56.789Z`, `before.2026-10-02T12:34:56.789Z`, or
`between.2026-10-02T12:34:56.789Z,2026-10-03T00:00:00.000Z`. `after` and `before` may
be combined; `between` cannot be combined with either. Boundaries are strict for `after`
and `before`, inclusive for `between`, and query rows store integer epoch milliseconds.

Exact metadata tokens are `item.<registry_id>`, `fingerprint.<sha256>`,
`name."<text>"`, `damage.<integer>`, `trim.<material_id>/<pattern_id>`,
`enchantment.<registry_id>[:level]`, `lore."<text>"`, and
`component.<registry_id>=<canonical JSON>`. Component values use persistent-codec JSON,
canonicalized by sorting object keys while preserving array order. `name` compares the
plain-text projection derived from the decoded `minecraft:custom_name` component. ItemGraph
does not infer component values from arbitrary display text or historical GriefLogger
payloads. A fingerprint whose
component index is missing or incomplete remains a visibly unresolved candidate. Imported
GriefLogger/audit rows without a fingerprint link cannot satisfy a rich metadata predicate.

`limit` has no upper bound in the command grammar on purpose. An over-large request is
**capped, not rejected**: an admin chasing an incident gets the first page of real output
plus an explicit "capped from N" and "Only the newest N steps are shown" marker, rather than a usage message
and no data. The cap lives in `QueryLimits.clampLimit`, applied before the value reaches
SQL.

`sinceMinutes` is relative rather than an absolute epoch value because a human cannot
sanity-check a 13-digit number they typed by hand — an off-by-1000 typo would silently
return an empty result that reads like a real negative finding. Relative minutes fail
visibly. It is resolved against wall-clock "now" on the server thread, so the window shown
in the output is the moment the command was run.

Omitting `sinceMinutes` gives an all-time trace. That is still a bounded query: for a
single fingerprint the row count is already hard-capped by the limit. The time filter
narrows a noisy fingerprint; it is not what makes the query safe.

### In-game help and completion

`/ig help commands` routes users to detailed topic help; the feature map in
[`ADMIN_QUICK_START.md`](ADMIN_QUICK_START.md) enumerates shipped command and feature
surfaces. Bare `/ig` is deliberately task-first. Topic help states syntax, level-2
permission, defaults, asynchronous/read-only behavior,
observed-versus-inferred semantics, and at least one valid example. Brigadier suggestions
cover command literals, live help topics, online player names for player arguments,
registered item IDs for item queries, and loaded dimension IDs for `/ig gui container`.
The test suite cross-checks the registered command tree against `CommandHelp`, so adding a
command without help fails `ItemGraphCommandsHelpTest`.

New operators can follow the [admin quick start](ADMIN_QUICK_START.md) for task-based
recipes, feature status, safe first-use steps, and plain-language evidence definitions.

### Execution model

`/ig event`, `/ig explain`, `/ig trace`, `/ig audit`, `/ig lookup`, and the database-backed portion of
`/ig status` run SQL and formatting off the server thread on a dedicated `ItemGraph-Query-Worker`, then marshal the finished lines back onto the server thread with
`source.getServer().execute(Runnable)` before calling `sendSuccess`/`sendFailure`. Each
query reads through its own short-lived read-only connection rather than the ingestion
worker's writer connection. The shared worker accepts at most 64 waiting queries; excess
requests receive an explicit queue-full failure. Full rationale and prior art:
"Query execution: off-thread, reported back on-thread" in `docs/ARCHITECTURE.md`.

A player command returns success as soon as the query is *accepted* and tells the player so;
the answer arrives a tick or two later. Entity-less commands dispatched on the server
thread, including vanilla RCON, receive an acceptance message and write completed results
to the server log because the RCON response buffer is returned with the command. Entity-less
off-thread callers can receive results synchronously within the five-second buffer timeout.
Player queries have a five-second SQLite cancellation deadline measured from dispatch: when
the deadline fires mid-execution the failure says the query timed out, and when it fires
before the query body begins — while queued or still opening its connection — the failure
says it waited too long in the queue — never the raw JDBC cancellation text. The progress handler interrupts a
selective scan so the single query worker cannot be monopolized by one lookup. If the
originating permission is revoked before delivery, the completed result is replaced by an
explicit permission-revoked failure on every async path. Bounded incident export and verification jobs use a
separate two-minute deadline, with explicit owner/operator cancellation and
server-shutdown paths.

`/ig inspect` changes only per-player volatile state and returns immediately. A left-click
uses the bounded query worker for an exact-position audit-history page. Right-clicking a
block entity implementing `Container` opens the vanilla flow browser and queries the
container item-flow timeline. Either half of a valid double chest resolves to the same
canonical anchor used by container capture. Other right-clicks open the audit-history view:
supported functional blocks select the clicked block, and ordinary blocks select the
adjacent block on the clicked face. A query rejected for a missing grant consumes the
click — except container right-clicks, which preserve vanilla interaction — while a
transient rejection does not consume the click.
The inspector excludes rows with a schema V19 supersession link, while ordinary lookup
shows those immutable rows with the replacement break ID and reason.

### Unified filtered lookup

In chat, a lookup that names neither an action nor a user leaves out `CHAT_MESSAGE`,
`COMMAND_ATTEMPT`, and `COMMAND_EXECUTED`, and its header says so. Otherwise the lookup
commands would push the events at that spot off the first page. Exports never leave them out.

`/ig lookup filters` resolves the radius around the issuing player's current
dimension and position (when none is typed: 10 blocks, or 1,024 with a user filter), then dispatches one read-only query on the bounded query worker.
`UnifiedEvidenceQueryService` reads `ig_audit_events`, `ig_observations`, and
`ig_item_transformations` with parameterized predicates, fetching at most
`offset + limit` rows from each source. It merges rows by timestamp descending with a
stable source/evidence-id tie-breaker before applying the global page offset. The action
and state filters are OR within their comma-separated values; action, user, include/exclude,
time, state, and radius filters are ANDed. State predicates run inside each source query
before its bounded row limit. A user value matches either stored name or UUID. Imported rows
retain `source_type=GRIEFLOGGER`, and output keeps the original action and prefixed
`audit#`, `observation#`, or `transformation#` evidence reference. Radius checks require
non-null coordinates and use the documented cubic bounds. No GriefLogger database is
opened or modified by this path.

### Vanilla flow browser

```text
/ig gui item <query> [sinceMinutes]
/ig gui player <playerName> [sinceMinutes]
/ig gui container <dimension> <x> <y> <z> [sinceMinutes]
```

These player-only GUI-permission commands open a vanilla `MenuType.GENERIC_9x6`
through `SimpleMenuProvider`; there is no custom `MenuType`, client screen, packet, or
ItemGraph item. Each timeline page contains at most nine entries; the sixth row is reserved
for navigation and detail pagination. Since vanilla chest menus show item labels only when
hovered, opening a page also sends a numbered chat companion with one concise description
per row. The row number is the one-based menu slot, so admins can scan meaning without
hovering and use the matching slot to open details. Icons and hover text add detail but are
not the only row labels. The detail view shows one paper icon per field; hover an icon to read
its full text, use the labeled page controls for additional fields, and select Back to return.
Item queries use the same fingerprint resolver as `/ig trace item`, player
queries use the same player-node lookup as `/ig trace player`, and container queries match
the explicit dimension and coordinates through the same container-node lookup as the trace
service. Ambiguous item, player-node, or container-node matches open a candidate-selection
view rather than choosing a target silently. Candidate lists are capped at 10 matches and
paginate separately from nine-entry timeline pages. A
resolved target with no rows shows an explicit empty state.

Each numbered companion row names its evidence class and shortened safe item identity (or an
unavailable fallback): `OBSERVED` or `INFERRED conf=X.XXXX`. Candidate pages are marked
`AMBIGUOUS`; missing targets or empty histories are marked `UNRESOLVED`. The menu slot hover
contains amount, event kind, exact UTC time, endpoints, evidence ID, and detail text.
No raw NBT or component payload is shown. Selecting
an observation opens its raw event detail; selecting a transformation opens its stored
transformation detail; selecting an inferred edge opens `/ig explain`-equivalent detail with
the stored explanation and evidence IDs. Session intervals, UNKNOWN endpoints,
and source-group ambiguity are preserved. Navigation, selection, and close are the only
accepted menu actions: server-side handling rejects pickup, placement, shift-click, drag,
throw, swap, clone, and pickup-all paths. `itemgraph.command`, `itemgraph.gui`, and
`itemgraph.audit` are rechecked for menu validity and each action; an unset node falls
back to vanilla permission level 2, while an explicit provider denial blocks access.

Pages use keyset pagination, not offsets. The stable total-order cursor is
`(timestamp_ms, provenance kind, row id, source kind)`; each database source fetches at most
10 rows for a nine-entry page, merges them by the same ordering, and keeps the `QueryWindow`
resolved when the GUI was opened. This prevents ties at page boundaries from skipping or
repeating observations, edges, or transformations. Next pages query after the last entry;
previous pages query before the first entry in reverse order and reverse the bounded result for
display, so navigation does not retain an unbounded list of prior cursors or use offsets. The
SQL and formatting use the existing `QueryDispatcher` read-only worker; menu creation and state changes happen on the server
thread. The vanilla menu path follows the NeoForge 1.21.1 [`ChestMenu`](https://lexxie.dev/neoforge/1.21.1/net/minecraft/world/inventory/ChestMenu.html), [`SimpleMenuProvider`](https://lexxie.dev/neoforge/1.21.1/net/minecraft/world/SimpleMenuProvider.html), and [`AbstractContainerMenu`](https://lexxie.dev/neoforge/1.21.1/net/minecraft/world/inventory/AbstractContainerMenu.html) APIs. The cursor follows keyset-pagination guidance to include all tie-breakers from the stable order in the cursor predicate ([GitLab keyset pagination](https://docs.gitlab.com/development/database/keyset_pagination/)). Each page uses a new read-only connection rather than a long-lived SQLite snapshot; ingestion or correlation can change later pages while the GUI is open. Keyset correctness is guaranteed across page boundaries for an unchanged result set, not as a multi-page snapshot. Reopen the GUI to refresh the timeline.

### Structured chat details and location actions

The console and the log always print the full `QueryFormatter` lines. In player chat,
`/ig trace` and history lookups show one `ChatSummary` line per row instead; the full line
moves into the hover, and a click runs `/ig event <id>` or `/ig explain <id>` for that row.
Every row that is not `OBSERVED` names its class in the short line, inferred rows with their
confidence. `/ig event` and `/ig explain` keep their full lines. Player chat rows may carry a bounded hover payload with
evidence class, safe item identity, canonical fingerprint hash when present, event kind,
exact UTC timestamp, and recorded endpoints. Raw NBT and component serialization are never
included. Console output stays plain text. Recorded spatial endpoints may add a `Go to:`
link that works only for the requesting player through a short-lived, one-use token; the
token stores the exact permission nodes for the originating query and checks them again on
click. The link's hover discloses that it teleports only the clicker. At most eight links
are rendered; when more distinct locations were recorded a closing line reports how many
were not shown. The target dimension must currently be loaded, and all target coordinates
must be finite.

**Chat density is a deliberate trade-off (recorded limit).** Each result row is its own
chat message, so a `limit=100` lookup produces ~101 short lines plus one line of up to eight
`Go to:` links and the `[Previous]/[Next]` action row. Per-row hovers carry evidence
identity and must not be stripped to save lines. If flooding
becomes a complaint, the designated remedy is a summary mode (count + top N + a
"page for more" prompt), not thinner rows.

`/ig page` continues a live in-player lookup session and therefore requires a player
entity — it fails with `page.player_required` for console or RCON sources. Saved-session
continuation is the only player-gated paging path: console/RCON can still fetch a page
directly via `/ig lookup page <page> <eventType>` (rows go to the server log) or re-run
the originating query with a tighter `limit` or narrower filters.

### Not-found handling

A missing id is reported as a command **failure** with a plain message
(`There is no recorded observation #42. Trace and lookup results show the numbers.`), never an empty success and never a
stack trace. For `/ig trace item` this matters most: an unknown fingerprint id and a real
item with no recorded movement are different findings, and conflating them would let a
typo read as "nothing ever happened to it".

## Query design notes

The entries below mix current behavior with follow-up design intent. Explicit status labels
are authoritative; the implemented surface above documents the current command contract.

### Trace an item

**Implemented.** `/ig trace item <query> [limit] [sinceMinutes]` and `/ig gui item <query>
[sinceMinutes]` resolve numeric fingerprint IDs, item registry IDs, and custom names through
`TraceQueryService.resolveFingerprints`. A string matching multiple fingerprints is not
chosen arbitrarily: chat trace output lists candidates, while the GUI opens a candidate
selection menu. String matching is exact-or-substring and returns at most 10 candidates.

`/ig trace item-filtered` adds exact metadata and time predicates, applying them before the
candidate cap. `/ig gui item-filtered` applies the same metadata and time predicates before opening
the candidate or timeline view. Both require `itemgraph.metadata`. A possible candidate with
an incomplete component index is labeled `COMPONENT_FILTER_UNRESOLVED`; it is not a confirmed
metadata match.

```text
/ig trace item "minecraft:iron_chestplate"
/ig gui item "minecraft:iron_chestplate"
```

Filtered metadata example:

```text
/ig trace item-filtered minecraft:iron_chestplate name."Old Reliable" after.2026-10-02T12:34:56.789Z
/ig gui item-filtered diamond_sword damage.4 enchantment.minecraft:sharpness:5 after.2026-10-02T12:34:56.789Z
```

Absolute timestamps require UTC and exactly three fractional digits. `after` and `before`
are exclusive; `between` is inclusive and takes comma-separated start and end timestamps.
Relative `time` cannot be combined with absolute bounds. Metadata filters require
`itemgraph.metadata`.

### Trace a player

**Implemented.** `/ig trace player <playerName> [limit] [sinceMinutes]` lists observed and
inferred movements for an exact stored player-label match; it does not substitute a
substring match such as `Alex2` for `Alex`. If several stored player nodes share that exact
label, chat lists the candidates and the GUI lets the moderator choose. `/ig gui player
<playerName> [sinceMinutes]` uses that same resolver in the read-only browser.

### Inspect a container

**Implemented.** Use `/ig trace container <x> <y> <z>` for chat output, `/ig gui container
<dimension> <x> <y> <z> [sinceMinutes]` for an explicit GUI lookup, or `/ig inspect` for
in-world selection. `/ig inspect` toggles the caller's mode; `/ig inspect on`, `/ig inspect
off`, and `/ig inspect status` are deterministic forms.

While active, a server-side right-click on a block whose block entity implements `Container`
opens that exact dimension/position in the read-only browser. After the browser query is
accepted, the normal container screen and held-item use path do not run. Left-clicking any
block continues to open that block's exact-position paginated audit-history view in chat.
Right-clicking a non-container block opens block history too: supported functional blocks
select the clicked block; ordinary blocks select the block on the clicked face. When an
inspection request is not accepted, the outcome depends on the cause and the target: a
missing downstream grant (`itemgraph.audit` for block history, `itemgraph.gui` for
containers) is a stable denial that is already reported in chat, so the click is consumed
and cannot break blocks or toggle functional blocks — except container
right-clicks, which always fall through so a denied flow request still opens the chest
normally. Transient rejections (a full query queue or an unavailable database) preserve
vanilla interaction for every target. If `itemgraph.command.inspect` itself is revoked
while the mode is on, the click that detects it disables inspection, tells the player the
permission was revoked, and is consumed. Consumption covers the whole click: the off-hand
`useItemOn` and the item-use twin packet are consumed while the mode is on or within five
ticks of a consumed click, so held or off-hand items are never used on the inspected
scene. Entity right-clicks are consumed the same way and recorded as denied
`INTERACT_ENTITY_DENIED` evidence, so armor-stand equipping, shearing, milking,
and name tags cannot mutate the scene either. Entity left-clicks (attacks) are
likewise consumed and recorded as `ATTACK_ENTITY_DENIED` evidence, so a
predicted hit cannot damage or pop the inspected entity. The mode is per player UUID, requires
`itemgraph.command` and `itemgraph.command.inspect` on command and click, and clears on
logout and server stop. An unset node falls back to vanilla permission level 2; an explicit
provider denial blocks access. Opening ItemGraph's menu is not recorded as a
container-transfer observation.

### View an observation

**Implemented.**

```text
/ig event 8812
```

Shows one raw source row: source and source event id, action and amount, item fingerprint,
endpoints, correlation state, and any derived source-group metadata. A confirmed source group
identifies the canonical capacity row and corroborating aliases; an ambiguous group states
that no independent quantity capacity was allocated. Interval rows show `timestamp_ms` to
`timestamp_end_ms` and their capture scope. Labelled `[OBSERVED]`; nothing on this view is
scored or reconstructed.

### Explain an inferred edge

**Implemented.**

```text
/ig explain 9931
```

Shows:

- source node
- destination node
- item
- quantity
- confidence label (`[INFERRED conf=0.9025]`, and again as a `confidence:` field)
- the stored scoring narrative, read from the row, never recomputed
- every observation cited through `ig_edge_evidence`, each labelled `[OBSERVED]`, each
  rendered in the same shape `/ig event` uses and cross-referenced as `/ig event <id>`

Competing candidates are named inside the stored explanation string written by the
correlation engine (for example `2 admissible pickups`). Confirmed cross-source group
members are listed as evidence so both source row IDs remain auditable. An edge superseded
by source-equivalence repair is labelled `[SUPERSEDED INFERENCE]`, excluded from current
traces and capacity, and remains addressable by `/ig explain <edgeId>`.

### Operational status

**Implemented.**

```text
/ig status
```

Reports the mod version, optional GriefLogger reachability, database connection/schema/path,
correlation window and last-pass counts, ingestion running state, total observation count,
both source checkpoints, last-cycle counts, active/superseded edge counts, internal queue
size/enqueued/persisted/dropped counts, capability queue-rejection count, transformations,
and ItemEntity tracking counters. Database counts/checkpoints run through `QueryDispatcher` off the server
thread. `/ig ingest now` queues one bounded manual ingest-and-correlate cycle on the existing
background worker and returns immediately; `/ig status` reports its result when available.

## Time filters

Support:

- `since` — implemented as positional `sinceMinutes` on `/ig trace item`, `/ig trace player`, `/ig trace container`, and all `/ig gui` commands
- `time.<n><unit>` — relative window in `/ig lookup` filters
- `after`, `before`, and `between` — absolute UTC windows in the filters of `/ig lookup`,
  `/ig trace item-filtered`, `/ig gui item-filtered`, and `/ig export`

Avoid unbounded searches by default.

A trace without an explicit time filter is currently unbounded *in time* but still bounded
*in rows* by the hard limit cap, which is what keeps it a safe query. A server-configured
default window is not implemented; `QueryWindow.unbounded()` is used instead. Point
observations are selected by their timestamp; session observations are selected when their
`timestamp_ms`–`timestamp_end_ms` interval overlaps the requested window. Inferred edges also
use overlap (`time_end >= since AND time_start <= until`), because an edge whose drop predates
the window but whose pickup falls inside it really did happen during the window, and excluding
it would leave a visible gap in the reconstructed path. Session rows display their interval
and state that order inside it is unknown.

## Item matching modes

Implemented item lookup accepts:

- the quoted `"id:<numericId>"` form for an unambiguous exact `ig_item_fingerprints.id` lookup;
- a bare numeric query, which includes an ID candidate and any text matches;
- an exact or substring match against the item registry ID, such as `minecraft:diamond` or `netherite`;
- an exact or substring match against a custom item name, such as `"Old Reliable"`.

A numeric query includes its matching database-ID candidate plus distinct registry-ID or
custom-name matches, capped at 10 candidates total; multiple matches are never silently
resolved to the ID. A non-numeric query also returns up to 10 candidates.
`/ig trace item` prints candidates; `/ig gui item` presents them as selectable entries. An ID
from `/ig event` output appears as the numeric ID candidate; choose it from the list if text
matches collide. Lookup does not treat
`fingerprint_hash` as an input and does not claim that equal fingerprints identify the same
physical item.

Item details such as enchantments, trims, names, and fingerprint hashes, and absolute UTC times, are
filter tokens for `/ig lookup`, `/ig trace item-filtered`, `/ig gui item-filtered`, and `/ig export`; see
[Arguments](#arguments). `/ig trace item` takes only the forms listed above.

### Items inside other items

`ig_fingerprint_contents` stores which items a shulker box, bundle, or other holder carries. Queries use it
in two ways:

- `/ig trace item` and `/ig gui item` add every movement of a holder that has the item inside. The amount is the
  holders moved times the items in each. The row keeps the label of the holder's own row and names the holder
  in its details: `[inside fingerprint#7 minecraft:red_shulker_box]`.
- `include` and the item filters of `/ig lookup` also match what is inside. Item details inside a holder match
  only when that item's component index is `COMPLETE`, so nothing inside is ever a "possible" match. The row's
  details end with `holding=[...]`. `exclude` never hides a holder because of its contents.

Player and container trails list a holder once, as itself, and say what it holds.

## Result representation

Chat output should distinguish:

```text
[OBSERVED]      directly evidenced; quantity impact is the recorded amount
[INFERRED]      deterministic reconstruction; quantity impact is the allocated amount
[AMBIGUOUS]     candidate set shown; quantity impact is zero
[UNRESOLVED]    stable reason shown; quantity impact is zero
```

Trace, `/ig event`, `/ig explain`, unified lookup, GUI details, API preview-3 results, and
incident bundles use the same four-state vocabulary. Ambiguous source-equivalence rows list
candidate observation refs prioritized by the alternatives that set the score's nearest-candidate
gaps, capped at 50 with an explicit truncation
flag. Unresolved rows show their stable reason code and remain queryable even when their
disposition excludes them from active flow allocation. Unknown endpoints render as `UNKNOWN`;
the output does not invent a destination. Unified lookup accepts state filters as
`state.observed`, `state.inferred`, `state.ambiguous`, or `state.unresolved`.

Implemented line shape for a `/ig trace item` hop:

```text
<label> <origin> -> <destination> : <amount>x at <time> (<ref>)
```

Real examples:

```text
[OBSERVED] CONTAINER 10,64,10 -> AlphaA : 1x at 2026-09-16 14:31:08 UTC (observation#8812 REMOVE_ITEM)
[OBSERVED] AlphaA -> GROUND 20,64,20 : 1x at 2026-09-16 14:31:18 UTC (observation#8813 DROP_ITEM)
[INFERRED conf=0.9025] AlphaA -> BetaB : 1x at 2026-09-16 14:31:18 UTC (edge#9931 inferred transfer spanning 1m0s)
[OBSERVED] GROUND 20,64,20 -> BetaB : 1x at 2026-09-16 14:32:18 UTC (observation#8814 PICKUP_ITEM)
```

Provenance comes first on every line, so it is read before the claim it qualifies. The
full set of rules is "Query output: the labelling convention" in `docs/ARCHITECTURE.md`.

Note that the inferred bridge and the two observations underneath it all appear. That is
deliberate: hiding the observations would hide the evidence, and hiding the bridge would
hide the claim.

## Mod API query mapping

`ItemGraphService.traceItem`, `tracePlayer`, and `traceContainer` reuse these same
read-only query services on a bounded API worker. `ApiQueryBridge` converts internal
results to immutable `QueryResult<FlowResult>` DTOs without exposing JDBC, schema IDs, or
`NodeRef` internals. Observed observations retain `EvidenceKind.OBSERVATION` and
`Provenance.OBSERVED`; transformations retain `EvidenceKind.TRANSFORMATION`; inferred
hops retain `EvidenceKind.INFERRED_EDGE`, `Provenance.INFERRED`, the stored explanation,
and bounded supporting observation/transformation refs. Each `FlowHop` also carries
`evidenceClass`, `reasonCode`, `candidateEvidenceIds`, `candidateEvidenceTruncated`, and
`quantityImpact`; this DTO contract requires exact API negotiation at `PREVIEW_3`.
Evidence is exposed only through
opaque URIs (`itemgraph:observation:<id>`, `itemgraph:transformation:<id>`, and
`itemgraph:inferred-edge:<id>`). API limits are validated separately but share the
default `20`, hard cap `100`, `requestedLimit`/`appliedLimit`, and `truncated` contract;
`sinceMinutes` resolves once at query acceptance. `AMBIGUOUS` results contain candidates
and no hops; `NOT_FOUND` and invalid domains are explicit result statuses rather than
exceptions.

## Pagination

Never dump an unbounded result set.

Implemented:

- page size (`limit`, default 10, capped by `query.max_page_size`, at most 100); a trace that has
  more steps keeps the newest ones, and `/ig gui` pages from the newest step to older ones
- loot from explosions, and loot whose cause is unknown (`LOOT_GENERATION` without a known player, such
  as mob farms), is left out of traces, because it says nothing about where an item went; the rows stay
  stored and `/ig lookup action.loot_generation` shows them
- an explicit `Only the newest N steps are shown.` marker, produced by fetching
  `LIMIT applied + 1` on each side so "there is more" is a fact rather than a guess
- an explicit `(capped from N)` marker when the request exceeded the ceiling
- a separate 50-row cap on the `/ig explain` evidence listing, with its own truncation line
- textual cross-references: every hop names `observation#<id>`, `transformation#<id>`, or
  `edge#<id>`; `/ig event <id>` is for observations and `/ig explain <id>` is for edges
- GUI paging: `/ig gui` returns at most nine entries per page using the composite keyset cursor
  described above; equal timestamps are ordered by provenance, row ID, and source table
- audit lookup paging: `/ig lookup page` adds permission-checked Previous/Next chat actions
  that rerun the same bounded event-type and time-window filters

Not yet implemented:

- next/previous actions for chat `/ig trace` output; chat traces remain limit-capped rather
  than page-navigable
- full canonical component hover summaries beyond the item identity and evidence details
  shown by the GUI
- clickable `ClickEvent` links in chat for `/ig event` and `/ig explain`; chat cross-references
  remain plain text, while GUI entry selection opens the detail view

## Player-facing queries

A future non-admin mode must be separately designed.

It must not expose:

- unrelated player inventory contents
- hidden coordinates
- faction bases
- private containers
- another player's movement history

No player-facing query should inherit admin visibility accidentally.

## Export

A future moderation-case export may produce:

- plain text
- JSON
- Markdown report

Exports should include evidence IDs and clearly mark inference.
