#!/usr/bin/env bash
# Stops a profile's emulator (and its slowing). scripts/tv-emulator/stop.sh <profile>
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: stop.sh <profile>"
load_profile "$1"
powershell -NoProfile -ExecutionPolicy Bypass -File "$(win "$HERE/throttle.ps1")" -Avd "$AVD" -Stop >/dev/null
sleep 2
"$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 && echo "Stopped $AVD" || echo "$AVD wasn't running"
