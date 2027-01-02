#!/bin/bash
# Builds libffmpegJNI.so (the sound decoders the devices lack) into src/main/jniLibs, which is
# committed: the app's own build doesn't need FFmpeg. Run it again only to change the decoders or
# FFmpeg's version. Runs in WSL with the Windows NDK, on a folder of the Windows drive:
#
#   git clone --depth 1 --branch n6.1.7 https://git.ffmpeg.org/ffmpeg.git
#   build.sh <that ffmpeg folder> <ndk folder>
#
# FFmpeg is unchanged and built without its GPL parts (LGPL 2.1). ffmpeg_jni.cc and the Java beside
# it (androidx/media3/decoder/ffmpeg) are Media3's own FFmpeg extension, from tag 1.11.1: Google
# publishes it as source only. Take both again when Media3 is updated, and put back the changes in
# ffmpeg_jni.cc marked "Changed from Media3's"; the Java is unchanged.
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
FFMPEG="$(cd "$1" && pwd)"
NDK_BIN="$(cd "$2" && pwd)/toolchains/llvm/prebuilt/windows-x86_64/bin"
DECODERS="truehd mlp dca ac3 eac3"
API=26

cd "$FFMPEG"
mkdir -p tools-ndk tmp out
export TMPDIR=tmp
# The compiler is a Windows program, so every path it's given is relative to this folder.
cp "$HERE/ffmpeg_jni.cc" .

build() {
    local abi=$1 target=$2
    shift 2
    printf '#!/bin/bash\nexec "%s/clang.exe" --target=%s%s "$@"\n' "$NDK_BIN" "$target" "$API" > tools-ndk/cc
    printf '#!/bin/bash\nexec "%s/clang++.exe" --target=%s%s "$@"\n' "$NDK_BIN" "$target" "$API" > tools-ndk/cxx
    for tool in ar nm ranlib strip; do
        printf '#!/bin/bash\nexec "%s/llvm-%s.exe" "$@"\n' "$NDK_BIN" "$tool" > "tools-ndk/$tool"
    done
    chmod +x tools-ndk/*
    make distclean > /dev/null 2>&1 || true
    local enabled=()
    for d in $DECODERS; do enabled+=("--enable-decoder=$d"); done
    ./configure --target-os=android --enable-cross-compile \
        --cc=tools-ndk/cc --cxx=tools-ndk/cxx --ld=tools-ndk/cc --as=tools-ndk/cc \
        --ar=tools-ndk/ar --nm=tools-ndk/nm --ranlib=tools-ndk/ranlib --strip=tools-ndk/strip \
        --enable-static --disable-shared --enable-pic --disable-doc --disable-programs --disable-debug \
        --disable-everything --disable-avdevice --disable-avformat --disable-swscale --disable-postproc \
        --disable-avfilter --disable-symver --disable-network --disable-v4l2-m2m --disable-vulkan \
        --enable-swresample "${enabled[@]}" "$@"
    make -j"$(nproc)" libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a
    mkdir -p "out/$abi"
    tools-ndk/cxx -shared -fPIC -O2 -std=c++17 -fvisibility=hidden -static-libstdc++ -I. ffmpeg_jni.cc \
        libswresample/libswresample.a libavcodec/libavcodec.a libavutil/libavutil.a \
        -Wl,-Bsymbolic -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-s \
        -Wl,-soname,libffmpegJNI.so -llog -landroid -lm -o "out/$abi/libffmpegJNI.so"
    mkdir -p "$HERE/../../jniLibs/$abi"
    cp "out/$abi/libffmpegJNI.so" "$HERE/../../jniLibs/$abi/"
}

build arm64-v8a aarch64-linux-android --arch=aarch64 --cpu=armv8-a
build armeabi-v7a armv7a-linux-androideabi --arch=arm --cpu=armv7-a --extra-cflags="-mfloat-abi=softfp"
# Only the emulator is x86, so its assembly (which needs nasm) is left out.
build x86_64 x86_64-linux-android --arch=x86_64 --cpu=x86-64 --disable-asm
