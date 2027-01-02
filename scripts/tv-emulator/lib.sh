# Shared by the tv-emulator scripts (README.md). Sourced, not run.
set -euo pipefail
export MSYS_NO_PATHCONV=1
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
ADB="$SDK/platform-tools/adb"
[ -x "$ADB" ] || ADB="$ADB.exe"
EMULATOR="$SDK/emulator/emulator"
[ -x "$EMULATOR" ] || EMULATOR="$EMULATOR.exe"
PROFILES="$HERE/profiles"

# People watch the real boxes: nothing here may press a key on a box, wake it, or put anything on its
# screen. Reading (getprop, dumpsys, files) and app_process runs are invisible.
# Your own addresses, not in git (README.md, "Your own addresses").
# shellcheck disable=SC1091
if [ -f "$HERE/local.conf" ]; then . "$HERE/local.conf"; fi

die() { echo "$*" >&2; exit 1; }

load_profile() {  # load_profile <name>: sets the profile's variables (profile.conf, emu.conf, box.local)
    PROFILE="$1"; PDIR="$PROFILES/$1"
    [ -f "$PDIR/profile.conf" ] || die "No profile $1 (scripts/tv-emulator/capture.sh makes one)"
    # shellcheck disable=SC1091
    . "$PDIR/profile.conf"
    [ -f "$PDIR/emu.conf" ] && . "$PDIR/emu.conf"
    [ -f "$PDIR/box.local" ] && . "$PDIR/box.local"
    AVD="${AVD:-onn_${1#onn-4k-pro-}}"; RUN="${RUN:-1}"; PERIOD_MS="${PERIOD_MS:-4}"; PORT="${PORT:-5556}"
    SERIAL="emulator-$PORT"
}

need_box() {  # the profile's real box: sets BOX and connects to it
    [ -n "${BOX_IP:-}" ] || die "Which box? Put BOX_IP=<its address> in $PDIR/box.local"
    BOX="$BOX_IP:5555"; "$ADB" connect "$BOX" >/dev/null
}

# adb is a Windows program: files on the PC go to it as Windows paths (MSYS_NO_PATHCONV is on).
win() { cygpath -w "$1"; }

bench_dex() { bash "$HERE/bench/build.sh" >/dev/null; win "$HERE/bench/build/bench.dex"; }

# A box is busy when it's awake and something is playing: a benchmark would make it stutter.
box_busy() {
    local s; s=$("$ADB" -s "$1" shell 'dumpsys power | grep -m1 mWakefulness=; dumpsys media_session | grep -c "state=PlaybackState {state=3"' | tr -d '\r ')
    grep -q "Awake" <<<"$s" && [ "$(tail -1 <<<"$s")" != 0 ]
}

# The median of each "key value" line over several runs of a command's output files.
median_lines() {
    awk '{v[$1]=v[$1] " " $2} END {for (k in v) {n=split(v[k],a," "); for(i=1;i<=n;i++) for(j=i+1;j<=n;j++) if (a[j]<a[i]) {t=a[i];a[i]=a[j];a[j]=t}; print k, a[int((n+1)/2)]}}' "$@" | sort
}

run_bench() {  # run_bench <serial> <runs> > file: the processor tests' medians
    local tmp; tmp=$(mktemp -d)
    "$ADB" -s "$1" push "$(bench_dex)" /data/local/tmp/bench.dex >/dev/null
    for r in $(seq 1 "$2"); do
        "$ADB" -s "$1" shell 'app_process -cp /data/local/tmp/bench.dex / Bench cpu' | tr -d '\r' > "$tmp/$r"
    done
    median_lines "$tmp"/*
    rm -rf "$tmp"
}
