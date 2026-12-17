#!/bin/sh
# Builds the guest side of the hardware video decoder: an OMX plugin for 32-bit ARM Android 4.0 - 6.0 guests
# (omx_bridge.c), installed by TreeFixer as /system/lib/libstagefrighthw.so. Needs the NDK (any recent one: the result is
# linked against libc.so and libdl.so only and runs on bionic back to Android 4.0).
#
#   NDK=/path/to/ndk sh build.sh [output]     (default: app/src/main/assets/engines/common/libstagefrighthw_aemu.so)
set -eu
NDK=${NDK:-${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/$(ls "$HOME/Android/Sdk/ndk" | sort -V | tail -1)}}
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-"$HERE/../../app/src/main/assets/engines/common/libstagefrighthw_aemu.so"}
mkdir -p "$(dirname "$OUT")"
"$BIN/clang" --target=armv7a-linux-androideabi21 -march=armv7-a -mthumb -mfloat-abi=softfp -O2 -fPIC -shared \
    -nostdlib -fvisibility=hidden -fno-stack-protector -ffreestanding -fno-builtin -Wall -Wextra -Werror \
    -Wl,--hash-style=sysv -Wl,-z,norelro -Wl,--build-id=none -Wl,--no-undefined -Wl,-soname,libstagefrighthw.so \
    -o "$OUT" "$HERE/omx_bridge.c" -lc -ldl
"$BIN/llvm-strip" "$OUT"
# only libc/libdl symbols may be imported, and none from the compiler runtime
if "$BIN/llvm-readelf" --dyn-syms "$OUT" | awk '$7=="UND" {print $8}' | grep -E '^__(aeabi_(l|i)div|udiv|div|mod)'; then
    echo "error: compiler runtime symbol needed" >&2; exit 1
fi
"$BIN/llvm-readelf" -d "$OUT" | grep NEEDED
ls -l "$OUT"
