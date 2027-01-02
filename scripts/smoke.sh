#!/usr/bin/env bash
# The session routine's check on a real device, in one command: install the release build, play a
# spread of channels (TV) or songs (Music) through the app's `--es play` hook, walk around, then read
# the app's own event log for the run and print a short summary ending in PASS or FAIL.
#
# Usage:
#   scripts/smoke.sh tv [device]          default emulator-5556 (a box emulator: start it with
#                                         scripts/tv-emulator/start.sh onn-4k-pro-s905x5m); a real box's
#                                         IP when nobody's watching (CONVENTIONS); channels in CHANNELS
#   scripts/smoke.sh music [adb-serial]   default emulator-5554 (the livetv_phone emulator)
# Settings (environment):
#   INSTALL=0      skip building and installing (test what's on the device)
#   DWELL=60       seconds on each channel / song (the routine says a minute)
#   CHANNELS="3.1 41.1 15.1 ESPN CNN"   TV only: what to play, in order; a number or part of a name
#   SONGS="*"      Music only: words to search for, or * for the whole library shuffled
#   KEEP_LOG=file  also save the run's log lines there
#   REPLAY=file    summarise a saved run again (no device needed)
#   FORCE=1        test even if the device is awake with another app in front (it may be in use)
#
# It never sends keys unless the app is in front (CONVENTIONS, Testing on a device), wakes a box that's
# asleep or on its screensaver, and doesn't publish anything. Exit code 0 = PASS, 1 = FAIL.
set -euo pipefail
cd "$(dirname "$0")/.."

APP="${1:-}"; shift || true
case "$APP" in
    tv) PKG=app.tv; DEV="${1:-emulator-5556}"; [[ "$DEV" == *:* || "$DEV" == emulator-* ]] || DEV="$DEV:5555" ;;
    music) PKG=app.music; DEV="${1:-emulator-5554}" ;;
    *) sed -n '2,19p' "$0"; exit 2 ;;
esac
DWELL="${DWELL:-60}"
ADB_BIN="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
adb() { MSYS_NO_PATHCONV=1 "$ADB_BIN" -s "$DEV" "$@"; }
LOGFILE="/sdcard/Android/data/$PKG/files/logs/events.log"
say() { printf '\n== %s\n' "$*"; }

if [[ -z "${REPLAY:-}" ]]; then
[[ "$DEV" == *:* ]] && "$ADB_BIN" connect "$DEV" >/dev/null
adb get-state >/dev/null || { echo "Can't reach $DEV over adb"; exit 1; }

# ---- install
if [[ "${INSTALL:-1}" != 0 ]]; then
    say "Building and installing $PKG on $DEV"
    if [[ $APP == tv ]]; then
        scripts/install.sh "${DEV%:5555}" | tail -1
    else
        ./gradlew --console=plain -q :music:assembleRelease
        adb install -r -i app.music music/build/outputs/apk/release/music-release.apk | tail -1
    fi
fi
VERSION=$(adb shell dumpsys package "$PKG" | grep -m1 -oE 'versionName=[^ ]+' | cut -d= -f2 || true)

# ---- the device awake and the app in front
awake() { adb shell dumpsys power | grep -q 'mWakefulness=Awake'; }
in_front() { adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | grep -q "$PKG/"; }
front_app() { adb shell dumpsys window | grep -m1 -oE 'mCurrentFocus=Window\{[^ ]+ [^ ]+ [^/ }]+' | awk '{print $3}'; }
# A box that's awake with another app in front may be in use: leave it be unless FORCE=1 (emulators are never in use).
if [[ "$DEV" != emulator-* ]] && awake && [[ "${FORCE:-0}" != 1 ]]; then
    case "$(front_app)" in
        "$PKG"|*launcher*|*tvhome*|*projectivy*|*dream*|"") ;;
        *) echo "$DEV is awake with $(front_app) in front; someone may be using it. FORCE=1 to test anyway."; exit 1 ;;
    esac
