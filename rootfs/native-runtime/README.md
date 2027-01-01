# Omdroid Runtime Lab

Runtime Lab is a separate, opt-in Android build on the Home Preview 8 source.
It ships the Android ARM64 loader and PRoot. Existing Omdroid variants retain
their original app IDs, guests and PRoot launches. The implementation is
independent of NixBox.

**Only run trusted applications and test data.** The loader provides Linux
compatibility under the app's real Android permissions. It provides no
security boundary between guest code and the app. Use a disposable test
environment. Keep important data in the original installation.

## Build and select

Use the fully populated Preview 8 checkout with its four verified assets,
desktop properties, JNI libraries, submodules, SDK and signing configuration.
The ARM64 target requires Linux x86-64, Android NDK 27.2.12479018, GNU make
and binutils. From the project root, use a fresh output directory and run

```sh
./gradlew -PnativePreview=true :app:assembleOmdroidRelease
./gradlew -PnativePreview=true :app:test :app:lintDebug
```

The Omdroid output is `com.phoshdroid.nativepreview` with its own storage,
provider authorities and Agent endpoints. It can coexist with Preview 8.
See [the launch contract](../../docs/omarchy/launch-contract.md) for the
host arguments, roles, identity checks and paths.

1. Open **Home settings → Desktop and controller settings → Linux runtime**.
   The initial mode is PRoot.
2. Select Native. The device must list ARM64 as its primary 64-bit ABI.
   The selector declines translated ARM on x86. A child process checks the bundled executable, supervisor,
   signal filter, identity translation and self-exec before accepting the
   preference. Failure leaves the prior selection in place. This is a basic
   compatibility check. Guest execution can still fail later.
3. Save work and close all Linux apps. Use **Open app settings** to force
   stop **Omdroid Runtime Lab**, then reopen it. A running process keeps its
   current root. The first Linux launch sets up that mode's own image.
   Allow about 6.5 GB of free storage per Linux installation.
4. To return, select PRoot and repeat the cold start. The two homes stay
   separate. Runtime Lab's app preferences, temporary bridge, Agent state
   and externalized models are shared between modes. No other installation
   is copied, converted or upgraded.

## Build the loader

From `rootfs/native-runtime` on Linux x86-64 with Android NDK 27.2.12479018 and GNU make and binutils installed, run

```sh
export ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/27.2.12479018"
make
readelf -lWr build/omdroid-native
```

The output is a standalone ARM64 static PIE targeting the API 31 headers. It uses the Linux syscall ABI without a libc or dynamic relocations. The make target rejects dynamic relocations or an ELF interpreter in the loader itself. Rebuild with `make -B` after changing NDKs.

## How execution works

* `src/start.S` hands the kernel stack to `loader.c`. The Android entry validates the real UID, data user, owned directories and fixed service profiles. The alternate `--lab` test entry accepts VM UID 10555 and the lab fixture only. Both modes check the root and link store. Guest identities 1000 and 0 are virtual.
* The loader checks ELF class, byte order, architecture, headers, bounds, entry point, segment permissions and page alignment. It reads AT_PAGESZ from the kernel's auxiliary vector at process start. It reserves each image, maps immutable code from the file and prepares zero-filled writable data. It builds the guest auxiliary vector before entering the Arch interpreter. The image can be PIE or fixed-address ARM64 ELF. Shell scripts run through Bash or a single interpreter line on child exec.
* `src/trap.c` installs a per-process seccomp filter and handles selected calls with SIGSYS. Normal reads, writes, memory allocation and arithmetic need no tracer. A marker in the unused sixth argument prevents recursive translation of the wrapper's own calls. It is visible to the guest. A process that deliberately avoids translation can access the same resources as the caller.
* A child exec re-enters the runtime via the kernel, preserving the filter while resetting old mappings, TLS, caught signals and close-on-exec descriptors. The loader reinstalls and checks its handler. The filter makes clone3 unavailable to libc because clearing all dispositions in an intermediate child would lose SIGSYS. Libc uses its clone fallback. Temporary argument storage is released before exec to avoid retaining mappings in a vfork parent.
* `src/path.c` walks guest links and parent components, handles directory-relative paths, maps the shared runtime and temporary files, substitutes Preview 8's five fake proc files and keeps proc root identity for the covered processes. The virtual UID changes the view of app-owned files. A normal session sees its own virtual Unix peer ID for D-Bus. The broker sees real kernel peer credentials. The existing token, owner and no-follow checks and guest scripts are unchanged.
* The Android profile uses PRoot-compatible hard links under the isolated root's `.l2s`. The loader serializes mutations and maintains the backing file and count. VM tests create a pair through PRoot, mutate it through Native, then reopen the result through PRoot. The older `--lab` entry retains read-only handling of existing PRoot links and uses kernel links for new files. Neither mode converts an installed guest.
* The Android supervisor reaps forked helpers and detached descendants on normal stop. It watches the parent process, so a worker thread can finish without stopping the desktop. It cannot guarantee cleanup after an uncatchable kill.

