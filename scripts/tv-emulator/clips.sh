#!/usr/bin/env bash
# Records the antenna clips the decoding test uses, 15 s each, into clips/ (not in git: broadcast TV).
# Kept once recorded; delete clips/ to record again. Uses one tuner for 15 s per clip.
#   ch41.1.ts  HD MPEG-2 (most antenna channels)   ch41.3.ts  SD MPEG-2   ch16.2.ts  H.264
. "$(dirname "$0")/lib.sh"
TUNER="${HDHOMERUN:-}"; [ -n "$TUNER" ] || die "Set HDHOMERUN (the tuner's address) in $HERE/local.conf"
mkdir -p "$HERE/clips"
for c in 41.1 41.3 16.2; do
    f="$HERE/clips/ch$c.ts"
    [ -s "$f" ] && continue
    curl -sf -o "$(win "$f")" "http://$TUNER:5004/auto/v$c?duration=15" || { rm -f "$f"; die "Couldn't record $c (tuners busy?)"; }
    echo "recorded $f ($(( $(wc -c < "$f") / 1024 )) KB)"
done
