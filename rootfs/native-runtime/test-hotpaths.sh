#!/bin/bash
# Host ARM64 QEMU test of native-runtime path dcache, cross-process invalidation,
# -ENOTDIR retry, non-.l2s cache, and .l2s link mutations.
set -euo pipefail
dir=$(dirname "$(realpath "$0")")
ndk="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/27.2.12479018}"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android31-clang"
qemu=$(command -v qemu-aarch64-static || command -v qemu-aarch64)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
"$cc" -std=gnu11 -O2 -Wall -Wextra -Werror -ffreestanding -fPIE -fno-stack-protector \
    -fvisibility=hidden -fno-unwind-tables -mno-outline-atomics -fno-asynchronous-unwind-tables \
    "$dir/src/start.S" "$dir/test-hotpaths.c" "$dir/src/path.c" "$dir/src/links.c" "$dir/src/base.c" \
    -nostdlib -static -Wl,-pie,--no-dynamic-linker,-z,noexecstack,-z,max-page-size=16384,--no-undefined,-z,text \
    -o "$work/test-hotpaths"
out=$("$qemu" "$work/test-hotpaths" "$work")
echo "$out"
[[ "$out" == "NATIVE_HOTPATHS_OK" ]]
