#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# Cross-builds stock QEMU (ppc-softmmu only) for Android arm64 with the NDK clang.
# Result (in $OUT, default <repo>/qemu-out):
#   jniLibs/arm64-v8a/libqemu-system-ppc.so   PIE executable named like a library, so the
#                                             package manager extracts it into nativeLibraryDir
#   assets/qemu/openbios-ppc, vgabios-stdvga.bin   firmware read with -L
#
# Needs: ANDROID_NDK_HOME (r26+), meson, ninja, pkg-config, python3, curl, make, xz.
# The sources are downloaded unmodified; the small bionic fixes are applied by patch_qemu().
set -euo pipefail

QEMU_VERSION=${QEMU_VERSION:-10.2.4}
GLIB_VERSION=${GLIB_VERSION:-2.78.6}
PIXMAN_VERSION=${PIXMAN_VERSION:-0.43.4}
LIBFFI_VERSION=${LIBFFI_VERSION:-3.4.6}
PCRE2_VERSION=${PCRE2_VERSION:-10.42}
API=${ANDROID_API:-30}
TRIPLE=aarch64-linux-android

root=$(CDPATH='' cd -- "$(dirname -- "$0")/../.." && pwd)
WORK=${WORK:-$root/.qemu-build}
OUT=${OUT:-$root/qemu-out}
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "Set ANDROID_NDK_HOME" >&2; exit 1; }
TOOLS=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
JOBS=${JOBS:-$(nproc)}

PREFIX=$WORK/prefix
SRC=$WORK/src
SHIM=$WORK/shim
mkdir -p "$PREFIX" "$SRC" "$SHIM"

export CC="$TOOLS/${TRIPLE}${API}-clang"
export CXX="$TOOLS/${TRIPLE}${API}-clang++"
export AR="$TOOLS/llvm-ar" RANLIB="$TOOLS/llvm-ranlib" NM="$TOOLS/llvm-nm"
export STRIP="$TOOLS/llvm-strip" OBJCOPY="$TOOLS/llvm-objcopy" LD="$TOOLS/ld.lld"
# QEMU's own code is compiled without branch protection; its coroutines use the assembly
# backend tools/qemu/coroutine-aarch64.c because bionic's PAC-signed longjmp crashes the stock one.
COMMON_CFLAGS="-O2 -fPIC -mbranch-protection=none -I$PREFIX/include"

fetch() { # url dir
    local url=$1 dir=$2 file
    [ -d "$SRC/$dir" ] && return
    file=$SRC/$(basename "$url")
    [ -f "$file" ] || curl -fL --retry 3 -o "$file" "$url"
    mkdir -p "$SRC/$dir.tmp"
    tar -xf "$file" -C "$SRC/$dir.tmp" --strip-components=1
    mv "$SRC/$dir.tmp" "$SRC/$dir"
}

# pkg-config for the target: only our prefix, static link line.
cat > "$SHIM/pkg-config" <<SH
#!/bin/sh
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig:$PREFIX/share/pkgconfig"
export PKG_CONFIG_PATH=
exec pkg-config --static "\$@"
SH
chmod +x "$SHIM/pkg-config"

cross_file() { # name [extra properties lines]
    cat > "$WORK/$1.ini" <<INI
[binaries]
c = '$CC'
cpp = '$CXX'
ar = '$AR'
strip = '$STRIP'
pkg-config = '$SHIM/pkg-config'

[built-in options]
c_args = ['-O2', '-fPIC', '-mbranch-protection=none', '-I$PREFIX/include']
c_link_args = ['-L$PREFIX/lib']

[properties]
growing_stack = false
have_c99_vsnprintf = true
have_c99_snprintf = true
have_unix98_printf = true
va_val_copy = true
needs_exe_wrapper = true

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
INI
}

build_libffi() {
    [ -f "$PREFIX/lib/libffi.a" ] && return
    fetch "https://github.com/libffi/libffi/releases/download/v$LIBFFI_VERSION/libffi-$LIBFFI_VERSION.tar.gz" libffi
    (cd "$SRC/libffi" && ./configure --host=$TRIPLE --prefix="$PREFIX" --enable-static --disable-shared \
        --disable-docs CFLAGS="$COMMON_CFLAGS" >/dev/null && make -j"$JOBS" install >/dev/null)
}

