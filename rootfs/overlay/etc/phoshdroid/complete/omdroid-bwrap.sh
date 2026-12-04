#!/bin/bash
# Keep fresh images and APK-updated guests on the same PRoot bwrap shim.
set -euo pipefail
root=${1:-/}
shim="$root/etc/phoshdroid/bwrap-shim.sh"
binary="$root/usr/bin/bwrap"
test -f "$shim"
# diffutils/cmp is not installed in the locked guest; coreutils supplies sha256sum.
if [ -f "$binary" ] && [ "$(sha256sum < "$shim")" = "$(sha256sum < "$binary")" ]; then
    exit 0
fi
mkdir -p "$(dirname "$binary")"
if [ -e "$binary" ] && ! grep -aFq 'bwrap shim for proot' "$binary"; then
    mv -f "$binary" "$binary.real"
fi
# An interrupted install is retried; never expose a partially copied executable.
install -m755 "$shim" "$binary.omdroid-new"
mv -f "$binary.omdroid-new" "$binary"
