# omdroid-text-focus-cursor.so (unused)

Omnihome raises Android's keyboard only from its button, so nothing reads the
desktop's text focus any more: the sensor, the accessibility watcher and the
cursor plugin's supervisor are gone. The plugin itself is still built, signed and
shipped by the graphics transaction (`rootfs/graphics-runtime`, artifact `cursor`),
and `install_native_overlay` checks this copy against it, so it stays here, never
loaded, until the next graphics package drops it.

## Build

| | |
|---|---|
| source | `rootfs/text-focus-cursor/` (`omdroid-text-focus-cursor.cpp`, `cursor_focus_core.*`, `xfixes_watcher.*`, `selftest.cpp`) |
| target ABI | `/opt/omarchy-android/hyprland/bin/Hyprland` (`5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6`) |
| build | `./rootfs/build-text-focus-cursor.sh` (arm64 guest container, `g++ 16.1.1`, `-std=c++23 -Werror`) |
| gates | in-image `--self-test`, `--probe-plugin` ABI check, 0 unresolved dynamic symbols against `/opt` Hyprland + guest libs |
| committed binary | 134 344 bytes, sha256 `833926c573b413c538458b0cf096c35cda1120b0aa5503a56e7e9fdeabd1b453` |
| docs | `docs/omarchy/ime-text-focus.md` |
