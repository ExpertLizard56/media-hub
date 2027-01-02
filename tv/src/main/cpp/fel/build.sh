#!/bin/bash
# Builds the Dolby Vision FEL player (CMakeLists.txt here) into src/main/jniLibs/armeabi-v7a, which is
# committed: the app's own build doesn't need it. armeabi-v7a only: the boxes' apps are 32-bit.
# Runs on Linux (WSL, or the Debian laptop) with a Linux Android NDK, CMake, git, Rust 1.85 or later and
# cargo-c:
#
#   rustup target add armv7-linux-androideabi && cargo install cargo-c
#   build.sh <ndk folder>
#
# libdovi (MIT, the Dolby Vision metadata parser the player links) is taken from quietvoid/dovi_tool at
# tag libdovi-3.3.2, Felo's version, and checked against that tag's commit before it's built.
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="$(cd "$1" && pwd)"
OUT="$HERE/../../jniLibs/armeabi-v7a"
WORK="$HERE/build"
API=26
TARGET=armv7-linux-androideabi
DOVI_TAG=libdovi-3.3.2
DOVI_COMMIT=4fd2b2235c9f93582dd4a00e65ee34a07800afd7

rm -rf "$WORK"
mkdir -p "$WORK"
git clone --quiet --depth 1 --branch "$DOVI_TAG" https://github.com/quietvoid/dovi_tool "$WORK/dovi_tool"
[ "$(git -C "$WORK/dovi_tool" rev-parse HEAD)" = "$DOVI_COMMIT" ] || { echo "$DOVI_TAG isn't commit $DOVI_COMMIT any more" >&2; exit 1; }

BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CC_armv7_linux_androideabi="$BIN/armv7a-linux-androideabi$API-clang"
export AR_armv7_linux_androideabi="$BIN/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$CC_armv7_linux_androideabi"
(cd "$WORK/dovi_tool/dolby_vision" && cargo cinstall --release --locked --target "$TARGET" \
    --library-type staticlib --prefix / --destdir "$WORK/dovi" --libdir lib --includedir include)
[ -f "$WORK/dovi/include/libdovi/rpu_parser.h" ] && [ -f "$WORK/dovi/lib/libdovi.a" ] ||
    { echo "libdovi didn't install where the player expects it" >&2; exit 1; }

cmake -S "$HERE" -B "$WORK/cmake" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=armeabi-v7a -DANDROID_PLATFORM=android-$API \
    -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release \
    -DLIBDOVI_DIR="$WORK/dovi"
cmake --build "$WORK/cmake" --parallel
cmake --install "$WORK/cmake" --strip --prefix "$OUT"
rm -rf "$WORK"
ls -l "$OUT/libfeljni.so" "$OUT/libdvfelplay.so"
