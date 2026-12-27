#!/usr/bin/env python3
"""Measure ItemGraph on real dedicated servers and compare the result with the agreed budgets.

    python3 tools/performance-lab/lab.py run --loader neoforge --backend sqlite --jar build/libs/itemgraph-X-neoforge.jar --out reports
    python3 tools/performance-lab/lab.py run --loader neoforge --backend none --out reports     (control, without ItemGraph)
    python3 tools/performance-lab/lab.py check --reports reports

One run starts a fresh server, gives it an old history, and measures four things in this order:
idle, load, load with four moderators searching, and a server stop while the database does not answer.
docs/PERFORMANCE.md explains the workload and the budgets. Needs Java 21, Node.js, and Docker for MySQL and MariaDB.
Everything lives below --work (default build/performance-lab). It never touches an existing server or database.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import platform
import random
import re
import secrets
import shutil
import signal
import sqlite3
import subprocess
import sys
import time
import urllib.request
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MINECRAFT = "1.21.1"
NEOFORGE = "21.1.248"
FABRIC_LOADER = "0.20.1"
MINEFLAYER = "4.39.1"
SEED = 7
OBSERVATIONS = 200_000
AUDIT_EVENTS = 120_000
FIRST_ID = 1_000_000
FLOOR = -60
MODERATORS = ["Mod1", "Mod2", "Mod3", "Mod4"]
WORKERS = ["Worker1", "Worker2"]
MODRINTH = "https://cdn.modrinth.com/data/"
DOWNLOADS = {
    "neoforge": [
        ("hopper-gadgetry", "21.1.2", MODRINTH + "RCK4uOMN/versions/oNpW2PtS/HopperGadgetry-v21.1.2-1.21.1-NeoForge.jar",
         "ba5562fb8eb4f62d9da98a1c36cf2c0825728e4ff3391e6f869817f6e0a19cf7d8f003ada13bfe6c7110cb3036487748a174d6d6438432a221d710b48dcdd836"),
        ("create", "6.0.10", MODRINTH + "LNytGWDc/versions/UjX6dr61/create-1.21.1-6.0.10.jar",
         "11cc8fc049d2f67f6548c7abfada6b82a3adb5c7ca410a742de04bbca76e03862c518721b88d806f6e6d768a4d68531fdb903a85859b25d1484d550cc7bafd4b"),
        ("puzzles-lib", "21.1.66", MODRINTH + "QAGBst4M/versions/kmN5PWk9/puzzleslib-v21.1.66-mc1.21.1%2Bneoforge.jar",
         "d265016586d39d7e0ac63b064fcad6fd64df79ce885ae81aa1d7a51ba32b4c6849c4b3021b563667eb392599512fe193adfa52b40d99a101ab411dd0b5c5d484"),
    ],
    "fabric": [
        ("hopper-gadgetry", "21.1.2", MODRINTH + "RCK4uOMN/versions/oFDXEdZD/HopperGadgetry-v21.1.2-1.21.1-Fabric.jar",
         "394cb1c1d48947081957d88803dbf2361e19733781f2a404286b27d4d69e194393a46c14e50be70002992192ede5e1c536d999b29e445cc892a63caa5fc8ea78"),
        ("puzzles-lib", "21.1.66", MODRINTH + "QAGBst4M/versions/IV6k1yRp/puzzleslib-v21.1.66-mc1.21.1%2Bfabric.jar",
         "e74aa63ea4593f37a4a342b555b68da696786c21a44d81961573e96d6cb60113029b1e408eaadb0e7b12e4c858771f372dc2d825f43f725f74b98a1ad90f018f"),
        ("forge-config-api-port", "21.1.6", MODRINTH + "ohNO6lps/versions/N5qzq0XV/ForgeConfigAPIPort-v21.1.6-1.21.1-Fabric.jar",
         "cd9296e78ba969f7aed6e3692aa25eb61c102c79c55ca5f9592576bacaa26feab5d5d48fa30cf07ca852e0f1d42afc4d4558feff69a67b225183d2bc15898cf9"),
        ("fabric-api", "0.116.12", MODRINTH + "P7dR8mSH/versions/Lwt6YYHL/fabric-api-0.116.12%2B1.21.1.jar",
         "e2da98d9885b2d1c2d15b77bfdafa5df6c294cc96844ded739c8fd61a358fc69c4c391e3296534ea67806cb8ec8d250c0343c0b237c567d9740c586e6d67333a"),
    ],
}
NEOFORGE_INSTALLER = (
    f"https://maven.neoforged.net/releases/net/neoforged/neoforge/{NEOFORGE}/neoforge-{NEOFORGE}-installer.jar",
    "2c1c2795ee873eeb40be18cdc1fc1edf4791d6aefe8708f7ffb29abb317e218bda5c5369759443e3ed2f46528784c2d07ae2ecde8ce67e0a5259eedc6f5d3f42")
FABRIC_SERVER = f"https://meta.fabricmc.net/v2/versions/loader/{MINECRAFT}/{FABRIC_LOADER}/1.0.1/server/jar"
IMAGES = {"mariadb": "mariadb:10.11", "mysql": "mysql:8.0"}


def say(text: str) -> None:
    print(time.strftime("%H:%M:%S"), text, flush=True)


def download(url: str, target: Path, sha512: str | None) -> Path:
    if not target.is_file():
        target.parent.mkdir(parents=True, exist_ok=True)
        part = target.with_suffix(".part")
        request = urllib.request.Request(url, headers={"User-Agent": "itemgraph-performance-lab"})
        with urllib.request.urlopen(request, timeout=120) as answer, part.open("wb") as out:
            shutil.copyfileobj(answer, out)
        part.rename(target)
    if sha512 and hashlib.sha512(target.read_bytes()).hexdigest() != sha512:
        raise SystemExit(f"{target} is not the pinned file")
    return target


def percentile(values: list[float], share: float) -> float | None:
    """Nearest rank: the smallest sample that at least this share of all samples does not exceed."""
    if not values:
        return None
    ordered = sorted(values)
    return ordered[max(0, math.ceil(share * len(ordered)) - 1)]


class Database:
    """A disposable MySQL or MariaDB container, or the SQLite file of the server."""

    def __init__(self, backend: str, server: Path):
        self.backend, self.server, self.lock = backend, server, None
        self.name = f"itemgraph-lab-{os.getpid()}"
        self.password = secrets.token_hex(12)
        self.port = 3306

    @property
    def network(self) -> bool:
        return self.backend in IMAGES

    @property
    def file(self) -> Path:
        return self.server / "itemgraph" / "itemgraph.db"

    def start(self) -> str:
        if not self.network:
            return "3.46.1 (sqlite-jdbc 3.46.1.0)" if self.backend == "sqlite" else "none"
        kind = "MARIADB" if self.backend == "mariadb" else "MYSQL"
        env = dict(os.environ, LAB_PASSWORD=self.password)
        options = [f"-e{kind}_{key}={value}" for key, value in
                   {"DATABASE": "itemgraph", "USER": "itemgraph", "PASSWORD": self.password,
                    "ROOT_PASSWORD": self.password}.items()]
        subprocess.run(["docker", "run", "--rm", "-d", "--name", self.name, "-p", "127.0.0.1::3306", *options,
                        IMAGES[self.backend]], check=True, stdout=subprocess.DEVNULL, env=env)
        self.port = int(subprocess.check_output(["docker", "port", self.name, "3306/tcp"], text=True).split(":")[-1])
        for _ in range(90):
            probe = subprocess.run(self.client() + ["-e", "select version()", "-N"], capture_output=True, text=True)
            if probe.returncode == 0:
                return probe.stdout.strip()
            time.sleep(1)
        raise SystemExit("the database container did not get ready")

    def client(self) -> list[str]:
        program = "mariadb" if self.backend == "mariadb" else "mysql"
        return ["docker", "exec", "-i", "-e", f"MYSQL_PWD={self.password}", self.name, program,
                "-h127.0.0.1", "-uitemgraph", "itemgraph"]

    def query(self, sql: str) -> list[list[str]]:
        if self.network:
            out = subprocess.run(self.client() + ["-N", "-e", sql], check=True, capture_output=True, text=True).stdout
            return [line.split("\t") for line in out.splitlines()]
        with sqlite3.connect(f"file:{self.file}?mode=ro", uri=True, timeout=20) as db:
            return [[str(value) for value in row] for row in db.execute(sql)]

    def statements(self) -> list[dict]:
        """Where MySQL spent its time, to tell a slow query of ItemGraph from a slow disk. MariaDB does not record this."""
        if self.backend != "mysql":
            return []
        sql = ("select count_star, round(avg_timer_wait / 1e9, 2), round(max_timer_wait / 1e9, 1), left(digest_text, 160)"
               " from performance_schema.events_statements_summary_by_digest where schema_name = 'itemgraph'"
               " and (digest_text like '%ig_%' or digest_text = 'COMMIT') order by sum_timer_wait desc limit 15")
        root = [part.replace("-uitemgraph", "-uroot") for part in self.client()]
        out = subprocess.run(root + ["-N", "-e", sql], check=True, capture_output=True, text=True).stdout
        return [{"count": int(count), "ms_average": float(average), "ms_max": float(longest), "statement": text}
                for count, average, longest, text in (line.split("\t") for line in out.splitlines())]

    def forget_statements(self) -> None:
        if self.backend == "mysql":
            root = [part.replace("-uitemgraph", "-uroot") for part in self.client()]
            subprocess.run(root + ["-e", "truncate performance_schema.events_statements_summary_by_digest"], check=True)

    def load(self, statements) -> None:
        if not self.network:
            db = sqlite3.connect(self.file)
            for statement in statements:
                db.execute(statement)
            db.commit()
            db.close()
            return
        with subprocess.Popen(self.client(), stdin=subprocess.PIPE, text=True) as process:
            process.stdin.write("set autocommit=0; set unique_checks=0;\n")
            for statement in statements:
                process.stdin.write(statement + ";\n")
            process.stdin.write("commit;\n")
            process.stdin.close()
        if process.returncode:
            raise SystemExit("the old history could not be loaded")

    def stall(self) -> None:
        """Freezes the database: open connections stay open and nothing answers."""
        if self.network:
            subprocess.run(["docker", "pause", self.name], check=True, stdout=subprocess.DEVNULL)
        else:
            self.lock = sqlite3.connect(self.file, timeout=30, isolation_level=None)
            self.lock.execute("begin immediate")

    def resume(self) -> None:
        if self.network:
            subprocess.run(["docker", "unpause", self.name], check=True, stdout=subprocess.DEVNULL)
        elif self.lock:
            self.lock.execute("rollback")
            self.lock.close()
            self.lock = None

    def remove(self) -> None:
        if self.network:
            subprocess.run(["docker", "rm", "-f", self.name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def history(now: int):
    """90 days of a small busy server, the same rows on every run except for the times, which end now."""
    pick = random.Random(SEED)
    span = 90 * 86_400_000
    world = "minecraft:overworld"
    players = [(FIRST_ID + i, str(uuid.UUID(int=pick.getrandbits(128)))) for i in range(40)]
    chests = [(FIRST_ID + 1000 + i, pick.randint(-250, 250), FLOOR, pick.randint(-250, 250)) for i in range(2000)]
    items = ["minecraft:diamond", "minecraft:bread", "minecraft:oak_log", "minecraft:iron_ingot", "minecraft:stone"]

    def insert(table: str, columns: str, rows):
        batch = []
        for row in rows:
            batch.append("(" + ",".join("NULL" if v is None else str(v) if isinstance(v, (int, float))
                                        else v if v.startswith("X'") else "'" + v + "'" for v in row) + ")")
            if len(batch) == 400:
                yield f"insert into {table}({columns}) values {','.join(batch)}"
                batch = []
        if batch:
            yield f"insert into {table}({columns}) values {','.join(batch)}"

    yield from insert("ig_nodes", "id,node_type,owner_uuid,level_id,x,y,z,block_id,custom_label,external_key",
                      [(n, "PLAYER", u, world, 0, 0, 0, None, f"Old{i}", u) for i, (n, u) in enumerate(players)]
                      + [(n, "CONTAINER", None, world, x, y, z, "minecraft:chest", None, f"lab:{n}")
                         for n, x, y, z in chests])
    yield from insert("ig_item_fingerprints", "id,item_id,fingerprint_hash,component_index_state",
                      [(FIRST_ID + i, items[i % 5], f"lab{i}", "COMPLETE") for i in range(500)])
    raw = "X'" + b'{"capture":"lab"}'.hex().upper() + "'"

    def observations():
        for i in range(OBSERVATIONS):
            player, chest = players[int(pick.paretovariate(.6)) % 40][0], chests[int(pick.paretovariate(.4)) % 2000][0]
            source, target, action = (player, chest, "ADD_ITEM") if i % 2 else (chest, player, "REMOVE_ITEM")
            when = now - span + span * i // OBSERVATIONS
            yield (FIRST_ID + i, "ITEMGRAPH_INTERNAL", when, source, target, FIRST_ID + pick.randrange(500), action,
                   1 + i % 64, raw, when + 9, "CLOSED_UNRESOLVED", str(uuid.UUID(int=i + (1 << 100))))

    yield from insert("ig_observations", "id,source_type,timestamp_ms,node_id,target_node_id,fingerprint_id,action_type,"
                      "amount,raw_data,correlated_at,correlation_status,ingest_event_uuid", observations())
    yield from insert("ig_observation_match_checks", "observation_id,checked_at_ms,result",
                      ((FIRST_ID + i, now, "NO_MATCH") for i in range(OBSERVATIONS)))

    def events():
        kinds = ("BREAK_BLOCK", "PLACE_BLOCK", "INTERACT_BLOCK", "KILL_ENTITY", "CHAT", "COMMAND")
        for i in range(AUDIT_EVENTS):
            _, x, y, z = chests[int(pick.paretovariate(.4)) % 2000]
            who = int(pick.paretovariate(.6)) % 40
            yield (kinds[i % 6], now - span + span * i // AUDIT_EVENTS, players[who][1], f"Old{who}", world,
                   x + pick.randint(-6, 6), y, z + pick.randint(-6, 6), "minecraft:stone", str(uuid.UUID(int=i + (1 << 101))))

    yield from insert("ig_audit_events", "event_type,timestamp_ms,player_uuid,player_name,level_id,x,y,z,subject_id,"
                      "ingest_event_uuid", events())


class Server:
    def __init__(self, loader: str, cache: Path, folder: Path, jar: Path | None):
        self.loader, self.cache, self.folder = loader, cache, folder
        self.process, self.pid, self.log = None, 0, folder / "out.log"
        shutil.rmtree(folder, ignore_errors=True)
        (folder / "mods").mkdir(parents=True)
        self.add_mods(lambda name: name == "fabric-api")
        if loader == "neoforge":
            base = cache / "neoforge-server"
            if not (base / "run.sh").is_file():
                installer = download(NEOFORGE_INSTALLER[0], cache / f"neoforge-{NEOFORGE}-installer.jar", NEOFORGE_INSTALLER[1])
                base.mkdir(exist_ok=True)
                subprocess.run(["java", "-jar", str(installer), "--install-server", str(base)], check=True,
                               cwd=base, stdout=subprocess.DEVNULL)
            (folder / "libraries").symlink_to(base / "libraries")
            self.start_with = [f"@libraries/net/neoforged/neoforge/{NEOFORGE}/unix_args.txt"]
        else:
            jar_file = download(FABRIC_SERVER, cache / f"fabric-server-{FABRIC_LOADER}.jar", None)
            base = cache / "fabric-server"
            base.mkdir(exist_ok=True)
            for name in ("libraries", "versions", ".fabric"):
                (base / name).mkdir(exist_ok=True)
                (folder / name).symlink_to(base / name)
            shutil.copy(jar_file, folder / "server.jar")
            self.start_with = ["-jar", "server.jar"]
        if jar:
            shutil.copy(jar, folder / "mods" / "itemgraph.jar")
        (folder / "eula.txt").write_text("eula=true\n")
        self.port = 25700 + os.getpid() % 200
        (folder / "server.properties").write_text("\n".join([
            "online-mode=false", r"level-type=minecraft\:flat", "level-seed=7", "spawn-monsters=false",
            "spawn-animals=false", "spawn-npcs=false", "generate-structures=false", "max-tick-time=-1",
            f"server-port={self.port}", "server-ip=127.0.0.1", "view-distance=5", "simulation-distance=5",
            "spawn-protection=0", "enforce-secure-profile=false"]) + "\n")

    def add_mods(self, wanted) -> None:
        for name, version, url, sha in DOWNLOADS[self.loader]:
            if wanted(name):
                shutil.copy(download(url, self.cache / self.loader / f"{name}-{version}.jar", sha), self.folder / "mods")

    def configure(self, database: Database) -> None:
        """Only the database login differs from the defaults."""
        config = self.folder / "config"
        if self.loader == "neoforge":
            for file, values in (("itemgraph-server.toml", {"database_backend": f'"{database.backend}"'}),
                                 ("itemgraph-database.toml", {"database_port": database.port,
                                                              "database_password": f'"{database.password}"'})):
                self.replace(config / file, values, " = ")
        else:
            self.replace(config / "itemgraph.properties", {"database_backend": database.backend,
                         "database_port": database.port, "database_password": database.password}, "=")

    @staticmethod
    def replace(file: Path, values: dict, sign: str) -> None:
        text = file.read_text(encoding="utf-8")
        for key, value in values.items():
            text, count = re.subn(rf"(?m)^(\s*){key}\s*=.*$", rf"\g<1>{key}{sign}{value}", text)
            if count != 1:
                raise SystemExit(f"{key} is not in {file.name}")
        file.write_text(text, encoding="utf-8")

    def start(self) -> float:
        begun = time.monotonic()
        out = self.log.open("wb")
        self.process = subprocess.Popen(["java", "-Xms1536M", "-Xmx1536M", "-XX:+UseG1GC", *self.start_with, "nogui"],
                                        cwd=self.folder, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        self.pid = self.process.pid
        self.wait_for(r"Done \(", 240)
        return time.monotonic() - begun

    def text(self) -> str:
        return self.log.read_text(encoding="utf-8", errors="replace")

    def wait_for(self, pattern: str, seconds: float, since: int = 0) -> re.Match:
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            found = re.search(pattern, self.text()[since:])
            if found:
                return found
            if self.process.poll() is not None:
                break
            time.sleep(.1)
        raise SystemExit(f"the server never said {pattern!r}:\n" + self.text()[-3000:])

    def run(self, *commands: str) -> None:
        for command in commands:
            self.process.stdin.write((command + "\n").encode())
        self.process.stdin.flush()

    def ask(self, command: str, pattern: str, seconds: float = 20) -> re.Match:
        since = len(self.text())
        self.run(command)
        return self.wait_for(pattern, seconds, since)

    def stop(self, limit: float = 180) -> float:
        begun = time.monotonic()
        self.run("stop")
        try:
            self.process.wait(limit)
        except subprocess.TimeoutExpired:
            self.kill()
            raise SystemExit(f"the server did not stop within {limit:.0f} s")
        return time.monotonic() - begun

    def kill(self) -> None:
        if self.process and self.process.poll() is None:
            self.process.kill()
            self.process.wait()

    def jcmd(self, *arguments: str) -> str:
        return subprocess.run(["jcmd", str(self.pid), *arguments], check=True, capture_output=True, text=True).stdout

    def threads(self) -> dict[str, tuple[float, float]]:
        """CPU milliseconds and allocated megabytes per thread, as counted by the JVM."""
        scale = {"B": 1e-6, "K": 1.024e-3, "M": 1.048576, "G": 1073.741824}
        result: dict[str, tuple[float, float]] = {}
        for name, cpu, size, unit in re.findall(r'^"([^"]+)".*? cpu=([\d.]+)ms .*?allocated=([\d.]+)([BKMG])',
                                                self.jcmd("Thread.print", "-e"), re.M):
            old = result.get(name, (0.0, 0.0))
            result[name] = (old[0] + float(cpu), old[1] + float(size) * scale[unit])
        return result

    def cpu_seconds(self) -> float:
        fields = Path(f"/proc/{self.pid}/stat").read_text().rsplit(")", 1)[1].split()
        return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")

    def live_heap(self) -> float:
        """Megabytes still in use after a full collection."""
        self.jcmd("GC.run")
        used = re.search(r"garbage-first heap\s+total \S+ used (\d+)K", self.jcmd("GC.heap_info"))
        return int(used.group(1)) / 1024


class Bots:
    def __init__(self, cache: Path, port: int):
        modules = cache / "bots" / "node_modules"
        if not (modules / "mineflayer").is_dir():
            (cache / "bots").mkdir(parents=True, exist_ok=True)
            subprocess.run(["npm", "install", "--silent", "--no-audit", "--no-fund", "--ignore-scripts", "--prefix",
                            str(cache / "bots"), f"mineflayer@{MINEFLAYER}"], check=True, stdout=subprocess.DEVNULL)
        self.process = subprocess.Popen(["node", str(HERE / "bots.js"), str(port)], stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, text=True, env=dict(os.environ, NODE_PATH=str(modules)))

    def send(self, **order) -> None:
        self.process.stdin.write(json.dumps(order) + "\n")
        self.process.stdin.flush()

    def answer(self) -> dict:
        for line in self.process.stdout:
            if line.startswith('{"ok"'):
                value = json.loads(line)
                if not value["ok"]:
                    raise SystemExit("a bot failed: " + value["error"])
                return value["result"]
        raise SystemExit("the bots stopped")

    def close(self) -> None:
        if self.process.poll() is None:
            self.process.kill()


def measure(server: Server, seconds: int) -> dict:
    """Samples the server for this long. /tick query covers the last 100 ticks, so every sample is new."""
    before, cpu, begun = server.threads(), server.cpu_seconds(), time.monotonic()
    windows = []
    for _ in range(seconds // 5):
        time.sleep(5)
        found = server.ask("tick query", r"Average time per tick: ([\d.]+)ms[\s\S]*?P50: ([\d.]+)ms P95: ([\d.]+)ms"
                                         r" P99: ([\d.]+)ms")
        windows.append([float(value) for value in found.groups()])
    elapsed = time.monotonic() - begun
    after = server.threads()
    threads = {}
    for name, (used, allocated) in after.items():
        old = before.get(name, (0.0, 0.0))
        if name == "Server thread" or name.startswith("ItemGraph"):
            key = re.sub(r"[-#\d]+$", "", name)
            total = threads.setdefault(key, {"cpu_ms_per_s": 0.0, "allocated_mb_per_s": 0.0})
            total["cpu_ms_per_s"] += max(0.0, used - old[0]) / elapsed
            total["allocated_mb_per_s"] += max(0.0, allocated - old[1]) / elapsed
    return {
        "seconds": round(elapsed, 1), "tick_windows": len(windows), "ticks_per_window": 100,
        "tick_ms_average": round(sum(w[0] for w in windows) / len(windows), 3),
        "tick_ms_p95_median_window": percentile([w[2] for w in windows], .5),
        "tick_ms_p99_worst_window": max(w[3] for w in windows),
        "process_cpu_percent_of_one_core": round(100 * (server.cpu_seconds() - cpu) / elapsed, 1),
        "threads": {name: {key: round(value, 3) for key, value in total.items()}
                    for name, total in sorted(threads.items())},
    }


def pairs(server: Server, block: str, row: int) -> None:
    """20 pairs of hoppers that pass 32 items back and forth for ever, so the load never changes."""
    for i in range(20):
        x, z = 10 + 3 * i, 10 + 4 * row
        server.run(f'setblock {x} {FLOOR} {z} {block}[facing=east]{{Items:[{{Slot:0b,id:"minecraft:cobblestone",count:32}}]}}',
                   f"setblock {x + 1} {FLOOR} {z} {block}[facing=west]")


def vanilla_machines(server: Server) -> dict:
    y = FLOOR
    server.run("gamerule sendCommandFeedback false", "gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
               "forceload add -16 -16 95 63")
    pairs(server, "minecraft:hopper", 0)
    for i in range(100):
        server.run(f"setblock {10 + i % 50} {y} {20 + 2 * (i // 50)} minecraft:hopper")
    for i in range(len(WORKERS)):
        for x in (0, 2):
            server.run(f"setblock {x} {y} {1 + 3 * i} minecraft:chest")
        for slot in range(5):
            server.run(f"item replace block 0 {y} {1 + 3 * i} container.{slot} with minecraft:diamond 64")
    server.run(f"setblock 0 {y} 6 minecraft:chest")
    return {"hoppers_moving": 40, "hoppers_idle": 100}


def third_party_machines(server: Server) -> dict:
    y = FLOOR
    pairs(server, "hoppergadgetry:grated_hopper", 1)
    result = {"hopper_gadgetry_grated_hoppers_moving": 40}
    if server.loader == "neoforge":
        # A smart chute takes items out of the upper chest and puts them into the lower one, both through
        # NeoForge's item capability. 27 stacks last longer than the measurement.
        items = ",".join(f'{{Slot:{slot}b,id:"minecraft:iron_ingot",count:64}}' for slot in range(27))
        for i in range(10):
            x, z = 10 + 5 * i, 30
            server.run(f"setblock {x} {y} {z} minecraft:chest", f"setblock {x} {y + 1} {z} create:smart_chute",
                       f"setblock {x} {y + 2} {z} minecraft:chest{{Items:[{items}]}}")
        result["create_smart_chutes"] = 10
    return result


def counters(server: Server) -> dict:
    line = server.ask("ig status full", r"DIAGNOSTIC performance counters: ([^\n]+)").group(1)
    return dict(pair.split("=", 1) for pair in re.findall(r"\w+=\S+", line))


def new_records(database: Database) -> dict:
    return {f"{action} {block}": int(count) for action, block, count in database.query(
        "select o.action_type, coalesce(n.block_id, n.node_type), count(*) from ig_observations o"
        f" join ig_nodes n on n.id = o.node_id where o.id >= {FIRST_ID + OBSERVATIONS} group by 1, 2 order by 1, 2")}


def lookups(answers: dict) -> dict:
    every = [ms for answer in answers.values() for ms in answer["ms"]]
    return {"answered": len(every), "unanswered": sum(a["unanswered"] for a in answers.values()),
            "ms_p50": percentile(every, .5), "ms_p95": percentile(every, .95), "ms_max": max(every, default=None),
            "by_command": {name: {"answered": len(a["ms"]), "ms_p50": percentile(a["ms"], .5),
                                  "ms_max": max(a["ms"], default=None)} for name, a in sorted(answers.items())}}


def commit() -> str:
    state = subprocess.run(["git", "-C", str(ROOT), "status", "--porcelain", "--", "common", "core", "neoforge", "fabric"],
                           capture_output=True, text=True).stdout.strip()
    head = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
    return head + ("+changes" if state else "")


def run(arguments: argparse.Namespace) -> int:
    work, seconds, backend = Path(arguments.work).resolve(), arguments.seconds, arguments.backend
    with_mod = backend != "none"
    jar = Path(arguments.jar).resolve() if with_mod else None
    label = f"{arguments.loader}-{backend}"
    server = Server(arguments.loader, work / "cache", work / label, jar)
    database, bots = Database(backend, server.folder), None
    report: dict = {
        "schema_version": 1, "loader": arguments.loader, "backend": backend,
        "environment": {
            "itemgraph_commit": commit() if with_mod else None,
            "itemgraph_jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest() if jar else None,
            "minecraft": MINECRAFT, "loader_version": NEOFORGE if arguments.loader == "neoforge" else FABRIC_LOADER,
            "java": subprocess.run(["java", "-version"], capture_output=True, text=True).stderr.splitlines()[-1],
            "heap": "1536 MB, G1", "cpus": os.cpu_count(), "system": platform.platform(),
            "third_party_mods": {name: version for name, version, _, _ in DOWNLOADS[arguments.loader]},
        },
    }
    try:
        report["environment"]["database"] = database.start()
        say(f"{label}: first start")
        server.start()
        if with_mod:
            server.stop()
            server.configure(database)
            if database.network:
                server.start()
                server.stop()
            say(f"{label}: loading the old history")
            database.load(history(int(time.time() * 1000)))
            database.forget_statements()
            server.start()
        report["workload"] = {
            "seed": SEED, "old_observations": OBSERVATIONS if with_mod else 0,
            "old_events": AUDIT_EVENTS if with_mod else 0, "seconds_per_phase": seconds}
        time.sleep(15)
        phases = report["phases"] = {}
        say(f"{label}: idle")
        phases["idle"] = measure(server, seconds)
        phases["idle"]["live_heap_mb"] = round(server.live_heap(), 1)
        report["workload"].update(vanilla_machines(server))
        bots = Bots(work / "cache", server.port)
        bots.send(do="join", names=WORKERS + (MODERATORS if with_mod else []))
        bots.answer()
        for i, name in enumerate(WORKERS):
            server.run(f"gamemode survival {name}", f"tp {name} 1.5 {FLOOR} {2.5 + 3 * i}")
        for i, name in enumerate(MODERATORS if with_mod else []):
            server.run(f"op {name}", f"gamemode creative {name}", f"tp {name} {4 + i}.5 {FLOOR} 6.5")
        time.sleep(10)
        report["workload"].update(worker_players=len(WORKERS), moderators=len(MODERATORS) if with_mod else 0)
        for phase in ["load"] + (["load_and_moderators"] if with_mod else []):
            say(f"{label}: {phase}")
            moderators = MODERATORS if phase == "load_and_moderators" else []
            bots.send(do="play", workers=WORKERS, moderators=moderators, seconds=seconds + 2)
            result = phases[phase] = measure(server, seconds)
            played = bots.answer()
            result["worker_trips"], result["worker_errors"] = played["trips"], played["errors"]
            result["live_heap_mb"] = round(server.live_heap(), 1)
            if moderators:
                result["lookups"] = lookups(played["answers"])
                if arguments.verbose:
                    print(json.dumps({name: a["sample"] for name, a in played["answers"].items()}, indent=1))
        bots.close()
        if with_mod:
            time.sleep(3)
            report["counters"] = counters(server)
            report["new_records"] = new_records(database)
            report["database_statements"] = database.statements()
        report["normal_stop_seconds"] = round(server.stop(), 1)
        say(f"{label}: third-party mods")
        server.add_mods(lambda name: name != "fabric-api")
        server.start()
        report["workload"].update(third_party_machines(server))
        time.sleep(15)
        phases["third_party"] = measure(server, seconds)
        phases["third_party"]["live_heap_mb"] = round(server.live_heap(), 1)
        if with_mod:
            time.sleep(3)
            report["third_party_counters"] = counters(server)
            stalls(server, database, report, label)
        else:
            server.stop()
    finally:
        if bots:
            bots.close()
        server.kill()
        database.resume() if database.lock else None
        database.remove()
    out = Path(arguments.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / f"{label}.json").write_text(json.dumps(report, indent=2) + "\n")
    say(f"{label}: written")
    return 0


def stalls(server: Server, database: Database, report: dict, label: str) -> None:
    """Hangs the database twice: for ten seconds on a running server, and right before the server stops."""
    pending = server.folder / "itemgraph" / "itemgraph-pending-evidence.json"
    new = f"from ig_observations where action_type = 'ADMIN_ITEM_CREATE' and id >= {FIRST_ID + OBSERVATIONS}"
    stored = lambda: int(database.query(f"select count(*) {new}")[0][0])

    def fill(slots) -> None:
        for slot in slots:
            server.run(f"item replace block 0 {FLOOR} 6 container.{slot} with minecraft:emerald {slot + 1}")

    def wait(count: int) -> bool:
        until = time.monotonic() + 60
        while stored() < count and time.monotonic() < until:
            time.sleep(.5)
        return stored() == count and not pending.is_file()

    say(f"{label}: the database hangs for ten seconds")
    count = stored()
    database.stall()
    fill(range(10))
    time.sleep(10)
    tick = server.ask("tick query", r"P99: ([\d.]+)ms")
    database.resume()
    report["stall"] = {"tick_ms_p99": float(tick.group(1)), "records_stored_afterwards": wait(count + 10)}
    time.sleep(5)
    say(f"{label}: stop while the database hangs")
    since = len(server.text())
    database.stall()
    fill(range(10, 20))
    time.sleep(1.5)
    seconds = server.stop()
    text = server.text()[since:]
    saved = pending.is_file()
    database.resume()
    before = stored()
    server.start()
    report["stalled_stop"] = {
        "seconds": round(seconds, 1), "recovery_file_written": saved, "records_waiting": count + 20 - before,
        "records_stored_after_restart": wait(count + 20), "critical_errors": text.count("CRITICAL")}
    report["third_party_records"] = new_records(database)
    server.stop()


def check(arguments: argparse.Namespace) -> int:
    budgets = json.loads((HERE / "budgets.json").read_text())["limits"]
    reports = {(r["loader"], r["backend"]): r for r in
               (json.loads(file.read_text()) for file in sorted(Path(arguments.reports).glob("*.json")))}
    failures, rows = [], 0
    for (loader, backend), report in reports.items():
        if backend == "none":
            continue
        control = reports.get((loader, "none"))
        if control is None:
            failures.append(f"{loader}: the run without ItemGraph is missing")
            continue
        for name, limit in budgets.items():
            value = measured(name, report, control)
            rows += 1
            ok = value is not None and (value >= limit["min"] if "min" in limit else value <= limit["max"])
            sign = f">= {limit['min']}" if "min" in limit else f"<= {limit['max']}"
            print(f"{'ok  ' if ok else 'FAIL'} {loader:8} {backend:8} {name:36} {value} (budget {sign})")
            if not ok:
                failures.append(f"{loader} {backend}: {name} is {value}, budget {sign}")
    if not rows:
        failures.append("no report with ItemGraph was found")
    for failure in failures:
        print("BUDGET MISSED:", failure, file=sys.stderr)
    return 1 if failures else 0


def measured(name: str, report: dict, control: dict):
    phases, plain, stop = report["phases"], control["phases"], report["stalled_stop"]
    busy = phases["load_and_moderators"]
    workers = [t for n, t in busy["threads"].items() if n.startswith("ItemGraph")]
    top = lambda text: float(re.sub(r"[^\d.]", "", text)) if not text.startswith(">") else math.inf
    values = {
        "idle_tick_ms_added": lambda: round(phases["idle"]["tick_ms_average"] - plain["idle"]["tick_ms_average"], 3),
        "load_tick_ms_added": lambda: round(phases["load"]["tick_ms_average"] - plain["load"]["tick_ms_average"], 3),
        "third_party_tick_ms_added": lambda: round(phases["third_party"]["tick_ms_average"]
                                                   - plain["third_party"]["tick_ms_average"], 3),
        "moderators_tick_ms_added": lambda: round(busy["tick_ms_average"] - phases["load"]["tick_ms_average"], 3),
        "moderators_tick_ms_p95": lambda: busy["tick_ms_p95_median_window"],
        "live_heap_mb_added": lambda: round(phases["load"]["live_heap_mb"] - plain["load"]["live_heap_mb"], 1),
        "worker_cpu_ms_per_s": lambda: round(sum(t["cpu_ms_per_s"] for t in workers), 1),
        "worker_allocated_mb_per_s": lambda: round(sum(t["allocated_mb_per_s"] for t in workers), 1),
        "commit_p95_ms": lambda: top(report["counters"]["commitP95"]),
        "correlation_p95_ms": lambda: top(report["counters"]["correlationP95"]),
        "lookup_p95_ms": lambda: busy["lookups"]["ms_p95"],
        "lookups_answered": lambda: busy["lookups"]["answered"],
        "lookups_unanswered": lambda: busy["lookups"]["unanswered"],
        "rejected_records": lambda: int(report["counters"]["queueRejectedItems"]),
        "failed_operations": lambda: sum(int(report["counters"][key]) for key in
                                         ("enqueueFailed", "persistFailedBatches", "queryFailed", "correlationFailed")),
        "new_observations": lambda: sum(report["third_party_records"].values()),
        "stalled_stop_seconds": lambda: stop["seconds"],
        "stalled_tick_ms_p99": lambda: report["stall"]["tick_ms_p99"],
        "stalled_records_stored": lambda: int(report["stall"]["records_stored_afterwards"]
                                              and stop["records_stored_after_restart"]),
        "normal_stop_seconds": lambda: report["normal_stop_seconds"],
    }
    return values[name]()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    one = commands.add_parser("run")
    one.add_argument("--loader", choices=("neoforge", "fabric"), required=True)
    one.add_argument("--backend", choices=("none", "sqlite", "mariadb", "mysql"), required=True)
    one.add_argument("--jar")
    one.add_argument("--out", required=True)
    one.add_argument("--work", default=str(ROOT / "build" / "performance-lab"))
    one.add_argument("--seconds", type=int, default=60)
    one.add_argument("--verbose", action="store_true")
    two = commands.add_parser("check")
    two.add_argument("--reports", required=True)
    arguments = parser.parse_args()
    if arguments.command == "check":
        return check(arguments)
    if arguments.backend != "none" and not arguments.jar:
        parser.error("--jar is needed unless --backend is none")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    return run(arguments)


if __name__ == "__main__":
    sys.exit(main())
