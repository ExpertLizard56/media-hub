#!/usr/bin/env bash
# Build the optimised APK, install it on a box (or a box emulator), and precompile it.
# Precompiling is what makes scrolling smooth straight away (Sep 27: 53% janky frames -> 1%);
# without it Android only does it during idle maintenance, which can take a day. Everything is
# compiled ("speed"), not just what a usage profile names: a fresh install has no profile yet, so
# "speed-profile" left the first scroll after each install running uncompiled code (Sep 28).
#
# Installed as if by the app itself (-i app.tv): the app stays its own installer, which is what
# lets it update itself without asking (see shared/hubclient/.../update/Updater.kt); a plain adb install would undo that.
#
# Usage: scripts/install.sh [device]   (default emulator-5556, a box emulator; or a real box's
# IP, when nobody's watching: installing closes the TV app. CONVENTIONS)
set -euo pipefail
cd "$(dirname "$0")/.."

BOX="${1:-emulator-5556}"
[[ "$BOX" == *:* || "$BOX" == emulator-* ]] || BOX="$BOX:5555"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"

./gradlew --console=plain -q :tv:assembleRelease
[[ "$BOX" == *:* ]] && "$ADB" connect "$BOX" >/dev/null
"$ADB" -s "$BOX" install -r -i app.tv tv/build/outputs/apk/release/tv-release.apk
"$ADB" -s "$BOX" shell cmd package compile -f -m speed app.tv
echo "Installed and precompiled on $BOX"
