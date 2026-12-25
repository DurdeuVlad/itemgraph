# ItemGraph Event Taxonomy

**Audience:** contributors and moderators checking which event types exist.
The tables below answer two different questions — "what can I query today?"
and "what is registered but not captured yet?" — and mixing them up produces
false expectations about coverage.

## Purpose and authority

`com.itemgraph.audit.EventTaxonomy` is the shared runtime catalog for stable
ItemGraph audit-event, item-observation, and transformation identifiers. It is
the source for the native audit command list, unified-lookup suggestions,
canonical aliases, and audit evidence-class display. This taxonomy describes ItemGraph behavior; it does not replace or
change the separate GriefLogger compatibility registry in
[`GRIEFLOGGER_COMPATIBILITY.json`](GRIEFLOGGER_COMPATIBILITY.json).

The taxonomy uses stable string identifiers because event IDs are persisted in
existing databases and older records must remain readable after new IDs are
added. A runtime that does not recognize an ID must preserve and display the
stored value; it must not relabel the row or infer its meaning from a similar
name. `EventTaxonomy.find(id, surface)` returns `Optional.empty()` for an unknown ID.
Unified audit results retain that stored ID and display `UNCLASSIFIED`; this is
an unknown taxonomy classification, not the `UNRESOLVED` evidence class.

## Versioning

The taxonomy version is `4.3.0` (`EventTaxonomy.VERSION`) and is independent of
the ItemGraph mod version and GriefLogger registry version.

- Increment the major taxonomy version when an existing ID is removed, renamed,
  changes evidence, quantity, reliability, endpoint, actor, or privacy meaning,
  or changes from queryable to non-queryable on a loader.
- Increment the minor version when adding IDs or adding loader support without
  changing existing meanings.
- Increment the patch version for wording or documentation corrections that do
  not change the contract.

Every definition names its owning GitHub issue. `HISTORICAL_ONLY`, `PLANNED`,
and `UNSUPPORTED` loader entries carry stable reason codes. `HISTORICAL_ONLY`
means the query surface may return preserved/imported rows but there is no
current native writer. A planned definition is not evidence that a runtime
listener exists; only `IMPLEMENTED` means the current loader adapter and its
fixtures establish capture support.

Support status legend — where each state appears in this document:

