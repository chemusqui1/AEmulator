#!/usr/bin/env bash
# Build libqemu_aemuplus_{arm,x86}.so (static x86_64 musl qemu-user 8.2.4) with zig.
# Adapted from build_linuxaarch64_zig.sh for x86_64 Android hosts (e.g. ThinkPad GoogleBook).
# Usage:
#     bash native/qemu_kk_new_aemuplus/build_linux_x86_64_zig.sh            # build (re-running resumes)
#     bash native/qemu_kk_new_aemuplus/build_linux_x86_64_zig.sh --clean    # start over (downloads kept)
# Overridable: WORK, OUT_DIR, JOBS, VENV
set -Eeuo pipefail

QEMU_VER=8.2.4
QEMU_SHA=f446b29757094234c7a766a47af3d35a93d62d331f03befffd2e969d1c05ea56
ZIG_VER=0.17.1
GLIB_VER=2.76.6
PCRE2_VER=10.44
FFI_VER=3.4.6
ZLIB_VER=1.3.1
GVDB_REV=0854af0fdb6d527a8d1999835ac2c5059976c210
TRIPLE=x86_64-linux-musl

SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORK="${WORK:-$HOME/.cache/aemuplus-build-x86_64}"
OUT_DIR="${OUT_DIR:-$SRC/../../app/src/main/jniLibs/x86_64}"
VENV="${VENV:-$HOME/.cache/aemu-tools/venv}"

if [ -z "${JOBS:-}" ]; then
    mem=$(awk '/MemAvailable/{print int($2/1048576)}' /proc/meminfo 2>/dev/null || echo 2)
    JOBS=$(nproc 2>/dev/null || echo 2)
    [ "$mem" -ge 1 ] || mem=1
    [ "$JOBS" -le "$mem" ] || JOBS=$mem
fi

DL="$WORK/dl" B="$WORK/build" SYS="$WORK/sysroot" BIN="$WORK/bin"

log() { printf '\n\033[1;32m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }
trap 'die "failed at line $LINENO: $BASH_COMMAND"' ERR

[ -d "$SRC/patches" ] && [ -d "$SRC/src" ] || die "put this script next to patches/ and src/"
[ "${1:-}" = "--clean" ] && rm -rf "$B" "$SYS" "$BIN"
mkdir -p "$DL" "$B" "$SYS" "$BIN" "$WORK/tmp"
export TMPDIR="$WORK/tmp"
unset CC CXX AR CFLAGS CXXFLAGS CPPFLAGS LDFLAGS PKG_CONFIG_PATH

# ---- 1. zig, meson, ninja (reuse shared venv if present) ---------------------
if [ ! -x "$VENV/bin/meson" ]; then
    log "installing zig $ZIG_VER, meson, ninja into $VENV"
    rm -rf "$VENV"
    python3 -m venv "$VENV"
    "$VENV/bin/pip" install --retries 10 "ziglang==$ZIG_VER" meson==1.5.2 ninja packaging tomli setuptools
fi
export PATH="$BIN:$VENV/bin:$PATH"
if [ "$(cat "$WORK/.zigver" 2>/dev/null || true)" != "$ZIG_VER" ]; then
    rm -rf "$B" "$SYS" "$WORK/zig-cache"
    mkdir -p "$B" "$SYS"
    echo "$ZIG_VER" > "$WORK/.zigver"
fi
ZIGDIR=$("$VENV/bin/python" -c 'import ziglang,os;print(os.path.dirname(ziglang.__file__))')

# ---- 2. cross tool wrappers ---------------------------------------------------
wrap() {
    local n=$1; shift
    cat > "$BIN/$TRIPLE-$n" <<W
#!/bin/bash
export ZIG_LIB_DIR="$ZIGDIR/lib"
export ZIG_LOCAL_CACHE_DIR="$WORK/zig-cache" ZIG_GLOBAL_CACHE_DIR="$WORK/zig-cache"
W
    case $n in
    gcc|g++) cat >> "$BIN/$TRIPLE-$n" <<W
case "\$*" in *-Wl,--version*) echo "LLD 19.1.7 (compatible with GNU linkers)"; exit 0;; esac
args=()
for a in "\$@"; do
    case "\$a" in
    -static-pie) args+=(-static -pie) ;;
    *.fa) if [ -f "\$a" ]; then ln -sf "\${a##*/}" "\$a.a"; a="\$a.a"; fi; args+=("\$a") ;;
    *) args+=("\$a") ;;
    esac
