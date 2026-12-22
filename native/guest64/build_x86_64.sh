#!/usr/bin/env bash
# Builds all 16 guest64 runners (libaemu64_<api>.so) with -O3 into app/src/main/jniLibs/<abi>/
# using Android NDK r28c. Defaults to x86_64 (-O3 -march=x86-64-v3); set ARCH=arm64 for arm64-v8a
# (-O3 -mno-outline-atomics) or ARCH=all for both.
set -Eeuo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
NDK="${NDK:-$HOME/Android/Sdk/ndk/28.2.13676358}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$BIN/clang"
STRIP="$BIN/llvm-strip"
ARCH="${ARCH:-x86_64}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"
APIS="${APIS:-21 22 23 24 25 26 27 28 29 30 31 33 34 35 36 37}"

[ -x "$CC" ] || { echo "ERROR: clang not found at $CC" >&2; exit 1; }
TMP="$(mktemp -d "${TMPDIR:-/tmp}/aemu-guest64.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

build_one() {
    local arch=$1 api=$2
    local dir="$HERE/$api"
    local out_dir out_tmp
    if [ "$arch" = "x86_64" ]; then
        out_dir="${OUT_DIR:-$ROOT/app/src/main/jniLibs/x86_64}"
        out_tmp="$TMP/libaemu64_${api}_x86_64.so"
        "$CC" --target=x86_64-linux-android26 -O3 -march=x86-64-v3 -Wall -Wextra -Wno-unused-function -Wno-unused-parameter -Wno-empty-body \
            -static -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -fPIE -no-pie \
            -Wl,--image-base=0x2000000000 -Wl,--build-id=none -Wl,-z,norelro -Wl,-z,max-page-size=16384 \
            "$HERE/start_x86_64.S" "$dir/run64.c" -o "$out_tmp"
    else
        out_dir="${OUT_DIR_ARM64:-$ROOT/app/src/main/jniLibs/arm64-v8a}"
        out_tmp="$TMP/libaemu64_${api}_arm64.so"
        "$CC" --target=aarch64-linux-android26 -O3 -mno-outline-atomics -Wall -Wextra -Wno-unused-function -Wno-unused-parameter -Wno-empty-body \
            -static -nostdlib -ffreestanding -fno-builtin -fno-stack-protector -fno-pic -no-pie \
            -Wl,--image-base=0x2000000000 -Wl,--build-id=none -Wl,-z,norelro -Wl,-z,max-page-size=16384 \
            "$dir/start.S" "$dir/run64.c" -o "$out_tmp"
    fi
    "$STRIP" "$out_tmp"
    mkdir -p "$out_dir"
    cp -f "$out_tmp" "$out_dir/libaemu64_${api}.so"
    echo "  built $arch libaemu64_${api}.so"
}
export -f build_one
export HERE ROOT CC STRIP TMP OUT_DIR="${OUT_DIR:-}" OUT_DIR_ARM64="${OUT_DIR_ARM64:-}"

targets=()
case "$ARCH" in
    x86_64) for api in $APIS; do targets+=("x86_64 $api"); done ;;
    arm64)  for api in $APIS; do targets+=("arm64 $api"); done ;;
    all)    for api in $APIS; do targets+=("x86_64 $api" "arm64 $api"); done ;;
    *)      echo "Unknown ARCH=$ARCH (use x86_64, arm64, or all)" >&2; exit 1 ;;
esac

echo "==> building ${#targets[@]} guest64 runners ($JOBS parallel jobs)"
printf '%s\n' "${targets[@]}" | xargs -P "$JOBS" -n 2 bash -c 'build_one "$1" "$2"' _
echo "==> done"