fi
if ! awake; then adb shell input keyevent KEYCODE_WAKEUP; sleep 3; fi
awake || { echo "The device won't wake (dumpsys power); not sending keys"; exit 1; }
# Keys only when the app is in front; otherwise they'd go to the launcher or screensaver.
key() { in_front || { echo "  ($PKG not in front; key $1 not sent)"; return 1; }; adb shell input keyevent "$@"; }
play() { adb shell am start -n "$PKG/.ui.MainActivity" --es play "'$1'" >/dev/null 2>&1; }
# Waits [seconds], checking every 5 s that the app still has the screen. If it doesn't (someone
# pressed Home, another app or script took over, the device went offline), the run stops there:
# relaunching over a person, or another agent's test, would only fight them.
LOST=""
hold() {
    local left=$1
    while (( left > 0 )); do
        sleep $(( left < 5 ? left : 5 )); left=$(( left - 5 ))
        in_front && continue
        if adb get-state >/dev/null 2>&1; then LOST="the app lost the screen to $(front_app) during $2"
        else LOST="the device went offline during $2 (adb $DEV)"; fi
        return 1
    done
}

START=$(adb shell date -u +%Y-%m-%dT%H:%M:%S)
adb shell am force-stop "$PKG"

if [[ $APP == tv ]]; then
    read -r -a WANT <<< "${CHANNELS:-3.1 41.1 15.1 ESPN CNN}"
    say "TV $VERSION on $DEV: ${WANT[*]}, ${DWELL}s each, then the guide"
    for ch in "${WANT[@]}"; do
        play "$ch"
        echo "  playing $ch"
        hold "$DWELL" "$ch" || break
    done
    if [[ -z $LOST ]]; then
        # The guide: Back leaves the channel on in the small picture; walk forward in time and down
        # the list, back again, then Back closes the picture.
        sleep 1; key 4 && sleep 2
        for k in 22 22 22 22 20 20 20 20 20 21 21 21 21 19 19; do key "$k" || break; sleep 0.4; done
        sleep 2; key 4 || true; sleep 2
    fi
else
    read -r -a WANT <<< "${SONGS:-*}"
    say "Music $VERSION on $DEV: ${WANT[*]}, ${DWELL}s each; pause, skip, in the background"
    for q in "${WANT[@]}"; do play "$q"; echo "  playing $q"; hold "$DWELL" "$q" || break; done
    adb shell cmd media_session dispatch pause; sleep 3
    adb shell cmd media_session dispatch play; sleep 5
    adb shell cmd media_session dispatch next; sleep 15
    key 3 || true  # Home: playing should carry on without the app in front
    sleep 20
    BACKGROUND_STATE=$(adb shell dumpsys media_session | grep -m1 -oE 'state=PlaybackState \{state=[A-Z_0-9]+' | grep -oE '[A-Z_0-9]+$' || true)
    adb shell cmd media_session dispatch pause
fi
sleep 3

# ---- read the run's log
if [[ "$DEV" == *:* ]] && ! adb get-state >/dev/null 2>&1; then
    "$ADB_BIN" disconnect "$DEV" >/dev/null; sleep 5; "$ADB_BIN" connect "$DEV" >/dev/null || true
fi
RUN=$( (adb shell cat "$LOGFILE" 2>/dev/null || true) | tr -d '\r' | awk -v s="$START" 'substr($1,1,19) >= s')
[[ -n "$RUN" ]] || echo "  (couldn't read the app's log on $DEV)"
else
    # REPLAY=<saved log>: summarise a run saved with KEEP_LOG (or any stretch of events.log) again.
    if [[ $APP == tv ]]; then read -r -a WANT <<< "${CHANNELS:-3.1 41.1 15.1 ESPN CNN}"; else read -r -a WANT <<< "${SONGS:-*}"; fi
    RUN=$(tr -d '\r' < "$REPLAY")
    LOST=""
fi
[[ -n "${KEEP_LOG:-}" ]] && printf '%s\n' "$RUN" > "$KEEP_LOG"
# The run's lines matching a pattern; none is not an error (pipefail).
lines() { printf '%s\n' "$RUN" | grep -E "$1" || true; }
count() { lines " ($1)( |$)" | grep -c . || true; }
field() { grep -oE "(^| )$1=(\"[^\"]*\"|[^ ]*)" | head -1 | sed -E "s/^ ?$1=//; s/\"//g"; }
FAIL=()
[[ -n $LOST ]] && FAIL+=("stopped early: $LOST")