done
exec "$ZIGDIR/zig" $* -fPIE "\${args[@]}" -UNDEBUG -fno-sanitize=undefined
W
        ;;
    *) echo "exec \"$ZIGDIR/zig\" $* \"\$@\"" >> "$BIN/$TRIPLE-$n" ;;
    esac
    chmod +x "$BIN/$TRIPLE-$n"
}
wrap gcc cc -target $TRIPLE
wrap g++ c++ -target $TRIPLE
wrap ar ar
wrap ranlib ranlib
ln -sf /usr/bin/nm "$BIN/$TRIPLE-nm"
cat > "$BIN/$TRIPLE-pkg-config" <<W
#!/bin/sh
export PKG_CONFIG_LIBDIR="$SYS/lib/pkgconfig" PKG_CONFIG_PATH=
exec /usr/bin/pkg-config --static "\$@"
W
chmod +x "$BIN/$TRIPLE-pkg-config"
T="$BIN/$TRIPLE"

# ---- 3. downloads ---------------------------------------------------------------
fetch() {
    if [ ! -f "$DL/$1" ]; then
        log "downloading $1"
        curl -fL --retry 10 --retry-all-errors -o "$DL/$1.part" "$2"
        mv "$DL/$1.part" "$DL/$1"
    fi
    if [ -n "${3:-}" ]; then
        echo "$3  $DL/$1" | sha256sum -c --quiet || { rm -f "$DL/$1"; die "bad checksum for $1, run again"; }
    fi
}
unpack() {
    rm -rf "$2"; mkdir -p "$2"; tar -xf "$DL/$1" -C "$2" --strip-components=1
}
GH=https://github.com
fetch qemu.tar.gz "$GH/qemu/qemu/archive/refs/tags/v$QEMU_VER.tar.gz" $QEMU_SHA
fetch zlib-$ZLIB_VER.tar.gz "$GH/madler/zlib/releases/download/v$ZLIB_VER/zlib-$ZLIB_VER.tar.gz" 9a93b2b7dfdac77ceba5a558a580e74667dd6fede4585b91eefb60f03b72df23
fetch pcre2-$PCRE2_VER.tar.bz2 "$GH/PCRE2Project/pcre2/releases/download/pcre2-$PCRE2_VER/pcre2-$PCRE2_VER.tar.bz2" d34f02e113cf7193a1ebf2770d3ac527088d485d4e047ed10e5d217c6ef5de96
fetch libffi-$FFI_VER.tar.gz "$GH/libffi/libffi/releases/download/v$FFI_VER/libffi-$FFI_VER.tar.gz" b0dea9df23c863a7a50e825440f3ebffabd65df1497108e5d437747843895a4e
fetch glib-$GLIB_VER.tar.gz "$GH/GNOME/glib/archive/refs/tags/$GLIB_VER.tar.gz"
fetch gvdb.tar.gz "$GH/GNOME/gvdb/archive/$GVDB_REV.tar.gz"

# ---- 4. static dependencies ----------------------------------------------------
export CC="$T-gcc" AR="$T-ar" RANLIB="$T-ranlib"
if [ ! -f "$SYS/.zlib" ]; then
    log "building zlib"
    unpack zlib-$ZLIB_VER.tar.gz "$B/zlib"
    (cd "$B/zlib" && CHOST=$TRIPLE ./configure --static --prefix="$SYS" && make -j"$JOBS" install)
    touch "$SYS/.zlib"
fi
autodep() {
    local n=$1 a=$2; shift 2
    [ -f "$SYS/.$n" ] && return 0
    log "building $n"
    unpack "$a" "$B/$n"
    (cd "$B/$n" &&
        ./configure --host=$TRIPLE --prefix="$SYS" --libdir="$SYS/lib" --disable-shared --enable-static "$@" &&
        make -j"$JOBS" && make install)
    touch "$SYS/.$n"
}
autodep pcre2 pcre2-$PCRE2_VER.tar.bz2
autodep libffi libffi-$FFI_VER.tar.gz --disable-docs
unset CC AR RANLIB

