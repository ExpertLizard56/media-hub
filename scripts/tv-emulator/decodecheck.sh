#!/usr/bin/env bash
# Does a stream's picture and sound decode on the box's own chips, and how does that compare with the
# emulator? The part the emulator can't copy (the boxes decode video and Dolby sound in hardware; the
# emulator has no Dolby decoder at all), checked on the real box with nothing on its screen: the clip
# goes to the box and is decoded there in the background (bench/Bench.java decode and audio: no app,
# no picture, no sound, no keys), so it is safe on any box.
#   scripts/tv-emulator/decodecheck.sh <profile> <source> [frames]
# source: ch:41.1 (15 s recorded from the antenna), http://… (15 s of a stream), or a file on the PC.
# Prints the decoder each one picked, how long it took to open and to give the first picture or sound,
# how many frames a second it decodes (live TV needs 30; 60 for 60 fps channels), and realtime_x: how
# many times faster than playing speed (1 or more keeps up).
. "$(dirname "$0")/lib.sh"
[ $# -ge 2 ] || die "usage: decodecheck.sh <profile> <ch:N.N | http://… | file> [frames]"
load_profile "$1"
SRC="$2"; FRAMES="${3:-2000}"
TMP=$(mktemp -d); CLIP="$TMP/clip.ts"
case "$SRC" in
    ch:*) [ -n "${HDHOMERUN:-}" ] || die "Set HDHOMERUN (the tuner's address) in $HERE/local.conf"
          for _ in 1 2 3; do curl -sf -o "$(win "$CLIP")" "http://$HDHOMERUN:5004/auto/v${SRC#ch:}?duration=15" && break; sleep 5; done
          [ -s "$CLIP" ] || die "Couldn't record ${SRC#ch:} (tuners busy?)" ;;
    http*) curl -s -m 15 -o "$(win "$CLIP")" "$SRC" || [ -s "$CLIP" ] || die "Couldn't read $SRC" ;;
    *) [ -f "$SRC" ] || die "No file $SRC"; cp "$SRC" "$CLIP" ;;
esac
echo "$SRC: $(( $(wc -c < "$CLIP") / 1024 )) KB"

decode_on() {  # decode_on <serial> <label>: "key value" lines, numbers the median of 3 runs
    "$ADB" -s "$1" push "$(bench_dex)" /data/local/tmp/bench.dex >/dev/null
    "$ADB" -s "$1" push "$(win "$CLIP")" /data/local/tmp/check.ts >/dev/null
    local run="app_process -cp /data/local/tmp/bench.dex / Bench"
    for _ in 1 2 3; do
        "$ADB" -s "$1" shell "$run decode /data/local/tmp/check.ts $FRAMES; $run audio /data/local/tmp/check.ts" | tr -d '\r'
    done > "$TMP/$2.txt"
    "$ADB" -s "$1" shell rm /data/local/tmp/check.ts
    { grep '_codec \|_error ' "$TMP/$2.txt" | sort -u | awk '{k=$1; $1=""; print k, substr($0,2)}' | sed 's/ /|/'
      grep -v '_codec \|_error ' "$TMP/$2.txt" | median_lines /dev/stdin | sed 's/ /|/'; } > "$TMP/$2.sum"
}

need_box
for i in $(seq 1 20); do box_busy "$BOX" || break; [ "$i" = 1 ] && echo "The box is playing something: waiting"; sleep 30; done
box_busy "$BOX" && die "The box is still playing: try later"
decode_on "$BOX" box
if "$ADB" -s "$SERIAL" get-state >/dev/null 2>&1; then decode_on "$SERIAL" emulator; else echo "emulator|not running" > "$TMP/emulator.sum"; fi
printf "  %-22s %-44s %s\n" "" "box ($SOC)" "emulator ($AVD)"
awk -F'|' 'FNR==NR {b[$1]=$2; if (!($1 in seen)) {seen[$1]=1; order[++n]=$1}; next}
    {e[$1]=$2; if (!($1 in seen)) {seen[$1]=1; order[++n]=$1}}
    END {for (i=1;i<=n;i++) {k=order[i]; printf "  %-22s %-44s %s\n", k, (k in b ? b[k] : "-"), (k in e ? e[k] : "-")}}' \
    "$TMP/box.sum" "$TMP/emulator.sum"
rm -rf "$TMP"
