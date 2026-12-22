#!/usr/bin/env bash
# Builds all x86_64 Android host binaries/libraries (non-QEMU) into app/src/main/jniLibs/x86_64/.
# Uses the Android NDK (clang --target=x86_64-linux-android*) for dynamic Android binaries/JNI libs,
# and Zig (x86_64-linux-musl static) for libtund64.so.
#
# Usage:
#   sh native/build_host_x86_64.sh [out_dir]
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="${1:-$ROOT/app/src/main/jniLibs/x86_64}"

NDK="${NDK:-${ANDROID_NDK_HOME:-}}"
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    NDK="$(ls -d "$HOME"/Android/Sdk/ndk/* 2>/dev/null | sort -V | tail -n 1)"
fi
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$BIN/clang" ] || { echo "ERROR: NDK clang not found (set NDK=...)" >&2; exit 1; }
CC="$BIN/clang"
STRIP="$BIN/llvm-strip"

ZIG="${ZIG:-}"
if [ -z "$ZIG" ]; then
    if [ -x "$HOME/.cache/aemu-tools/venv/bin/python" ]; then
        ZIG="$HOME/.cache/aemu-tools/venv/bin/python -m ziglang"
    else
        ZIG="python3 -m ziglang"
    fi
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/aemu-host-x86_64.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$OUT"
PAGE="-Wl,-z,max-page-size=16384"

log() { printf '\n==> %s\n' "$*"; }

# 1. libaemuhost.so (JNI host helper, API 29 for fdsan)
log "libaemuhost.so"
"$CC" --target=x86_64-linux-android29 -Os -fPIC -shared $PAGE -Wl,-soname,libaemuhost.so \
    -o "$OUT/libaemuhost.so" "$HERE/hostjni/hostjni.c"
"$STRIP" "$OUT/libaemuhost.so"

# 2. libdhdrun_kk.so & libdhdrun_gb.so (guest process launcher)
log "libdhdrun_kk.so & libdhdrun_gb.so"
"$CC" --target=x86_64-linux-android26 -O3 -march=x86-64-v3 -Wall -fPIE -pie $PAGE \
    -o "$OUT/libdhdrun_kk.so" "$HERE/hostjni/dhdrun.c"
"$STRIP" "$OUT/libdhdrun_kk.so"
cp -f "$OUT/libdhdrun_kk.so" "$OUT/libdhdrun_gb.so"

# 3. libdhdslot.so (slot runner JNI library)
log "libdhdslot.so"
"$CC" --target=x86_64-linux-android26 -O3 -march=x86-64-v3 -Wall -fPIC -shared $PAGE -Wl,-soname,libdhdslot.so \
    -o "$OUT/libdhdslot.so" "$HERE/hostjni/slot.c" -llog
"$STRIP" "$OUT/libdhdslot.so"

# 4. libbinderd_kk.so (open-source KK binder daemon)
log "libbinderd_kk.so"
"$CC" --target=x86_64-linux-android26 -O3 -march=x86-64-v3 -Wall -fPIE -pie $PAGE \
    -o "$OUT/libbinderd_kk.so" "$HERE/binderd_kk/binderd_kk.c"
"$STRIP" "$OUT/libbinderd_kk.so"

# 5. libaemugl.so (open GLES bridge host renderer)
log "libaemugl.so"
"$CC" --target=x86_64-linux-android29 -O3 -march=x86-64-v3 -fPIC -shared -Wall -Wno-unused-function $PAGE \
    -Wl,-soname,libaemugl.so \
    -o "$OUT/libaemugl.so" "$HERE/glbridge/host.c" -lEGL -lGLESv3 -llog -lnativewindow -landroid
"$STRIP" "$OUT/libaemugl.so"

# 6. libaemuvk.so (Vulkan bridge host renderer)
log "libaemuvk.so"
"$CC" --target=x86_64-linux-android26 -O3 -march=x86-64-v3 -fPIC -shared -fvisibility=hidden -Wall -Wno-unused-function $PAGE \
    -Wl,-soname,libaemuvk.so \
    -o "$OUT/libaemuvk.so" "$HERE/vkbridge/host.c" -ldl -llog
"$STRIP" "$OUT/libaemuvk.so"

# 7. libaemuvideohost.so (host H.264 MediaCodec decoder daemon)
log "libaemuvideohost.so"
"$CC" --target=x86_64-linux-android29 -O3 -march=x86-64-v3 -Wall -Wextra -Werror -fPIE -pie $PAGE \
    -o "$OUT/libaemuvideohost.so" "$HERE/videobridge/host_decode.c" -lmediandk -ldl
"$STRIP" "$OUT/libaemuvideohost.so"

# 8. libaemuglid.so (GL identity helper)
log "libaemuglid.so"
"$CC" --target=x86_64-linux-android21 -Os -fPIC -shared -fvisibility=hidden -Wall $PAGE \
    -Wl,-soname,libaemuglid.so \
    -o "$OUT/libaemuglid.so" "$HERE/glid/glid.c" -ldl
"$STRIP" "$OUT/libaemuglid.so"

# 9. libglbuf.so (buffered client reads helper)
log "libglbuf.so"
"$CC" --target=x86_64-linux-android21 -O2 -fPIC -shared -fvisibility=hidden -Wall $PAGE \
    -Wl,-soname,libglbuf.so \
    -o "$OUT/libglbuf.so" "$HERE/glbuf/glbuf.c"
