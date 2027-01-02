#!/usr/bin/env bash
# The box's real smoothness, from the TV app's own frame_stats in the logs the boxes send the hub
# (diagnostics/, every 120 frames of real use): nothing is run on the box.
#   scripts/tv-emulator/boxframes.sh <profile> [days]     (default: the last 14 days)
# Writes profiles/<profile>/frames.txt: the medians of p50 and p90 frame time (ms) and the share of
# slow frames (over 16.7 ms, a missed refresh), over every record from boxes of this model.
# Needs HUB_SSH (the hub's machine, as ssh takes it: "user@address", options too) and, if the hub's folder
# isn't /share/media-hub there, HUB_DIAGNOSTICS: in local.conf or the environment.
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: boxframes.sh <profile> [days]"
load_profile "$1"
[ -n "${HUB_SSH:-}" ] || die "Set HUB_SSH (the hub's machine) in $HERE/local.conf"
DAYS="${2:-14}"
SINCE=$(date -u -d "-$DAYS days" +%Y-%m-%dT%H)
# The hub names a box "<manufacturer> <model>"; the TV app's folder is the one without "(Music)".
# shellcheck disable=SC2086
ssh $HUB_SSH "cd ${HUB_DIAGNOSTICS:-/share/media-hub/diagnostics}; for d in */; do grep -qx '  \"name\": \"onn $MODEL\",' \$d/box.json 2>/dev/null && cat \$d/*.log; done | grep frame_stats" |
    awk -v since="$SINCE" '$1 >= since' > "$PDIR/frames-raw.tmp"
[ -s "$PDIR/frames-raw.tmp" ] || die "No frame_stats from $MODEL in the last $DAYS days"
frame_medians() {  # frame_medians < frame_stats lines
    awk '{for(i=1;i<=NF;i++){split($i,kv,"="); v[kv[1]]=kv[2]}; n++; p50[n]=v["total_p50"]; p90[n]=v["total_p90"]; slow[n]=v["slow"]/v["frames"]*100}
        function med(a,  i,j,t,k) {for(i=1;i<=n;i++) for(j=i+1;j<=n;j++) if (a[j]<a[i]) {t=a[i];a[i]=a[j];a[j]=t}; return a[int((n+1)/2)]}
        END {printf "frames_p50_ms %.1f\nframes_p90_ms %.1f\nframes_slow_pct %.0f\nframes_records %d\n", med(p50), med(p90), med(slow), n}'
}
frame_medians < "$PDIR/frames-raw.tmp" > "$PDIR/frames.txt"
rm -f "$PDIR/frames-raw.tmp"
echo "$PROFILE, real use over $DAYS days:"; sed 's/^/  /' "$PDIR/frames.txt"
