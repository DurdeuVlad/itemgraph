# Performance

For server owners who want to know what ItemGraph costs, and for contributors who must keep it that way.

ItemGraph records on the server thread and writes, links, and searches on threads of its own. This page shows what that costs
on real servers, which limits (budgets) each version is checked against, and how to measure it again.

In short: ItemGraph added at most 0.6 ms to a tick of 50 ms, and about 10 to 18 MB of memory. Lookups on a history of 320,000 records
took 0.1 seconds on SQLite and 0.6 seconds on MySQL or MariaDB (p95). When the database stopped answering, the server
kept its tick, stopped in under 5 seconds, and no record was lost.

## Results

Measured on 2026-12-27. "Added" means the difference from the same server, players, and machines without ItemGraph.

| | NeoForge, SQLite | Fabric, SQLite | NeoForge, MariaDB | Fabric, MariaDB | NeoForge, MySQL | Fabric, MySQL |
|---|---:|---:|---:|---:|---:|---:|
| Added to a tick, idle (ms) | -0.03 | 0.03 | -0.03 | -0.03 | -0.02 | -0.02 |
| Added to a tick, load (ms) | -0.01 | 0.58 | 0.00 | 0.37 | -0.11 | 0.06 |
| Added to a tick, other mods (ms) | 0.17 | 0.14 | 0.33 | 0.05 | 0.09 | 0.01 |
| Added by four searching moderators (ms) | -0.31 | -0.47 | -0.14 | -0.38 | -0.17 | -0.25 |
| Tick p95 with all of that (ms) | 1.9 | 2.3 | 2.2 | 2 | 2.2 | 1.9 |
| Added memory (MB) | 16.8 | 10.2 | 18.3 | 10.8 | 18.1 | 10.4 |
| CPU of ItemGraph's own threads (ms per second) | 77.9 | 84.5 | 56 | 58.1 | 56.1 | 52.2 |
| Short-lived memory of these threads (MB per second) | 4.6 | 4.2 | 8.9 | 9.1 | 9.4 | 9.7 |
| Store a batch, p95 (ms) | 5 | 5 | 25 | 25 | 25 | 25 |
| Link new records, p95 (ms) | 250 | 250 | 1000 | 1000 | 2500 | 1000 |
| Lookup, p95 (ms) | 95.1 | 107.2 | 587.4 | 578.3 | 637.1 | 578.1 |
| Lookups answered | 252 | 252 | 252 | 252 | 252 | 252 |
| Lookups without an answer | 0 | 0 | 0 | 0 | 0 | 0 |
| Records refused because a queue was full | 0 | 0 | 0 | 0 | 0 | 0 |
| Failed writes, links, or lookups | 0 | 0 | 0 | 0 | 0 | 0 |
| New item records after all phases | 1115 | 1030 | 1113 | 999 | 1102 | 1062 |
| Tick p99 while the database hangs (ms) | 1.6 | 1.4 | 1.6 | 1.1 | 1.1 | 1.6 |
| Server stop while the database hangs (s) | 0.9 | 0.8 | 4.1 | 4 | 4.9 | 4 |
| All waiting records stored afterwards | yes | yes | yes | yes | yes | yes |
| Normal server stop (s) | 1 | 1 | 1 | 1.1 | 0.9 | 0.9 |

The whole tick, average in ms, for comparison:

| | Idle | Load | Other mods |
|---|---:|---:|---:|
| NeoForge, without ItemGraph | 0.23 | 1.69 | 0.71 |
| NeoForge, SQLite | 0.20 | 1.68 | 0.88 |
| NeoForge, MariaDB | 0.21 | 1.69 | 1.03 |
| NeoForge, MySQL | 0.22 | 1.58 | 0.80 |
| Fabric, without ItemGraph | 0.20 | 1.43 | 0.68 |
| Fabric, SQLite | 0.23 | 2.02 | 0.82 |
| Fabric, MariaDB | 0.17 | 1.80 | 0.73 |
| Fabric, MySQL | 0.18 | 1.49 | 0.69 |

