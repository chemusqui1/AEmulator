#!/bin/sh
# OneAEmu, 2026-12-17: builds the host decoder program (host_decode.c) into the app's native libraries, where the VM starts
# it as an executable (packaged as lib*.so so the installer extracts it). Needs the NDK.
#
#   sh build-host.sh [output]      (default: app/src/main/jniLibs/arm64-v8a/libaemuvideohost.so)
set -eu
NDK=${NDK:-${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/$(ls "$HOME/Android/Sdk/ndk" | sort -V | tail -1)}}
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-"$HERE/../../app/src/main/jniLibs/arm64-v8a/libaemuvideohost.so"}
"$BIN/clang" --target=aarch64-linux-android29 -O2 -Wall -Wextra -Werror -fPIE -pie -Wl,-z,max-page-size=16384 \
    -o "$OUT" "$HERE/host_decode.c" -lmediandk -ldl
"$BIN/llvm-strip" "$OUT"
ls -l "$OUT"
