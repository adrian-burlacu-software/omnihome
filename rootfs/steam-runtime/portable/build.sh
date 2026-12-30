#!/bin/bash
# Same ARM64 glibc ABI and link settings as ../build-ipc.sh.
set -euo pipefail
dir=$(dirname "$(realpath "$0")")
sysroot=$(realpath "${1:?Pass the path to an extracted Arch ARM64 root}")
target="${2:-$dir/../../overlay/etc/phoshdroid/complete/wine-portable-arm64.so}"
stage=$(mktemp "$target.XXXXXX")
trap 'if [[ -f "$stage" ]]; then unlink "$stage"; fi' EXIT
clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" \
    -O2 -Wall -Wextra -Werror -fPIC -shared -nostdlib \
    -Wl,-z,now,-z,relro,-z,noexecstack,-z,max-page-size=16384,-z,defs \
    "$dir/portable.c" -L"$sysroot/usr/lib" -l:libc.so.6 -l:ld-linux-aarch64.so.1 -o "$stage"
chmod 644 "$stage"
mv -f "$stage" "$target"
sha256sum "$target"
