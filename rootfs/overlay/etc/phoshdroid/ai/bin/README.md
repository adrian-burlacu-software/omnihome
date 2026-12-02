# vulkan_tf (TensorFold Vulkan inference engine)

Prebuilt ARM64 (`aarch64`) `vulkan_tf` binary bundled inside the APK overlay and
guest image so standalone TensorFold (`com.phoshdroid.tensorfold`) and Omdroid
AI mode can start inference out of the box without copying an engine binary by
hand.

## Provenance

| | |
|---|---|
| Upstream project | TensorFold (`https://github.com/ashhart/TensorFold`) |
| Upstream commit | `62352c0d` |
| Licence | **Apache-2.0** (redistributed under the Apache License, Version 2.0) |
| Local patch | `docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch` |
| Build toolchain | Cross-compiled with Zig 0.17 for `aarch64-linux-gnu.2.35` |
| Binary format | ARM aarch64 ELF, dynamically linked against the guest glibc |
| Committed binary | 64,903,464 bytes, sha256 `63f7d13249b762787210edb65ab898a484698edb86be8525718abbaba6887935` |

## Redistribution and Licence

This binary is built from TensorFold (`https://github.com/ashhart/TensorFold`),
which is licensed under the **Apache License, Version 2.0**, with the local
Adreno patch tracked in `docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch`.
It is redistributed unmodified from that build in compliance with Apache-2.0.

## Install Path

Installed in the guest at `/etc/phoshdroid/ai/bin/vulkan_tf` (mode `0755`) via
both `rootfs/package-omarchy-rootfs.sh` and the APK cold-start overlay sync
(`syncGuestOverlay` in `app/build.gradle.kts` / `GuestOverlay.kt`).
`/etc/phoshdroid/ai/omdroid-ai.sh` searches `/etc/phoshdroid/ai/bin` first,
falling back to `~/.local/bin` and `/usr/local/bin`.
