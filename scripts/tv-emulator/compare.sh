#!/usr/bin/env bash
# The box beside its emulator, test by test: scripts/tv-emulator/compare.sh <profile> [--saved]
# Benchmarks the running emulator now (--saved: uses the last calibrate.sh run) and prints each test's
# time on both and how far apart (+30% = the emulator takes 30% longer than the box).
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: compare.sh <profile> [--saved]"
load_profile "$1"
[ "${2:-}" = --saved ] || run_bench "$SERIAL" 3 > "$PDIR/emu-slowed.txt"
echo "$PROFILE ($MODEL, $SOC) vs emulator $AVD at RUN=$RUN"
awk 'FNR==NR {box[$1]=$2; next} {printf "  %-16s box %5d ms   emulator %5d ms   %+4.0f%%\n", $1, box[$1], $2, ($2/box[$1]-1)*100}' \
    "$PDIR/bench.txt" "$PDIR/emu-slowed.txt"