A difference below about 0.6 ms is noise: the same server gives other values from run to run, and some runs with ItemGraph were
faster than the run without it.

### Compared with 1.2.0

The same run with the released 1.2.0 JAR on NeoForge and SQLite:

| | 1.2.0 | Now |
|---|---:|---:|
| Lookup, middle value (ms) | 60.3 | 39 |
| Lookup, p95 (ms) | 229.8 | 95.1 |
| Slowest lookup (ms) | 397.8 | 214.6 |
| CPU of the lookup thread (ms per second) | 123 | 73 |
| Tick p95 with moderators (ms) | 1.7 | 1.9 |

The gap grows with the history. With 1 million item records and 600,000 events, lookups at a place did not finish within 150 seconds on
1.2.0 and take 2 to 780 ms now.

### How to read the numbers

- A tick may take 50 ms before a server slows down. `/tick query` gives the average, p95, and p99 of the last 100 ticks,
  and each phase reads it every 5 seconds. "p95" for ticks is the middle value of those readings.
- Moderators seem to make ticks faster. They do not: Java is still warming up, and their phase comes after the load phase.
- Lookup times are what a moderator waits: from sending the command to the first line of the answer. They
  are percentiles by nearest rank over every answered command of the run.
- Memory is what is still in use after a full garbage collection, not the size that the system shows for Java.
- After this measurement, linking and storing were made faster, because the first run on GitHub missed the budget for
  storing on Fabric with MySQL. A repeat of that setup on this machine: the longest time to store a batch fell from 2300 to
  153 ms. New records now wait for linking at most about 50 ms at a time, instead of until all of it is done.
- The times to store and to link come from ItemGraph's own counters, which only know steps (5, 10, 25, 50, 100, 250 ms and so on).
  The value is the upper end of the step.

## The workload

One run is one fresh dedicated server. It has a flat world, so nearly all of the tick belongs to the machines and to ItemGraph.

1. **Old history.** The database starts with 200,000 item records and 120,000 other events from fixed random numbers (seed 7).
2. **Idle.** No players, no machines.
3. **Load.** 40 hoppers pass items back and forth without a pause, 100 hoppers wait empty, and two player bots carry diamonds
   between chests, drop some, and pick them up.
4. **Load with moderators.** The same, and four operators send one command per second each: `/ig lookup` by place, player, and item,
   `/ig near`, `/ig trace item`, `/ig trace player`, and `/ig audit`.
5. **Other mods.** The server restarts with Hopper Gadgetry, and on NeoForge also with Create. 40 grated hoppers and, on
   NeoForge, 10 smart chutes move items as well. Player bots cannot join a server with these mods, so they are gone by now.
6. **Database hangs.** The database stops answering for ten seconds while new records arrive. Then it hangs again, and
   the server is told to stop while it hangs. After the next start every waiting record must be in the database.

Each of the phases 2 to 5 is measured for 60 seconds.

### Environment

| | |
|---|---|
| Machine | 4 virtual CPUs (Intel Xeon, 2.10 GHz), 16 GB of memory, a Linux container. Server, bots, and database shared it |
| Java | OpenJDK 21.0.13.1+2-1-24.04.1-Ubuntu, 1536 MB heap, G1 |
| Minecraft | 1.21.1, NeoForge 21.1.248, Fabric Loader 0.20.1 with Fabric API 0.116.12 |
| Databases | SQLite 3.46.1, MariaDB 10.11.20, MySQL 8.0.46 |
| Other mods | Hopper Gadgetry 21.1.2 with Puzzles Lib 21.1.66, default settings; Create 6.0.10 on NeoForge, default settings |
| ItemGraph | commit `755a268967f5c80b3c1f2d4bb93b8fcf27f8e69b`, default settings apart from the database |
| Samples | 12 readings of 100 ticks per phase, 252 lookups per run |

