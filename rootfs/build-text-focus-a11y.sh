#!/bin/bash
# Builds omdroid-text-focus-a11y, the OS-wide text-focus watcher (the AT-SPI
# source next to the Wayland sensor), for aarch64 and installs it where the
# guest image and the APK overlay pick it up.
#
# Why a container: the guest image is aarch64, so its libatspi, libgio and
# libglib are the only ones the binary may link against (the same reason
# build-text-focus.sh builds inside the image). The image ships the at-spi2-core
# headers (atspi-2.pc), the glib headers and the runtime libraries, but no
# compiler and no pkg-config, so both are installed into the builder container
# on first use.
#
# Usage: ./rootfs/build-text-focus-a11y.sh [--keep] [--no-install]
#   --keep         leave the builder container running
#   --no-install   do not install gcc/pkgconf into the container (fail instead)
#
# Output:
#   rootfs/overlay/etc/phoshdroid/bin/omdroid-text-focus-a11y   (committed)
#   $OMDROID_TEXT_FOCUS_A11Y_WORK (default ~/.cache/omdroid/text-focus-a11y)
#     omdroid-text-focus-a11y, logs/build.log
#
# The gate: the freshly built aarch64 binary runs --self-test inside the image
# under qemu-user before anything is copied into the tree.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

SRC_DIR="$SCRIPT_DIR/text-focus-a11y"
SRC="$SRC_DIR/omdroid-text-focus-a11y.c"
OUT_DIR="$SCRIPT_DIR/overlay/etc/phoshdroid/bin"
OUT="$OUT_DIR/omdroid-text-focus-a11y"

ROOTFS="$PROJECT_DIR/app/src/main/assets/rootfs.bin"
IMAGE="${OMDROID_TEXT_FOCUS_A11Y_IMAGE:-${OMDROID_TEXT_FOCUS_IMAGE:-omdroid-guest:0.0.14}}"
CONTAINER="${OMDROID_TEXT_FOCUS_A11Y_CONTAINER:-omdroid-text-focus-a11y-builder}"
WORK="${OMDROID_TEXT_FOCUS_A11Y_WORK:-${XDG_CACHE_HOME:-$HOME/.cache}/omdroid/text-focus-a11y}"
KEEP=0
INSTALL=1

while [ $# -gt 0 ]; do
    case "$1" in
        --keep) KEEP=1 ;;
        --no-install) INSTALL=0 ;;
        -h|--help) sed -n '2,29p' "$0"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
    shift
done

say() { printf '\n=== %s ===\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[ -f "$SRC" ] || fail "missing $SRC"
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

if ! docker exec "$CONTAINER" bash -lc 'command -v gcc >/dev/null && command -v pkg-config >/dev/null' 2>/dev/null; then
    [ "$INSTALL" = 1 ] || fail "the container has no gcc/pkg-config and --no-install was given"
    echo "installing gcc and pkgconf in the container (the image ships no compiler)"
    docker exec "$CONTAINER" bash -lc 'pacman -Sy --noconfirm && pacman -S --needed --noconfirm gcc pkgconf' \
        > "$WORK/logs/install.log" 2>&1 || { tail -20 "$WORK/logs/install.log" >&2; fail "gcc/pkgconf install failed"; }
fi
docker exec "$CONTAINER" bash -lc 'command -v gcc >/dev/null && command -v pkg-config >/dev/null && test -f /usr/include/at-spi-2.0/atspi/atspi.h && pkg-config --exists atspi-2 gio-2.0' \
    || fail "the image lacks gcc, pkg-config, the at-spi2-core headers or atspi-2.pc"

# ---------------------------------------------------------------- build
say "Building"
docker exec "$CONTAINER" bash -lc '
    set -eo pipefail
    rm -f /build/omdroid-text-focus-a11y /build/omdroid-text-focus-a11y.o
    # pkg-config supplies the include and library paths of the image own
    # libatspi/gio, so the binary links against exactly what the guest runs.
    gcc -O2 -Wall -Wextra -Werror $(pkg-config --cflags atspi-2 gio-2.0) \
        -c /src/text-focus-a11y/omdroid-text-focus-a11y.c -o /build/omdroid-text-focus-a11y.o
    gcc -O2 -s -o /build/omdroid-text-focus-a11y /build/omdroid-text-focus-a11y.o \
        $(pkg-config --libs atspi-2 gio-2.0)
' 2>&1 | tee "$WORK/logs/build.log" | tail -25

NEW="$WORK/omdroid-text-focus-a11y"
[ -f "$NEW" ] || fail "the build produced no $NEW"

# ---------------------------------------------------------------- gate
say "Self-test inside the guest image (qemu-user)"
docker exec "$CONTAINER" /build/omdroid-text-focus-a11y --self-test

say "Binary"
echo "machine: $(readelf -h "$NEW" | awk -F: '/Machine/ {gsub(/^ +/, "", $2); print $2}')"
echo "needed:  $(readelf -d "$NEW" | awk '/NEEDED/ {gsub(/[][]/, "", $NF); printf "%s ", $NF}')"
new_glibc="$(readelf -V "$NEW" | grep -oE 'GLIBC_[0-9]+\.[0-9]+(\.[0-9]+)?' | sed 's/GLIBC_//' | sort -V | tail -1)"
guest_glibc="$(docker exec "$CONTAINER" bash -lc 'pacman -Q glibc' | awk '{print $2}' | cut -d+ -f1)"
echo "glibc:   needs $new_glibc, the image has $guest_glibc"
if [ "$(printf '%s\n%s\n' "$new_glibc" "$guest_glibc" | sort -V | tail -1)" != "$guest_glibc" ]; then
    fail "the binary needs a newer glibc than the image provides"
fi
machine="$(readelf -h "$NEW" | awk -F: '/Machine/ {print $2}' | tr -d ' ')"
[ "$machine" = "AArch64" ] || fail "not an aarch64 binary: $machine"
echo "size:    $(stat -c %s "$NEW") bytes"
echo "sha256:  $(sha256sum "$NEW" | awk '{print $1}')"

say "Installing"
mkdir -p "$OUT_DIR"
install -m 755 "$NEW" "$OUT"
echo "installed $OUT ($(stat -c %s "$OUT") bytes)"

if [ "$KEEP" = 0 ] && [ "${OMDROID_TEXT_FOCUS_A11Y_CONTAINER:-}" = "" ]; then
    docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
    echo "removed the builder container (pass --keep to keep it)"
fi

say "Result"
echo "the packager installs it at /etc/phoshdroid/bin, the APK overlay syncs it"
echo "there every start; start.sh runs omdroid-text-focus-a11y-run.sh inside the"
echo "session bus (docs/omarchy/ime-text-focus-host.md)"