"$STRIP" "$OUT/libglbuf.so"

# 10. libaemuseld.so (SELinux userspace daemon)
log "libaemuseld.so"
(
    cd "$HERE/aemu_selinux"
    SEP=third_party/libsepol
    SE_TMP="$WORK/aemuseld"
    mkdir -p "$SE_TMP"
    for f in $SEP/src/*.c $SEP/cil/src/*.c; do
        "$CC" --target=x86_64-linux-android21 -Os -w -D_GNU_SOURCE \
            -I "$SEP/include" -I "$SEP/src" -I "$SEP/cil/include" \
            -c "$f" -o "$SE_TMP/sepol_$(basename "$f" .c).o"
    done
    for f in src/aemusel.c src/aemusel_fs.c src/aemusel_label.c src/aemusel_task.c \
             src/aemusel_server.c src/aemusel_sockclass.c src/aemusel_cil.c src/aemuseld.c; do
        "$CC" --target=x86_64-linux-android21 -Os -Wall -D_GNU_SOURCE \
            -I "$SEP/include" -I "$SEP/cil/include" \
            -c "$f" -o "$SE_TMP/ase_$(basename "$f" .c).o"
    done
    "$CC" --target=x86_64-linux-android21 -fPIE -pie -Wl,--gc-sections $PAGE \
        -o "$OUT/libaemuseld.so" "$SE_TMP"/*.o
    "$STRIP" "$OUT/libaemuseld.so"
)

# 11. libaemuarc.so (native decompression + 7z + RAR JNI library)
log "libaemuarc.so"
(
    ARC_DIR="$HERE/archive"
    . "$ARC_DIR/sources.sh"
    ARC_TMP="$WORK/archive"
    mkdir -p "$ARC_TMP"
    OPT="-O3 -DNDEBUG -fPIC -fvisibility=hidden -fno-stack-protector -D_FORTIFY_SOURCE=0 -DBZ_NO_STDIO -fno-builtin-bcmp -w"
    OBJS=()
    cc_group() {
        local name=$1 inc=$2 def=$3; shift 3
        for f in "$@"; do
            local o="$ARC_TMP/${name}-$(echo "$f" | tr / _).o"
            "$CC" --target=x86_64-linux-android26 $OPT $def $inc -c "$f" -o "$o"
            OBJS+=("$o")
        done
    }
    cd "$ARC_DIR"
    SDKI="-I$TP/lzma-sdk"
    cc_group zlib "-I$TP/zlib" "-DHAVE_UNISTD_H -DHAVE_STDARG_H" $(for f in $SRC_ZLIB; do echo "$TP/zlib/$f"; done)
    cc_group bz2  "-I$TP/bzip2" "-D_FILE_OFFSET_BITS=64" $(for f in $SRC_BZIP2; do echo "$TP/bzip2/$f"; done)
    cc_group lz4  "-I$TP/lz4" "" $(for f in $SRC_LZ4; do echo "$TP/lz4/$f"; done)
    cc_group zstd "-I$TP/zstd -I$TP/zstd/common -I$TP/zstd/decompress" "-DZSTD_DISABLE_ASM -DZSTD_LEGACY_SUPPORT=0 -DXXH_NAMESPACE=ZSTD_ -DZSTD_STRIP_ERROR_STRINGS" $(for f in $SRC_ZSTD; do echo "$TP/zstd/$f"; done)
    cc_group brotli "-I$TP/brotli/include -I$TP/brotli" "" $(for f in $SRC_BROTLI; do echo "$TP/brotli/$f"; done)
    cc_group sdk  "$SDKI" "-DZ7_ST" $(for f in $SRC_SDK; do echo "$TP/lzma-sdk/$f"; done)
    cc_group arc  "-Iinclude -Isrc -I$TP/zlib -I$TP/bzip2 -I$TP/lz4 -I$TP/zstd -I$TP/brotli/include $SDKI" "-DZ7_ST" $ARC_CORE
    cc_group jni  "-Iinclude -Isrc -I$ARC_DIR/jni" "" $ARC_JNI
    "$CC" --target=x86_64-linux-android26 -shared -Wl,--no-undefined \
        -Wl,--version-script="$ARC_DIR/exports.map" $PAGE -Wl,--build-id=none -Wl,-soname,libaemuarc.so \
        -o "$OUT/libaemuarc.so" "${OBJS[@]}" -lm
    "$STRIP" "$OUT/libaemuarc.so"
)

# 12. libtund64.so (static musl VPN TUN hub)
log "libtund64.so"
(
    cd "$HERE/tund"
    export ZIG_LOCAL_CACHE_DIR="$HOME/.cache/aemu-tools/zig-cache"
    export ZIG_GLOBAL_CACHE_DIR="$HOME/.cache/aemu-tools/zig-cache"
    $ZIG cc --target=x86_64-linux-musl -O2 -static -Wall -Wextra -Wl,-s -Wl,--build-id=none \
        -o "$OUT/libtund64.so" tund.c engines.c stack.c
)

log "Done! Built x86_64 host binaries:"
ls -lh "$OUT"
file "$OUT"/*.so
