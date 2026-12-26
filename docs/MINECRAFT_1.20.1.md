# Minecraft 1.20.1 notes

**Audience:** server operators who run ItemGraph on Minecraft 1.20.1, and maintainers who carry
changes between this line and the 1.21.1 line on `main`.

The branch `ver/1.20.1` holds the same ItemGraph as the 1.21.1 release with the same version number.
Commands, permissions, evidence rules and the database layout are the same. This page lists only
what differs. Documents that describe past work, such as [the implementation plan](IMPLEMENTATION_PLAN.md),
[the test plan](TEST_PLAN.md) and [the world event notes](WORLD_EVENT_CAPTURE.md), were written for
1.21.1 and name NeoForge where this line has Forge.

## For server operators

| Subject | On Minecraft 1.20.1 |
| --- | --- |
| Loaders | Forge 47.1.10 or newer, NeoForge 47.1, or Fabric Loader 0.16.10 or newer with Fabric API 0.92.0 or newer. Forge 47.1.7 and 47.1.8 crash without any mod when a pig spawns, so they are refused. |
| Java | 17 |
| Forge settings file | `world/serverconfig/itemgraph-server.toml`. Each world has its own; a copy in `defaultconfigs/` is used for new worlds. |
| Forge database login | `config/itemgraph-database.toml`, one file for all worlds. Only for MySQL and MariaDB. |
| Fabric settings file | `config/itemgraph.properties`, as on 1.21.1 |
| Players without the mod | They can join, and Forge does not mark the server as incompatible in their server list. |
| GriefLogger 2.0.0 | Database in `config/grieflogger/database.db`, settings in `config/grieflogger/grieflogger-server.yaml` |
| GriefLogger 1.2 | Database in the server folder as `database.db`, settings in `config/grieflogger/grieflogger.toml`. It saves item data as ASCII text, so accents and other special characters in names are already `?` in its database, and such an item gets another fingerprint than the live item. |

Both lines use the same database schema. After an update of the world to 1.21.1 the old records can
still be searched, but every item gets a new fingerprint, because 1.21.1 describes items with more
data. A trail therefore ends at the update; search by item name to see both parts.

## Item data

Minecraft 1.20.1 has no data components; an item carries one NBT tag. `ItemTagComponents` gives the
entries of that tag the component IDs that 1.21.1 uses, so the `component` filter and the metadata
filters accept the same names: `Enchantments` is `minecraft:enchantments`, `display.Name` is
`minecraft:custom_name`, and so on. An entry without a counterpart is named `nbt:` plus its
lower-case path, for example `nbt:mymod_charge`.

## Capture points that differ from 1.21.1

Mixins stay the last resort. Each of these replaces an event that the 1.20.1 loader does not have.

| Mixin | Why it exists |
| --- | --- |
| Forge `EnchantmentMenuMixin` | Forge has no event for a finished enchantment. |
| Forge `GrindstoneResultSlotMixin` | `GrindstoneEvent.OnTakeItem` names neither the player nor the position. |
| Forge `ContainerCapabilityMixin`, `BlockEntityObservedHandlersMixin` | Forge has no event to observe the item handlers of vanilla containers; NeoForge registers them in one place. |
| Forge and Fabric `PendingLootMixin` | A container holds its loot table in fields of its own on 1.20.1. |
| Fabric `LootDataManagerMixin` | A loot table does not know its own ID on 1.20.1. |
| Forge and Fabric `ShiftClickedResultMixin` | Vanilla moves the result of a shift-click first and then reports an empty stack, so the taken result has to be read before the move. |

Crafters, vaults and other blocks that came after 1.20.1 do not exist here.

## Build, test and release

- `./gradlew clean build` builds and checks both jars. `-PskipFabric` builds only the Forge side.
- `.github/scripts/server-boot.sh` starts a real server with a released jar, optionally beside
  GriefLogger, and reads back what ItemGraph recorded. Development runs use readable Minecraft
  names, so only this shows that the jar works on a real server.
- A release is the tag `v<version>-mc1.20.1` on `ver/1.20.1`. The workflow takes the notes from the
  changelog section `## [<version>+mc1.20.1]` and uploads both jars to the same CurseForge project.