The complete reports are in [`docs/test-evidence/performance-2026-12-27`](test-evidence/performance-2026-12-27).

## Budgets

`tools/performance-lab/budgets.json` holds the limits. They apply to every loader and database.

| Measured value | Name in the file | Limit |
|---|---|---:|
| Added to a tick, idle (ms) | `idle_tick_ms_added` | at most 0.5 |
| Added to a tick, load (ms) | `load_tick_ms_added` | at most 2 |
| Added to a tick, other mods (ms) | `third_party_tick_ms_added` | at most 2 |
| Added by four searching moderators (ms) | `moderators_tick_ms_added` | at most 1 |
| Tick p95 with all of that (ms) | `moderators_tick_ms_p95` | at most 10 |
| Added memory (MB) | `live_heap_mb_added` | at most 64 |
| CPU of ItemGraph's own threads (ms per second) | `worker_cpu_ms_per_s` | at most 300 |
| Short-lived memory of these threads (MB per second) | `worker_allocated_mb_per_s` | at most 40 |
| Store a batch, p95 (ms) | `commit_p95_ms` | at most 100 |
| Link new records, p95 (ms) | `correlation_p95_ms` | at most 5000 |
| Lookup, p95 (ms) | `lookup_p95_ms` | at most 2000 |
| Lookups answered | `lookups_answered` | at least 100 |
| Lookups without an answer | `lookups_unanswered` | 0 |
| Records refused because a queue was full | `rejected_records` | 0 |
| Failed writes, links, or lookups | `failed_operations` | 0 |
| New item records after all phases | `new_observations` | at least 500 |
| Tick p99 while the database hangs (ms) | `stalled_tick_ms_p99` | at most 25 |
| Server stop while the database hangs (s) | `stalled_stop_seconds` | at most 15 |
| All waiting records stored afterwards | `stalled_records_stored` | yes |
| Normal server stop (s) | `normal_stop_seconds` | at most 5 |

The limits leave room above the measured values, because the machines of the automatic checks are shared and slower at times.
They catch a change that makes ItemGraph clearly slower. They do not promise a value for your server.

The code also has a fixed ceiling for a stop, whatever the database does. ItemGraph waits up to 10 seconds for linking and
copying, 5 seconds for searches, 10 seconds for the writer, and 5 seconds for the recovery file: 30 seconds together.
What the database did not take is then in `itemgraph/itemgraph-pending-evidence.json` and is stored after the next start.

## Measure it again

You need Java 21, Node.js, and Docker (for MySQL and MariaDB). The lab downloads the servers and mods, checks their hashes, and
works only below `build/performance-lab`. It never touches a server or database of yours.

```bash
./gradlew :neoforge:jar :fabric:remapJar
python3 tools/performance-lab/lab.py run --loader neoforge --backend none --out reports
python3 tools/performance-lab/lab.py run --loader neoforge --backend sqlite --jar build/libs/itemgraph-<version>-neoforge.jar --out reports
python3 tools/performance-lab/lab.py check --reports reports
```

`--loader` is `neoforge` or `fabric`. `--backend` is `none`, `sqlite`, `mariadb`, or `mysql`; `none` is the run
without ItemGraph that the others are compared with. One run takes about six minutes. Run them one after another, or they measure
each other.

On GitHub, the workflow "CI" with `run_m9_batch` measures all of this on both loaders, fails when a budget is missed, and keeps the
reports for 90 days (`itemgraph-server-performance-neoforge` and `-fabric`).

## What this does not show

- Hundreds of players at once. Two players carry items here, and the hoppers stand in for the rest.
- A database on another machine. MySQL and MariaDB ran on the same machine, so the network adds its own delay to lookups. The
  server thread never waits for the database, so ticks do not change.
- Other mods than the two above. Their items are recorded through the same loader interfaces.
- Minecraft 1.20.1. That version has no `/tick query`. It shares the storage, linking, and lookup code.
