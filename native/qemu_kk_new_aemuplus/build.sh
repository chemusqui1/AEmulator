#!/bin/bash
# Added for OneAEmu (2026-12-13). Rebuilds libqemu_aemuplus_arm.so (static aarch64 musl qemu-arm) from QEMU 8.2.4 + patches/ + src/.
#
# Needs: zig (default ~/.local/opt/zig-x86_64-linux-0.17.1/zig), ninja on PATH, python3, pkg-config, curl, llvm-strip (NDK).
# Meson comes from QEMU's own python/wheels. Network is used for the QEMU and glib tarballs and glib's wrap fallbacks
# (pcre2, libffi, zlib). Everything is built under $WORK; only the stripped binary is copied into jniLibs.
#
#   WORK=/tmp/qb ./build.sh            # builds and installs app/src/main/jniLibs/arm64-v8a/libqemu_aemuplus_arm.so
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
WORK=${WORK:-/tmp/qemu-aemu-build}
ZIG=${ZIG:-$HOME/.local/opt/zig-x86_64-linux-0.17.1/zig}
STRIP=${STRIP:-$HOME/Android/Sdk/ndk/30.0.16248370/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip}
mkdir -p "$WORK/dl" "$WORK/tools"; T=$WORK/tools

fetch() { [ -f "$WORK/dl/$2" ] || curl -sSL -o "$WORK/dl/$2" "$1"; echo "$3  $WORK/dl/$2" | sha256sum -c -; }
fetch https://github.com/qemu/qemu/archive/refs/tags/v8.2.4.tar.gz v8.2.4.tar.gz f446b29757094234c7a766a47af3d35a93d62d331f03befffd2e969d1c05ea56
fetch https://download.gnome.org/sources/glib/2.78/glib-2.78.6.tar.xz glib-2.78.6.tar.xz 244854654dd82c7ebcb2f8e246156d2a05eb9cd1ad07ed7a779659b4602c9fae

# compiler wrappers: meson 1.2 does not know "zig ld" (answer its probe as LLD); zig defines NDEBUG at -O2, which QEMU
# refuses (osdep.h); zig's linker rejects QEMU's .fa archive names, so they are passed as .fa.a links
for pair in acc:cc acxx:c++; do f=${pair%%:*}; m=${pair##*:}; cat > "$T/$f" <<EOF
#!/bin/bash
args=()
for a in "\$@"; do
  [ "\$a" = "-Wl,--version" ] && { echo "LLD 22.1.8 (compatible with GNU linkers)"; exit 0; }
  if [[ "\$a" == *.fa ]]; then ln -sf "\$(basename "\$a")" "\$a.a"; a="\$a.a"; fi
  args+=("\$a")
done
exec $ZIG $m -target aarch64-linux-musl "\${args[@]}" -UNDEBUG
EOF
done
printf '#!/bin/sh\nexec %s ar "$@"\n' "$ZIG" > "$T/aar"; printf '#!/bin/sh\nexec %s ranlib "$@"\n' "$ZIG" > "$T/aranlib"
chmod +x "$T"/*
BIN=$(dirname "$STRIP")
ln -sf acc "$T/x-gcc"; ln -sf acxx "$T/x-g++"; ln -sf aar "$T/x-ar"; ln -sf aranlib "$T/x-ranlib"
for t in strip nm objcopy windres; do ln -sf "$BIN/llvm-$t" "$T/x-$t"; done; ln -sf "$(command -v pkg-config)" "$T/x-pkg-config"

rm -rf "$WORK/qemu-8.2.4"; tar xzf "$WORK/dl/v8.2.4.tar.gz" -C "$WORK"
Q=$WORK/qemu-8.2.4
python3 -m zipfile -e "$Q"/python/wheels/meson-1.2.3-py3-none-any.whl "$T/mesonpkg"
cat > "$T/meson" <<EOF
#!/usr/bin/env python3
import sys; sys.path.insert(0, '$T/mesonpkg')
from mesonbuild.mesonmain import main
sys.exit(main())
EOF
chmod +x "$T/meson"; export PATH=$T:$PATH

cat > "$WORK/cross.ini" <<EOF
[binaries]
c = '$T/acc'
cpp = '$T/acxx'
ar = '$T/aar'
ranlib = '$T/aranlib'
strip = '$STRIP'
pkg-config = 'pkg-config'
[properties]
pkg_config_libdir = '$WORK/sys/lib/pkgconfig'
[host_machine]
system = 'linux'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
EOF
if [ ! -f "$WORK/sys/lib/libglib-2.0.a" ]; then
    rm -rf "$WORK/glib-2.78.6"; tar xJf "$WORK/dl/glib-2.78.6.tar.xz" -C "$WORK"
    (cd "$WORK/glib-2.78.6" && meson setup build --cross-file "$WORK/cross.ini" --prefix="$WORK/sys" --libdir=lib \
        --default-library=static --buildtype=release -Dtests=false -Dnls=disabled -Dlibmount=disabled -Dselinux=disabled \
        -Dxattr=false -Dlibelf=disabled -Dglib_debug=disabled -Dman=false -Ddtrace=false -Dsystemtap=false \
        -Dbsymbolic_functions=false --force-fallback-for=pcre2,libffi,zlib && ninja -C build install)
fi

cd "$Q"
for p in "$HERE"/patches/*.patch; do patch -p1 -s --no-backup-if-mismatch < "$p"; done
cp "$HERE"/src/* linux-user/; cp "$HERE"/src-target/i386/target_proc.h linux-user/i386/
# configure insists on a venv with pip (ensurepip); use the meson above instead
python3 - <<'EOF'
s = open('configure').read()
s = s.replace('python="$($python -B "${source_path}/python/scripts/mkvenv.py" create pyvenv)"',
              'mkdir -p pyvenv/bin; ln -sf "$(command -v python3)" pyvenv/bin/python3; ln -sf "$(command -v meson)" pyvenv/bin/meson; python="$(pwd)/pyvenv/bin/python3"', 1)
s = s.replace('$mkvenv ensuregroup --dir "${source_path}/python/wheels" \\\n     ${source_path}/pythondeps.toml meson || exit 1', 'true', 1)
open('configure', 'w').write(s)
EOF
mkdir -p b && cd b
PKG_CONFIG_LIBDIR=$WORK/sys/lib/pkgconfig ../configure --cross-prefix="$T/x-" --host-cc=cc --static --disable-system \
    --enable-linux-user --target-list=arm-linux-user --disable-tools --disable-docs --disable-werror \
    --without-default-features --disable-plugins --python=python3
ninja qemu-arm
"$STRIP" -o "$ROOT/app/src/main/jniLibs/arm64-v8a/libqemu_aemuplus_arm.so" qemu-arm
echo "installed $ROOT/app/src/main/jniLibs/arm64-v8a/libqemu_aemuplus_arm.so"
