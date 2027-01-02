#!/usr/bin/env bash
# How smooth the TV app is on a profile's emulator, beside the box's real use (boxframes.sh):
#   scripts/tv-emulator/uibench.sh <profile> [rounds]     (default 3 rounds)
# Each round opens the TV app, waits for its channel list, scrolls down and up through it with the
# remote's arrows and reads the app's frame_stats, as scripts/scrollbench.sh does on a box. Emulator
# only: these are key presses. The box's numbers come from real watching, which is lighter than
# non-stop scrolling, so expect the emulator's to be a little worse when the speed matches.
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: uibench.sh <profile> [rounds]"
load_profile "$1"
ROUNDS="${2:-3}"
E=("$ADB" -s "$SERIAL")
"${E[@]}" get-state >/dev/null 2>&1 || die "$AVD isn't running: start.sh $PROFILE"
: > "$PDIR/emu-frames-raw.tmp"
for r in $(seq 1 "$ROUNDS"); do
    "${E[@]}" logcat -c
    "${E[@]}" shell am force-stop app.tv
    "${E[@]}" shell am start -n app.tv/.ui.MainActivity >/dev/null
    for _ in $(seq 1 120); do "${E[@]}" logcat -d -s TV:* | grep -q "channel_list_shown\|load_failed" && break; sleep 0.5; done
    sleep 4
    "${E[@]}" logcat -c
    "${E[@]}" shell 'for i in $(seq 1 40); do input keyevent 20; done; for i in $(seq 1 40); do input keyevent 19; done'
    sleep 2
    "${E[@]}" logcat -d -s TV:* | grep frame_stats | sed -E 's/.*frame_stats /x frame_stats /' >> "$PDIR/emu-frames-raw.tmp"
done
"${E[@]}" shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null
[ -s "$PDIR/emu-frames-raw.tmp" ] || die "The TV app logged no frame_stats (no channel list? set its source first)"
awk '{for(i=1;i<=NF;i++){split($i,kv,"="); v[kv[1]]=kv[2]}; n++; p50[n]=v["total_p50"]; p90[n]=v["total_p90"]; slow[n]=v["slow"]/v["frames"]*100}
    function med(a,  i,j,t) {for(i=1;i<=n;i++) for(j=i+1;j<=n;j++) if (a[j]<a[i]) {t=a[i];a[i]=a[j];a[j]=t}; return a[int((n+1)/2)]}
    END {printf "frames_p50_ms %.1f\nframes_p90_ms %.1f\nframes_slow_pct %.0f\nframes_records %d\n", med(p50), med(p90), med(slow), n}' \
    "$PDIR/emu-frames-raw.tmp" > "$PDIR/emu-frames.txt"
rm -f "$PDIR/emu-frames-raw.tmp"
echo "$PROFILE: the TV app's frames, box (real use) vs emulator $AVD at RUN=$RUN"
if [ -f "$PDIR/frames.txt" ]; then
    awk 'FNR==NR {b[$1]=$2; next} {printf "  %-16s box %6s   emulator %6s\n", $1, b[$1], $2}' "$PDIR/frames.txt" "$PDIR/emu-frames.txt"
else
    sed 's/^/  /' "$PDIR/emu-frames.txt"; echo "  (no box numbers yet: boxframes.sh $PROFILE)"
fi
