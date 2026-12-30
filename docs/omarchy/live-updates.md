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

## Stage 2: Omarchy itself (done, not yet tried on a phone)

`/usr/share/omarchy` comes from the desktop payload, which Omnihome takes byte for byte from
Omdroid 0.0.39's APK: Omarchy 4.6.0 with the patches in `rootfs/patches/omarchy/`. Omnihome
never rebuilds that payload, so a newer Omarchy reaches the phone only through `omarchy update`:

1. `complete/omnihome-omarchy-update.py` (step 2 of `omnihome-update.sh`, as root) compares the
   `omarchy` package in Omarchy's stable repository with the running release
   (`omdroid-release.json`). Nothing newer: nothing to do.
2. It downloads that package and its signature, checks the checksum against the repository
   database and the signature with pacman's keyring (`pacman-key --verify`).
3. It downloads the release's source, the `v<version>` tag from GitHub: the patches are written
   against the source tree, and the package splits it over several packages. Every file the
   signed package installs under `/usr/share/omarchy` (its `bin/` links followed to
   `/usr/bin`) must be in the source byte for byte, so the files the package covers are as
   Omarchy signed them.
4. It applies Omnihome's live series, `complete/omarchy-live/patches/`, with `git apply`, in
   name order. If one does not apply, nothing changes and the message names the patch: the
   desktop stays on its Omarchy until an Omnihome update brings a series for the new release.
5. It adds what `rootfs/package-desktop.py` adds after the patches (the Android bridge plugin,
   the Qt Quick import preparation from the shared `complete/omarchy_tree.py`, the release
   files) and leaves the tree in `/usr/share/.omnihome-live-stage`. The running desktop is not
   touched.

On the next start the app swaps it in before the session runs (`DesktopUpdate.applyLive`). If
that start never draws the desktop, the start after it puts the old tree back and writes
`/usr/share/.omnihome-live-rejected`; the updater then skips that release with that series.

Once the new Omarchy has drawn the desktop, the one it replaced is kept
(`/usr/share/.omnihome-live-kept`, one copy of about 70 MB, replaced by the next update), for a
release that starts but misbehaves: `omarchy update --previous` stages it again for the next
start and sets the release being left aside, so a plain `omarchy update` skips it until
Omnihome's patches change. A
new APK desktop payload replaces a live-updated tree (and drops a staged one); the next
`omarchy update` brings the newest Omarchy back on top of it with the new APK's patches.

Omarchy's own migrations do not run, as they never have for the APK's desktop either: they are
written for a booted Arch machine (packages, services, hardware) and need going through one by
one before any runs here.

The live series is `rootfs/patches/omarchy/` rebased onto 4.6.3 with git's three-way merge
(`complete/omarchy-live/series.json`). The conflicts were in the audio, Bluetooth and network
panels, which upstream rewrote, and the update check, which moved from the bar widget to the
`system-update` service. Each new Omarchy release that breaks a patch needs the same rebase.

## Watching upstream (daily)

`.github/workflows/upstream-watch.yml` runs `docs/omarchy/tools/upstream_watch.py` every day and
asks what a phone's `omarchy update` would meet: a newer Omarchy that the live series no longer
applies to (applied as `complete/omnihome-omarchy-update.py` applies it), and packages the
tripwire holds back (the real guard on the guest image's package database and Omarchy's current
repositories). It opens an issue (label `upstream-watch`) only when someone has to act: a rebase of
the series, or graphics built for a held package. The issue's text is edited without a comment
while the finding changes, and the issue is closed once it is gone. A new Omarchy the patches apply
to raises nothing, since phones take it by themselves.

## Stage 3: graphics builds for held packages (later)

A held package moves once there are graphics built against its new version: a new
`omdroid-graphics-runtime`, from `rootfs/graphics-runtime/build.py` and `package.py`, rebuilt by
CI when a hold appears and published in a signed pacman repository of our own, listed before
Omarchy's. pacman then upgrades both together, with no special handling: the tripwire stops
holding the package as soon as the new graphics package no longer needs its old version. Signing
the repository needs a key that the project owner creates.
