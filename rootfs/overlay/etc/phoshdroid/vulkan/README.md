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
