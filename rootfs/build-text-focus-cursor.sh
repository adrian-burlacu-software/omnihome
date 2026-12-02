#!/bin/bash
# Builds omdroid-text-focus-cursor.so, the Hyprland cursor-shape text-focus
# plugin, for aarch64 and installs it where the guest image and the APK overlay
# pick it up.
#
# Why a container: Hyprland's plugin ABI is pinned to the exact compiler,
# header tree and commit hash of /opt/omarchy-android/hyprland/bin/Hyprland
# (v0.56.1-1-g5c897c03). Building inside the guest image against
# /opt/omarchy-android/hyprland/share/pkgconfig/hyprland.pc guarantees the
# plugin's __hyprland_api_get_client_hash() and C++ ABI match the image's
# compositor binary. The image ships the headers and runtime libraries, but no
# compiler or pkg-config, so gcc and pkgconf are installed into the builder
# container on first use.
#
# Usage: ./rootfs/build-text-focus-cursor.sh [--keep] [--no-install]
#   --keep         leave the builder container running
#   --no-install   do not install gcc/pkgconf into the container (fail instead)
#
# Output:
#   rootfs/overlay/etc/phoshdroid/bin/omdroid-text-focus-cursor.so  (committed)
#   $OMDROID_TEXT_FOCUS_CURSOR_WORK (default ~/.cache/omdroid/text-focus-cursor)
#     omdroid-text-focus-cursor.so, omdroid-text-focus-cursor-selftest, logs/
#
# Gates (all run inside the guest image under qemu-user before installing):
#   1. Standalone harness (--self-test): record writer, Adwaita Xcursor theme
#      loading + 0 false positives across all non-text cursors, and full
#      cursor/focus state machine.
#   2. Plugin ABI probe (--probe-plugin): dlopen(RTLD_LAZY), check
#      pluginAPIVersion() == "0.1" and __hyprland_api_get_client_hash() ==
#      /opt/omarchy-android/hyprland/bin/Hyprland's Version ABI string.
#   3. Symbol resolution: every undefined dynamic symbol in the plugin must be
#      exported by /opt/omarchy-android/hyprland/bin/Hyprland or its runtime
#      shared libraries in the guest image.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

SRC_DIR="$SCRIPT_DIR/text-focus-cursor"
OUT_DIR="$SCRIPT_DIR/overlay/etc/phoshdroid/bin"
OUT="$OUT_DIR/omdroid-text-focus-cursor.so"

ROOTFS="$PROJECT_DIR/app/src/main/assets/rootfs.bin"
IMAGE="${OMDROID_TEXT_FOCUS_CURSOR_IMAGE:-${OMDROID_TEXT_FOCUS_IMAGE:-omdroid-guest:0.0.14}}"
CONTAINER="${OMDROID_TEXT_FOCUS_CURSOR_CONTAINER:-omdroid-text-focus-cursor-builder}"
WORK="${OMDROID_TEXT_FOCUS_CURSOR_WORK:-${XDG_CACHE_HOME:-$HOME/.cache}/omdroid/text-focus-cursor}"
KEEP=0
INSTALL=1

while [ $# -gt 0 ]; do
    case "$1" in
        --keep) KEEP=1 ;;
        --no-install) INSTALL=0 ;;
        -h|--help) sed -n '2,35p' "$0"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
    shift
done

