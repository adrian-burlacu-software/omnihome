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
| `radv-xclipse` | Samsung Xclipse via the `sgpu` DRM render node | [Miu-exe/mesa-for-android-container](https://github.com/Miu-exe/mesa-for-android-container/tree/xclipse) `6664c4b7` (ACO, no LLVM) |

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
- RADV sgpu is validated upstream on the Xclipse 920 (Exynos 2200). Hardware Vulkan
  on the Xclipse 530 (Galaxy A55) has been seen working under DroidDeck, but this
  build hasn't run on one yet. Other parts are experimental.

In `auto`, any hardware start that dies at once falls back to software
(`session-child.sh`), so an experimental driver can never leave a phone without a
desktop.
