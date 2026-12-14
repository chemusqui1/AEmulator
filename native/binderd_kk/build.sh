#!/bin/sh
# Builds binderd_kk as an aarch64 Android PIE executable (the app ships it as jniLibs/arm64-v8a/libbinderd_kk.so).
#   sh native/binderd_kk/build.sh [output path]      default: native/binderd_kk/out/libbinderd_kk.so
# NDK: $NDK, else $ANDROID_NDK_HOME, else the newest NDK under ~/Android/Sdk/ndk.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-$HERE/out/libbinderd_kk.so}
NDK=${NDK:-$ANDROID_NDK_HOME}
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    NDK=$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -n 1)
fi
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$BIN/clang" ] || BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -x "$BIN/clang" ] || { echo "build.sh: no NDK clang found (set NDK=...)" >&2; exit 1; }
mkdir -p "$(dirname "$OUT")"
"$BIN/clang" --target=aarch64-linux-android26 -O2 -Wall -fPIE -pie -o "$OUT" "$HERE/binderd_kk.c"
"$BIN/llvm-strip" "$OUT"
echo "built $OUT"
