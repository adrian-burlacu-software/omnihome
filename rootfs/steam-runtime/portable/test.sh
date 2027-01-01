#!/bin/bash
# Rebuild independently and exercise the committed binary through glibc.
set -euo pipefail
dir=$(dirname "$(realpath "$0")")
sysroot=$(realpath "${1:?Pass the path to an extracted Arch ARM64 root}")
overlay=$(realpath "$dir/../../overlay/etc/phoshdroid/complete")
reader="$overlay/wine-portable-arm64.so"
work=$(mktemp -d)
cleanup() {
    for file in reader.so ntdll.so wine/aarch64-unix/ntdll.so test; do
        if [[ -f "$work/$file" ]]; then unlink "$work/$file"; fi
    done
    for dir in "$work/wine/aarch64-unix" "$work/wine" "$work"; do
        if [[ -d "$dir" ]]; then rmdir "$dir"; fi
    done
}
trap cleanup EXIT
"$dir/build.sh" "$sysroot" "$work/reader.so"
cmp "$work/reader.so" "$reader"
cc=(clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" -nostdlib
    -Wall -Wextra -Werror -O2 -L"$sysroot/usr/lib" '-Wl,-z,defs')
"${cc[@]}" "$sysroot/usr/lib/Scrt1.o" -fPIE -pie "$dir/test.c" -lc -o "$work/test"
mkdir -p "$work/wine/aarch64-unix"
"${cc[@]}" -DTEST_CALLER -fno-optimize-sibling-calls -fPIC -shared "$dir/test.c" \
    -lc -o "$work/wine/aarch64-unix/ntdll.so"
cp "$work/wine/aarch64-unix/ntdll.so" "$work/ntdll.so"

run=(qemu-aarch64-static -L "$sysroot" -E "LD_LIBRARY_PATH=$sysroot/usr/lib")
"${run[@]}" -U LD_PRELOAD "$work/test" "$work/wine/aarch64-unix/ntdll.so" 0
for preload in "$reader" "$reader:$overlay/steam-ipc-arm64.so:$sysroot/usr/lib/libXrandr.so.2"; do
    "${run[@]}" -E "LD_PRELOAD=$preload" "$work/test" "$work/wine/aarch64-unix/ntdll.so" 1
    "${run[@]}" -E "LD_PRELOAD=$preload" "$work/test" "$work/ntdll.so" 0
done
