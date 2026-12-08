# Omnihome graphics build inputs

This release line is based on Omdroid 0.0.37, whose guest ships the Android Mesa
root in `/opt/omarchy-android/mesa/root` (freedreno/KGSL, Zink, llvmpipe).

## Per-vendor Vulkan drivers (Omnihome)

GL in every GPU mode comes from the one `mesa` root above: freedreno on Adreno, Zink on
Mali and Xclipse, llvmpipe in software. Mali and Xclipse each add one Vulkan ICD for
Zink to run on, and nothing else. No second GL stack is ever loaded:

| Component | GPUs | Source (pinned in `sources.json`) |
|---|---|---|
| `panvk` | Mali / Immortalis arch v6..v14 via `/dev/mali0` | upstream Mesa `5a07217f` + [zenithblue-oss/panvk-kbase-android](https://github.com/zenithblue-oss/panvk-kbase-android) `cf70e02b`, universal tree from its own `prepare-rc5-tree.sh` (strict patching) |
| `radv-xclipse` | Samsung Xclipse via the `sgpu` DRM render node | [JimVulkan/radv-xclipse](https://github.com/JimVulkan/radv-xclipse) v1.9.0, `cc87fdf7` (ACO, no LLVM, static libdrm) |

`build-vulkan-icds.sh` builds them natively on aarch64. CI
(`.github/workflows/gpu-drivers.yml`) runs it on a GitHub ARM64 runner inside a
signature-checked Arch Linux ARM root that uses the guest's frozen package snapshot
(`arm-stable-mirror.omarchy.org`). The script fails unless each library is an aarch64
glibc object that needs no newer glibc than the guest's, and every library it links
belongs to a package in `rootfs/guest-packages.lock.json`.

The reviewed artifacts are committed to `rootfs/overlay/etc/phoshdroid/vulkan/`
(see its README). The APK's guest-overlay sync writes them into every guest on cold
start, so a driver update ships with the APK and needs no new guest image.

Validation status:
- PanVK kbase is validated upstream on the Mali-G615 (arch v11). Other arches are
  experimental. Midgard (T-series) is not supported.
- RADV Xclipse (JimVulkan/radv-xclipse) covers the Xclipse 920, 530, 940, 540, 550, 950 and
  960; its author tests on the 920 and 940. On a Galaxy A55 (Xclipse 530, "TITAN") the
  v1.9.0 glibc build lists the GPU in `vulkaninfo` and runs Zink's OpenGL 4.6 / ES 3.2 on it
  (checked 2026-12-08). The previous pin (Miu-exe, 920 only) rejected the 530's family id 147.

In `auto`, any hardware start that dies at once falls back to software
(`session-child.sh`), so an experimental driver can never leave a phone without a
desktop.
