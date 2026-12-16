#!/bin/sh
# The 32-bit engine's (KK, armv7) gralloc wrapper with the bridge's note (AEMU_META): sh build-kk.sh -> assets engines/kk/gralloc.meta.so.
# gralloc.meta48.so: FREE_AT_48, for a libui that frees through alloc_device_t +0x48 (Samsung 4.4).
# TreeFixer.wrapKkGralloc puts it in front of the gralloc of the tree (moved to system/lib/libgralloc_aosp.so), 4.4 - 6.0.
NDK=${NDK:-$ANDROID_NDK_HOME}
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -x "$BIN/clang" ] || BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
cd "$(dirname "$0")" || exit 1
for V in "" 48; do
OUT=../../app/src/main/assets/engines/kk/gralloc.meta$V.so
F=; [ -n "$V" ] && F=-DFREE_AT_48
"$BIN/clang" --target=armv7a-linux-androideabi21 -Os -fPIC -shared -nostdlib -ffreestanding -fno-builtin -fvisibility=hidden -fno-stack-protector \
  -Wl,-z,norelro -Wl,--build-id=none -Wl,--no-undefined -Wl,-soname,gralloc.default.so \
  $F -DAEMU_META -DNOTE_FB_USAGE '-DREAL_DIR="/system"' -o "$OUT" gralloc_wrap.c -ldl -lc "$(ls "$BIN"/../lib/clang/*/lib/linux/libclang_rt.builtins-arm-android.a | head -1)" || exit 1
"$BIN/llvm-strip" "$OUT" 2>/dev/null || true
ls -la "$OUT"
done
