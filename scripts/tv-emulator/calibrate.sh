#!/usr/bin/env bash
# Finds how much to slow a profile's emulator so it runs the processor tests at the box's speed, and
# keeps it in profiles/<profile>/emu.conf (RUN). Takes about 5 minutes; the PC should be otherwise quiet.
#   scripts/tv-emulator/calibrate.sh <profile>
# The fit is on the tests that look like app work (MATCH below): the emulator's processor is a
# different kind (x86, wider math units), so each test slows differently and one setting can't match
# them all. compare.sh shows how close each lands.
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: calibrate.sh <profile>"
load_profile "$1"
[ -f "$PDIR/bench.txt" ] || die "No box benchmark: capture.sh <box-ip> $PROFILE"
MATCH="cpu_hash_ms cpu_alloc_ms cpu_strings_ms cpu_memcopy_ms cpu_hash4_ms"

# How much slower the box is than these numbers: the geometric mean of box/emulator over MATCH.
slower_by() {
    awk -v m="$MATCH" 'BEGIN {n=split(m,k," "); for(i=1;i<=n;i++) want[k[i]]=1}
        FNR==NR {box[$1]=$2; next} ($1 in want) && $2>0 {s+=log(box[$1]/$2); c++} END {printf "%.4f", exp(s/c)}' "$PDIR/bench.txt" "$1"
}

bash "$HERE/start.sh" "$PROFILE" --free >/dev/null
run_bench "$SERIAL" 3 > "$PDIR/emu-free.txt"
f=$(slower_by "$PDIR/emu-free.txt")
run=$(awk -v f="$f" 'BEGIN {r=1/f; if (r>1) r=1; if (r<0.05) r=0.05; printf "%.3f", r}')
echo "At full speed the emulator is ${f}x the box's speed: trying RUN=$run"
for round in 1 2; do
    sed -i '/^RUN=/d' "$PDIR/emu.conf" 2>/dev/null || true; echo "RUN=$run" >> "$PDIR/emu.conf"
    load_profile "$PROFILE"
    bash "$HERE/start.sh" "$PROFILE" >/dev/null
    sleep 3
    run_bench "$SERIAL" 3 > "$PDIR/emu-slowed.txt"
    off=$(slower_by "$PDIR/emu-slowed.txt")   # >1: still too fast
    echo "  round $round: RUN=$run is ${off}x the box's speed"
    run=$(awk -v r="$run" -v o="$off" 'BEGIN {r=r/o; if (r>1) r=1; if (r<0.05) r=0.05; printf "%.3f", r}')
done
sed -i '/^RUN=/d' "$PDIR/emu.conf"; echo "RUN=$run" >> "$PDIR/emu.conf"
load_profile "$PROFILE"
bash "$HERE/start.sh" "$PROFILE" >/dev/null
sleep 3
run_bench "$SERIAL" 3 > "$PDIR/emu-slowed.txt"
echo "Kept RUN=$run in emu.conf"
bash "$HERE/compare.sh" "$PROFILE" --saved
