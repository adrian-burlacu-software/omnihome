# Box64 pthread compatibility check

This helper supplies the calling thread’s real ARM64 glibc robust mutex list when Android reports the self-query as unavailable. It is scoped to the Box64 process. It leaves permissions, kernel registration, Steam APIs and game files alone.

The Debian Box64 0.4.3-3+dfsg-1 build translates x86-64 syscall 274 to the native three-argument syscall in both dispatch paths in `src/emu/x64syscall.c`. The helper records the process name during library initialization because Box64 overwrites the original argument string in `src/core.c` before the game starts. The source archives are available from [Debian’s Box64 pool](https://deb.debian.org/debian/pool/main/b/box64/).

The implementation adapts Omdroid’s `rootfs/steam-runtime/robust.c`. It calls the kernel first. Only a PID-zero query returning ENOSYS with both output pointers supplied is eligible. It locks a private robust mutex, verifies the glibc list linkage and expected offset, then unlocks and destroys the probe. The caller must provide valid writable output pointers. The helper depends on the current glibc ABI and the translator’s use of native pthreads. Retest after upgrading either one.

## Using the binary

The game-specific launcher should put the absolute guest path to `box64-pthread.so` first in the **native** `LD_PRELOAD` list, preserving Omdroid’s existing `steam-ipc-arm64.so` and remaining entries. Keep this environment local to the game’s process tree. Invoke the verified executable with basename `box64`. No system-wide configuration is needed. Remove that one preload entry to revert.

## Reproduce the checks

Run from this directory on x86-64 Linux. The runner needs Bash, GNU coreutils, GNU cpio, GCC with glibc development files, Clang and LLD with AArch64 support, and `qemu-system-aarch64`. The recorded run used Clang and LLD 23.1.5 and GCC 16.2.1. Set `TMPDIR` to a writable build volume if needed. A local QEMU distribution can be selected with absolute paths in `QEMU_BIN`, `QEMU_LIB` and `QEMU_DATA`.

Supply four local inputs, in order.

1. An extracted Arch Linux ARM glibc sysroot with development headers, startup objects, Bash, lscpu and their libraries. The tested libc.so.6 has SHA-256 `6ab264fb4e8df9942b0fb75b48fcd5c30b2f081d8dfaa6c25d7be1d3fce5b2ab`.
2. The ARM64 executable from the pinned Debian package. Omdroid’s `rootfs/overlay/etc/phoshdroid/complete/steam_play.py` records the package URL and both digests. Extract the executable without running package installation scripts.
3. The Omdroid 11.10 source root with the original managed ARM64 IPC library. The runner verifies both the translator and IPC library against the tested hashes.
4. A Linux ARM64 kernel Image for QEMU virt with initramfs, devtmpfs, procfs, sysfs and seccomp filtering. The recorded run used Alpine 7.3.9-0-virt with Image SHA-256 `9704c5270982d8e4fabf85a9aa3a0457c130c582be47ec1b8396e784486a779a`.

```bash
sha256sum -c SHA256SUMS
bash run.sh ../arch-arm64 ../box64 ../omdroid ../Image
```

The runner rebuilds in a new temporary directory and compares the result byte for byte with the included helper. A changed toolchain may produce a different binary. To inspect a build separately, invoke `bash /path/to/build.sh /path/to/arch-arm64` from an empty directory. The build script writes `box64-pthread.so` to the current directory.

The temporary VM has no attached disks or network interfaces. Only the test process trees receive an extra syscall restriction. `init.c` runs inside that ramdisk as PID 1. No Steam client, title or account is required. `test.log` shows all seven checks passing.

- Three native checks compare the recovered pointer with the original kernel result, preserve EPERM and leave an unrelated program’s ENOSYS result unchanged.
- Four checks run a two-thread x86-64 program through the pinned Box64 build. They reproduce ENOSYS without the helper, verify the normal kernel path, recover from ENOSYS and preserve EPERM. Successful queries must agree through libc and the raw x86-64 syscall instruction. Each thread must observe its own list and an actual held robust mutex without disturbing the list.

These checks establish the compatibility behavior in the ARM64 VM. A game reaching its menu on Android requires a separate device test.
