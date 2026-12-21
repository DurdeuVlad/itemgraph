# CurseForge Publishing Guide & Brand Assets

This document is a local draft for a future ItemGraph CurseForge listing. Verify every
version-specific asset and feature claim against the approved release before publishing.
Editing this draft does not publish or authorize changes to the external CurseForge page.

---

## 1. Asset Checklist & File Paths

| Asset | File Path | Dimensions | CurseForge Field | Notes |
|---|---|---|---|---|
| **Project Avatar (Logo)** | [`docs/branding/curseforge_avatar_512.png`](curseforge_avatar_512.png) | 512 × 512 | **Project Logo** | Three chests joined in a triangle graph with a diamond, 32×32 pixel art, made by [`generate_logo.py`](generate_logo.py). Also available in 1024×1024 at [`docs/branding/curseforge_avatar_1024.png`](curseforge_avatar_1024.png). |
| **Header Banner** | [`docs/branding/curseforge_banner.png`](curseforge_banner.png) | 1024 × 256 | **Project Description Header** | Includes title "ItemGraph", tagline, and slate graph motifs. Embed at top of Description. |
| **In-Game Icon** | `common/src/main/resources/itemgraph_icon.png` | 256 × 256 | Bundled in Jar | Same art as the project logo. `neoforge.mods.toml` and `fabric.mod.json` both reference `itemgraph_icon.png`. |
| **Release Jar** | `itemgraph-<version>-neoforge.jar` | Jar File | **File Upload** | Upload only the approved release artifact for the target game and loader. Do not use a stale local build path. |

---

## 2. Project Metadata

- **Project Name**: `ItemGraph`
- **Primary Tagline / Short Description**:
  > *A server-side forensic moderation mod for Minecraft 1.21.1. NeoForge is the primary loader; Fabric is also supported. Reconstruct item movement through time from recorded evidence.*
- **Primary Category**: `Server Utility`
- **Secondary Categories**: `Utility & QoL`, `Management & Hosting`
- **Environment**:
  - **Server**: Required
  - **Client**: Unsupported / Optional (Server-Side only)
- **License**: MIT (or project default)
- **Source Code URL**: `https://github.com/DurdeuVlad/itemgraph`
- **Issue Tracker URL**: `https://github.com/DurdeuVlad/itemgraph/issues`

---

## 3. Recommended Gallery Screenshots

CurseForge projects with 3–5 clean screenshots convert substantially higher. The following screenshots should be captured in-game:

1. **Screenshot 1: The Core Reconstructed Trace (`/ig trace item`)**
   - **Caption**: *Chronological item trace distinguishing [OBSERVED] raw facts from [INFERRED] temporal flows.*
   - **Content**: Run `/ig trace item <query>` showing container withdraw, ground drop, inferred bridge, pickup, and container deposit.

2. **Screenshot 2: Forensic Explanation (`/ig explain <edgeId>`)**
   - **Caption**: *Deterministic factor breakdown and evidence citations for every inferred transfer.*
   - **Content**: Run `/ig explain <id>` showing confidence arithmetic, candidate counts, spatial delta, and exact supporting observations.

3. **Screenshot 3: Player Timeline Trace (`/ig trace player <player>`)**
   - **Caption**: *Comprehensive movement timeline for a player across containers, ground drops, and armor stands.*
   - **Content**: Run `/ig trace player <player>` highlighting multi-hop transfers.

4. **Screenshot 4: Database Invariant Audit (`/ig audit`)**
   - **Caption**: *Live off-thread verification of quantity conservation, positivity, and graph integrity.*
   - **Content**: Run `/ig audit` reporting `HEALTHY (ALL INVARIANTS SATISFIED)`.

5. **Screenshot 5: Server Status & Telemetry (`/ig status`)**
   - **Caption**: *Operational status showing ItemGraph capture, queue throughput, and entity tracking.*
   - **Content**: Run `/ig status`.

---

## 4. Full Project Description (Ready to Paste into CurseForge)

