#!/usr/bin/env bash
# Starts a real dedicated server with the jar that players download, lets a hopper move 16 bread
# into a chest and a block of sand fall, then reads ItemGraph's database. Development runs use
# readable Minecraft names, so only a real server proves that the released jar works.
#
# Usage: server-boot.sh <forge|neoforge|fabric> <loader-version> <itemgraph-jar> <grieflogger: none|1.2.4|2.0.0>
set -euo pipefail
LOADER="$1"; VERSION="$2"; JAR="$(realpath "$3")"; GRIEFLOGGER="$4"
MC=1.20.1
WORK="build/server-boot/${LOADER}-${VERSION}-${GRIEFLOGGER}"
rm -rf "$WORK"; mkdir -p "$WORK/mods"; cd "$WORK"

fetch() { curl -fsSL --retry 5 --retry-all-errors --max-time 300 -o "$1" "$2"; }
modrinth() { fetch "mods/$1" "https://cdn.modrinth.com/data/$2"; }

if [ "$LOADER" = fabric ]; then
  FAMILY=fabric
  if [ "$VERSION" = latest ]; then
    fetch loaders.json "https://meta.fabricmc.net/v2/versions/loader/${MC}"
    VERSION="$(python3 -c 'import json; print(next(v["loader"]["version"] for v in json.load(open("loaders.json")) if v["loader"]["stable"]))')"
  fi
  fetch server.jar "https://meta.fabricmc.net/v2/versions/loader/${MC}/${VERSION}/1.0.1/server/jar"
  if [ "$GRIEFLOGGER" = 2.0.0 ]; then # it needs this version
    modrinth fabric-api.jar P7dR8mSH/versions/yrEIcolH/fabric-api-0.92.13%2B1.20.1.jar
  else # the oldest version that ItemGraph accepts
    modrinth fabric-api.jar P7dR8mSH/versions/YG53rBmj/fabric-api-0.92.0%2B1.20.1.jar
  fi
  START=(java -Xmx2G -jar server.jar nogui)
else
  FAMILY=forge
  if [ "$LOADER" = forge ]; then
    MAVEN=https://maven.minecraftforge.net/net/minecraftforge/forge
  else
    MAVEN=https://maven.neoforged.net/releases/net/neoforged/forge
  fi
  fetch installer.jar "${MAVEN}/${MC}-${VERSION}/forge-${MC}-${VERSION}-installer.jar"
  timeout 600 java -jar installer.jar --installServer > installer.log 2>&1 || { tail -50 installer.log; exit 1; }
  echo '-Xmx2G' > user_jvm_args.txt
  START=(./run.sh nogui)
fi

case "${FAMILY}-${GRIEFLOGGER}" in
  *-none) ;;
  forge-1.2.4)
    modrinth grieflogger.jar 8oGVUFuX/versions/lXYmV1xl/grieflogger-1.2.4-1.20.1-forge.jar
    modrinth architectury.jar lhGA9TYQ/versions/1MKTLiiG/architectury-9.2.14-forge.jar
    modrinth configlib.jar LN9BxssP/versions/KT8WtKbg/supermartijn642configlib-1.1.8.1-forge-mc1.20.1.jar ;;
  forge-2.0.0)
    modrinth grieflogger.jar 8oGVUFuX/versions/AyAeyIcQ/grieflogger-forge-2.0.0.jar
    modrinth knot.jar V9WxBDCZ/versions/gHGYgcho/knot-forge-core-2.0.1.jar
    modrinth yamlconfig.jar L1FFB418/versions/mV1J9sfl/yamlconfig-forge-2.0.0.jar
    modrinth uilib.jar AOEDs9Al/versions/KDtjQQ7V/uilib-forge-2.0.0.jar ;;
  fabric-1.2.4)
    modrinth grieflogger.jar 8oGVUFuX/versions/hHiDy0Ap/grieflogger-1.2.4-1.20.1-fabric.jar
    modrinth architectury.jar lhGA9TYQ/versions/WbL7MStR/architectury-9.2.14-fabric.jar
    modrinth configlib.jar LN9BxssP/versions/q2fejzGk/supermartijn642configlib-1.1.8.2-fabric-mc1.20.1.jar ;;
  fabric-2.0.0)
    modrinth grieflogger.jar 8oGVUFuX/versions/ZspPZ7uJ/grieflogger-fabric-2.0.0.jar
    modrinth knot.jar V9WxBDCZ/versions/AKqWrIo6/knot-fabric-core-2.0.1.jar
    modrinth yamlconfig.jar L1FFB418/versions/Jrgo9m0Q/yamlconfig-fabric-2.0.0.jar
    modrinth uilib.jar AOEDs9Al/versions/uovciR51/uilib-fabric-2.0.0.jar ;;
  *) echo "Unknown GriefLogger version: ${GRIEFLOGGER}" >&2; exit 2 ;;
