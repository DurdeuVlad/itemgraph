# Performance

For server owners who want to know what ItemGraph costs, and for contributors who must keep it that way.

ItemGraph records on the server thread and writes, links, and searches on threads of its own. This page shows what that costs
on real servers, which limits (budgets) each version is checked against, and how to measure it again.

@@SUMMARY@@

## Results

Measured on 2026-12-27. "Added" means the difference from the same server, players, and machines without ItemGraph.

@@TABLE@@

How to read the numbers:

- A tick may take 50 ms before a server slows down. `/tick query` gives the average, p95, and p99 of the last 100 ticks,
  and each phase reads it every 5 seconds. "p95" for ticks is the middle value of those readings.
- Lookup times are what a moderator waits: from sending the command to the first line of the answer. They
  are percentiles by nearest rank over every answered command of the run.
- Memory is what is still in use after a full garbage collection, not the size that the system shows for Java.
- Commit and linking times come from ItemGraph's own counters, which only know steps (1, 5, 10, 50 ms and so on).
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

@@ENV@@

## Budgets

`tools/performance-lab/budgets.json` holds the limits. They apply to every loader and database.

@@BUDGETS@@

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
