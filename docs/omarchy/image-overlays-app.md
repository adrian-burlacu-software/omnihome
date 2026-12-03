# Image overlays: the app half

Branch `feat/image-overlays` (worktree `proot-post-overlay`), cut from `origin/main` at `e3ff7e1`.
Brief: `~/.hermes/cache/scratch/omdroid-ime/brief-overlays-app.md`, plus the parent's amendment
(a pre-overlay stamp with a matching `sha256` and no `base=` is adopted, not re-extracted).
Contract: `image-updates-formats.md`. Design: `image-updates.md`.

## Status

| step | state | proof |
| --- | --- | --- |
| 1. stamp `base` + `overlays` | PASS (unit) | `GuestImageInstallerTest` 15/15 |
| 2. `OverlayApplier` + `OverlayBackup` | PASS (unit) | `OverlayApplierTest` 6/6 |
| 3. chain logic (`GuestImageInstaller.ensureChain`) | PASS (unit) | `OverlayChainTest` 8/8; extraction package 44 run, 0 failed, 1 skipped (the real-image test, `OMDROID_IMAGE` unset) |
| 4. assets + `GUEST_IMAGE_OVERLAYS` | PASS (build) | dummies `rootfs-{36,37,100}.tar.zst` + `manifest-36.txt.zst` + `rootfs-agent-36.tar.zst`: synced exactly the three, omdroid `GUEST_IMAGE_OVERLAYS="rootfs-36.tar.zst,rootfs-37.tar.zst,rootfs-100.tar.zst"`, tensorfold `""`; directory removed: sync deletes its old output, field `""`, build green |
| 5. wiring (both launchers, prune at ready) | PENDING | |
| gate `:app:test :app:assembleOmdroidDebug` | PENDING | |