## Replay

The published evidence can be checked without the SDK or a VM. From the extracted archive root run

```sh
sha256sum -c SHA256SUMS
python3 rootfs/native-runtime/lab/verify.py evidence omdroid-native --skip-bench
```

A full replay also needs Python 3.11+, Clang/LLD, GCC, unzip, zstd, tar, bsdtar, patch, cpio and QEMU system AArch64. Use a non-root Linux x86-64 account, absolute paths without spaces, about 18 GiB scratch space and 6 GiB available memory. The runner refuses an existing output directory. Nothing is installed or fetched during a run. No physical device, host mount, network adapter, Steam account or personal guest is used.

1. Use Home Preview 8 code 48, APK SHA-256 `15ce0d294c0dda1c0e475430c34043eed1ec4d9f12bace915f00c0e8496e049e`. The reference source tree is `f5458e95d39fe56c90909370019d90ba7c46cd16`. The archive includes the exact Omdroid PRoot patches and two regression scripts used by the lab.
2. The VM directory holds the 4 KiB Alpine 7.3.9 virt kernel as `Image`, and `rd/bin/busybox` and `rd/lib/ld-musl-aarch64.so.1` from the ARM64 initramfs. The recorded digests are checked in `lab/stage.py`. The existing Steam lab's `vm` folder also contains a locally unpacked QEMU under `tools`.
3. To build the separate 16 KiB kernel, unpack the [Linux 6.12 tarball](https://cdn.kernel.org/pub/linux/kernel/v6.x/linux-6.12.tar.xz) with SHA-256 `b1a2562be56e42afb3f8489d4c2a7ac472ac23098f1ef1c1e40da601f54625eb`. Run this checkout's `lab/kernel16` by absolute path inside that fresh source tree with LLVM tools, bc, bison and flex installed. Use the resulting `arch/arm64/boot/Image` for KERNEL16. The test kernel uses a minimal QEMU configuration. Other builds can differ in compiler and timestamp. The guest test verifies the actual page size.
4. Supply a local inputs folder with the [pinned Termux PRoot source](https://codeload.github.com/termux/proot/tar.gz/52d65a4dc140ca554d241a1438ddd4f6b00c9813) named `termux-proot.tar.gz`, [libtalloc-dev](https://deb.debian.org/debian/pool/main/t/talloc/libtalloc-dev_2.4.0-f2_arm64.deb) and [libtalloc2](https://deb.debian.org/debian/pool/main/t/talloc/libtalloc2_2.4.0-f2_arm64.deb) under their Debian filenames. Provide the three files pinned by Preview 8's Steam launcher as `box64`, `powder+steam-x86_64` and `libmvec.so.1`. The script validates their hashes. The source archive omits these binaries, the APK, kernels and root filesystem.

From `rootfs/native-runtime` run

```sh
lab/replay "$APK" "$VM" "$INPUTS" "$KERNEL16" "$NEW_OUTPUT"
```

Set `SKIP_BENCH=1` to repeat this preview's checks. Without it, the
harness also times nine workloads in the VM-only profile. Each page size
covers 19 probes, loader rejections, guest and app profiles, writable link
interoperability, lifecycle, nested roots, the authenticated broker and
a bounded Box64 Wayland game sample. The desktop test uses Xwayland on
headless Cage in place of Android's Xlorie surface. It runs the real guest
startup scripts, X11 Cage, Hyprland, Quickshell and Omamobile layers, waits
for the ready marker, checks shell recovery with the same compositor PID,
and sends X11 pointer and keyboard events through to a Wayland client.
The desktop fixture uses the attach path, software rendering and no Android
sensor or text-focus services. The verifier checks the exact loader hash.

## Remaining limitations

* The two ARM64 Linux kernels exercise 4 KiB and 16 KiB pages. They do not
  simulate Android's app execution restrictions or SELinux policy. Test the
  loader, executable guest mappings and lifecycle on real ARM64 Android before
  relying on Native.
* The syscall translator reserves SIGSYS and assumes valid guest pointers.
  The supported bind profiles are fixed. The process-root registry allows
  32 changes among fork relatives per exec. Nested-root exec, arbitrary peer
  discovery and full POSIX namespace semantics are unsupported.
* The link store does not guarantee atomic recovery after power loss during
  a multi-file update. In-place migration and general package upgrades are
  unverified. Use the separate guest only.
* The VM has no KGSL device. Physical display, touch, rotation, game streaming,
  sustained gameplay, device frame rates and battery use remain unmeasured.