| Status | Where it lives | What a reader may assume |
| --- | --- | --- |
| Implemented on both loaders | [Current native audit IDs](#current-native-audit-ids) table (except the two historical-only rows it names) | Queryable today; native writer exists |
| `HISTORICAL_ONLY` | Same table, rows explicitly labelled | Past/imported rows may exist; no current capture |
| `PLANNED` | [Planned child issue families](#planned-child-issue-families) table | A registered ID with no adapter; never proof of coverage |
| `UNSUPPORTED` | Named inline (for example `CREATIVE_ITEM_TRANSFORM`) | Classifiable for compatibility; excluded from suggestions |

## Definition fields

| Field | Meaning |
| --- | --- |
| `id` | Stable uppercase persisted/query identifier. |
| `family` | Related event group, such as `world_environment` or `item_processing`. |
| `surface` | `AUDIT_EVENT`, `ITEM_OBSERVATION`, or `TRANSFORMATION` storage/query boundary. |
| `evidenceClass` | `OBSERVED`, `INFERRED`, `AMBIGUOUS`, or `UNRESOLVED`; catalog entries do not promote an inference to observation. |
| `sourceReliability` | Capture boundary: authoritative game result, callback attempt, direct state delta, correlated evidence, or unresolved cause. |
| `evidenceIds` | Every queued row has an ItemGraph `ingest_event_uuid` and may also retain the source-provided event ID. |
| `endpoints` | The endpoint relationship the event may support: world location, actor/target, source/destination, input/output, or unknown. |
| `quantity` | `NONE`, `SIGNED_DELTA`, `INPUT_OUTPUT`, or `UNKNOWN`. `UNKNOWN` never authorizes a quantity change. |
| `actor` | Whether the actor is a player, entity, world, or unknown. Unknown is not replaced by the nearest player. |
| `privacy` | Redaction policy category. `SENSITIVE_LOCATION` includes locations that can disclose private bases or storage. |
| `fabric`, `neoForge` | Independent capture/query states and a reason code for historical-only, planned, or unsupported coverage. |
| `ownerIssue` | The issue responsible for implementation and acceptance evidence. |
| `aliases` | Stable lookup spellings mapped to one canonical identifier. |

## Current native audit IDs

The audit query offers current event IDs and historical-only IDs on both loaders.
The capture state remains distinct: `COMMAND_EXECUTED` and `INTERACT_BLOCK` are
queryable for preserved/imported history but have no current native writer.
Other entries in this table are registered as implemented on both loaders.
The shared command and suggestion lists use the intersection of the two loaders'
queryable IDs, so every offered ID works on both Fabric and NeoForge.
These claims state the current capture boundary only; they do not claim complete
event coverage or full GriefLogger parity.

| Family | IDs | Evidence boundary |
| --- | --- | --- |
| Player session | `PLAYER_JOIN`, `PLAYER_QUIT` | Server-reported player lifecycle; player activity. |
| Chat and commands | `CHAT_MESSAGE`, `COMMAND_ATTEMPT`, `COMMAND_EXECUTED` | Callback attempt or execution receipt; player activity may contain private text. |
| Block actions | `PLACE_BLOCK`, `BREAK_BLOCK`, `INTERACT_BLOCK`, `INTERACT_BLOCK_ATTEMPT` | `PLACE_BLOCK` uses NeoForge's cancellable `EntityPlaceEvent`; `BREAK_BLOCK` uses NeoForge's cancellable `BreakEvent`, documented as a player attempt. The shared taxonomy conservatively labels both as attempts across loaders. [NeoForge 1.21.1 `EntityPlaceEvent`](https://nekoyue.github.io/ForgeJavaDocs-NG/javadoc/1.21.x-neoforge/net/neoforged/neoforge/event/level/BlockEvent.EntityPlaceEvent.html), [NeoForge 1.21.1 `BreakEvent`](https://nekoyue.github.io/ForgeJavaDocs-NG/javadoc/1.21.x-neoforge/net/neoforged/neoforge/event/level/BlockEvent.BreakEvent.html). Both are player-attributed at a sensitive world location. |
| Entity interaction | `INTERACT_ENTITY`, `INTERACT_ENTITY_COMPLETED`, `INTERACT_ENTITY_DENIED`, `INTERACT_ENTITY_UNRESOLVED`, `ATTACK_ENTITY_DENIED` | Attempt, method/callback result, denied interact or attack, or explicit unresolved boundary; no quantity claim. |
| Entity/projectile | `KILL_ENTITY`, `THROW_ITEM`, `SHOOT_ITEM`, `PROJECTILE_SPAWN_ACCEPTED` | Captured player/entity event boundary; projectile attempt and accepted spawn remain distinct. Every current row includes exact world coordinates and uses `SENSITIVE_LOCATION`, so audit lookup, filtering, and saved pages require `itemgraph.audit`. |
| Entity lifecycle | `ENTITY_SPAWN`, `ENTITY_DESPAWN`, `ENTITY_KILL`, `ENTITY_LIFECYCLE_UNRESOLVED` | Fresh spawn is recorded only where the loader proves a new addition (NeoForge `loadedFromDisk()` filtering, Fabric `addFreshEntity`); despawn records only `KILLED`/`DISCARDED` removal reasons, never chunk unloads. `ENTITY_KILL` covers non-player killers (typed entity actor) and world damage causes (typed world actor); `ENTITY_LIFECYCLE_UNRESOLVED` preserves callback failures and rejected queue submissions with a reason code. `quantity=NONE`; `SENSITIVE_LOCATION`. |
| Projectile lifecycle | `PROJECTILE_LAUNCH`, `PROJECTILE_IMPACT` | Launch is the authoritative fresh-spawn of a projectile (owner captured when the event supplies it); impact uses NeoForge `ProjectileImpactEvent` and Fabric's `hitTargetOrDeflectSelf` dispatch — the game's own impact boundary on each loader. `quantity=NONE`; `SENSITIVE_LOCATION`. |
| Item-entity lifecycle | `ITEM_ENTITY_SPAWN`, `ITEM_ENTITY_DESPAWN` | Item-entity join/removal with the exact observed stack count (`SIGNED_DELTA`). Merge removes the source entity as a `DISCARDED` despawn; pickup removal is captured by the pickup path. Spawn cause is unknown unless a death-drop scope supplies the victim. `SENSITIVE_LOCATION`. |
| World/environment | `EXPLOSION_BLOCK_CHANGE`, `PISTON_BLOCK_MOVE`, `PISTON_BLOCK_ATTEMPT`, `WORLD_EFFECT_ATTEMPT`, `FLUID_BLOCK_CHANGE`, `FIRE_BLOCK_CHANGE`, `ENDERMAN_BLOCK_MOVE`, `FALLING_BLOCK_CHANGE`, `WORLD_EFFECT_UNRESOLVED` | Confirmed explosion, piston, fluid, fire, Enderman, and falling-block changes use bounded before/after block-state deltas. `PISTON_BLOCK_ATTEMPT` records a piston result with no observed state delta, while `WORLD_EFFECT_ATTEMPT` preserves a boolean world-write result that returned false. Both use `GAME_CALLBACK_ATTEMPT` reliability and make no state-delta claim. Incomplete callback results, candidate coverage, and queue rejection use unresolved rows. All use `quantity=NONE`, `SENSITIVE_LOCATION`, and require `itemgraph.audit` for lookup. |
| Item processing | `CRAFT_OUTPUT_UNRESOLVED`, `SMELT_OUTPUT_UNRESOLVED`, `TRANSFORMATION_UNRESOLVED` | A player took a craft/smelt result; output fingerprint/count and event metadata are observed, but input stacks are not. `UNRESOLVED`, `TRANSFORMATION_INPUTS_NOT_OBSERVED`, `quantity=UNKNOWN`; no lineage edge. `TRANSFORMATION_UNRESOLVED` preserves a station effect whose transformation evidence could not be persisted (queue rejection or callback failure) with `TRANSFORMATION_EVIDENCE_NOT_SUBMITTED`. |
| Transformation | `TRADE`, `ENCHANTING`, `BREWING`, `SMITHING`, `GRINDSTONE`, `LOOT_GENERATION` | Issue #57 station effects on the transformation surface: trades via NeoForge `TradeWithVillagerEvent` / Fabric `MerchantResultSlot.onTake` (offer costA/costB/result + merchant entity); enchanting via NeoForge `PlayerEnchantItemEvent` / Fabric `EnchantmentMenu.clickMenuButton` (pre/post item + lapis delta + applied enchantments); brewing via shared `BrewingStandBlockEntity.doBrew` mixin (NeoForge `PotionBrewEvent.Post` lacks level/position); smithing via shared `SmithingMenu.onTake` mixin (no documented take event exists); grindstone via NeoForge `GrindstoneEvent.OnTakeItem` / Fabric `GrindstoneMenu$4.onTake` (NeoForge's event lacks the result, so `GrindstoneResultSlotMixin` hands the taken stack to its listener; a mod's own grindstone that only fires the event stays `unobserved_output`, never fabricated); on a shift-click `onTake` receives an emptied stack, so `ShiftClickedResultMixin` keeps the clicked one for anvil, smithing, and grindstone; loot-table generation via shared `LootTable.getRandomItemsRaw` wrapper (all contexts — block/entity/fishing/chest/barter — with loot-table id from `Registries.LOOT_TABLE` reverse lookup and context actor). Cancelled operations persist `outcome=CANCELLED` with `TRANSFORMATION_CANCELLED`; unobserved inputs/outputs stay explicit rather than guessed. `SENSITIVE_LOCATION`. |

The item-flow and transformation action IDs are cataloged on their own storage
surfaces. Current IDs include `ADD_ITEM`, `REMOVE_ITEM`, `DROP_ITEM`,
`PICKUP_ITEM`, `THROW_ITEM`, `SHOOT_ITEM`, `BREAK_ITEM`, `CONSUME_ITEM`,
`INSERT_ITEM`, `TRANSFER_ITEM`, `CREATE_ITEM`, `DESTROY_ITEM`,
`CONTAINER_NET_DELTA`, `DIRECT_OBSERVED`,
`HOPPER_INSERT`, `HOPPER_EXTRACT`, `DISPENSER_DROP`, `DROPPER_DROP`,
`CAPABILITY_INSERT`, `CAPABILITY_EXTRACT`, `TRANSFER_ITEM`,
`DEATH_DROP`, `ADD_ITEM_ENDER`,
`REMOVE_ITEM_ENDER`, legacy `CRAFT` / `SMELT`, `ANVIL_RENAME`, and
`ANVIL_REPAIR`. Craft/smelt outputs use `CRAFT_OUTPUT_UNRESOLVED` and
`SMELT_OUTPUT_UNRESOLVED` on the audit surface because the current hooks cannot
observe complete inputs. Their result fingerprints and output counts are kept
in raw audit evidence; the unknown input is not a fingerprint or trace edge.
Legacy craft/smelt transformations are historical-only and unresolved. The
automation IDs prove a signed delta at the changed endpoint only:
`CAPABILITY_INSERT`/`CAPABILITY_EXTRACT` are emitted by the NeoForge
`IItemHandler` wrapper (Fabric keeps them queryable for imported rows) and
never identify the caller or remote endpoint; `TRANSFER_ITEM` is the adapter-API
committed-transfer action and leaves the remote endpoint `UNKNOWN` when the
native API does not expose it. A generic capability or transfer delta does not
prove a hopper transfer. The
code-level definitions identify issue ownership and the exact surface for each ID. External API
submissions use `DIRECT_STATE_DELTA`, assigned by ItemGraph and persisted with the
observation; consumers cannot set reliability or reclassify an attempted operation as a
committed transfer.

`CREATIVE_ITEM_TRANSFORM` remains classifiable for forward compatibility but is
`UNSUPPORTED` on both loaders with reason
`CREATIVE_TRANSFORM_CAUSE_NOT_REPORTED`. Creative slot packets prove separate
before/after quantity deltas; they do not prove a transformation between the
two fingerprints. The ID is therefore excluded from query suggestions. This
support correction was introduced in taxonomy `2.0.0` while preserving the
stable identifier.
Unified lookup continues to show the legacy row and its source/result
fingerprints, but omits its free-form legacy details so an old numeric string
cannot be mistaken for a proven quantity. Item traces include only transformation
IDs with an implemented native writer on both loaders; shared queries have no
loader provenance. Unknown, malformed, and unsupported IDs remain queryable
evidence without becoming observed movement hops.

## Event family roadmap

Issue #55 world-cause definitions are implemented on Fabric and NeoForge; see
[`WORLD_EVENT_CAPTURE.md`](WORLD_EVENT_CAPTURE.md) for capture limits and
remaining acceptance evidence. Issue #56 lifecycle definitions are implemented
on both loaders with the fresh-spawn/removal/impact boundaries described above.
Issue #57 transformation definitions are implemented on both loaders: trades,
enchanting, brewing, smithing, grindstone, and loot-table generation record
observed input/output endpoints through the shared `TransformationEvidence`
builder, with `TRANSFORMATION_UNRESOLVED` fallback for queue rejection or
callback failure and `TRANSFORMATION_CANCELLED`/`TRANSFORMATION_INPUTS_NOT_OBSERVED`
for incomplete or hidden endpoints.

Planned definitions are classified `UNRESOLVED` with
`UNRESOLVED_CAUSE` reliability. Audit-event definitions always use
`quantity=NONE`; a planned event cannot be rendered as an observed transfer or
contribute item quantity before an authoritative writer exists.

| Issue | IDs | Acceptance focus |
| --- | --- | --- |
| [#55](https://github.com/DurdeuVlad/itemgraph/issues/55) | World cause families above are implemented on both loaders; see [`WORLD_EVENT_CAPTURE.md`](WORLD_EVENT_CAPTURE.md) for capture limits and remaining acceptance evidence. | Authoritative world cause, before/after state, endpoint, cancellation/partial outcome, stable unresolved reason. |
| [#56](https://github.com/DurdeuVlad/itemgraph/issues/56) | Implemented on both loaders: `ENTITY_SPAWN`, `ENTITY_DESPAWN`, `ENTITY_KILL`, `ENTITY_LIFECYCLE_UNRESOLVED`, `PROJECTILE_LAUNCH`, `PROJECTILE_IMPACT`, `ITEM_ENTITY_SPAWN`, `ITEM_ENTITY_DESPAWN` plus non-player `DEATH_DROP` observations. | Fresh-spawn vs chunk-load and removal vs unload stay distinct; UUID continuity only when the event supplies it; never item identity. |
| [#57](https://github.com/DurdeuVlad/itemgraph/issues/57) | `TRADE`, `ENCHANTING`, `BREWING`, `SMITHING`, `GRINDSTONE`, `LOOT_GENERATION` | Explicit input/output or unknown inputs; failed/cancelled/partial operations remain distinct. |

No row should be emitted as a successful effect solely because an attempt
callback ran. No quantity may be manufactured from an `UNKNOWN` quantity
definition. An unavailable or ambiguous cause remains unresolved with its
reason code and supporting evidence IDs.

Issue #44 reason codes are `SOURCE_EQUIVALENCE_AMBIGUOUS`, `UNKNOWN_ENDPOINT`,
`ITEM_FINGERPRINT_UNRESOLVED`, `COMPONENT_DECODE_FAILED`,
`CORRELATION_COMPETING_CANDIDATES`, `CORRELATION_CANDIDATES_UNAVAILABLE`, and
`EVIDENCE_SUPERSEDED`. They classify query results without changing or replacing
stored raw evidence. A legacy inferred edge with a null candidate-set column is
reported as unavailable; an empty string means candidate tracking ran and found
no competing candidate. Ambiguous and unresolved results allocate zero quantity.

Initial unresolved reason codes are `WORLD_EVENT_API_UNAVAILABLE`,
`WORLD_EFFECT_PARTIAL`, and `CAUSE_NOT_REPORTED` (#55);
`ENTITY_CAUSE_NOT_REPORTED` and `PROJECTILE_IMPACT_NOT_AUTHORITATIVE` (#56);
and `TRANSFORMATION_INPUTS_NOT_OBSERVED` and `TRANSFORMATION_CANCELLED` (#57).
`CONTAINER_BREAK_UNRESOLVED` has taxonomy actor status `UNKNOWN` because some
unresolved cases lack an authoritative actor. Audit lookup labels a row with no
player identity `(actor unavailable)` and never assigns a nearby player.
Container-break reason codes (#140) distinguish actor unavailable,
block entity unavailable, inventory adapter explicitly known but unsupported,
slot limit exceeded, snapshot failure, queue rejection, and a drop relationship
not authoritatively linked. Non-inventory block entities such as signs are
ignored and do not produce container-break events.
Their exact definitions and owning issues are in
`EventTaxonomy.unresolvedReasonCodes()`.

## Relationship to other work

- #35 owns the taxonomy, evidence vocabulary, stable reason-code rules, and
  synchronization with the child issues.
- #55, #56, and #57 own the loader adapters and reproducible event fixtures.
- #34 owns modded inventory/automation endpoint contracts; event adapters must
  use that identity contract instead of guessing from location.
- #36 and #37 own the external API and redacted export surfaces that will expose
  these definitions and their version.

The GriefLogger compatibility matrix remains authoritative only for the exact
GriefLogger target and its mapped behavior. ItemGraph-only event IDs are
extensions and must not be represented as GriefLogger actions.
