#!/bin/bash
# Omnihome direct display: builds the second aquamarine, the one Hyprland loads when the app's
# "Direct display" setting is on (rootfs/overlay/etc/phoshdroid/lib-direct/README.md).
#
# It is the shipped aquamarine (sources.json: the pinned 0.16.0 archive plus patches/aquamarine.patch)
# with patches/aquamarine-direct-display.patch on top. When that patch no longer applies, after an
# aquamarine update, this script says so and exits 3: the session then keeps using the stock
# library, and the setting falls back to X11 by itself, until the patch is brought up to date.
#
# No QEMU: the ARM sysroot is the desktop image from the base pack release plus the pinned ARM
# development packages, checksum-verified and only unpacked; hyprwayland-scanner is the host's.
# Host needs: clang, cmake, bsdtar, curl, python3, hyprwayland-scanner (same version as the
# guest's, see guest-packages.lock.json). Around 6 GB of disk under WORK.
#
#   rootfs/graphics-runtime/build-direct-display.sh WORK [OUT]
#   OUT defaults to rootfs/overlay/etc/phoshdroid/lib-direct/libaquamarine.so.15
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
work=$(mkdir -p "${1:?usage: $0 WORK [OUT]}" && cd "$1" && pwd)
out=${2:-$repo/rootfs/overlay/etc/phoshdroid/lib-direct/libaquamarine.so.15}
sysroot=$work/sysroot host=$work/host cache=$work/cache
mkdir -p "$sysroot" "$host" "$cache"

# 1. The sysroot.
pack_prop() { grep "^$1=" "$repo/rootfs/base-pack.properties" | cut -d= -f2; }
img=$cache/rootfs.bin
if [[ ! -f $img ]]; then
    curl -fsSL --retry 3 -o "$img.part" \
        "https://github.com/$(pack_prop repository)/releases/download/$(pack_prop tag)/rootfs.bin"
    mv "$img.part" "$img"
fi
echo "$(pack_prop rootfs.bin.sha256)  $img" | sha256sum -c --quiet -
[[ -e $sysroot/usr/lib/libc.so.6 ]] || bsdtar -xpf "$img" -C "$sysroot"
python3 - "$repo" "$work" <<'PY'
import hashlib, json, pathlib, subprocess, sys, urllib.request
repo, work = map(pathlib.Path, sys.argv[1:])
def unpack(p, dest):
    f = work / 'cache' / p['url'].rsplit('/', 1)[1]
    if not f.exists() or hashlib.sha256(f.read_bytes()).hexdigest() != p['sha256']:
        urllib.request.urlretrieve(p['url'], f)
    if hashlib.sha256(f.read_bytes()).hexdigest() != p['sha256']:
        sys.exit(f'{f.name}: checksum mismatch')
    stamp = dest / '.unpacked' / f.name
    if stamp.exists():
        return
    subprocess.run(['bsdtar', '-xpf', str(f), '-C', str(dest), '--exclude', '.PKGINFO', '--exclude', '.BUILDINFO',
                    '--exclude', '.MTREE', '--exclude', '.INSTALL'], check=True)
    stamp.parent.mkdir(exist_ok=True)
    stamp.touch()
for p in json.load(open(repo / 'rootfs/graphics-runtime/build-dependencies.lock.json'))['packages']:
    unpack(p, work / 'sysroot')
for p in json.load(open(repo / 'rootfs/graphics-runtime/host-tools.lock.json'))['tools']:
    if isinstance(p, dict) and 'url' in p:
        unpack(p, work / 'host')
PY