build_pcre2() {
    [ -f "$PREFIX/lib/libpcre2-8.a" ] && return
    fetch "https://github.com/PCRE2Project/pcre2/releases/download/pcre2-$PCRE2_VERSION/pcre2-$PCRE2_VERSION.tar.gz" pcre2
    (cd "$SRC/pcre2" && ./configure --host=$TRIPLE --prefix="$PREFIX" --enable-static --disable-shared \
        CFLAGS="$COMMON_CFLAGS" >/dev/null && make -j"$JOBS" install >/dev/null)
}

build_glib() {
    [ -f "$PREFIX/lib/libglib-2.0.a" ] && return
    fetch "https://download.gnome.org/sources/glib/${GLIB_VERSION%.*}/glib-$GLIB_VERSION.tar.xz" glib
    cross_file glib
    python3 - "$SRC/glib" <<'PY'
import sys, pathlib, re
root = pathlib.Path(sys.argv[1])
p = root / "meson.build"
s = p.read_text()
old = "cc.has_header_symbol('pthread.h', 'pthread_cond_timedwait_relative_np')"
assert old in s, "glib: pthread_cond_timedwait_relative_np anchor not found"
p.write_text(s.replace(old, "false"))
PY
    rm -rf "$SRC/glib/build"
    (cd "$SRC/glib" && meson setup build --cross-file "$WORK/glib.ini" --prefix "$PREFIX" \
        --default-library static --buildtype release \
        -Dtests=false -Dglib_debug=disabled -Dselinux=disabled \
        -Dlibmount=disabled -Dxattr=false -Dnls=disabled -Dsysprof=disabled -Dlibelf=disabled \
        -Dman=false -Ddtrace=false -Dsystemtap=false -Dbsymbolic_functions=false \
        -Dglib_assert=false -Dglib_checks=false \
        && ninja -C build install)
}

build_pixman() {
    [ -f "$PREFIX/lib/libpixman-1.a" ] && return
    fetch "https://www.cairographics.org/releases/pixman-$PIXMAN_VERSION.tar.gz" pixman
    cross_file pixman
    rm -rf "$SRC/pixman/build"
    (cd "$SRC/pixman" && meson setup build --cross-file "$WORK/pixman.ini" --prefix "$PREFIX" \
        --default-library static --buildtype release -Dtests=disabled -Ddemos=disabled \
        -Dopenmp=disabled -Dgtk=disabled -Dlibpng=disabled && ninja -C build install)
}

patch_qemu() {
    python3 - "$SRC/qemu" <<'PY'
import sys, pathlib
root = pathlib.Path(sys.argv[1])

def edit(path, old, new):
    p = root / path
    s = p.read_text()
    if "MAMULATOR" in s and new in s:
        return
    assert old in s, f"{path}: anchor not found"
    p.write_text(s.replace(old, new, 1))

# bionic has neither shm_open() nor librt (the functions live in libc); do not require it.
edit("meson.build", "rt = cc.find_library('rt', required: true)",
     "rt = cc.find_library('rt', required: false) # MAMULATOR")
# bionic: major()/minor() live in sys/sysmacros.h.
edit("include/qemu/osdep.h", "#include <sys/types.h>\n#include <stdlib.h>",
     "#include <sys/types.h>\n#ifdef __ANDROID__ /* MAMULATOR */\n#include <sys/sysmacros.h>\n#endif\n#include <stdlib.h>")
# linux/mman.h clashes with bionic headers; the two flags are defined below instead.
edit("util/mmap-alloc.c", "#ifdef CONFIG_LINUX\n#include <linux/mman.h>",
     "#if defined(CONFIG_LINUX) && !defined(__ANDROID__) /* MAMULATOR */\n#include <linux/mman.h>")
edit("util/mmap-alloc.c", "#define MAP_SYNC              0x0\n#define MAP_SHARED_VALIDATE   0x0\n#endif /* CONFIG_LINUX */",
     "#ifndef MAP_SYNC\n#define MAP_SYNC              0x0\n#endif\n#ifndef MAP_SHARED_VALIDATE\n#define MAP_SHARED_VALIDATE   0x0\n#endif\n#endif /* CONFIG_LINUX */")
# bionic has no shm_open(): anonymous shared memory comes from memfd_create().
edit("util/oslib-posix.c",
     "    cur_sequence = qatomic_fetch_inc(&sequence);\n\n    /*\n     * Let's use `mode = 0`",
     "#ifdef __ANDROID__ /* MAMULATOR */\n    (void)shm_name; (void)oflag; (void)cur_sequence; (void)sequence; (void)mode;\n"
     "    fd = memfd_create(\"qemu-shm\", MFD_CLOEXEC);\n    if (fd < 0 || ftruncate(fd, size) == -1) {\n"
     "        error_setg_errno(errp, errno, \"failed to create shared memory\");\n"
     "        if (fd >= 0) {\n            close(fd);\n        }\n        return -1;\n    }\n    return fd;\n#else\n"
     "    cur_sequence = qatomic_fetch_inc(&sequence);\n\n    /*\n     * Let's use `mode = 0`")
edit("util/oslib-posix.c",
     "                         \"failed to resize POSIX shared memory to %zu\", size);\n        close(fd);\n        return -1;\n    }\n\n    return fd;\n}",
     "                         \"failed to resize POSIX shared memory to %zu\", size);\n        close(fd);\n        return -1;\n    }\n\n    return fd;\n#endif\n}")
PY
    # PAC-safe coroutine switching: replaces the setjmp-based sigaltstack backend.
    cp "$root/tools/qemu/coroutine-aarch64.c" "$SRC/qemu/util/coroutine-sigaltstack.c"
}

