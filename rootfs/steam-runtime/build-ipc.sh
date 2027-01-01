#!/bin/bash
# Build only against the ARM64 Arch guest ABI. Check any output change
# against the review hash in the Steam launcher before shipping.
set -euo pipefail
dir=$(dirname "$(realpath "$0")")
sysroot=$(realpath "${1:?Pass the path to an extracted Arch ARM64 root}")
target="$dir/../overlay/etc/phoshdroid/complete/steam-ipc-arm64.so"
stage=$(mktemp "$target.XXXXXX")
trap 'rm -f "$stage"' EXIT
clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" \
    -O2 -Wall -Wextra -Werror -fPIC -shared -nostdlib \
    -Wl,-z,now,-z,relro,-z,noexecstack,-z,max-page-size=16384,-z,defs \
    "$dir/ipc3.c" "$dir/robust.c" "$dir/loopback.c" -L"$sysroot/usr/lib" -l:libc.so.6 -l:ld-linux-aarch64.so.1 -o "$stage"
chmod 644 "$stage"
mv -f "$stage" "$target"
sha256sum "$target"
