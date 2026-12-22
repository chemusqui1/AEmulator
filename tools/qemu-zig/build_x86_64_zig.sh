#!/usr/bin/env bash
# Builds stock QEMU 8.2.7 user-mode translators (aarch64, arm, i386) as static-pie x86_64-linux-musl
# executables into app/src/main/jniLibs/x86_64/ for Engine.N64 on x86_64 Android hosts.
# Reuses the static x86_64-linux-musl sysroot built by native/qemu_kk_new_aemuplus/build_linux_x86_64_zig.sh.
#
# Usage:
#   JOBS=8 bash tools/qemu-zig/build_x86_64_zig.sh
set -Eeuo pipefail

QEMU_VER=8.2.7
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SRC/../.." && pwd)"
SYSWORK="${SYSWORK:-$HOME/.cache/aemuplus-build-x86_64}"
WORK="${WORK:-$HOME/.cache/aemu-qemu827-x86_64}"
OUT_DIR="${OUT_DIR:-$ROOT/app/src/main/jniLibs/x86_64}"
VENV="${VENV:-$HOME/.cache/aemu-tools/venv}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"
TRIPLE=x86_64-linux-musl

T="$SYSWORK/bin/$TRIPLE"
[ -x "$T-gcc" ] && [ -f "$SYSWORK/sysroot/.glib" ] || {
    echo "ERROR: run native/qemu_kk_new_aemuplus/build_linux_x86_64_zig.sh first to populate $SYSWORK/sysroot" >&2
    exit 1
}

DL="$WORK/dl"
Q="$WORK/qemu-$QEMU_VER"
mkdir -p "$DL" "$WORK/tmp"
export TMPDIR="$WORK/tmp"
export PATH="$SYSWORK/bin:$VENV/bin:$PATH"
unset CC CXX AR CFLAGS CXXFLAGS CPPFLAGS LDFLAGS PKG_CONFIG_PATH

if [ ! -f "$DL/qemu-$QEMU_VER.tar.gz" ]; then
    echo "==> downloading QEMU $QEMU_VER"
    curl -fL --retry 10 --retry-all-errors \
        -o "$DL/qemu-$QEMU_VER.tar.gz.part" \
        "https://github.com/qemu/qemu/archive/refs/tags/v$QEMU_VER.tar.gz"
    mv "$DL/qemu-$QEMU_VER.tar.gz.part" "$DL/qemu-$QEMU_VER.tar.gz"
fi

if [ ! -f "$Q/.unpacked" ]; then
    echo "==> unpacking QEMU $QEMU_VER"
    rm -rf "$Q" && mkdir -p "$Q"
    tar -xf "$DL/qemu-$QEMU_VER.tar.gz" -C "$Q" --strip-components=1
    mkdir -p "$Q/subprojects/keycodemapdb" && touch "$Q/subprojects/keycodemapdb/README"
    sed -i "/subdir('fp')/d" "$Q/tests/meson.build"
    touch "$Q/.unpacked"
fi

# Patch do_ioctl(): when running with -B 0 (guest_base == 0) under libaemu64_<api>.so,
# pass unknown Android/device ioctls (ashmem, binder, evdev, fb, ion, dma_heap, sync)
# directly through to safe_ioctl() so libaemu64's seccomp filter handles them.
if ! grep -q "aemu64_ioctl_passthrough" "$Q/linux-user/syscall.c"; then
    echo "==> patching linux-user/syscall.c for guest_base==0 ioctl passthrough"
    python3 - "$Q/linux-user/syscall.c" <<'PY'
import sys
p = sys.argv[1]
s = open(p).read()
old = """        if (ie->target_cmd == 0) {
            qemu_log_mask(
                LOG_UNIMP, "Unsupported ioctl: cmd=0x%04lx\\n", (long)cmd);
            return -TARGET_ENOTTY;
        }"""
new = """        if (ie->target_cmd == 0) {
            /* aemu64_ioctl_passthrough: with -B 0, forward Android ioctls to libaemu64 seccomp */
            if (guest_base == 0) {
                return get_errno(safe_ioctl(fd, (unsigned long)(unsigned int)cmd, (unsigned long)(abi_ulong)arg));
            }
            qemu_log_mask(
                LOG_UNIMP, "Unsupported ioctl: cmd=0x%04lx\\n", (long)cmd);
            return -TARGET_ENOTTY;
        }"""
assert old in s, "do_ioctl target block not found"
open(p, "w").write(s.replace(old, new, 1))
PY
fi

if [ ! -f "$Q/build/.configured" ]; then
    echo "==> configuring QEMU $QEMU_VER for x86_64-linux-musl"
    rm -rf "$Q/build" && mkdir -p "$Q/build"
    (cd "$Q/build" && ../configure \
        --python="$VENV/bin/python" \
        --cross-prefix="$T-" --cc="$T-gcc" --cxx="$T-g++" --host-cc=cc \
        --cpu=x86_64 \
        --target-list=aarch64-linux-user,arm-linux-user,i386-linux-user \
        --static --enable-pie --disable-werror --disable-download \
        --disable-system --disable-tools --disable-docs --disable-guest-agent \
        --disable-capstone --disable-debug-info \
        --extra-cflags="-O3 -march=x86_64_v3 -D_LARGEFILE64_SOURCE" \
        --extra-ldflags="-s -Wl,-z,max-page-size=16384")
    touch "$Q/build/.configured"
fi

echo "==> building qemu-aarch64, qemu-arm, qemu-i386 ($JOBS jobs)"
ninja -C "$Q/build" -j"$JOBS" qemu-aarch64 qemu-arm qemu-i386

mkdir -p "$OUT_DIR"
for arch in aarch64 arm i386; do
    bin="$Q/build/qemu-$arch"
    dst="$OUT_DIR/libqemu_${arch}.so"
    file -b "$bin" | grep -q 'x86-64.*static-pie linked' || { echo "unexpected binary: $(file -b "$bin")" >&2; exit 1; }
    "$bin" --version
    cp -f "$bin" "$dst"
    chmod 755 "$dst" 2>/dev/null || true
    ls -lh "$dst"
done
echo "==> done"
