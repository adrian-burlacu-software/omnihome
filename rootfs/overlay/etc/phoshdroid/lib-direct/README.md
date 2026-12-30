# Direct display aquamarine

`libaquamarine.so.15` here is the stock one in `../lib/` plus Omnihome's direct display backend
(`rootfs/graphics-runtime/patches/aquamarine-direct-display.patch`). The app lends Hyprland
Android's own display buffers over `$XDG_RUNTIME_DIR/direct-display.sock` and `start.sh` puts this
directory first in `LD_LIBRARY_PATH` and starts Hyprland on it: this is the only display path. Touch and keys come over the same socket. Hyprland itself is unchanged.

`shell/quickshell` is a wrapper `start.sh` puts first in `PATH` with an Xclipse
GPU: the shell then draws with Qt Quick's Vulkan renderer instead of the software one.

When this file is missing, `start.sh` logs it and the session does not start.

Rebuild with `rootfs/graphics-runtime/build-direct-display.sh WORK` (no QEMU) and update its pin
in `rootfs/elf-pins.json`. BSD-3-Clause, like aquamarine (LICENSE).
