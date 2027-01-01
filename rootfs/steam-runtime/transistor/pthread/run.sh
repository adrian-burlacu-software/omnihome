#!/usr/bin/env bash
# Build and run the helper checks in a diskless ARM64 VM.
set -euo pipefail
if [[ $# != 4 ]]; then
    echo 'usage: bash run.sh ARCH_ARM64_ROOT BOX64 OMDROID_SOURCE LINUX_ARM64_IMAGE' >&2
    exit 2
fi
sysroot=$(realpath "$1")
box64=$(realpath "$2")
ipc=$(realpath "$3/rootfs/overlay/etc/phoshdroid/complete/steam-ipc-arm64.so")
kernel=$(realpath "$4")
here=$(dirname "$(realpath "$0")")
temp=$(mktemp -d "${TMPDIR:-/tmp}/omdroid-robust.XXXXXXXX")
temp=$(realpath "$temp")
trap 'rm -rf -- "$temp"' EXIT
export TMPDIR="$temp"
verify() {
    local digest=$1 file=$2
    if [[ $(sha256sum <"$file" | cut -d' ' -f1) != "$digest" ]]; then
        printf 'Unexpected SHA-256 for %s\n' "$file" >&2
        exit 1
    fi
}
verify 280f847c366ee73c59642d70d71f2644fe36c4ca8427efb337857cd3e8dbc218 "$box64"
verify d09802df98c58e09db3399ea5d70cf0b7ad8996cf119b5be85e3b817929c0b07 "$ipc"
cd "$temp"
bash "$here/build.sh" "$sysroot"
if [[ -f "$here/box64-pthread.so" ]]; then
    cmp "$here/box64-pthread.so" box64-pthread.so
fi
mkdir -p rd/{etc,tmp,dev,proc,sys,lib,bin,home,usr,native}
ln -s ../lib rd/usr/lib
for lib in ld-linux-aarch64.so.1 libc.so.6 libm.so.6 librt.so.1 libpthread.so.0 libdl.so.2 \
        libgcc_s.so.1 libstdc++.so.6 libresolv.so.2 libsmartcols.so.1 libreadline.so.8 libncursesw.so.6; do
    install -m755 "$sysroot/usr/lib/$lib" rd/lib/
done
install -m755 "$sysroot/usr/bin/bash" rd/bin/sh
install -m755 "$sysroot/usr/bin/lscpu" rd/bin/
install -m755 "$box64" rd/bin/box64
install -m644 box64-pthread.so "$ipc" rd/lib/
printf 'root:x:0:0:root:/home:/bin/sh\n' >rd/etc/passwd
armcc() {
    clang --target=aarch64-linux-gnu -fuse-ld=lld --sysroot="$sysroot" \
        -O2 -Wall -Wextra -Werror -fPIE -pie -nostdlib \
        -Wl,-z,now,-z,relro,-z,noexecstack,-z,max-page-size=16384,-z,defs \
        "$sysroot/usr/lib/Scrt1.o" "$sysroot/usr/lib/crti.o" "$here/$1" \
        -L"$sysroot/usr/lib" -l:libc.so.6 -l:ld-linux-aarch64.so.1 "$sysroot/usr/lib/crtn.o" -o "$2"
}
armcc test-robust.c rd/native/box64
armcc restrict.c rd/bin/restrict
armcc init.c rd/init
cp rd/native/box64 rd/native/unrelated
gcc -Wall -Wextra -Werror -O2 -pthread "$here/query.c" -o rd/query
(cd rd; find . -print0 | cpio --quiet -o --null -H newc --owner 0:0 >../rd.cpio)
extra=()
if [[ -n ${QEMU_DATA:-} ]]; then extra+=(-L "$QEMU_DATA"); fi
LD_LIBRARY_PATH="${QEMU_LIB:-${LD_LIBRARY_PATH:-}}" timeout -k 3 120 \
    "${QEMU_BIN:-qemu-system-aarch64}" "${extra[@]}" -machine virt -cpu cortex-a76 \
    -m 1536 -smp 2 -display none -monitor none -serial stdio -nodefaults -no-reboot \
    -kernel "$kernel" -initrd rd.cpio -nic none \
    -append 'console=ttyAMA0 rdinit=/init quiet panic=-1 OMDROID_TEST_RAMDISK=1' \
    | tr -d '\r' | tee result
grep -qx 'ALL-ROBUST-PASS' result
[[ $(grep -c '^PASS ' result) = 7 ]]
