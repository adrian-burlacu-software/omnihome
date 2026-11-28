# omdroid-text-focus, omdroid-text-focus-a11y

The two guest producers of the text-focus state the Android host reads. The first
is a passive Wayland client (`zwp_input_method_manager_v2`); the second is an
AT-SPI subscriber (`object:state-changed:focused`), which is what makes the
signal OS-wide: it sees GTK3/GTK4, Qt, Chromium and Electron applications
whatever their display backend, XWayland included.

Both never touch the keyboard or the text; they only write one small record each.

The binary is built and committed here so an install and an updated install run
the same sensor (the same pattern as `../lib/`, the patched aquamarine).

| | |
|---|---|
| source | `rootfs/text-focus/omdroid-text-focus.c` |
| protocol | `rootfs/text-focus/protocols/input-method-unstable-v2.xml` (vendored from Hyprland v0.56.1, sha256 pinned) |
| build | `./rootfs/build-text-focus.sh` (guest image as an arm64 container under qemu-user, gcc inside it) |
| gate | the fresh binary runs `--self-test` inside the image before it is copied here |
| committed binary | 68 296 bytes, sha256 `f9e6841f02dc1c49938b9e3cc61ce7c4e67ec956f83548ff574d537715ccda37` |

## omdroid-text-focus-a11y

| | |
|---|---|
| source | `rootfs/text-focus-a11y/omdroid-text-focus-a11y.c` |
| library | `libatspi` (at-spi2-core 2.60 in the image), `gio`, `glib` |
| build | `./rootfs/build-text-focus-a11y.sh` (same arm64 container, gcc/pkgconf installed into it, `-Werror`) |
| gate | the fresh binary runs `--self-test` inside the image before it is copied here |
| record | `$XDG_RUNTIME_DIR/omdroid-text-focus-a11y`, same `1 <hint> <purpose>` / `0` shape as the sensor's |
| docs | `docs/omarchy/ime-text-focus-host.md`, `docs/omarchy/launch-contract.md` section 15 |

It runs inside the session bus (the accessibility bus is reached through
`org.a11y.Bus` there), started by `start.sh` from the `dbus-run-session` command
line through `omdroid-text-focus-a11y-run.sh`.

Install path in the guest: `/etc/phoshdroid/bin/omdroid-text-focus`, started by
`start.sh` through `omdroid-text-focus-run.sh`. Both the packager
(`rootfs/package-omarchy-rootfs.sh`) and the APK overlay sync
(`syncGuestOverlay` in `app/build.gradle.kts`) name this directory, so a rebuilt
binary reaches a fresh image and an updated install the same way.
