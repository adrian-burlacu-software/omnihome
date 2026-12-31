#!/bin/bash
set -euo pipefail
dir=$(dirname "$(realpath "$0")")
sysroot=$(realpath "${1:?Pass the extracted Arch ARM64 guest with SDL2 and SDL3 headers}")
out="${2:-$dir/../../overlay/etc/phoshdroid/complete}"
build() {
    local target="$out/$1-arm64.so"
    shift
    stage=$(mktemp "$target.XXXXXX")
    trap 'rm -f "$stage"' EXIT
    clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" \
        -O2 -Wall -Wextra -Werror -fPIC -shared -nostdlib \
        -Wl,-z,now,-z,relro,-z,noexecstack,-z,max-page-size=16384,-z,defs \
        -L"$sysroot/usr/lib" "$@" -l:libc.so.6 -l:ld-linux-aarch64.so.1 -o "$stage"
    chmod 644 "$stage"
    mv -f "$stage" "$target"
    sha256sum "$target"
}
build steam-pad "$dir/pad.c" "$dir/sdl.c" "$dir/uinput.c"
build steam-pad-wine "$dir/wine-loader.c"
build steam-pad-sdl2 -fvisibility=hidden "$dir/pad.c" "$dir/wine.c" -l:libSDL2-2.0.so.0
