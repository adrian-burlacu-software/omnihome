# Direct display aquamarine (experimental)

`libaquamarine.so.15` here is the stock one in `../lib/` plus Omnihome's direct display backend
(`rootfs/graphics-runtime/patches/aquamarine-direct-display.patch`). With Settings > Direct display
on, the app lends Hyprland Android's own display buffers over `$XDG_RUNTIME_DIR/direct-display.sock`
and `start.sh` puts this directory first in `LD_LIBRARY_PATH` and starts Hyprland without cage and
X11. Touch and keys come over the same socket. Hyprland itself is unchanged.

`shell/quickshell` is a wrapper `start.sh` puts first in `PATH` on the direct path with an Xclipse
GPU: the shell then draws with Qt Quick's Vulkan renderer instead of the software one.

Off, or when this file is missing, nothing changes: the stock library and the X11 path are used.
If Hyprland draws no frame on the direct path, the app falls back to X11 by itself.

Rebuild with `rootfs/graphics-runtime/build-direct-display.sh WORK` (no QEMU) and update its pin
in `rootfs/elf-pins.json`. BSD-3-Clause, like aquamarine (LICENSE).
