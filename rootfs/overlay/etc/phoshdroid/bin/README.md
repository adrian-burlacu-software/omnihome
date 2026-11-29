# omdroid-text-focus, omdroid-text-focus-a11y, omdroid-text-focus-cursor

The three guest producers of the text-focus state the Android host reads. The first
is a passive Wayland client (`zwp_input_method_manager_v2`); the second is an
AT-SPI subscriber (`object:state-changed:focused`); the third is a Hyprland 0.56.1
cursor-shape plugin (`omdroid-text-focus-cursor.so`) that detects I-beam cursors
across Wayland (`wp_cursor_shape_v1`), XWayland/Wayland SHM cursor buffers, and
XWayland `XFixesCursorNotify` cursor names, covering X11 clients (Brave, Chromium
on X11, Electron, legacy toolkits) that never speak `zwp_text_input_v3`.

None of them touches keyboard delivery or text composition; each writes one small
state record atomically.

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

## omdroid-text-focus-cursor.so

| | |
|---|---|
| source | `rootfs/text-focus-cursor/` (`omdroid-text-focus-cursor.cpp`, `cursor_focus_core.*`, `xfixes_watcher.*`, `selftest.cpp`) |
| target ABI | `/opt/omarchy-android/hyprland/bin/Hyprland` (`5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6`) |
| build | `./rootfs/build-text-focus-cursor.sh` (arm64 guest container, `g++ 16.1.1`, `-std=c++23 -Werror`) |
| gates | in-image `--self-test`, `--probe-plugin` ABI check, 0 unresolved dynamic symbols against `/opt` Hyprland + guest libs |
| committed binary | 134 344 bytes, sha256 `833926c573b413c538458b0cf096c35cda1120b0aa5503a56e7e9fdeabd1b453` |
| supervisor | `/etc/phoshdroid/bin/omdroid-text-focus-cursor-run.sh` (disable with `OMDROID_TEXT_FOCUS_CURSOR=0`) |
| record | `$XDG_RUNTIME_DIR/omdroid-text-focus-cursor`, same `1 0 0\n` / `0\n` shape as the other two sensors |
| docs | `docs/omarchy/ime-text-focus.md` |

Install path in the guest: `/etc/phoshdroid/bin/omdroid-text-focus`, started by
`start.sh` through `omdroid-text-focus-run.sh`. Both the packager
(`rootfs/package-omarchy-rootfs.sh`) and the APK overlay sync
(`syncGuestOverlay` in `app/build.gradle.kts`) name this directory (`bin/**`), so a
rebuilt binary and `omdroid-text-focus-cursor-run.sh` reach a fresh image and an
updated install the same way.
