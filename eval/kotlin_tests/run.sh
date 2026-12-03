#!/usr/bin/env bash
# Compiles the plain-Kotlin fusion engine with its tests and runs them (needs kotlinc + java).
# Usage: bash eval/kotlin_tests/run.sh [RIDE_DIR]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
ENGINE="$ROOT/app/rider/src/main/java/dtu/rider/fusion/FusionEngine.kt"
OUT="$(mktemp -d)"
kotlinc "$ENGINE" "$HERE/EdgeTests.kt" -include-runtime -d "$OUT/edge.jar"
java -jar "$OUT/edge.jar"
if [ $# -ge 1 ]; then
  kotlinc "$ENGINE" "$HERE/ReplayTest.kt" -include-runtime -d "$OUT/replay.jar"
  java -jar "$OUT/replay.jar" "$1"
fi
