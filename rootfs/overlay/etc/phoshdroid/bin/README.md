# omdroid-text-focus

The passive text-input focus sensor for the guest session: an aarch64 Wayland
client that binds `zwp_input_method_manager_v2`, never grabs the keyboard, and
writes the text-focus state the Android host reads.

The binary is built and committed here so an install and an updated install run
the same sensor (the same pattern as `../lib/`, the patched aquamarine).

| | |
|---|---|
| source | `rootfs/text-focus/omdroid-text-focus.c` |
| protocol | `rootfs/text-focus/protocols/input-method-unstable-v2.xml` (vendored from Hyprland v0.56.1, sha256 pinned) |
| build | `./rootfs/build-text-focus.sh` (guest image as an arm64 container under qemu-user, gcc inside it) |
| gate | the fresh binary runs `--self-test` inside the image before it is copied here |
| committed binary | 68 232 bytes, sha256 `63bcbce7e0d18b15d6a1caabbaf2c17f21565a9ccc3925f1631ef34b3bc85336` |
| docs | `docs/omarchy/ime-text-focus.md`, `docs/omarchy/launch-contract.md` section 15 |

Install path in the guest: `/etc/phoshdroid/bin/omdroid-text-focus`, started by
`start.sh` through `omdroid-text-focus-run.sh`. Both the packager
(`rootfs/package-omarchy-rootfs.sh`) and the APK overlay sync
(`syncGuestOverlay` in `app/build.gradle.kts`) name this directory, so a rebuilt
binary reaches a fresh image and an updated install the same way.