# 2. The source: the pinned archive, the shipped patch, then ours.
read -r archive sha patch patch_sha < <(python3 -c '
import json, sys
c = json.load(open(sys.argv[1]))["components"]["aquamarine"]
print(c["archive"], c["archive_sha256"], c["patch"], c["patch_sha256"])' "$here/sources.json")
[[ -f $cache/$archive ]] || curl -fsSL --retry 3 -o "$cache/$archive" \
    "$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["components"]["aquamarine"]["source_url"])' "$here/sources.json")"
echo "$sha  $cache/$archive" | sha256sum -c --quiet -
echo "$patch_sha  $here/$patch" | sha256sum -c --quiet -
src=$work/aquamarine-src
rm -rf "$src" && mkdir -p "$src"
tar -xzf "$cache/$archive" -C "$src" --strip-components=1
patch -d "$src" -p1 --quiet < "$here/$patch"
if ! patch -d "$src" -p1 --quiet --dry-run < "$here/patches/aquamarine-direct-display.patch" > /dev/null; then
    echo "patches/aquamarine-direct-display.patch no longer applies to this aquamarine: the shipped"
    echo "direct display library stays as it is; bring the patch up to date to rebuild it."
    exit 3
fi
patch -d "$src" -p1 --quiet < "$here/patches/aquamarine-direct-display.patch"

# 3. Build, with build.py's flags: no builder paths inside the library.
maps=()
for pair in "$HOME=/usr/src/builder" "$repo=/usr/src/omdroid" "$work=/usr/src/omdroid-build" "$host=/usr/src/toolchain" "$sysroot="; do
    maps+=("-ffile-prefix-map=$pair" "-fmacro-prefix-map=$pair")
done
cat > "$work/arm.cmake" <<EOF
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_SYSROOT "$sysroot")
set(CMAKE_C_COMPILER clang)
set(CMAKE_CXX_COMPILER clang++)
set(CMAKE_C_COMPILER_TARGET aarch64-unknown-linux-gnu)
set(CMAKE_CXX_COMPILER_TARGET aarch64-unknown-linux-gnu)
set(CMAKE_C_COMPILER_EXTERNAL_TOOLCHAIN "$sysroot/usr")
set(CMAKE_CXX_COMPILER_EXTERNAL_TOOLCHAIN "$sysroot/usr")
set(CMAKE_FIND_ROOT_PATH "$sysroot")
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
set(CMAKE_SHARED_LINKER_FLAGS_INIT "-fuse-ld=$host/usr/bin/ld.lld")
set(CMAKE_EXE_LINKER_FLAGS_INIT "-fuse-ld=$host/usr/bin/ld.lld")
EOF
export PATH=$host/usr/bin:$PATH LD_LIBRARY_PATH=$host/usr/lib PKG_CONFIG_SYSROOT_DIR=$sysroot \
    PKG_CONFIG_LIBDIR=$sysroot/usr/lib/pkgconfig:$sysroot/usr/share/pkgconfig
rm -rf "$work/build"
cmake -S "$src" -B "$work/build" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$work/arm.cmake" \
    -DCMAKE_INSTALL_PREFIX=/opt/omarchy-android/aquamarine -Dhyprwayland-scanner_DIR=/usr/lib/cmake/hyprwayland-scanner \
    -DCMAKE_C_FLAGS="${maps[*]}" -DCMAKE_CXX_FLAGS="${maps[*]}" > "$work/configure.log"
cmake --build "$work/build" -j"$(nproc)" > "$work/build.log"
mkdir -p "$(dirname "$out")"
cp "$work/build/libaquamarine.so.0.16.0" "$out"

# 4. It must stand in for the stock library: every symbol Hyprland may use is still there.
stock=$repo/rootfs/overlay/etc/phoshdroid/lib/libaquamarine.so.15
missing=$(comm -23 <(llvm-nm -D --defined-only "$stock" | awk '{print $3}' | sort) \
                   <(llvm-nm -D --defined-only "$out" | awk '{print $3}' | sort))
if [[ -n $missing ]]; then
    echo "the direct display library lacks symbols the stock one exports:"; echo "$missing" | head
    exit 1
fi
if strings "$out" | grep -qF "$HOME"; then
    echo "a builder path leaked into $out"; exit 1
fi
echo "built $out ($(sha256sum "$out" | cut -c1-64)); pin it in rootfs/elf-pins.json"