if [ ! -f "$SYS/.glib" ]; then
    log "building glib (static)"
    unpack glib-$GLIB_VER.tar.gz "$B/glib"
    unpack gvdb.tar.gz "$B/glib/subprojects/gvdb"
    cat > "$B/cross.ini" <<W
[binaries]
c = '$T-gcc'
cpp = '$T-g++'
ar = '$T-ar'
ranlib = '$T-ranlib'
pkg-config = '$T-pkg-config'
[host_machine]
system = 'linux'
cpu_family = 'x86_64'
cpu = 'x86_64'
endian = 'little'
W
    meson setup "$B/glib/_b" "$B/glib" --cross-file "$B/cross.ini" --prefix="$SYS" --libdir=lib \
        --default-library=static --buildtype=release --wrap-mode=nodownload \
        -Dtests=false -Dnls=disabled -Dselinux=disabled -Dlibmount=disabled -Dxattr=false \
        -Dlibelf=disabled -Dglib_debug=disabled
    ninja -C "$B/glib/_b" -j"$JOBS"
    meson install -C "$B/glib/_b" --no-rebuild
    touch "$SYS/.glib"
fi

# ---- 5. qemu source + our changes ------------------------------------------------
Q="$B/qemu"
STAMP=$(cd "$SRC" && find patches src src-target -type f -print0 | LC_ALL=C sort -z | xargs -0 sha256sum | sha256sum | cut -d' ' -f1)
if [ "$(cat "$Q/.stamp" 2>/dev/null || true)" != "$STAMP" ]; then
    log "unpacking qemu $QEMU_VER and applying patches"
    unpack qemu.tar.gz "$Q"
    while IFS= read -r p; do
        patch -d "$Q" -p1 --forward --batch --quiet < "$p" || die "patch failed: ${p##*/}"
    done < <(printf '%s\n' "$SRC"/patches/*.patch | LC_ALL=C sort)
    cp "$SRC"/src/* "$Q/linux-user/"
    cp "$SRC"/src-target/i386/target_proc.h "$Q/linux-user/i386/target_proc.h"
    mkdir -p "$Q/subprojects/keycodemapdb" && touch "$Q/subprojects/keycodemapdb/README"
    sed -i "/subdir('fp')/d" "$Q/tests/meson.build"
    echo "$STAMP" > "$Q/.stamp"
fi

# ---- 6. configure + build ----------------------------------------------------------
if [ ! -f "$Q/build/.configured" ]; then
    log "configuring qemu for x86_64-linux-musl"
    rm -rf "$Q/build"; mkdir -p "$Q/build"
    (cd "$Q/build" && ../configure \
        --python="$VENV/bin/python" \
        --cross-prefix="$T-" --cc="$T-gcc" --cxx="$T-g++" --host-cc=cc \
        --cpu=x86_64 \
        --target-list=arm-linux-user,i386-linux-user \
        --static --enable-pie --disable-werror --disable-download \
        --disable-system --disable-tools --disable-docs --disable-guest-agent \
        --disable-attr --disable-capstone --disable-debug-info \
        --extra-cflags="-O3 -march=x86_64_v3" \
        --extra-ldflags="-s -Wl,-z,max-page-size=16384") ||
        die "configure failed, see $Q/build/meson-logs/meson-log.txt"
    touch "$Q/build/.configured"
fi
log "compiling qemu with $JOBS job(s)"
ninja -C "$Q/build" -j"$JOBS" qemu-arm qemu-i386

# ---- 7. install ----------------------------------------------------------------------
log "copying to $OUT_DIR"
mkdir -p "$OUT_DIR"
for pair in arm:arm i386:x86; do
    bin="$Q/build/qemu-${pair%:*}" dst="$OUT_DIR/libqemu_aemuplus_${pair#*:}.so"
    file -b "$bin" | grep -q 'x86-64.*static-pie linked' || die "unexpected binary: $(file -b "$bin")"
    if [ "$(uname -m)" = x86_64 ]; then
        "$bin" --version || die "$bin does not run"
    fi
    cp -f "$bin" "$dst"
    chmod 755 "$dst" 2>/dev/null || true
    ls -lh "$dst"
done
log "done"