build_qemu() {
    fetch "https://download.qemu.org/qemu-$QEMU_VERSION.tar.xz" qemu
    patch_qemu
    rm -rf "$WORK/qemu-build"
    mkdir -p "$WORK/qemu-build"
    (
        cd "$WORK/qemu-build"
        export PKG_CONFIG="$SHIM/pkg-config"
        "$SRC/qemu/configure" \
            --target-list=ppc-softmmu --cross-prefix="${TRIPLE}-" --cpu=aarch64 \
            --cc="$CC" --cxx="$CXX" --host-cc=cc \
            --extra-cflags="$COMMON_CFLAGS -Wno-unknown-warning-option -Wno-unknown-attributes -Wno-unused-function" \
            --extra-ldflags="-L$PREFIX/lib" \
            --with-coroutine=sigaltstack --enable-coroutine-pool \
            --enable-vnc --audio-drv-list= \
            --disable-werror --disable-docs --disable-tools --disable-guest-agent --disable-user \
            --disable-linux-user --disable-bsd-user --disable-plugins --disable-rust \
            --disable-slirp --disable-vnc-jpeg --disable-png --disable-vnc-sasl --disable-sdl \
            --disable-gtk --disable-curses --disable-opengl --disable-virglrenderer --disable-kvm \
            --disable-xen --disable-capstone --disable-libssh --disable-gnutls --disable-nettle \
            --disable-gcrypt --disable-vhost-net --disable-vhost-user --disable-spice \
            --disable-usb-redir --disable-libusb --disable-numa --disable-seccomp --disable-bzip2 \
            --disable-lzo --disable-snappy --disable-zstd --disable-libnfs --disable-curl \
            --disable-dbus-display --disable-linux-aio --disable-linux-io-uring --disable-virtfs \
            --disable-cap-ng --disable-attr --disable-selinux --disable-libiscsi --disable-rdma \
            --disable-brlapi --disable-vde --disable-netmap --disable-tpm --disable-smartcard \
            --disable-install-blobs --disable-debug-info --disable-safe-stack
        make -j"$JOBS" qemu-system-ppc
    )
}

install_outputs() {
    mkdir -p "$OUT/jniLibs/arm64-v8a" "$OUT/assets/qemu"
    local bin
    bin=$(find "$WORK/qemu-build" -maxdepth 1 -name qemu-system-ppc -type f | head -n1)
    [ -n "$bin" ] || { echo "qemu-system-ppc was not produced" >&2; exit 1; }
    "$STRIP" -o "$OUT/jniLibs/arm64-v8a/libqemu-system-ppc.so" "$bin"
    for f in openbios-ppc vgabios-stdvga.bin; do
        cp "$SRC/qemu/pc-bios/$f" "$OUT/assets/qemu/$f"
    done
    printf '%s\n' "$QEMU_VERSION" > "$OUT/assets/qemu/VERSION"
    ls -l "$OUT/jniLibs/arm64-v8a" "$OUT/assets/qemu"
}

build_libffi
build_pcre2
build_glib
build_pixman
build_qemu
install_outputs
