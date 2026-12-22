#!/usr/bin/env bash
# Builds all 16 x86_64 guest64 runners (libaemu64_<api>.so) and binder daemons (libbinderd64_<api>.so)
# into app/src/main/jniLibs/x86_64/ using Android NDK r28c.
set -Eeuo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
NDK="${NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$BIN/clang"
STRIP="$BIN/llvm-strip"
OUT_DIR="${OUT_DIR:-$ROOT/app/src/main/jniLibs/x86_64}"

[ -x "$CC" ] || { echo "ERROR: clang not found at $CC" >&2; exit 1; }
mkdir -p "$OUT_DIR"

APIS="${APIS:-21 22 23 24 25 26 27 28 29 30 31 33 34 35 36 37}"
for api in $APIS; do
    dir="$HERE/$api"
    echo "==> building x86_64 guest64 API $api"
    # -fPIE + -no-pie uses RIP-relative addressing so the binary links cleanly at 0x2000000000 (> 2 GB)
    # while remaining a fixed-address static ET_EXEC mapped inside [IMAGE_HI<<32, +IMAGE_SPAN).
    "$CC" --target=x86_64-linux-android26 -O2 -Wall -Wextra -Wno-unused-function -Wno-unused-parameter \
        -static -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -fPIE -no-pie \
        -Wl,--image-base=0x2000000000 -Wl,--build-id=none -Wl,-z,norelro -Wl,-z,max-page-size=16384 \
        "$HERE/start_x86_64.S" "$dir/run64.c" -o "$OUT_DIR/libaemu64_${api}.so"
    "$STRIP" "$OUT_DIR/libaemu64_${api}.so"

    if [ "${BUILD_BINDERD:-0}" = "1" ] && [ -f "$dir/binderd64.c" ]; then
        "$CC" --target=x86_64-linux-android26 -O2 -Wall -fPIE -pie -Wl,-z,max-page-size=16384 \
            "$dir/binderd64.c" -o "$OUT_DIR/libbinderd64_${api}.so"
        "$STRIP" "$OUT_DIR/libbinderd64_${api}.so"
    fi
done
ls -lh "$OUT_DIR"/libaemu64_*.so
echo "==> done"
