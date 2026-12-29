# Live updates in the Omnihome desktop

`omarchy update` in the Android desktop runs `/etc/phoshdroid/complete/omnihome-update.sh`
(routed there by `omnihome-update-route.sh`), not Omarchy's own update: its snapshot, firmware,
boot and service steps belong to a booted machine. Everything comes straight from Omarchy's
servers. The guest's pacman uses Omarchy's aarch64 repository and its stable mirror of Arch Linux
ARM, which moves in tested snapshots, not the rolling repositories.

## Stage 1: system packages behind the tripwire (done)

`sudo pacman -Syu` (and so `omarchy update`) goes through the guest's pacman guard,
`complete/omnihome-pacman.py`, which keeps the desktop's graphics working:

- `omdroid-graphics-runtime` owns Hyprland, aquamarine and Mesa in `/opt` and declares the library
  versions (sonames) they were built against, so pacman refuses an upgrade that would take one
  away ("installing hyprutils (0.15.0-1) breaks dependency 'libhyprutils.so=13-64' required by
  omdroid-graphics-runtime").
- The app's own binaries in `/etc/phoshdroid` are no package's; the guard reads their ELF
  `DT_NEEDED` entries and checks the upgrade's new `PROVIDES` against them itself.
- Each package that would break one of them is held back (`--ignore`), and so is any package whose
  new version needs a held one; everything else is upgraded. The guard says what it held and why.
  When no consistent set remains, nothing changes and pacman's error is shown.
- Installing a package that would upgrade installed ones (a partial upgrade) is still refused:
  update first, then install.

Tested in `docs/omarchy/tools/test_omnihome_tripwire.py`, and against real data: the guest
image's package database with Omarchy's current repositories, plus a made-up hyprutils 0.15 that
drops `libhyprutils.so=13`, which was held back along with the hyprlang that needed it.

## Stage 2: Omarchy itself (next)

`/usr/share/omarchy` comes from the app's desktop payload (Omarchy 4.6.0 and the patches in
`rootfs/patches/omarchy/`). Omarchy also publishes it as the `omarchy` package. The plan: unpack a
newer `omarchy` package to a staging directory, apply the same patch series, and only if every
patch applies, swap it in and run Omarchy's migrations; otherwise keep the current version and
say which patch no longer applies. That is the same rule as the direct display library: the
patched version goes on top, or the old one stays.

## Stage 3: graphics builds for held packages (later)

A held package moves once there are graphics built against its new version: a new
`omdroid-graphics-runtime`, from `rootfs/graphics-runtime/build.py` and `package.py`, rebuilt by
CI when a hold appears and published in a signed pacman repository of our own, listed before
Omarchy's. pacman then upgrades both together, with no special handling: the tripwire stops
holding the package as soon as the new graphics package no longer needs its old version. Signing
the repository needs a key that the project owner creates.
