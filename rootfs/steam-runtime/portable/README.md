# Wine portable PE reader on Android

The Xiaomi Witcher 3 test used Wine's built-in copy path for private PE
image sections on Android storage. This helper returns `ENODEV` to request
that path when all of these checks pass.

- The game process has `OMDROID_WINE_PORTABLE=1`.
- The caller's module path ends in `/wine/aarch64-unix/ntdll.so`.
- The file starts with `MZ` and the caller requests a non-null address,
  exactly `PROT_READ | PROT_WRITE` and exactly `MAP_PRIVATE | MAP_FIXED`.

Wine applies the normal section protections. All other mappings go to
the kernel unchanged. The magic check reads two bytes at offset zero
without advancing the file position. These checks select a compatibility
path within an app and provide no isolation between applications.

Preload `/etc/phoshdroid/complete/wine-portable-arm64.so` for the selected
game only. Keep Steam's existing IPC helper and Xrandr in the process.
A new Wine release may use a different module path, mapping pattern or
error handler. Check it before enabling a new profile.

## Rebuild and verify

Use an extracted Arch Linux ARM64 guest with development headers and
libXrandr, the host's Clang and LLD and `qemu-aarch64-static`. Run from
the repository root.

```sh
rootfs/steam-runtime/portable/test.sh /path/to/arch-root
rootfs/steam-runtime/portable/build.sh /path/to/arch-root /tmp/reader.so
```

The test rebuilds to a temporary file and compares bytes with the packaged
library. The second command accepts an optional output path. Omit it to
replace the packaged library after review.

Clang and LLD 23.1.5 with Arch ARM64 glibc 2.43+r22+g8362e8ce10b2-2
produced the 5,016-byte library with SHA-256
`27606bf749b0d26ec660e7cd8195f3292c7145988efa8117b878f920baa48fea`.
The same toolchain reproduced the original Xiaomi prototype from its
archived source. This version replaces its trial-specific environment flag.

The tests run real ARM64 mappings from small fixture libraries. They cover
the baseline, the reader alone, and the reader with Steam IPC and Xrandr.
They check for the expected failure on an exact match, successful mappings
for other callers, flags, modes and file signatures, and preserved kernel
errors and descriptor positions. Testing an actual game still requires a
device run.
