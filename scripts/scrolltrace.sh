#!/usr/bin/env bash
# Trace the app's main thread on the box while scrolling the channel list; print time per traced section.
# Usage: scripts/scrolltrace.sh <scratch-dir> [device]
set -euo pipefail
OUT="$1"; BOX="${2:-emulator-5556}"; [[ "$BOX" == *:* || "$BOX" == emulator-* ]] || BOX="$BOX:5555"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb -s $BOX"
$ADB shell am force-stop app.tv
$ADB shell am start -n app.tv/.ui.MainActivity >/dev/null
sleep 9
PID=$($ADB shell pidof app.tv)
$ADB shell "atrace -a app.tv -t 6 -b 16384 view gfx input am > /data/local/tmp/trace.txt 2>&1 &"
sleep 0.5
$ADB shell 'for i in $(seq 1 20); do input keyevent 20; done; for i in $(seq 1 20); do input keyevent 19; done'
sleep 3
MSYS_NO_PATHCONV=1 $ADB pull /data/local/tmp/trace.txt "$OUT/trace.txt" >/dev/null
awk -v pid="$PID" '
/tracing_mark_write: [BE]/ {
  match($0, /-([0-9]+) +\(/, m); if (m[1] != pid) next
  match($0, / ([0-9]+\.[0-9]+): tracing_mark_write/, t); ts = t[1]
  if ($0 ~ /: B\|/) { n = $0; sub(/.*B\|[0-9]+\|/, "", n); d++; name[d] = n; st[d] = ts }
  else if (d > 0) { n = name[d]; dur = (ts - st[d]) * 1000; tot[n] += dur; cnt[n]++; d-- }
}
END { for (n in tot) if (n !~ /^Choreographer#doFrame/) printf "%8.1f ms  %5d x  avg %6.2f  %s\n", tot[n], cnt[n], tot[n]/cnt[n], n }' "$OUT/trace.txt" | sort -rn | head -${TOP:-18}
