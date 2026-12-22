#!/usr/bin/env python3
"""Open a real game client in singleplayer and check that ItemGraph records there.

Usage: python3 tools/test_singleplayer.py fabric|neoforge

Needs a display; on a server use `xvfb-run -a`. The check
1. lets a dedicated server create a world in a fresh temporary directory,
2. opens that world in the game client, where a data pack runs a hopper and a falling block,
3. quits the game normally and reads the history that must now be inside the world.
"""

from __future__ import annotations

import json
import os
import shutil
import signal
import sqlite3
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OPTIONS = "onboardAccessibility:false\npauseOnLostFocus:false\ntutorialStep:none\nrenderDistance:4\nmaxFps:30\n"
SCENE = """fill -2 200 -2 6 200 6 minecraft:stone
setblock 0 202 0 minecraft:chest{Items:[{Slot:0b,id:"minecraft:bread",count:16}]}
setblock 0 201 0 minecraft:hopper[facing=east]
setblock 1 201 0 minecraft:chest
setblock 4 205 4 minecraft:sand
say singleplayer scene placed
"""


def write_data_pack(world: Path) -> None:
    pack = world / "datapacks" / "singleplayer_check"
    functions = pack / "data" / "igcheck" / "function"
    tags = pack / "data" / "minecraft" / "tags" / "function"
    functions.mkdir(parents=True)
    tags.mkdir(parents=True)
    (pack / "pack.mcmeta").write_text(json.dumps(
        {"pack": {"pack_format": 48, "description": "ItemGraph singleplayer check"}}), encoding="utf-8")
    (tags / "load.json").write_text(json.dumps({"values": ["igcheck:load"]}), encoding="utf-8")
    (functions / "load.mcfunction").write_text(
        "forceload add 0 0\nschedule function igcheck:scene 10s\n", encoding="utf-8")
    (functions / "scene.mcfunction").write_text(SCENE, encoding="utf-8")


def game_process(run_directory: Path) -> int | None:
    """The Java process that runs in this check's own directory, never any other game."""
    for entry in Path("/proc").iterdir():
        if not entry.name.isdigit():
            continue
        try:
            if ((entry / "cwd").resolve() == run_directory.resolve()
                    and Path(os.readlink(entry / "exe")).name == "java"):
                return int(entry.name)
        except OSError:
            continue
    return None


def run_game(task: str, check_directory: Path, name: str, marker: str, extra_seconds: int) -> str:
    """Runs a Gradle game task until its log shows the marker, then quits the game normally."""
    run_directory = check_directory / name
    log_path = check_directory / f"{name}.out"
    command = [str(ROOT / "gradlew"), task, "--no-daemon",
               f"-PitemgraphSingleplayerCheckDirectory={check_directory}"]
    with log_path.open("w", encoding="utf-8") as log:
        gradle = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT,
                                  stdin=subprocess.DEVNULL, start_new_session=True)
        try:
            deadline = time.monotonic() + 420
            while marker not in log_path.read_text(encoding="utf-8", errors="replace"):
                if gradle.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError(f"{task} did not reach '{marker}'")
                time.sleep(1)
            time.sleep(extra_seconds)
            process = game_process(run_directory)
            if process is None:  # it crashed or quit
                raise RuntimeError(f"{task} stopped on its own")
            os.kill(process, signal.SIGTERM)
            gradle.wait(timeout=90)
        finally:
            if gradle.poll() is None:
                os.killpg(gradle.pid, signal.SIGKILL)
    return log_path.read_text(encoding="utf-8", errors="replace")


def check_history(client: Path) -> list[str]:
    database = client / "saves" / "world" / "itemgraph" / "itemgraph.db"
    problems = []
    if (client / "itemgraph" / "itemgraph.db").exists():
        problems.append("history was written to the shared game directory instead of the world")
    if not database.is_file():
        return problems + [f"no history inside the world: {database}"]
    connection = sqlite3.connect(database)
    try:
        moved = connection.execute(
            "SELECT COALESCE(SUM(o.amount), 0) FROM ig_observations o JOIN ig_nodes n ON n.id = o.target_node_id"
            " WHERE o.action_type = 'HOPPER_INSERT' AND n.x = 1 AND n.y = 201 AND n.z = 0").fetchone()[0]
        audits = dict(connection.execute(
            "SELECT event_type, COUNT(*) FROM ig_audit_events GROUP BY event_type").fetchall())
    finally:
        connection.close()
    print(f"bread into the second chest: {moved}; audit rows: {audits}")
    if moved != 16:
        problems.append(f"the hopper moved 16 bread into the second chest, but {moved} were recorded")
    for event_type in ("PLAYER_JOIN", "FALLING_BLOCK_CHANGE"):
        if not audits.get(event_type):
            problems.append(f"no {event_type} recorded")
    return problems


def main() -> int:
    if len(sys.argv) != 2 or sys.argv[1] not in ("fabric", "neoforge"):
        print(__doc__, file=sys.stderr)
        return 2
    loader = sys.argv[1]
    check_directory = Path(tempfile.mkdtemp(prefix=f"itemgraph-singleplayer-{loader}-"))
    server, client = check_directory / "server", check_directory / "client"
    server.mkdir()
    (client / "saves").mkdir(parents=True)
    (server / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (server / "server.properties").write_text(
        "level-type=minecraft\\:flat\nview-distance=4\nserver-port=25599\nonline-mode=false\n", encoding="utf-8")
    (client / "options.txt").write_text(OPTIONS, encoding="utf-8")

    try:
        run_game(f":{loader}:runServer", check_directory, "server", "Done (", 1)
        shutil.copytree(server / "world", client / "saves" / "world")
        write_data_pack(client / "saves" / "world")
        output = run_game(f":{loader}:runClient", check_directory, "client", "singleplayer scene placed", 20)
        problems = check_history(client)
        problems += [line for line in output.splitlines()
                     if ("/ERROR]" in line or "/FATAL]" in line) and "itemgraph" in line.lower()]
    except (RuntimeError, OSError, subprocess.TimeoutExpired, sqlite3.Error) as failure:
        problems = [str(failure)]
        for name in ("server", "client"):
            log = check_directory / f"{name}.out"
            if log.is_file():
                print(f"--- end of the {name} log ---\n{log.read_text(errors='replace')[-6000:]}", file=sys.stderr)
    for problem in problems:
        print(f"FAIL: {problem}", file=sys.stderr)
    print(f"{loader} singleplayer: {'failed' if problems else 'passed'} (files: {check_directory})")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
