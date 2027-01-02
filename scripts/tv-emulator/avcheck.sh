#!/usr/bin/env bash
# Is a 2026 Onn 4K Pro ready to pass a film's TrueHD through and show a disc's Dolby Vision in full
# (tv.md, On Demand), and what did the app's last films use? Reads only: getprop, dumpsys, files, a
# checksum and an app_process codec list (bench/Bench.java dolbyvision). No keys, nothing on its screen,
# so it is safe on any box.
#   scripts/tv-emulator/avcheck.sh <profile>
# PATCH_CHECK=<ONN4k-Lossless-Audio folder>: while the box's audio HAL is still stock, also pull it and
# check that kushmint's patch script turns it into exactly the patched HAL his module mounts (python3).
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: avcheck.sh <profile>"
load_profile "$1"
need_box
on_box() { "$ADB" -s "$BOX" shell "$1" | tr -d '\r'; }
yes_no() { if [ "$1" != 0 ]; then echo yes; else echo no; fi; }

# The audio HAL builds kushmint's module knows (its common/compat.sh, v2.3).
HAL_STOCK_US=bc26b0cda948f2021b35c7c2f95ced32809babc9bedc30a8e817deee2e91b228
HAL_PATCHED_US=5a9b8238a36f332eaa11a43130a210b7b26f68b388c5fc590f29c90bf8032b79
HAL_STOCK_CA=139a5fd567cddfb726669d0d4296817ebed4b17495c5af18e04064d184cb58e0
HAL_PATCHED_CA=2aaf74134edcf544c396540c1ae6a2b554a97a1c3c09f633ea5b02745ce82638
HAL=/vendor/lib/hw/audio.primary.amlogic.so

device=$(on_box 'getprop ro.product.device')
echo "box $BOX_IP: $device, firmware $(on_box 'getprop ro.build.version.incremental')"
[ "$device" = jarvis2 ] || { echo "Not a 2026 Onn 4K Pro: neither feature applies here"; exit 0; }

echo "-- TrueHD (kushmint's lossless sound module)"
hal=$(on_box "sha256sum $HAL" | cut -d' ' -f1)
case "$hal" in
    "$HAL_STOCK_US") echo "audio HAL: stock (US): the module isn't active" ;;
    "$HAL_PATCHED_US") echo "audio HAL: the module's patched build (US): active" ;;
    "$HAL_STOCK_CA") echo "audio HAL: stock (Canadian): the module isn't active" ;;
    "$HAL_PATCHED_CA") echo "audio HAL: the module's patched build (Canadian): active" ;;
    *) echo "audio HAL: a build the module doesn't know ($hal)" ;;
esac
echo "192 kHz helper loaded: $(yes_no "$(on_box 'ls -d /sys/module/t9015rate 2>/dev/null | wc -l')")"
echo "TrueHD in the audio policy (stock firmware lists it too): $(yes_no "$(on_box 'dumpsys media.audio_policy' | grep -c AUDIO_FORMAT_DOLBY_TRUEHD)")"
if [ -n "${PATCH_CHECK:-}" ] && [ "$hal" = "$HAL_STOCK_US" ]; then
    TMP=$(mktemp -d)
    "$ADB" -s "$BOX" pull "$HAL" "$(win "$TMP/stock.so")" >/dev/null
    python3 "$PATCH_CHECK/patch_hal_us.py" "$TMP/stock.so" "$TMP/patched.so" >/dev/null
    made=$(sha256sum "$TMP/patched.so" | cut -d' ' -f1)
    if [ "$made" = "$HAL_PATCHED_US" ]; then echo "patch check: the script makes exactly the module's patched HAL"
    else echo "patch check: MISMATCH, the script made $made"; fi
    rm -rf "$TMP"
fi

echo "-- Dolby Vision FEL (kushmint's Dolby Vision FEL module)"
on_box 'ls -lZ /dev/dvfel 2>/dev/null || echo "/dev/dvfel: missing: the module isn'"'"'t active"'
on_box 'v=$(cat /sys/module/dvfel/version 2>/dev/null) && echo "dvfel kernel module: $v"' || true
"$ADB" -s "$BOX" push "$(bench_dex)" /data/local/tmp/bench.dex >/dev/null
on_box 'app_process -cp /data/local/tmp/bench.dex / Bench dolbyvision'
echo "(the FEL player needs a hw=true one; profile 7 needn't be listed)"

echo "-- the app's last films (events.log)"
on_box 'grep -hE "fel_available|fel_library_missing|dolby_vision_fel|audio_output .*passthrough=|video_format|on_demand_cannot_decode" /sdcard/Android/data/app.tv/files/logs/events.log 2>/dev/null | tail -n 15' \
    | grep . || echo "nothing yet"
