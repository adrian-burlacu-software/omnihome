# R14: extraction without forks, the zero-copy Xlorie path, half-resolution software mode

Round 14 is three changes taken from a read-only audit of the project (one performance pass, one
device-support pass). None of them touches the guest image, so the APK is the whole delivery.

| PR | change | branch |
| --- | --- | --- |
| #28 | extraction creates symlinks with a syscall instead of 6,656 child processes | `fix/extraction-symlinks` |
| #29 | Xlorie initialises EGL before probing the zero-copy `AHardwareBuffer` path | `fix/xlorie-egl-capabilities` |
| #30 | software GPU mode renders at half resolution, upscaled by Xlorie | `feat/software-half-resolution` |

## What was measured on the tablet

Build `fb57e637`, `versionCode 22`, installed with `install.sh` after a verified uninstall
(`pm list packages` returned 0), so the guest extraction genuinely ran from scratch.

| Step | Before | After |
| --- | --- | --- |
| first-launch extraction | 102-104 s (`r10-integration.md:67`, `r11-verification.md:253`) | **14.5 s** (bootstrap 4.3 s, rootfs 10.2 s) |
| launch to ready marker, fresh install | — | 25.1 s |
| launch to ready marker, warm | 2.9-3.0 s (README D2) | 3.5 s |
| Xlorie renderer path | legacy ashmem upload, 24 MiB `glTexSubImage2D` per damaged frame | `AHardwareBuffer+EGLImageKHR` |
| software mode resolution | 3200x2136 rasterised on the CPU | 1600x1068, upscaled by Xlorie |

Evidence, all from `logcat` on that build:

```
I Phoshdroid: launch: prefix-extracted already=false 4265ms
I Phoshdroid: launch: rootfs-extracted 14508ms
I Phoshdroid: launch: ready marker 25142ms
D gles-renderer: lorie: renderer path AHardwareBuffer+EGLImageKHR
I Phoshdroid: launch: display-mode scaled scale=200 gpu=software guest-scale=1 root=1600x1068
I Phoshdroid: launch: ui-scale 1 half=true written
```

The desktop renders correctly in both paths: wallpaper, bar, dock and the summon button are where
they belong, and colours are normal after the switch to `AHardwareBuffer` (no BGRA swap).

## A crash the device found

The half-resolution change first wrote `displayScale` — an **Int** preference in Termux:X11 — with
`putString`. The first surface change then threw
`ClassCastException: java.lang.String cannot be cast to java.lang.Integer` in
`LorieView.getDimensionsFromSettings` and killed the activity. Fixed in `c985d18` (`putInt`, plus a
type audit of all fourteen Termux:X11 keys the app writes). A stale String typed into that key heals
on the next launch, because the launcher writes the int before `MainActivity` starts.

## Not verified

- Typing and scrolling CPU in software mode **on this build**. The R11 numbers the change rests on
  (455 % to 147 % typing CPU, session PSS 944 to 545 MB) were measured at full resolution; this round
  wires the host to produce the half-resolution session they describe, and the device pass confirmed
  the resolution, the guest scale, stability and the picture, not the CPU delta.
- Docked sessions: the rule deliberately leaves them native, and no dock was attached.
- Colour fidelity beyond a visual check, and any device without an Adreno GPU (the half-resolution
  path is what makes those usable, but none was available to test).
- 16 KB-page devices, unchanged by this round.
