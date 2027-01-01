#!/bin/bash
set -euo pipefail
sysroot=$(realpath "${1:?Pass the path to an extracted Arch ARM64 root}")
clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" \
    -O2 -Wall -Wextra -Werror -fPIC -shared -nostdlib \
    -Wl,-z,now,-z,relro,-z,noexecstack,-z,max-page-size=16384,-z,defs \
    "$(dirname "$(realpath "$0")")/robust-box64.c" -L"$sysroot/usr/lib" -l:libc.so.6 -l:ld-linux-aarch64.so.1 -o box64-pthread.so
chmod 644 box64-pthread.so
sha256sum box64-pthread.so
