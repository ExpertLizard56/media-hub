#!/usr/bin/env bash
# Builds bench.dex from Bench.java (javac, then d8 from the newest build-tools), into bench/build/.
# The other scripts call it when the dex is missing or older than the source.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
JAR="$SDK/platforms/android-34/android.jar"
D8=$(ls -d "$SDK"/build-tools/* | tail -1)/d8
[ -f "$D8" ] || D8="$D8.bat"
[ -f build/bench.dex ] && [ build/bench.dex -nt Bench.java ] && exit 0
rm -rf build && mkdir -p build/classes
javac -nowarn -source 17 -target 17 -cp "$JAR" -d build/classes Bench.java 2>&1 | grep -v "^warning\|bootstrap" || true
"$D8" --min-api 26 --lib "$JAR" --output build build/classes/*.class
mv build/classes.dex build/bench.dex
echo "built $(pwd)/build/bench.dex"
