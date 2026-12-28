# Evidence Model

**Audience:** moderators learning to read ItemGraph results, and contributors
implementing evidence capture. The first sections build the mental model; later
sections are the implementation contract.

## Goal

ItemGraph must make a strict distinction between what the server **knows** and what the system **infers**.

This is necessary for trustworthy moderation.

## The four evidence classes at a glance

Every stored row and every line of query output carries exactly one of these
labels. A moderator should know all four before trusting any result:

| Class | What it means | One-line example |
| --- | --- | --- |
| `OBSERVED` | Directly recorded by the server — a fact, not a reconstruction. | Alice took 1 helmet out of Chest A at 14:31. |
| `INFERRED` | Two or more observations linked by deterministic rules — an explanation, not a fact. | Alice's drop at 14:52 probably became Bob's pickup 60 s later. |
| `AMBIGUOUS` | Several explanations fit; ItemGraph preserves all of them rather than guessing. | Alice lost a diamond; both Bob and Chris gained one — either could match. |
| `UNRESOLVED` | The event is known but its cause or counterpart cannot be safely claimed. | Chest A lost 5 emeralds and no plausible destination was recorded. |

The detailed contract for each class follows; readers who only need to
interpret results can stop after the class sections and the
[conservation](#conservation-rule) and [temporal validity](#temporal-validity)
rules.

Event IDs and their evidence, quantity, source-reliability, endpoint, actor,
privacy, loader-support, and issue-ownership contracts are cataloged in the
[ItemGraph Event Taxonomy](EVENT_TAXONOMY.md). The taxonomy is versioned
independently from the mod and GriefLogger compatibility registry. A catalog
entry does not prove an adapter is implemented: only an `IMPLEMENTED` loader
status backed by its fixtures establishes capture support.

## Evidence classes

### 1. Observed

An event directly reported by a source.

Examples:

- `REMOVE_ITEM` from a chest
- `ADD_ITEM` to a chest
- player pickup
- player drop
- an armor-stand interaction result observed at `ArmorStand.interactAt` override or inherited `Entity.interact` fallback return (without a quantity claim)
- anvil rename

Observed evidence should include the source and original source identifier whenever available.

Administrative item commands (`/give`, `/clear`, `/item`) and creative inventory
outcomes keep their command/packet outcome separate from item-flow observations.
Only item observations or transformations accepted by ItemGraph's bounded ingest
queue are listed on the related outcome; an attempt, failure, or zero-quantity
creative block result does not create item quantity. Outcome payloads state
`LINKED`, `UNRESOLVED_EVIDENCE_RECORDED`, `PARTIAL_LINK_LIST`, or
`NO_ITEM_EVIDENCE_RECORDED`; each observation, transformation, and unresolved
reference list is capped independently at 32 IDs, with an omitted count when
truncated. `PARTIAL_LINK_LIST` means the displayed list is incomplete.

Use `/ig event event:<uuid>` with a linked event UUID to open an admin/creative
observation, transformation, or outcome audit row; `/ig event <observationId>`
continues to accept a numeric observation ID. Attempts retain their mutation and
command-attempt IDs, not selector expressions or command arguments. An unresolved
outcome may show a safe before/after item ID and count summary plus the affected
slot and player/entity endpoint. That summary does not prove a transfer or actor
identity. Command actor and target player/entity remain separate fields. Staff
item-command and creative evidence is protected by `itemgraph.audit` as described
in [Security and permissions](SECURITY_AND_PERMISSIONS.md).

For a successful player-caused container break, ItemGraph records the exact
pre-break non-empty slot stacks as observed `REMOVE_ITEM` rows. The source is the
container block entity at its dimension and coordinates. The player is retained
as actor evidence; the destination is `UNKNOWN` because the snapshot does not
prove that the player or a ground item entity received a particular stack. Each
row includes slot, item registry ID, canonical fingerprint, quantity, its own
event ID, and the parent `CONTAINER_BREAK_COMPLETED` event ID. That parent also
stores `break_event_id`, which equals the standard `BREAK_BLOCK` row's
`ingest_event_uuid`. The parent and all slot rows persist in one transaction, so
a partial slot write cannot leave a false complete-snapshot claim. A canceled or
failed break emits no removal row. A nonempty snapshot also emits a separate
`CONTAINER_BREAK_UNRESOLVED` event using
`CONTAINER_DROP_RELATIONSHIP_NOT_AUTHORITATIVELY_LINKED` until an authoritative
callback can associate a specific resulting entity with source contents. An empty
snapshot has no item-drop relationship to resolve, so it emits only its successful
zero-content summary. Missing actors, vanished block entities, unsupported block-entity
inventory contracts, and failed or oversized snapshots use distinct stable
unresolved reason codes; no unsupported inventory adapter is queried.

Raw observations and audit events are retained indefinitely unless an admin sets a number of
retention days or runs `/ig purge` ([details](CONFIGURATION.md#deleting-old-evidence)). A cleanup
deletes an inferred link together with its evidence, never the evidence alone, and results
state the date before which records were deleted. An archive ([details](CONFIGURATION.md#archiving-and-restoring-old-evidence))
moves a link, its evidence, and its allocations into the file together. A record that a newer link still cites stays in the
database, and the file holds a copy of every record that a moved link cites, so each file explains its links by itself. Restored rows
are byte for byte the old ones, with their old IDs. Legacy migrations V3, V4,
and V5 preserve every pre-reset observation's source identifiers, timestamp, endpoints,
fingerprint values, action, quantity, and `raw_data` bytes in
`ig_legacy_observation_evidence` before removing obsolete endpoint projections from
`ig_observations`. The archive is immutable historical evidence and is not mixed into
current graph queries because its endpoints may encode superseded semantics.

Every newly queued observation, transformation, and audit event also has a distinct
ItemGraph `ingest_event_uuid`, stored under a unique index in its ledger. This key is
separate from producer `source_event_id`: it makes retrying the same queued record
idempotent after an uncertain database commit, even when a producer supplied no ID.

Schema V19 represents GriefLogger-style interaction cleanup with append-only links,
not deletion. `ig_audit_event_supersessions` links an ItemGraph audit row to its
superseding block-break row; `ig_grieflogger_row_supersessions` links an imported
source hash/table/key to that same break row. The reason code is
`BLOCK_REMOVED_AT_TARGET`. The raw native audit row, imported provenance payload, and
normalized lookup projection remain stored. `/ig inspect` shows active history after
the link; `/ig lookup` can still return the original row with `superseded_by=audit#…`
and the reason code. This is a deterministic lifecycle fact, not an inferred transfer.

#### Evidence that was left out on purpose

A server owner can choose not to record some events ([settings](CONFIGURATION.md#choose-what-is-recorded)). ItemGraph then
makes the gap visible instead of hiding it: `ig_recording_changes` stores every change of those rules with its time and author, and
`/ig status` and empty results mention it. A missing event is never evidence that nothing happened, and a rule never
changes the confidence of an inference.

### 2. Inferred

A relationship constructed from two or more observations.

Example:

```text
Chest A -1 "Old Reliable"
Alice   +1 "Old Reliable"
```

may support:

```text
Chest A -> Alice
```

### 3. Ambiguous

Multiple candidate explanations are viable.

Example:

```text
Alice -1 diamond

Bob   +1 diamond
Chris +1 diamond
```

If both are temporally/spatially plausible, the system must preserve ambiguity.

### 4. Unresolved

Evidence exists, but no defensible matching counterpart is available.

Example:

```text
Chest A -5 emeralds
```

with no plausible destination event. In Phase 7, this is formally tracked as `CLOSED_UNRESOLVED` once the candidate correlation window expires.

## Cross-source corroboration (V11)

GriefLogger rows for events that ItemGraph recorded itself are not stored as observations; see
[Events that both mods record](GRIEFLOGGER_INTEGRATION.md#events-that-both-mods-record). The rules
below cover the rows that remain.

`source_type + source_event_id` is producer-local identity; a GriefLogger row ID is not
an ItemGraph event ID. ItemGraph preserves both raw observations and stores their derived
relationship in `ig_observation_groups` / `ig_observation_group_members`.

For native projectile events, `source_event_id` is a positive 63-bit projection of the
producer UUID retained as `event_id` in `raw_data`. Persistence checks that UUID in both
native ledgers and derives deterministic salted projections when distinct UUIDs collide;
the paired audit and quantity rows therefore keep one shared ID even when their additional
raw payload fields differ. A row that supplies a source ID without a parseable UUID payload
fails persistence explicitly.

A pair is `CONFIRMED` only when a unique cross-source counterpart shares a non-null
`item_entity_uuid`, action family, fingerprint, amount, actor, and a timestamp within 250 ms.
The canonical row is the only row with quantity capacity; corroborating rows are added to
`ig_edge_evidence` but never to allocations. If identity is missing, non-unique, or otherwise
uncertain, the group is `AMBIGUOUS`, its members receive `SOURCE_AMBIGUOUS`, and none of its
rows may support an inferred edge. Raw observations and source IDs are never deleted.

If a legacy active edge allocated through a corroborating or ambiguous row, ItemGraph keeps
the edge and allocations but changes `edge_state` to `SUPERSEDED_SOURCE_DUPLICATE` or
`SUPERSEDED_SOURCE_AMBIGUITY`. Migration V20 also retains legacy pre-use armor-stand
equipment callbacks, records `PRE_USE_ARMOR_STAND_TRANSFER_UNVERIFIED` in
`ig_observation_dispositions`, marks the observation `CLOSED_UNRESOLVED`, and changes any
dependent active edge to `SUPERSEDED_UNVERIFIED_EVIDENCE`. Disposed observations stay
available through `/ig event <id>`, item traces, and unified evidence results as unresolved
raw evidence with zero quantity impact. Superseded edges are excluded from active traces and
capacity audit totals; `/ig explain <edgeId>` labels them as superseded.

## Preview API raw observations (V12)

`EXTERNAL_API:<source_mod_id>` observations are direct evidence submitted by a registered
NeoForge mod through `com.itemgraph.api`. They may carry a bounded display `detail` payload,
`timestamp_end_ms`, and a durable `(source_mod_id, source_event_id)` deduplication key.
The API accepts only a single hop's two endpoints and item/quantity facts: callers cannot
submit inferred edges, confidence, schema IDs, or multi-hop claims. Endpoint kinds are
`PLAYER`, `WORLD`, `EXTERNAL_INVENTORY`, and `UNKNOWN`. `EXTERNAL_INVENTORY` identity is
`ig_nodes.external_key = <ownerModId>/<inventoryId>`; mutable display labels or optional
last-known coordinates do not affect identity. A coordinate-less external inventory
remains `EXTERNAL_INVENTORY` rather than `UNKNOWN`, and returned API evidence uses opaque
`itemgraph:observation:<id>` / `itemgraph:transformation:<id>` /
`itemgraph:inferred-edge:<id>` URIs.

## Interval and unresolved observations

`timestamp_end_ms` bounds interval observations. A container observation with
`captureType=container_session_net_delta` represents the net fingerprint-level change that a
player made between opening and closing the container; it is not click-time evidence. A
withdraw-and-return that leaves zero net change emits no row, and that absence is not evidence
that no transfer occurred.

The container is counted right before and right after every click that the server applies. What
changes in between belongs to the clicking player, so a hopper that takes a deposit away before the
screen closes does not hide who made it, and several viewers each get their own row. What changes
between clicks is the work of hoppers, droppers, furnaces, and other machines. It counts as a
player's transfer only up to the amount that a viewer's own inventory changed in the opposite
direction, also between clicks; this covers screen buttons of other mods and the recipe book. If
the inventories of several viewers explain such a change, it is one ambiguous row with the
candidates, not one row per viewer. Records from before this rule compared only the contents at
opening and closing: they miss deposits that a hopper took away, and on Fabric they can name a
viewer for what a hopper moved.

`capture=storage_screen_matched_delta` covers storage screens that are not backed by a vanilla
container: storage blocks of other mods, chest minecarts, chest boats, and ridden pack animals.
Its amount is the smaller of two net changes with opposite signs: that of the screen's own slots,
and that of the player's inventory. They are compared for every click, and the rest between opening
and closing the screen. `storage` is `block`
or `entity:<uuid>`; for an entity the recorded position is where it was when the screen opened.
Filter ghosts, machine input, and pipe traffic therefore create no rows. The same rule hides a
move when another viewer reverses it at the same time.

An `/ig inspect` click is an access request, not evidence. `InspectionListener` cancels the
supported-container interaction before `ContainerSessionListener` records a pending opening,
and the read-only `FlowBrowserMenu` is backed by `SimpleContainer`; therefore opening it
creates no block-entity watch, no net-delta row, and no held-item consumption observation.

`CAPABILITY_INSERT` and `CAPABILITY_EXTRACT` mean an item changed through an `IItemHandler`.
`IItemHandler` does not expose the caller or cause, so the remote endpoint is UNKNOWN and the
action is not labeled hopper/automation without separate evidence. Queue-rejected capability
rows are excluded from player session attribution and retried once at session close as
interval-bounded UNKNOWN-caller evidence. If the queue remains full, the retry is counted as
dropped and is not attributed to a player; `/ig status` reports `dropped` and
`capabilityQueueRejections` counters.

`HOPPER_INSERT` and `HOPPER_EXTRACT` are bounded net deltas around a successful vanilla
`HopperBlockEntity.tryMoveItems` call. Everything the target gains
in that call comes out of the hopper, and everything the container above loses goes into it, so one
record names both containers: `HOPPER_EXTRACT` runs from the container above to the hopper,
`HOPPER_INSERT` from the hopper to its target. A change of the hopper that these moves do not explain
(a picked up item entity, a target that is not a vanilla container) keeps an UNKNOWN other side.
Records from before 1.0.2 hold one row per changed container, each with an UNKNOWN other side. The
rows do not claim a player or a specific modded machine. Both loader
hooks snapshot only the hopper, the container it faces, and the container above it, never
open an ungenerated loot chest, and cap the snapshot at 512 total container slots.

The first transfer of an item is stored at once. Identical repeats (same action, both
containers, and fingerprint) within `merge_automation_seconds` are stored as one interval row:
the amount is the exact sum, and the raw data carries `"capture":"merged_transfers"` and the
number of transfers. No quantity is estimated. A clean stop writes open windows; a server
crash can lose at most the current window. `DISPENSER_DROP` and `DROPPER_DROP` are
emitted only for a vanilla default-behavior `ItemEntity` accepted by `addFreshEntity`; each
row connects the exact source block position to the ground node and retains the entity UUID.
They do not cover projectile launches, bucket/container behavior, custom behaviors that do not
use the default item spawn path, or rejected entity insertion.

Committed hopper and accepted dispenser/dropper observations enter the primary bounded
observation queue, followed by a separate bounded 1,024-row overflow queue when the primary
queue is saturated or has deferred native work. Failed database batches retry into either
bounded queue. One asynchronous worker drains both.
If both bounded queues are full, ItemGraph counts the evidence as dropped and exposes the
exhaustion count and pending overflow-queue occupancy in `/ig status`; the loader hook emits
a throttled warning. That occupancy can include rows requeued after a failed database write.
Shutdown attempts one write for pending rows; a failed final write is counted as dropped.
This backpressure buffer is in-memory and does not survive a process crash.

An integration using `AutomationTransferAdapter` may emit `TRANSFER_ITEM` only after its
native operation's outermost transaction commits. The reported amount is the quantity the
native API accepted; simulation, zero acceptance, rejection, and rollback emit no movement
row. `AutomationEndpoint` IDs bind owner mod, dimension, position, slot policy, and side
into a restart-stable opaque identifier. The default reference does not disclose coordinates.
Adapters that cannot identify both ends must preserve an UNKNOWN endpoint and leave
correlation unresolved.

A canceled `ItemTossEvent` is recorded as `DROP_CANCELLED` to UNKNOWN because it did not
produce a world item entity. A canceled `LivingDropsEvent` is recorded as
`DEATH_DROP_CANCELLED` with no destination. Neither is a ground transfer or correlation
capacity. `DROP_ITEM`/`DEATH_DROP` ground evidence is written only after the corresponding
`ItemEntity` is confirmed with `isAddedToLevel()`.

### 5. Quantity-Flow Evidence and Ledgers (Phase 7)

ItemGraph reconstructs stack flows without permanent item UUIDs by tracking exact quantity capacities and allocations:

- **Stack Split (1-to-many)**:
  ```text
  Observation 101: Alice drops 64x diamond at Ground
  Observation 102: Bob picks up 20x diamond at Ground
  Observation 103: Chris picks up 44x diamond at Ground

  -> Inferred Edge 1: Alice -> Bob   (20x diamonds, alloc 20/64)
  -> Inferred Edge 2: Alice -> Chris (44x diamonds, alloc 44/64)
  ```
  Both pickups are `FULLY_ALLOCATED`. Drop is `FULLY_ALLOCATED`. Total 64 conserved.

- **Stack Merge (many-to-1)**:
  ```text
  Observation 201: Alice drops 20x iron at Ground
  Observation 202: Bob drops 30x iron at Ground
  Observation 203: Chris picks up 50x iron at Ground

  -> Inferred Edge 1: Alice -> Chris (20x iron)
  -> Inferred Edge 2: Bob   -> Chris (30x iron)
  ```
  Chris picked up 50 units across two distinct drops. Total 50 conserved.

- **Partial Transfer & Residual Capacity**:
  ```text
  Observation 301: Alice drops 64x gold at Ground
  Observation 302: Bob picks up 20x gold at Ground

  -> Inferred Edge 1: Alice -> Bob (20x gold)
  ```
  - While correlation window remains open: Alice's drop is `PARTIALLY_ALLOCATED` with residual capacity of 44 units available for future pickups.
  - When correlation window expires: Alice's drop transitions to `CLOSED_UNRESOLVED` for the 44 unrecovered units. Quantity is never manufactured.

## Observation fields

A canonical observation should support:

- `observation_id`
- `source_type`
- `source_event_id`
- `timestamp`
- `event_type`
- `actor_uuid`
- `player_uuid`
- `world_key`
- `x`
- `y`
- `z`
- `inventory_node_id`
- `inventory_slot` if available
- `item_registry_id`
- `quantity_delta`
- `custom_name`
- `components_canonical`
- `components_hash`
- `damage`
- `enchantments`
- `trim`
- `lore`
- `item_entity_uuid` if available
- `raw_source_payload_ref` where practical

Not every source can supply every field.

Missing fields must remain missing rather than guessed.

## Item fingerprint

A fingerprint represents the comparable properties of an item or stack.

It is not a permanent item ID.

### Levels of specificity

#### Type-level

```text
minecraft:iron_ingot
```

Useful for ordinary stack flow.

#### Metadata-aware

```text
minecraft:iron_chestplate
name="Old Reliable"
trim=sentry/gold
damage=82
enchantments=...
```

Useful for distinctive items.

#### Exact canonical fingerprint

A deterministic hash over selected canonical components.

The canonicalization rules must be versioned.

The schema-v22 query projection stores persistent codec values in
`ig_fingerprint_components(fingerprint_id, component_id, value_hash, canonical_value)`.
The component ID is the registered Minecraft or mod component key; `canonical_value` is
registry-aware JSON with object keys sorted, arrays left ordered, and numbers normalized.
`ig_item_fingerprints.component_index_state` is `COMPLETE`, `PARTIAL`, or
`LEGACY_UNKNOWN`. Non-persistent codecs, decode failures, raw component patches over
1 MiB, and index size limits leave the state partial or unknown. The projection is an
ItemGraph-owned search index, not a second evidence source and not an item UUID. Raw source
evidence remains available for rebuilding or explaining the derived fingerprint. When a raw
patch decodes but one or more values cannot be canonically serialized, its SHA-256 is added
to the partial fingerprint as a conservative discriminator; equal known fields cannot make
two different raw patches appear to be the same fingerprint.

### Items inside an item

A filled shulker box is one item with its own fingerprint, and the fingerprint covers its contents. A recorded
movement of the box is therefore also direct evidence for everything inside: the game moved both in the same step.
ItemGraph shows it with the evidence class of the box's own row, never as a separate observation, and
names the box. An inferred movement of the box stays inferred for its contents.

Quantity is not counted twice. The movement belongs to the box, and the ledgers only know the box. The amount shown for
an item inside is the number of boxes moved times the number of items in each.

## Quantity model

Quantity is part of evidence.

If:

```text
Chest A -> Alice: 20 iron
Chest B -> Alice: 30 iron
Alice -> Chest C: 50 iron
```

ItemGraph does not need to decide which exact 20 atoms came from Chest A.

It only needs to respect compatible quantity flow.

## Conservation rule

In ordinary transfer flow:

```text
attributed_outgoing <= compatible_incoming + creation_events
```

A trace must never fabricate item quantity.

Destruction and transformation events must explicitly account for quantity leaving one item state and entering another.

## Temporal validity

A candidate transition is invalid if its destination observation occurs before its source observation.

A valid graph path must be time-monotonic.

## Candidate scoring

Initial scoring should be deterministic and documented.

Possible factors:

- exact item registry match
- exact canonical metadata match
- custom-name match
- quantity compatibility
- timestamp distance
- spatial distance
- same actor
- same GUI interaction/session
- same item entity UUID
- same slot or transfer context
- no competing compatible event
- source trust level

The first implementation should prefer simple, explainable scoring over complex opaque heuristics.

## Explainability

Every inferred edge should retain enough information to produce an explanation such as:

```text
Edge 9931: Chest A -> Alice
Confidence: VERY HIGH

Evidence:
- Observation 8812: Chest A removed 1x minecraft:iron_chestplate
- Observation 8813: Alice gained 1x minecraft:iron_chestplate

Supporting factors:
- Exact metadata fingerprint match
- Timestamp delta: 35 ms
- Same block interaction context
- Same coordinates
- No competing candidate within 2 seconds
```

## Renames and Transformations (Phase 9)

A custom name is distinctive evidence, not permanent identity.

Transformations are tracked in `ig_item_transformations` (schema V8):

```sql
CREATE TABLE IF NOT EXISTS ig_item_transformations (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    transformation_type TEXT NOT NULL,
    player_node_id INTEGER NOT NULL REFERENCES ig_nodes(id),
    source_fingerprint_id INTEGER NOT NULL REFERENCES ig_item_fingerprints(id),
    result_fingerprint_id INTEGER NOT NULL REFERENCES ig_item_fingerprints(id),
    quantity INTEGER NOT NULL,
    timestamp_ms INTEGER NOT NULL,
    details TEXT
);
```

Implemented transformation types:

- `ANVIL_RENAME`: captured via NeoForge `AnvilRepairEvent` when an item receives a custom name or repair.
- `CRAFT_OUTPUT_UNRESOLVED` / `SMELT_OUTPUT_UNRESOLVED`: records the observed output stack, count, fingerprint, actor, time, and position. Inputs are explicitly unknown, the row is not a transformation edge, and it cannot create a trace link.
- The raw fingerprint remains complete when a modded name or component summary is unusually long. Human-readable name/component summaries are capped at 512 characters and end with `…[truncated]`; this display bound does not alter the canonical fingerprint.
- Legacy `CRAFT` / `SMELT` rows may contain a first-slot approximation or synthetic input from older captures. The current registry labels them unresolved and trace queries exclude them; their historical raw rows are preserved.

In query output, transformations are represented chronologically as:

```text
[OBSERVED] PlayerB -> PlayerB : 1x at 2026-09-17 06:55:47 UTC (transformation#1 [TRANSFORMATION ANVIL_RENAME <- minecraft:netherite_boots] (Renamed on Anvil))
```

## Entity Continuity Tracking (Phase 8)

Authoritative Minecraft `ItemEntity` UUIDs are tracked only after an item entity is confirmed in the level, then reused on pickup when identity remains unique.

- Stored in `ig_observations.item_entity_uuid`.
- Tracked via `ItemEntityTracker` and `ItemEntityEventListener`.
- `ItemEntityTracker.findMatchingDropEntity` returns an exact UUID only when exactly one spatial/time candidate fits; ambiguity returns null.
- When matching a drop observation to a pickup observation, an identical unique `ItemEntity` UUID assigns a confidence score of `0.9990` and produces an explanation citing direct entity continuity on the ground.

