#!/usr/bin/env bash
# Scroll the channel list on the box and print the app's own frame_stats (see FrameStats.kt).
# Usage: scripts/scrollbench.sh [device] [presses]
set -euo pipefail
BOX="${1:-emulator-5556}"; [[ "$BOX" == *:* || "$BOX" == emulator-* ]] || BOX="$BOX:5555"; N="${2:-40}"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb -s $BOX"
$ADB logcat -c
$ADB shell am force-stop app.tv
$ADB shell am start -n app.tv/.ui.MainActivity >/dev/null
for _ in $(seq 1 60); do $ADB logcat -d -s TV:* | grep -q "channel_list_shown\|load_failed" && break; sleep 0.5; done
sleep 4
$ADB logcat -c
$ADB shell "for i in \$(seq 1 $N); do input keyevent 20; done; for i in \$(seq 1 $N); do input keyevent 19; done"
sleep 1
$ADB logcat -d -s TV:* | grep frame_stats | sed -E 's/.*frame_stats //'
