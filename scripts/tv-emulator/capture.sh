#!/usr/bin/env bash
# Captures a real box as a profile, by reading only: nothing is pressed or shown on its TV.
#   scripts/tv-emulator/capture.sh <box-ip> <profile> [--no-bench]
# e.g. capture.sh 192.168.1.60 onn-4k-pro-s905x4. Writes profiles/<profile>/:
#   profile.conf   what the box is (model, chip, graphics, memory, screen, app memory limits, network)
#   bench.txt      the processor tests (bench/Bench.java), median of 5 runs
#   codecs.txt     its video decoders; decode.txt: decoding the antenna clips on its own chip
#   apps-*.txt     apps on it, turned off, and removed; settings.txt: launcher, key services, screensaver
# The benchmarks wait while the box is playing something (they'd make it stutter); --no-bench skips them.
. "$(dirname "$0")/lib.sh"
[ $# -ge 2 ] || die "usage: capture.sh <box-ip> <profile> [--no-bench]"
IP="$1"; NAME="$2"; BOX="$IP:5555"; DIR="$PROFILES/$NAME"
mkdir -p "$DIR"
"$ADB" connect "$BOX" >/dev/null
sh_() { "$ADB" -s "$BOX" shell "$@" | tr -d '\r'; }

echo "Reading $BOX"
# Android's own view of the network in use: "ETHERNET ... 100000Kbps" becomes ethernet-100Mb.
NET=$(sh_ 'dumpsys connectivity' 2>/dev/null | grep -m1 -o 'Transports: [A-Z]*.*LinkDnBandwidth>=[0-9]*' |
    sed -E 's/Transports: ([A-Z]+).*LinkDnBandwidth>=([0-9]+)/\1 \2/' | awk '{print ($1=="ETHERNET" ? "ethernet-" $2/1000 "Mb" : "wifi")}')
echo "BOX_IP=$IP" > "$DIR/box.local"  # not in git
cat > "$DIR/profile.conf" <<EOF
# Captured on $(date +%Y-%m-%d) by capture.sh. What the box is; emu.conf is how the emulator matches it.
MODEL="$(sh_ getprop ro.product.model)"
DEVICE=$(sh_ getprop ro.product.device)
SOC=$(sh_ getprop ro.soc.model)
GPU="$(sh_ dumpsys SurfaceFlinger 2>/dev/null | grep -m1 '^GLES:' | cut -d, -f2 | sed 's/^ //')"
CPU_CORES=$(sh_ nproc)
CPU_MAX_MHZ=$(( $(sh_ cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq) / 1000 ))
ABI=$(sh_ getprop ro.product.cpu.abilist)
SDK_LEVEL=$(sh_ getprop ro.build.version.sdk)
BUILD=$(sh_ getprop ro.build.id)
RAM_MB=$(( $(sh_ grep MemTotal /proc/meminfo | awk '{print $2}') / 1024 ))
SCREEN=$(sh_ wm size | awk '/Override/ {print $3}' | grep . || sh_ wm size | awk '{print $3}')
DENSITY=$(sh_ wm density | awk '/Override/ {print $3}' | grep . || sh_ wm density | awk '{print $3}')
HEAP_GROWTH_LIMIT=$(sh_ getprop dalvik.vm.heapgrowthlimit)
HEAP_SIZE=$(sh_ getprop dalvik.vm.heapsize)
NETWORK=$NET
EOF
sh_ pm list packages | sed 's/package://' | sort > "$DIR/apps-on.txt"
sh_ pm list packages -d | sed 's/package://' | sort > "$DIR/apps-off.txt"
sh_ pm list packages -u | sed 's/package://' | sort | comm -23 - "$DIR/apps-on.txt" > "$DIR/apps-removed.txt"
{
    echo "home $(sh_ cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN | tail -1)"
    echo "accessibility $(sh_ settings get secure enabled_accessibility_services)"
    echo "screensaver $(sh_ settings get secure screensaver_components)"
    echo "animation $(sh_ settings get global window_animation_scale) $(sh_ settings get global transition_animation_scale) $(sh_ settings get global animator_duration_scale)"
} > "$DIR/settings.txt"
"$ADB" -s "$BOX" push "$(bench_dex)" /data/local/tmp/bench.dex >/dev/null
sh_ 'app_process -cp /data/local/tmp/bench.dex / Bench codecs' > "$DIR/codecs.txt"
echo "  $(grep -c . "$DIR/codecs.txt") video decoders, $(wc -l < "$DIR/apps-on.txt") apps"

[ "${3:-}" = --no-bench ] && { echo "Skipped the benchmarks"; exit 0; }
for i in $(seq 1 60); do box_busy "$BOX" || break; [ "$i" = 1 ] && echo "  playing something: waiting for it to stop"; sleep 30; done
box_busy "$BOX" && die "Still playing after 30 min: run again later (or --no-bench)"
echo "Benchmarking (processor ~1 min, then decoding the clips)"
run_bench "$BOX" 5 > "$DIR/bench.txt"
bash "$HERE/clips.sh" >/dev/null
: > "$DIR/decode.txt"
for clip in "$HERE"/clips/*.ts; do
    c=$(basename "$clip")
    "$ADB" -s "$BOX" push "$(win "$clip")" /data/local/tmp/ >/dev/null
    for r in 1 2 3; do sh_ "app_process -cp /data/local/tmp/bench.dex / Bench decode /data/local/tmp/$c 2000" | sed "s/^/$c /"; done > "$DIR/decode-runs.tmp"
    grep decode_codec "$DIR/decode-runs.tmp" | head -1 >> "$DIR/decode.txt"
    grep -v decode_codec "$DIR/decode-runs.tmp" | awk '{print $1"_"$2, $3}' > "$DIR/decode-one.tmp"
    median_lines "$DIR/decode-one.tmp" >> "$DIR/decode.txt"
    sh_ "rm /data/local/tmp/$c"
done
rm -f "$DIR"/*.tmp
cat "$DIR/bench.txt"
echo "Profile $NAME captured in $DIR"