esac
cp "$JAR" mods/itemgraph.jar

echo 'eula=true' > eula.txt
cat > server.properties <<PROPS
online-mode=false
level-type=minecraft\:flat
spawn-monsters=false
max-tick-time=-1
server-port=${SERVER_PORT:-25565}
PROPS

mkfifo cmd
"${START[@]}" < cmd > server.out 2>&1 &
PID=$!
exec 3>cmd
# A crashed server must fail the checks below, not end this script silently.
trap '' PIPE
say() { echo "$1" >&3 || true; }
for _ in $(seq 1 240); do
  if grep -q 'Done (' server.out || ! kill -0 $PID 2>/dev/null; then break; fi
  sleep 1
done
if grep -q 'Done (' server.out; then
  say 'forceload add 0 0'
  say 'fill -2 200 -2 6 200 6 minecraft:stone'
  say 'setblock 0 202 0 minecraft:chest{Items:[{Slot:0b,id:"minecraft:bread",Count:16b}]}'
  say 'setblock 0 201 0 minecraft:hopper[facing=east]'
  say 'setblock 1 201 0 minecraft:chest'
  say 'setblock 4 205 4 minecraft:sand'
  sleep 15
  say 'ig status'
  # Forge 47.1.7 and 47.1.8 loop forever on mobs that use the default eye height.
  say 'execute positioned 0 210 0 summon minecraft:pig run say MOB_SPAWNED'
  sleep 2
  say 'stop'
fi
exec 3>&-
# Never wait forever: print where a hung server is stuck, then end it.
for _ in $(seq 1 60); do kill -0 $PID 2>/dev/null || break; sleep 1; done
if kill -0 $PID 2>/dev/null; then
  echo 'Server still running; thread dump, then kill'
  JAVA_PIDS="$(pgrep -P $PID java || true) $PID"
  for p in $JAVA_PIDS; do jstack "$p" 2>/dev/null | head -150 || true; done
  # shellcheck disable=SC2086
  kill -9 $JAVA_PIDS 2>/dev/null || true
fi
wait $PID 2>/dev/null || true

echo '----- server log (end) -----'
tail -60 server.out
fail() { echo "FAIL: $1"; exit 1; }
grep -q 'Done (' server.out || fail 'the server never finished starting'
grep -q 'MOB_SPAWNED' server.out || fail 'no mob could be spawned'
if grep -iE '/(ERROR|FATAL)\].*itemgraph|itemgraph.*(Exception|Error:)' logs/latest.log; then
  fail 'ItemGraph errors in the server log'
fi
python3 - <<'PY' || fail 'the recorded history is wrong'
import sqlite3, sys
db = sqlite3.connect("file:itemgraph/itemgraph.db?mode=ro", uri=True)
moved = db.execute(
    "SELECT COALESCE(SUM(o.amount), 0) FROM ig_observations o JOIN ig_nodes n ON n.id = o.target_node_id"
    " WHERE o.action_type = 'HOPPER_INSERT' AND n.x = 1 AND n.y = 201 AND n.z = 0").fetchone()[0]
falls = db.execute(
    "SELECT COUNT(*) FROM ig_audit_events WHERE event_type = 'FALLING_BLOCK_CHANGE'").fetchone()[0]
print(f"bread into the second chest: {moved} of 16; falling block changes: {falls}")
sys.exit(0 if moved == 16 and falls > 0 else 1)
PY
echo "PASS: ${LOADER} ${MC}-${VERSION}, GriefLogger ${GRIEFLOGGER}"
