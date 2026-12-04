#!/bin/bash
# Adopt only the known image shim or our own link; preserve custom launchers.
set -euo pipefail
root=${1:-/}
binary="$root/usr/local/bin/uwsm-app"
target=/etc/phoshdroid/complete/bin/uwsm-app
legacy=d8c8205d9f9be84b2dccec5e58f19e7bfb2f3e25812701bd7ab606549562c037
test -f "$root$target"
if [ "$(readlink "$binary" 2>/dev/null || true)" = "$target" ]; then exit 0; fi
if [ -e "$binary" ] || [ -L "$binary" ]; then
    if [ -L "$binary" ] || [ ! -f "$binary" ] ||
        [ "$(sha256sum < "$binary")" != "$legacy  -" ]; then
        printf 'uwsm-app: keeping custom launcher\n'
        exit 0
    fi
fi
mkdir -p "$(dirname "$binary")"
ln -sfn "$target" "$binary.omdroid-new"
mv -Tf "$binary.omdroid-new" "$binary"
