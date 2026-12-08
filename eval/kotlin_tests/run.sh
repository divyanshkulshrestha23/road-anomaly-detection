#!/usr/bin/env bash
# Compiles the plain-Kotlin parts of the app (fusion engine, crash rule) with their tests and runs them.
# Needs kotlinc + java (kotlinc is looked up on PATH, then /opt/kotlinc/bin).
# Usage: bash eval/kotlin_tests/run.sh [RIDE_DIR ...]   (ride folders are also replayed)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
KOTLINC="$(command -v kotlinc || echo /opt/kotlinc/bin/kotlinc)"
SRC="$ROOT/app/rider/src/main/java/dtu/rider"
ENGINE="$SRC/fusion/FusionEngine.kt"; CRASH="$SRC/accident/CrashRule.kt"
OUT="$(mktemp -d)"
"$KOTLINC" -nowarn "$ENGINE" "$HERE/EdgeTests.kt" -include-runtime -d "$OUT/edge.jar"
java -jar "$OUT/edge.jar"
"$KOTLINC" -nowarn "$CRASH" "$HERE/CrashTests.kt" -include-runtime -d "$OUT/crash.jar"
java -jar "$OUT/crash.jar"
if [ $# -ge 1 ]; then
  "$KOTLINC" -nowarn "$ENGINE" "$HERE/ReplayTest.kt" -include-runtime -d "$OUT/replay.jar"
  "$KOTLINC" -nowarn "$CRASH" "$HERE/CrashReplay.kt" -include-runtime -d "$OUT/crash_replay.jar"
  for d in "$@"; do
    echo "== $d"
    java -jar "$OUT/replay.jar" "$d" || true
    java -jar "$OUT/crash_replay.jar" "$d"
    java -jar "$OUT/crash_replay.jar" "$d" test
  done
fi