```markdown
![ItemGraph Banner](https://raw.githubusercontent.com/DurdeuVlad/itemgraph/main/docs/branding/curseforge_banner.png)

# ItemGraph

**Trace item movement through time.**

ItemGraph is a server-side Minecraft moderation and forensic analysis mod for **Minecraft 1.21.1**. NeoForge is the primary loader; Fabric is also supported. Players do not need ItemGraph installed on their clients.

ItemGraph is a standalone server-side evidence and reconstruction mod. It records supported native server events and reconstructs plausible item movement across players, ground drops, and containers, with each inference linked to its supporting observations.

**ItemGraph adds that missing reconstruction layer.**

Instead of assigning artificial, invasive UUIDs to every Minecraft item, ItemGraph models item history as a **directed temporal multigraph** using canonical component fingerprints and an explicit quantity-allocation ledger.

> **Evidence first. Inference second. Confidence explicit. Every conclusion traceable.**

---

### 🛡️ Core Architectural Principles

1. **No Synthetic Per-Item UUIDs**: Works with vanilla and modded items without altering item NBT or bloating world save files.
2. **Strict Quantity Conservation**: The engine never manufactures quantity ($\sum \text{allocated} \le \text{evidenced capacity}$). Stack splits (1-to-many) and merges (many-to-1) are tracked through an explicit allocation ledger.
3. **Explicit Provenance**: Chat and logs strictly distinguish `[OBSERVED]` raw evidence from `[INFERRED conf=...]` transfers.
4. **Read-Only Integration**: GriefLogger's SQLite database is strictly read-only (`PRAGMA query_only = ON`). ItemGraph owns its own isolated SQLite storage (`run/itemgraph/itemgraph.db`).
5. **Bounded Background Work**: Historical scans and invariant audits run on background workers. Capture uses bounded queues and exposes queue health; no absolute zero-lag guarantee is made.

---

### ✨ Key Features

- **Ground Bridge Reconstruction**: Reconstructs player-to-player transfers across ground tosses and pickups within configurable correlation windows.
- **Authoritative Entity Continuity**: Where a drop and pickup share an observed Minecraft `ItemEntity` UUID, ItemGraph uses that continuity as a deterministic inference factor; its score is not a probability.
- **Transformation Tracking**: Automatically links item identity shifts across **Anvil repairs & renames**, **Crafting tables**, and **Smelting furnaces**.
- **Armor Stand & Container Integration**: Records the server's completed armor-stand interaction result without claiming an item transfer; supports standard chest, barrel, and hopper inventories.
- **Vanilla Flow Browser (`/ig gui`)**: Opens a six-row chest GUI for item, player, or container timelines on a vanilla client; menu interactions are display-only and cannot move items.
- **Container Inspector (`/ig inspect`)**: Lets a moderator right-click supported containers to inspect the exact dimension/position without opening or mutating the normal inventory.
- **Block interaction audit**: Records the same main-hand attempts on GriefLogger's supported vanilla functional blocks. These are attempt records; ItemGraph does not label a pre-use callback as a completed interaction.
- **Moderator Help (`/ig help`)**: Lists command routes and provides topic syntax, evidence semantics, limits, and examples; `/ig help permissions` explains access nodes.
- **Preview Integration API**: Trusted NeoForge mods can register an evidence source, submit direct observations, and query bounded flows through `com.itemgraph.api` `PREVIEW_3`.
- **Live Invariant Auditor (`/ig audit`)**: Self-diagnosing auditor verifies database health, quantity conservation, and relational integrity on demand.

---

### 📜 Commands & Examples

**Permissions:** Every command checks `itemgraph.command` plus its exact command-specific nodes. Each unset node falls back to vanilla permission level 2; an explicit permission-provider denial overrides operator status. For example, `/ig gui` also requires `itemgraph.gui` and `itemgraph.audit`. Read [`/ig help permissions`](https://github.com/DurdeuVlad/itemgraph/blob/main/docs/SECURITY_AND_PERMISSIONS.md) for the full command matrix before granting moderator access.

#### `/ig trace item <query> [limit] [sinceMinutes]`
Reconstructs the complete lifecycle of an item by numeric fingerprint ID, item registry ID (e.g. `minecraft:netherite_boots` or `diamond_sword`), or custom name.
```text
[OBSERVED] CONTAINER 10,64,10 -> Alice : 1x at 2026-09-17 12:00:00 UTC (observation#14 REMOVE_ITEM)
[OBSERVED] Alice -> GROUND 15,64,15 : 1x at 2026-09-17 12:00:05 UTC (observation#15 DROP_ITEM)
[INFERRED conf=0.9990] Alice -> Bob : 1x at 2026-09-17 12:00:05 UTC (edge#8 inferred transfer spanning 3s)
[OBSERVED] GROUND 15,64,15 -> Bob : 1x at 2026-09-17 12:00:08 UTC (observation#16 PICKUP_ITEM)
[OBSERVED] Bob -> Bob : 1x at 2026-09-17 12:00:30 UTC (transformation#1 [TRANSFORMATION ANVIL_RENAME <- minecraft:netherite_boots] (Renamed on Anvil))
```

#### `/ig explain <edgeId>`
Explains *why* ItemGraph inferred a transfer, detailing mathematical factor scores, candidate counts, spatial delta, and exact evidence citations.
```text
Inferred Edge #8: amount=1, conf=0.9990
Explanation: Ground bridge (exact transfer): Alice dropped 1x minecraft:netherite_boots at GROUND 15,64,15 (obs#15); Bob picked up 1x there 3s later (obs#16). Matched on exact item fingerprint, same ground block, within 300s window. Authoritative Minecraft ItemEntity UUID match establishes direct entity continuity on the ground.
```

The confidence score is deterministic evidence weighting, not a calibrated probability.
Use `/ig explain <edgeId>` to inspect the factors and supporting observation IDs.

#### `/ig trace player <playerName> [limit] [sinceMinutes]`
Reconstructs all item ingress, egress, container interactions, and ground exchanges involving a specific player.

#### `/ig trace container <x> <y> <z> [limit] [sinceMinutes]`
Shows all item additions and removals for a container at block coordinates `(x, y, z)` in the command sender's dimension.

#### `/ig gui item|player|container ...`
Opens the read-only vanilla flow browser for a target, with ambiguity pickers, paged timelines, and evidence/detail views.

#### `/ig inspect [on|off|status]`
Toggles moderator container-inspection mode; while enabled, clicking a supported container opens its ItemGraph timeline without opening or mutating the normal container inventory.

#### `/ig help [topic]`
Shows the complete moderator command reference or one command topic.

#### `/ig audit`
Runs an asynchronous invariant check across the database:
```text
[ItemGraph] === DATABASE INVARIANT AUDIT ===
  Status: HEALTHY (ALL INVARIANTS SATISFIED)
  Observations: 23 | Inferred edges: 10
  Allocations: 20 | Transformations: 1
  Conservation violations: 0
  Non-positive quantities: 0
  Orphaned allocations: 0
```

#### `/ig status`
Displays live operational health, background ingestion checkpoints, correlation metrics, internal queue throughput, and entity tracking counters.

---

### 📦 Installation & Requirements

- **Platform**: **Minecraft 1.21.1**, NeoForge primary (tested on `21.1.248+`); Fabric build also supported
- **Java**: Java 21+
- **Environment**: **Server-Side Only**. Players do not need ItemGraph installed on their clients to join.
- **Required**: Minecraft 1.21.1, the matching loader, and Java 21+.
- **Standalone operation**: ItemGraph records its supported native observations without GriefLogger. Installing GriefLogger does not enable or change ItemGraph's behavior. Operators can explicitly enable the read-only GriefLogger migration bridge with the loader config setting `general.grieflogger_integration_enabled` (NeoForge) or `grieflogger_integration_enabled` (Fabric).
```
