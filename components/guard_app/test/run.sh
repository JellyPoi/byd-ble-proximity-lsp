#!/bin/bash
# Host-side pure-logic tests (no Android SDK needed; JDK 17 javac/java on PATH or JDK_HOME set)
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$DIR/.."
OUT="$ROOT/build/test"
rm -rf "$OUT"; mkdir -p "$OUT"
JC="${JDK_HOME:+$JDK_HOME/bin/}javac"
J="${JDK_HOME:+$JDK_HOME/bin/}java"
"$JC" -encoding UTF-8 -d "$OUT" \
  "$ROOT/src/com/byd/proxguard/Thresholds.java" \
  "$ROOT/src/com/byd/proxguard/LockRules.java" \
  "$ROOT/src/com/byd/proxguard/PiGate.java" \
  "$ROOT/src/com/byd/proxguard/PullGate.java" \
  "$ROOT/src/com/byd/proxguard/UsageFormat.java" \
  "$ROOT/src/com/byd/proxguard/ConnectRules.java" \
  "$ROOT/src/com/byd/proxguard/CdmRules.java" \
  "$DIR/GuardLogicTest.java"
"$J" -cp "$OUT" com.byd.proxguard.GuardLogicTest