say "Result"
if [[ $APP == tv ]]; then
    TABLE=$(lines ' (play_requested|channel_switch|channel_first_frame|channel_playing|stream_error|buffer_underrun|stream_no_picture|stream_recovered|stream_recovery_failed|dropped_frames) ' | \
    awk '
        / play_requested / { q=$0; sub(/.* query=/,"",q); sub(/ .*/,"",q); order[++n]=q;
                             if ($0 ~ / channel=null/) { status[q]="not found"; cur="" } else { cur=q; status[q]="no picture" } next }
        cur=="" { next }
        / channel_first_frame / { t=$0; sub(/.*ttff_ms=/,"",t); sub(/ .*/,"",t); ttff[cur]=t; status[cur]="ok";
                                  d=$0; if (match(d,/video_decoder=[^ ]+/)) dec[cur]=substr(d,RSTART+14,RLENGTH-14) }
        / buffer_underrun / { stalls[cur]++ } / stream_error / { errs[cur]++ } / stream_recovery_failed / { status[cur]="recovery failed" }
        / stream_no_picture / { if (status[cur]!="ok") status[cur]="no picture" }
        END { for (i=1;i<=n;i++) { q=order[i]; printf "  %-10s %-15s first picture %5s ms  decoder %-28s stalls %d  errors %d\n",
              q, status[q], (q in ttff)?ttff[q]:"-", (q in dec)?dec[q]:"-", stalls[q], errs[q] } }')
    printf '%s\n' "$TABLE"
    asked=$(count play_requested)
    (( asked == ${#WANT[@]} || ${#LOST} > 0 )) || FAIL+=("only $asked of ${#WANT[@]} channels were asked for (did the list load?)")
    for problem in "not found" "no picture" "recovery failed"; do
        which=$(printf '%s\n' "$TABLE" | awk -v p="$problem" 'index($0, p) { printf "%s ", $1 }')
        [[ -z $which ]] && continue
        # A channel missing because its source didn't load (a lapsed IPTV subscription, Oct 25) is
        # the source's problem, listed under "source down"; the app itself did right.
        if [[ $problem == "not found" ]] && (( $(count source_load_failed) > 0 )); then
            echo "  not found, probably from the source that's down: ${which% }"
        else
            FAIL+=("$problem: ${which% }")
        fi
    done
    lines ' playback_health ' | tail -1 | sed 's/^[^ ]* /  last health: /'
    echo "  guide: $(count 'list_focus_failed') focus failures, $(count rows_built_slow) slow row builds"
else
    lines ' (play_requested|track_playing) ' | sed -E 's/^[^ ]+ /  /' | head -8
    plays=$(count track_playing)
    (( plays >= 2 )) || FAIL+=("only $plays song(s) started (expected the first and the one skipped to)")
    lines ' play_requested ' | grep -q ' tracks=0' && FAIL+=("a song search matched nothing")
    echo "  in the background: ${BACKGROUND_STATE:-unknown}"
    [[ -n "${REPLAY:-}" || "${BACKGROUND_STATE:-}" == PLAYING ]] || FAIL+=("not playing in the background (media session state ${BACKGROUND_STATE:-unknown})")
    (( $(count 'playback_error') == 0 )) || FAIL+=("$(count playback_error) playback error(s)")
fi

# Common to both: crashes, freezes, failed loads.
(( $(count crash) == 0 )) || FAIL+=("crashed")
lines ' source_load_failed ' | sed -E 's/.* source=([^ ]+) error=("[^"]*"|[^ ]*).*/\1: \2/' | sort -u | sed 's/^/  source down: /'
lines ' previous_exit ' | grep -qE 'reason=(ANR|CRASH|CRASH_NATIVE)' && FAIL+=("the last run ended in a freeze or crash (previous_exit)")
problems=$(lines ' [a-z_]*(failed|error|_underrun|no_picture|unreadable)( |$)' | awk '{print $2}' | sort | uniq -c | sort -rn)
[[ -n "$problems" ]] && { echo "  problems logged:"; printf '%s\n' "$problems" | sed 's/^/    /'; }
echo "  $(printf '%s\n' "$RUN" | grep -c .) log lines in the run${KEEP_LOG:+ (saved to $KEEP_LOG)}"

if (( ${#FAIL[@]} )); then
    printf 'FAIL\n'; printf '  - %s\n' "${FAIL[@]}"; exit 1
fi
echo PASS
