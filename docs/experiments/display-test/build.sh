#!/bin/bash
# Builds the desktop halves of the GPU display test with the NDK's clang against a glibc
# sysroot made from the exact Arch Linux ARM glibc and kernel-header packages the desktop uses
# (rootfs/guest-packages.lock.json), checksums verified. Output: ./out/.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
ndk=${ANDROID_NDK_HOME:-$HOME/.local/share/android-sdk/ndk/29.0.14206865}
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
work=${WORK:-$here/out}
sysroot=$work/sysroot
mkdir -p "$work/pkgs" "$sysroot"
for name in glibc linux-api-headers; do
  read -r url sha < <(python3 -c '
import json, sys
for p in json.load(open(sys.argv[1]))["packages"]:
    if p["name"] == sys.argv[2]:
        print(p["url"], p["sha256"]); break
' "$root/rootfs/guest-packages.lock.json" "$name")
  file=$work/pkgs/${url##*/}
  [[ -f $file ]] || curl -sfL -o "$file" "$url"
  echo "$sha  $file" | sha256sum -c --quiet -
  tar -C "$sysroot" -xf "$file" usr
done
cp -r "$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/vulkan" "$sysroot/usr/include/"
[[ -d $ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/vk_video ]] &&
  cp -r "$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include/vk_video" "$sysroot/usr/include/"
for prog in dma-heap-test omnihome-display-test fence-test omnihome-display-demo omnihome-fake-display; do
  "$bin/clang" --target=aarch64-linux-gnu --sysroot="$sysroot" -O2 -mno-outline-atomics -fuse-ld=lld \
    -nostartfiles -nostdlib "$sysroot/usr/lib/crt1.o" "$sysroot/usr/lib/crti.o" "$here/$prog.c" \
    "$sysroot/usr/lib/crtn.o" -L"$sysroot/usr/lib" -lc -ldl -lm \
    -Wl,--dynamic-linker=/lib/ld-linux-aarch64.so.1 -o "$work/$prog"
done
echo "built in $work: dma-heap-test omnihome-display-test fence-test omnihome-display-demo omnihome-fake-display"
