# Inherit the compositor's XWayland display

The base image's `~/.config/hypr/looknfeel.lua` contains the standalone stock
line `hl.env("DISPLAY", ":0")`. Loading that line can overwrite the display
selected by Hyprland and route X11 applications to the outer Android X server.
The device diagnostic recorded `DISPLAY=:0` in a compositor-launched child
while the actual XWayland server was on `:2`.

`start.sh` now runs `bin/omdroid-migrate-xwayland.py` before UI setup and before
starting Hyprland. This removes only that exact standalone stock line. It
does not assign a replacement display number: Hyprland owns its XWayland
display and exports the selected value to applications. Config reloads no
longer reintroduce the stock override.

The migration preserves all other bytes, custom display values/expressions,
annotated overrides, Lua comments/strings, symlinks, and file permissions. It
backs up the original beside the resolved file as
`looknfeel.lua.before-xwayland-display-<sha256>` (using the target's basename for a symlink),
then replaces the file atomically. Repeated starts leave an already migrated
file unchanged. Missing configs are not created, failed writes keep the old
config, and startup logs failures for retry on the next session. A deliberate
outer-display override can be retained by annotating the line, for example
`hl.env("DISPLAY", ":0") -- intentional custom routing`.

Cage, the resize helpers, the outer-display watcher, and the Android clipboard
bridge still receive `DISPLAY=:0` from `start.sh`. `PHOSHDROID_XDISPLAY` still
identifies that outer server for the session child and cursor plugin. The
migration runs on both fresh and existing installations; `bin/**` and
`start.sh` are already included in both the rootfs and APK overlay.

Host checks:

```sh
python3 docs/omarchy/tools/test_xwayland_display.py -v
bash docs/omarchy/tools/run-guest-tests.sh
```

The regression suite includes real Lua execution with stubbed Hyprland
bindings: the original config resets the display to `:0`, while the migrated
config preserves `:1`, `:2`, and `:8` across repeated loads. It also checks
backups, no-op starts, custom settings, comments/strings, line endings,
permissions, symlinks, failure/retry, concurrent edits, and the startup call.
Lua is optional for standalone host runs and installed by CI for this check.

Tablet validation remains pending: launch the Qt X11 fixture through the
compositor without a per-application DISPLAY override, require its window to
appear in Hyprland's clients, and repeat after a config reload. Exercise
cursor focus with the SHM bounds fix, plus Android clipboard and resize
behavior. No device installation or restart was performed for this change.
