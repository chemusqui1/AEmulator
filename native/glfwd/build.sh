#!/bin/sh
# Added for OneAEmu (2026-12-13). libGLES_fwd.so (see fwd.c) for 32-bit ARM firmware, with zig cc like ../glbridge/build32-zig.sh.
#   sh build.sh [output]   (default: ../../app/src/main/assets/engines/kk/libGLES_fwd.so)
# The export list comes from the bridge it forwards to, ../../app/src/main/assets/engines/kk/libGLES_aemu.so: rebuild this after the
# bridge gains a function. NM: an llvm-nm (the NDK's will do).
set -eu
ZIG=${ZIG:-python3 -m ziglang}
NM=${NM:-llvm-nm}
cd "$(dirname "$0")"
BRIDGE=../../app/src/main/assets/engines/kk/libGLES_aemu.so
OUT=${1:-../../app/src/main/assets/engines/kk/libGLES_fwd.so}
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
$NM -D --defined-only "$BRIDGE" | awk '$2 == "T" { print $3 }' | sort -u > "$W/names"
n=$(wc -l < "$W/names")
[ "$n" -gt 0 ] && [ "$n" -le 2048 ] || { echo "unexpected export count $n" >&2; exit 1; }
{
  echo '    .syntax unified'; echo '    .arm'; echo '    .text'
  i=0
  while read -r s; do
    printf '    .global %s\n    .type %s, %%function\n    .p2align 2\n%s:\n' "$s" "$s" "$s"
    printf '    push {r0-r4, lr}\n    movw r0, #%d\n    bl fwd_resolve\n    mov ip, r0\n    pop {r0-r4, lr}\n    bx ip\n' "$i"
    i=$((i + 1))
  done < "$W/names"
} > "$W/thunks.S"
{
  echo 'const char *const fwd_names[] = {'
  sed 's/.*/    "&",/' "$W/names"
  echo '};'
} > "$W/names.c"
echo 'void dlopen(void) {} void dlsym(void) {}' > "$W/dl.c"
echo 'LIBC { global: dlopen; dlsym; };' > "$W/dl.map"
T="--target=arm-linux-musleabi -mcpu=cortex_a8 -mfloat-abi=softfp -fPIC -shared -nostdlib"
$ZIG cc $T -Os -Wl,--version-script,"$W/dl.map" -Wl,-soname,libdl.so -o "$W/libdl_stub.so" "$W/dl.c"
$ZIG cc $T -Os -fno-stack-protector -fno-unwind-tables -fno-asynchronous-unwind-tables \
  -Wl,-z,norelro -Wl,-z,max-page-size=4096 -Wl,--build-id=none -Wl,--hash-style=both -Wl,--no-undefined -Wl,-s -Wl,-soname,libGLES_fwd.so \
  -L"$W" -o "$OUT" fwd.c "$W/names.c" "$W/thunks.S" -ldl_stub
echo "forwards $n functions"
ls -l "$OUT"
