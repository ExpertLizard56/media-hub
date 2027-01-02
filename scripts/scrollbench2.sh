#!/usr/bin/env bash
# Scroll the channel list like a held D-pad (N presses down, N up) and report what the viewer sees:
# the share of janky frames and frame-time percentiles from Android's own gfxinfo, over the whole run.
# Usage: scripts/scrollbench2.sh [device] [presses] [runs] [guide]   (guide: start inside the guide, Right first)
set -euo pipefail
BOX="${1:-emulator-5556}"; [[ "$BOX" == *:* || "$BOX" == emulator-* ]] || BOX="$BOX:5555"; N="${2:-40}"; RUNS="${3:-2}"; GUIDE="${4:-}"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb -s $BOX"
$ADB shell am force-stop app.tv
$ADB shell am start -n app.tv/.ui.MainActivity >/dev/null
sleep 22
[ -n "$GUIDE" ] && $ADB shell input keyevent 22 && sleep 1
for run in $(seq 1 "$RUNS"); do
  $ADB shell dumpsys gfxinfo app.tv reset >/dev/null
  $ADB shell "for i in \$(seq 1 $N); do input keyevent 20; done; for i in \$(seq 1 $N); do input keyevent 19; done"
  sleep 1
  $ADB shell dumpsys gfxinfo app.tv | grep -E "Total frames rendered|Janky frames:|50th|90th|95th|99th" | head -6 | tr -s ' ' | paste -sd'|' | sed "s/^/run $run: /"
done
