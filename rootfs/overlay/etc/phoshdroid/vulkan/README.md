# Per-vendor Vulkan ICDs (Omnihome)

The APK's guest-overlay sync installs this directory as `/etc/phoshdroid/vulkan/` in
every guest, on every cold start. The host enables a GPU mode only when its manifest is
present (`GpuDetector.installedModes`). GL for these GPUs is Zink from the main Mesa
root, so these are Vulkan drivers only.

| Directory | GPU | Manifest |
|---|---|---|
| `panvk/` | Mali / Immortalis, PanVK on `mali_kbase` (`/dev/mali0`) | `panfrost_icd.json` |
| `radv-xclipse/` | Samsung Xclipse, RADV on `sgpu` (DRM render node) | `radeon_icd.json` |

Each directory holds the stripped library, its manifest, its licences, and
`BUILDINFO.json`. That file records the SHA-256, the pinned sources, the libraries it
links (each checked against `rootfs/guest-packages.lock.json`), the glibc it needs,
and the CI run that built it.

Every binary here comes from `.github/workflows/gpu-drivers.yml`
(`rootfs/graphics-runtime/build-vulkan-icds.sh`) and no other source. To update one,
change the pin in `rootfs/graphics-runtime/sources.json`, let the workflow run, and
commit its artifact here unchanged.

## Current builds

Built by [GPU drivers run 48093596356](https://github.com/adrian-burlacu-software/omnihome/actions/runs/48093596356)
against the guest snapshot (glibc 2.43; both need at most GLIBC_2.38):

| File | SHA-256 | Bytes | Source |
|---|---|---|---|
| `panvk/libvulkan_panfrost.so` | `b675214731cadda0c4fcb72d3c1eb12d63bb656d01f1aa86536843dbaedc9e9b` | 35964320 | Mesa `5a07217f` + panvk-kbase-android `cf70e02b` (universal v6–v14 tree) |
| `radv-xclipse/libvulkan_radeon.so` | `8108571482930f0aff04a43b95ec118fb4ac41c96ddb6810088cc60e45fc4fba` | 18269016 | Miu-exe/mesa-for-android-container `6664c4b7` (xclipse) |

Device status: neither has run in Omnihome on a phone yet. In `auto`, a failed start
falls back to software for that session.
