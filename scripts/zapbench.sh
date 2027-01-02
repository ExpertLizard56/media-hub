#!/usr/bin/env bash
# Tune the first channel in the list, then channel-up through N more, DWELL seconds each, and
# summarise what the app logged: time to first picture and to playing, formats, decoders, stalls.
# Usage: scripts/zapbench.sh [device] [zaps] [dwell-seconds]
set -euo pipefail
BOX="${1:-emulator-5556}"; [[ "$BOX" == *:* || "$BOX" == emulator-* ]] || BOX="$BOX:5555"; N="${2:-8}"; DWELL="${3:-10}"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb -s $BOX"
$ADB shell am force-stop app.tv
$ADB shell am start -n app.tv/.ui.MainActivity >/dev/null
sleep 22
$ADB logcat -c
$ADB shell input keyevent 23
sleep "$DWELL"
for _ in $(seq 1 "$N"); do $ADB shell input keyevent 167; sleep "$DWELL"; done
$ADB shell input keyevent 4
sleep 1
LOG=$(MSYS_NO_PATHCONV=1 $ADB logcat -d -s TV:*)
stats() { sort -n | awk -v label="$1" '{a[NR]=$1; s+=$1} END {if (NR) printf "%-14s n=%d  median=%d ms  mean=%d ms  max=%d ms\n", label, NR, a[int((NR+1)/2)], s/NR, a[NR]}'; }
echo "$LOG" | grep -oE "channel_first_frame .*ttff_ms=[0-9]+" | grep -oE "ttff_ms=[0-9]+" | cut -d= -f2 | stats "first picture"
echo "$LOG" | grep -oE "channel_playing .* ms=[0-9]+" | grep -oE " ms=[0-9]+" | cut -d= -f2 | stats "playing"
echo "switches: $(echo "$LOG" | grep -c channel_switch)  stalls: $(echo "$LOG" | grep -c buffer_underrun)  errors: $(echo "$LOG" | grep -c stream_error)  no-picture: $(echo "$LOG" | grep -c stream_no_picture)"
echo "$LOG" | grep -oE "video_decoder=[^ ]+ audio_decoder=[^ ]+" | sort | uniq -c
echo "$LOG" | grep -E "buffer_underrun|stream_error|dropped_frames" | sed -E 's/.*TV *: //' | head -8
