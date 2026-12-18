# Release 0.0.39-alpha (Omdroid Desktop)

Desktop feature and performance release carrying Round 23 (`PR #178`): the touch-friendly Omdroid App Store (`omdroid.store`), the Omamobile home screen and OWL widget engine with 105 bundled widgets (`omamobile.home`), deep software-render / idle-CPU / startup optimizations across both the Android host and Arch/Omarchy guest, and web-app + TUI launch fixes.

Branch `release/0.0.39`, cut from `origin/main` = `3bbf050` (after PR #178).

## Status table

| # | Item | Status | Proof |
|---|------|--------|-------|
| 1 | Version bump: desktop 38 → 39 | PASS | `app/build.gradle.kts`: `versionCode = 39`, `versionName = "0.0.39-alpha"` |
| 2 | `./rootfs/package-omarchy-rootfs.sh` | PASS | 656 registered packages, `omdroid-graphics-runtime-20261216-1` (936 files / 0 altered), 61 prepared plugin QML files, `rootfs.bin` 993,005,961 B (91,622 members), `guest-update.bin` 74,476,271 B, `desktop.bin` 24,930,561 B |
| 3 | `:app:assembleOmdroidDebug` | PASS | `BUILD SUCCESSFUL in 1m 15s`; `aapt2` `versionCode='39' versionName='0.0.39-alpha'`; `omdroid-0.0.39-alpha.apk` 1,254,951,436 B |
| 3b | `verifyBootstrapAssets`, `verifyOmdroidAssets`, `verifyOmdroidRuntimeAssets` | PASS | All three Gradle asset gates passed against `rootfs.bin`, `bootstrap.bin`, `desktop.bin`, `guest-update.bin`, and `guest-runtime.properties` |
| 4 | `./gradlew :app:lintDebug` | PASS | `BUILD SUCCESSFUL` |
| 5 | `./gradlew :app:test` | PASS | `BUILD SUCCESSFUL` across `omdroid` and `tensorfold` debug unit tests |
| 6 | Guest harnesses, JS models & ELF pins | PASS | `run-guest-tests.sh` 23/23 PASS; `test-store-model.cjs`, `test-android-model.cjs`, `test-bluetooth-model.cjs` PASS; `check-elf-pins.py` 16/16 PASS |
| 7 | Device smoke verification | PASS | Installed and booted R23 build on real Android foldable hardware; verified `omamobile-launch` IPC cache, mobile UI overlay sync, and live session |
| 8 | Leak gate | PASS | Verified no local user paths, private IPs, device serials, or private keys in diff |

## Assets

| Asset | Bytes | sha256 |
|---|---|---|
| `omdroid-0.0.39-alpha.apk` | 1,254,951,436 | `5bea8f75470667610c7b53918699bc1c34fbb6b54ced0de3cc0c83ed4f272ced` |

### Bundled images inside `omdroid-0.0.39-alpha.apk`

| Asset | Bytes | sha256 |
|---|---|---|
| `rootfs.bin` | 993,005,961 | `ad64510a5662439fb64755263b6dfdcc77fd55fdb21ad3577218d59c4e444131` |
| `guest-update.bin` | 74,476,271 | `055f188f85fa6a18bfade4abc7fddae6cdd0e1fb1c9b61dee84baa59e1192e44` |
| `bootstrap.bin` | 71,844,011 | `0aaedff7fd74f76bb0352f8f2e4f5c354531fa809eb20cd702c30610a0064fcb` |
| `desktop.bin` | 24,930,561 | `bfc64637f8727d53a2a375ede51a3c32b336af7e6c571f38ce6e04944185fa63` |

## Highlights since 0.0.38-alpha

- **Touch-friendly Omdroid App Store (`omdroid.store`, #177):** Native Quickshell panel + zero-daemon Python backend available in both mobile and desktop modes (launcher icon and **Omarchy Menu → Install → App Store**). Browse 32 curated ARM64 apps, search Arch ARM & Omarchy sync DBs, install/create Web Apps (16 curated + custom Web App form), manage Installed apps & Updates (guarded by `omdroid-graphics-runtime`), and search/build AUR packages via `yay` — with live streaming progress, expandable logs, Cancel, and core-package removal protection.
- **Mobile home screen & OWL widgets (`omamobile.home`, #176):** Vendored Omamobile home screen, pure-JS/QML OWL widget engine, `omamobile-widget` CLI, and all 105 SHA-256-verified bundled OWL widgets — adapted for Android foldables/tablets (landscape edit mode), `omdroid.android` live battery/volume/torch/modes state, software-render `roundClip` bypass, and clean desktop-mode isolation.
- **Deep performance pass & app-launch fixes (#175):**
  - Fixed web-app (e.g. **X**) and `Terminal=true` TUI app launches via direct Hyprland IPC, cached exec probing, Chromium PWA matching, `uwsm-app` flag support, and live X11 socket fallback to native Wayland when XWayland is unavailable.
  - Cut software-render & mobile-shell overhead: `QT_WAYLAND_FRAME_CALLBACK_TIMEOUT=5000`, skipped ~23 unused desktop bar widgets in mobile mode, disabled animations under software rendering/low-mem, lazy-loaded Quick Settings sub-panels, and retired pre-4.6 `mem/qml-apply.sh` hashing on Omarchy 4.6+.
  - Eliminated permanent idle polling loops (`omdroid-clipboard.py`, `fit-x11.py`, `omarchy-watch.py`, `omdroid-text-focus-cursor-run.sh`, `AndroidState.qml`, `omdroid-rootd.py`) and consolidated three pre-cage Python scripts into `omdroid-preflight.py`.
  - Android host speedups: lazy on-demand root broker default for desktop sessions, single-syscall `PosixFileAttributes` overlay sync, dedicated `HandlerThread` for Android controls/Bluetooth, and off-main-thread session prep.

Full Round 23 technical report: `docs/omarchy/r23-report.md`.