say() { printf '\n=== %s ===\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

for f in cursor_focus_core.hpp cursor_focus_core.cpp cursor_buffer_access.hpp \
         xfixes_watcher.hpp xfixes_watcher.cpp \
         omdroid-text-focus-cursor.cpp selftest.cpp; do
    [ -f "$SRC_DIR/$f" ] || fail "missing $SRC_DIR/$f"
done
command -v docker >/dev/null || fail "docker is required (qemu-user binfmt runs the arm64 image)"

# ---------------------------------------------------------------- image
say "Builder image $IMAGE"
if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
    [ -f "$ROOTFS" ] || fail "no $IMAGE and no $ROOTFS: run rootfs/package-omarchy-rootfs.sh first, or docker import the guest image as $IMAGE"
    echo "importing $ROOTFS as $IMAGE (a few minutes)"
    docker import --platform linux/arm64 "$ROOTFS" "$IMAGE"
fi

mkdir -p "$WORK/logs"

# ---------------------------------------------------------------- container
say "Builder container ($CONTAINER)"
if docker inspect "$CONTAINER" >/dev/null 2>&1; then
    echo "reusing the existing builder container"
else
    docker run -d --name "$CONTAINER" --platform linux/arm64 \
        -v "$WORK:/build" -v "$SCRIPT_DIR:/src:ro" "$IMAGE" sleep infinity >/dev/null
fi

if ! docker exec "$CONTAINER" bash -lc 'command -v g++ >/dev/null && command -v pkg-config >/dev/null' 2>/dev/null; then
    [ "$INSTALL" = 1 ] || fail "the container has no g++/pkg-config and --no-install was given"
    echo "installing gcc (with g++) and pkgconf in the container (the image ships no compiler)"
    docker exec "$CONTAINER" bash -lc 'pacman -Sy --noconfirm && pacman -S --needed --noconfirm gcc pkgconf' \
        > "$WORK/logs/install.log" 2>&1 || { tail -30 "$WORK/logs/install.log" >&2; fail "gcc/pkgconf install failed"; }
fi
docker exec "$CONTAINER" bash -lc '
    command -v g++ >/dev/null && command -v pkg-config >/dev/null &&
    test -f /opt/omarchy-android/hyprland/share/pkgconfig/hyprland.pc &&
    test -f /opt/omarchy-android/hyprland/include/hyprland/src/plugins/PluginAPI.hpp
' || fail "the image lacks g++, pkg-config or /opt/omarchy-android/hyprland headers"

# ---------------------------------------------------------------- build
say "Building"
docker exec "$CONTAINER" bash -lc '
    set -eo pipefail
    export PKG_CONFIG_PATH=/opt/omarchy-android/hyprland/share/pkgconfig:/opt/omarchy-android/aquamarine/lib/pkgconfig:/usr/lib/pkgconfig:/usr/share/pkgconfig
    rm -rf /build/obj /build/omdroid-text-focus-cursor.so /build/omdroid-text-focus-cursor-selftest
    mkdir -p /build/obj

    echo "compiler: $(g++ --version | head -n 1)"
    HYPR_CFLAGS=$(pkg-config --cflags hyprland | sed "s/-I/-isystem /g")
    XCB_CFLAGS=$(pkg-config --cflags xcb xcb-xfixes)
    XCB_LIBS=$(pkg-config --libs xcb xcb-xfixes)

    # Keep assertion and debug file names independent of the builder account.
    path_flags=(-ffile-prefix-map=/src=/usr/src/omdroid
                -fmacro-prefix-map=/src=/usr/src/omdroid
                -ffile-prefix-map=/build=/usr/src/omdroid-build
                -fmacro-prefix-map=/build=/usr/src/omdroid-build
                "-ffile-prefix-map=$HOME=/usr/src/builder"
                "-fmacro-prefix-map=$HOME=/usr/src/builder")

    g++ "${path_flags[@]}" -std=c++23 -O2 -fPIC -Wall -Wextra -Werror \
        -c /src/text-focus-cursor/cursor_focus_core.cpp -o /build/obj/core.o
    g++ "${path_flags[@]}" -std=c++23 -O2 -fPIC -Wall -Wextra -Werror $XCB_CFLAGS \
        -c /src/text-focus-cursor/xfixes_watcher.cpp -o /build/obj/xfixes.o
    g++ "${path_flags[@]}" -std=c++23 -O2 -fPIC -Wall -Wextra -Werror $HYPR_CFLAGS \
        -c /src/text-focus-cursor/omdroid-text-focus-cursor.cpp -o /build/obj/plugin.o

    g++ "${path_flags[@]}" -std=c++23 -O2 -shared -fPIC -s \
        -o /build/omdroid-text-focus-cursor.so \
        /build/obj/core.o /build/obj/xfixes.o /build/obj/plugin.o \
        $XCB_LIBS -lpthread

    g++ "${path_flags[@]}" -std=c++23 -O2 -Wall -Wextra -Werror -rdynamic \
        -o /build/omdroid-text-focus-cursor-selftest \
        /src/text-focus-cursor/selftest.cpp /src/text-focus-cursor/cursor_focus_core.cpp \
        -ldl
' 2>&1 | tee "$WORK/logs/build.log" | tail -35

NEW="$WORK/omdroid-text-focus-cursor.so"
[ -f "$NEW" ] || fail "the build produced no $NEW"

# ---------------------------------------------------------------- gate
say "Gate 1: Self-test and cursor harness inside the guest image (qemu-user)"
docker exec "$CONTAINER" /build/omdroid-text-focus-cursor-selftest --self-test

say "Gate 2: Plugin API version and Hyprland ABI hash check"
HYPR_ABI="$(docker exec "$CONTAINER" bash -lc '
    XDG_RUNTIME_DIR=/tmp \
    LD_LIBRARY_PATH=/opt/omarchy-android/mesa/root/usr/lib:/opt/omarchy-android/aquamarine/lib \
    /opt/omarchy-android/hyprland/bin/Hyprland --version | awk "/^Version ABI string:/ {print \$4}"
')"
[ -n "$HYPR_ABI" ] || fail "could not read Hyprland Version ABI string"
echo "hyprland ABI: $HYPR_ABI"
docker exec "$CONTAINER" /build/omdroid-text-focus-cursor-selftest --probe-plugin \
    /build/omdroid-text-focus-cursor.so "$HYPR_ABI"

say "Gate 3: Undefined dynamic symbol check against /opt Hyprland + guest libs"
docker exec "$CONTAINER" bash -lc '
    set -eo pipefail
    export LD_LIBRARY_PATH=/opt/omarchy-android/mesa/root/usr/lib:/opt/omarchy-android/aquamarine/lib
    nm -D --undefined-only /build/omdroid-text-focus-cursor.so \
        | awk "\$1 == \"U\" {print \$NF}" | sed "s/@.*//" | sort -u > /build/undef.txt
    {
        nm -D --defined-only /opt/omarchy-android/hyprland/bin/Hyprland
        for lib in $(ldd /build/omdroid-text-focus-cursor.so /opt/omarchy-android/hyprland/bin/Hyprland \
                     | awk "/=> \// {print \$3}" | sort -u); do
            nm -D --defined-only "$lib" 2>/dev/null || true
        done
    } | awk "NF >= 3 {print \$3}" | sed "s/@.*//" | sort -u > /build/defined.txt
    comm -23 /build/undef.txt /build/defined.txt > /build/missing.txt
    undef_n=$(wc -l < /build/undef.txt)
    miss_n=$(wc -l < /build/missing.txt)
    echo "undefined symbols: $undef_n, unresolved: $miss_n"
    if [ "$miss_n" -ne 0 ]; then
        echo "UNRESOLVED SYMBOLS:" >&2
        cat /build/missing.txt >&2
        exit 1
    fi
'

say "Binary"
echo "machine: $(readelf -h "$NEW" | awk -F: '/Machine/ {gsub(/^ +/, "", $2); print $2}')"
echo "type:    $(readelf -h "$NEW" | awk -F: '/Type/ {gsub(/^ +/, "", $2); print $2}')"
echo "needed:  $(readelf -d "$NEW" | awk '/NEEDED/ {gsub(/[][]/, "", $NF); printf "%s ", $NF}')"
new_glibc="$(readelf -V "$NEW" | grep -oE 'GLIBC_[0-9]+\.[0-9]+(\.[0-9]+)?' | sed 's/GLIBC_//' | sort -V | tail -1)"
guest_glibc="$(docker exec "$CONTAINER" bash -lc 'pacman -Q glibc' | awk '{print $2}' | cut -d+ -f1)"
echo "glibc:   needs $new_glibc, the image has $guest_glibc"
if [ "$(printf '%s\n%s\n' "$new_glibc" "$guest_glibc" | sort -V | tail -1)" != "$guest_glibc" ]; then
    fail "the plugin needs a newer glibc than the image provides"
fi
new_glibcxx="$(readelf -V "$NEW" | grep -oE 'GLIBCXX_[0-9]+\.[0-9]+(\.[0-9]+)?' | sed 's/GLIBCXX_//' | sort -V | tail -1 || true)"
guest_glibcxx="$(docker exec "$CONTAINER" bash -lc 'readelf -V /usr/lib/libstdc++.so.6 | grep -oE "GLIBCXX_[0-9]+\.[0-9]+(\.[0-9]+)?" | sed "s/GLIBCXX_//" | sort -V | tail -1')"
echo "glibcxx: needs ${new_glibcxx:-none}, the image has $guest_glibcxx"
if [ -n "$new_glibcxx" ] && [ "$(printf '%s\n%s\n' "$new_glibcxx" "$guest_glibcxx" | sort -V | tail -1)" != "$guest_glibcxx" ]; then
    fail "the plugin needs a newer libstdc++ than the image provides"
fi
machine="$(readelf -h "$NEW" | awk -F: '/Machine/ {print $2}' | tr -d ' ')"
[ "$machine" = "AArch64" ] || fail "not an aarch64 binary: $machine"
echo "size:    $(stat -c %s "$NEW") bytes"
echo "sha256:  $(sha256sum "$NEW" | awk '{print $1}')"

say "Installing"
mkdir -p "$OUT_DIR"
install -m 644 "$NEW" "$OUT"
echo "installed $OUT ($(stat -c %s "$OUT") bytes)"

if [ "$KEEP" = 0 ] && [ "${OMDROID_TEXT_FOCUS_CURSOR_CONTAINER:-}" = "" ]; then
    docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
    echo "removed the builder container (pass --keep to keep it)"
fi

say "Result"
echo "the packager installs /etc/phoshdroid/bin and the APK overlay syncs bin/**"
echo "every start; start.sh runs /etc/phoshdroid/bin/omdroid-text-focus-cursor-run.sh"
echo "(docs/omarchy/ime-text-focus.md)"
