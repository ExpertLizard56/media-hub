#!/usr/bin/env bash
# Starts a profile's emulator as the box: its network speed, and slowed to its
# processor speed (emu.conf's RUN, from calibrate.sh; throttle.ps1 runs in the background).
#   scripts/tv-emulator/start.sh <profile> [--free]     (--free: not slowed)
#   scripts/tv-emulator/stop.sh <profile>
# Waits until Android has started; already running, it only changes the slowing.
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: start.sh <profile> [--free]"
load_profile "$1"
FREE="${2:-}"

if ! "$ADB" devices | grep -q "^$SERIAL"; then
    args=(-avd "$AVD" -port "$PORT" -no-snapshot-save -no-boot-anim)
    # App memory limits can't be set: the emulator takes only qemu.* properties and Google's TV image
    # has no root. It gives apps 192 MB (576 large) against the boxes' 256 (384): stricter for most apps.
    # A box on 100 Mb Ethernet gets 100 Mb here too; Wi-Fi is left at full speed.
    case "${NETWORK:-}" in ethernet-*Mb) kbps=$(( ${NETWORK//[^0-9]/} * 1000 )); args+=(-netspeed "$kbps:$kbps") ;; esac
    "$EMULATOR" "${args[@]}" > "$TEMP/tv-emulator-$AVD.log" 2>&1 &
    echo "Starting $AVD ($PROFILE) on $SERIAL"
    "$ADB" -s "$SERIAL" wait-for-device
    for _ in $(seq 1 90); do [ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 3; done
    sleep 15   # the first minute after start-up is busy with Android's own jobs
fi

powershell -NoProfile -ExecutionPolicy Bypass -File "$(win "$HERE/throttle.ps1")" -Avd "$AVD" -Stop >/dev/null
sleep 2
if [ "$FREE" = --free ] || [ "$RUN" = 1 ]; then
    echo "$AVD runs at full speed"
else
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process powershell -WindowStyle Hidden -ArgumentList '-NoProfile','-ExecutionPolicy','Bypass','-File','$(win "$HERE/throttle.ps1")','-Avd','$AVD','-Run','$RUN','-PeriodMs','$PERIOD_MS','-Cores','$CPU_CORES'"
    echo "$AVD slowed to the box: runs $RUN of every $PERIOD_MS ms on $CPU_CORES cores"
fi
