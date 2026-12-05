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

# llama-server (llama.cpp with the smolmaxxing expert pager)

Prebuilt ARM64 `llama-server` for the agent app's llama.cpp backend
(`docs/omarchy/llamacpp-backend.md`): it serves GGUF models larger than RAM by paging
routed experts from flash. Started by `/etc/phoshdroid/ai/omdroid-ai.sh` only when the
app wrote `~/.config/omdroid/ai-engine` for a `backend: "llamacpp"` catalogue entry.

## Provenance

| | |
|---|---|
| Release | `zweck/omdroid` release `llama-smolmax-qwen4`, asset `llama-smolmax-qwen4-aarch64.tar.gz` (23,268,471 bytes, sha256 `fd1d073d058ddce8a02e646529ca887f680aa404b96e06bbcc482ea4275f14ee`); this file is its `llama-smolmax-qwen4/llama-server`, byte for byte |
| llama.cpp | `https://github.com/ggml-org/llama.cpp` master `a4e5552dbbb8` (contains `qwen4exp`, `74e7f44650`) |
| Pager | smolmaxxing (`https://github.com/hyperionaidev/smolmaxxing`, commit `85aec83e2ee1`) `patches/llama.cpp-v0.8.0-tvbox.patch`, rebased onto that master, plus a fix so the pager state is never destroyed (exit hang on glibc); series `0001`/`0002` in the release tarball |
| Build toolchain | Zig 0.17, `-target aarch64-linux-gnu.2.35 -mcpu=oryon_1`, CPU only, static libc++, stripped |
| Binary format | ARM aarch64 ELF, dynamically linked against `libc.so.6` and `libm.so.6` only (newest symbol `GLIBC_2.34`) |
| Committed binary | 15,752,408 bytes, sha256 `3b15521b96a2f655f09b4c75bc367c627710b89618a212e5abee1c584270f3b6` |

Committed rather than fetched at build time for the same reason as `vulkan_tf`: the APK
build then has no network dependency, and the bytes that ship are the bytes reviewed here.
`llama-cli` (15.9 MB) is not shipped: `llama-server` answers `/health`, `/props` and a one-shot
`curl` completion, which covers diagnostics; `llama-cli` and `llama-bench` come from the same
release when a device measurement needs them (`docs/omarchy/llamacpp-backend.md`).

## Licences

- llama.cpp: **MIT** (`licenses/LICENSE-llama.cpp`, "Copyright (c) 2023-2026 The ggml authors").
- smolmaxxing pager patch: **MIT** (`licenses/LICENSE-smolmaxxing`).
- Linked into the binary from llama.cpp's `vendor/`: nlohmann/json, **MIT**
  (`licenses/LICENSE-jsonhpp`); cpp-httplib, **MIT** (`licenses/LICENSE-cpp-httplib`).

MIT asks for the copyright and permission notice to travel with copies, so the texts are
installed beside the binary in the guest (`/etc/phoshdroid/ai/bin/licenses/`) and in the APK.

## Install path

`/etc/phoshdroid/ai/bin/llama-server` (mode `0755`), installed by
`rootfs/package-omarchy-rootfs.sh` and by the APK cold-start overlay sync (`syncGuestOverlay`
in `app/build.gradle.kts`, `GuestOverlay.kt`, which marks it executable). `omdroid-ai.sh`
looks for it in `/etc/phoshdroid/ai/bin` first, then `~/.local/bin` and `/usr/local/bin`.
