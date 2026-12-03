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
| 4. assets + `GUEST_IMAGE_OVERLAYS` | PENDING | |
| 5. wiring (both launchers, prune at ready) | PENDING | |
| gate `:app:test :app:assembleOmdroidDebug` | PENDING | |
