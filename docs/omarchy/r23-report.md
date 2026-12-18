# Round 23 Report — Deep Performance Pass, Mobile Widgets & Omdroid App Store

- **Integration branch:** `r23/integration` (base `main` at `62ee243` / `v0.0.38-alpha`)
- **Stream PRs:**
  - **PR #175 (`r23/perf`):** Software-render / idle-CPU / startup optimizations, Kotlin host startup/broker improvements, and web-app + TUI app launch fixes (`1f26753`, `5568305`, `3e31f32`).
  - **PR #176 (`r23/widgets`):** Vendored Omamobile home screen (`omamobile.home`), pure-JS/QML OWL widget engine, `omamobile-widget` CLI, and 105 SHA-256-verified bundled OWL widgets (`1e4ced2`).
  - **PR #177 (`r23/app-store`):** Touch-friendly Omdroid App Store (`omdroid.store`) Quickshell panel and zero-daemon Python backend (`acb119b`).

## 1. Stream 1 — Performance Optimizations & App Launch Fixes (PR #175)

### Guest software-rendering, mobile shell & app-launch fixes (`1f26753`)
- **Wayland frame-callback timeout:** Added `QT_WAYLAND_FRAME_CALLBACK_TIMEOUT=5000` in `rootfs/patches/omarchy/0001-android-runtime.patch` (`bin/omarchy-launch-shell`) and `start.sh`, preventing Qt Wayland surfaces from dropping frame delivery under slow pixman renders.
- **Skip unused desktop bar widgets in mobile mode:** Added `"usesBarWidgetRegistry": false` to `omamobile.bar/manifest.json` and honored it in `rootfs/patches/omarchy/0003-lazy-bar-widgets.patch` (`test_startup_widgets.py` updated), avoiding compilation of ~23 unused desktop bar widgets at startup.
- **Plugin-index & startup cleanup:** `omarchy-plugin-index.sh` skips `services/remote-session/manifest.json` under PRoot unless `OMDROID_REMOTE_SESSION=1` and writes with a single redirection; `mem/session-start.sh` skips obsolete pre-4.6 `mem/qml-apply.sh` hashing on Omarchy 4.6+ (where `Background.qml` already implements `decodeSize`).
- **Software-render animations & QML overhead:** `omdroid-ui.sh` disables Hyprland resize/drag animations in mobile mode and disables Hyprland animations in desktop mode under `OMDROID_GPU=software` or `OMDROID_LOW_MEM=1` (tracked in `ui_cache_digest()`). Wrapped transition durations across vendored mobile QML files with `Style.duration(...)`. In `QuickSettings.qml`, replaced 3-fork `sh`/`grep`/`head` clock-format probing with `FileView`, short-circuited 7 desktop-only steps under `android.hosted`, and lazy-loaded `RecordPanel`, `WifiPanel`, and `BluetoothPanel` behind `Loader`s; skipped no-op `omamobile-browser-setup` in `Bar.qml` and unsupported `hotspot`/`dictation`/`data` probes in `tile-state.sh` under PRoot; queued overlapping taps in `Launcher.qml`.
- **Web-app & TUI launch fixes (`omamobile-launch` + `complete/bin/uwsm-app`):**
  - Switched `omamobile-launch` to direct Hyprland `.socket.sock` IPC with per-instance cached `hyprland_exec_works()` (eliminating a ~1 s stall per app tap).
  - Added `Terminal=true` wrapping via `xdg-terminal-exec`, `Path=` working-directory support, embedded `%[fFuU...]` / `%%` cleanup, `uwsm-app`/`setsid` unwrapping, and Chromium `--app=` PWA window matching.
  - Updated `wayland_fallback()` to check for a live X11 socket and cover `omarchy-launch-webapp` / `omarchy-launch-browser` so web apps (such as **X**) launch natively on Wayland instead of silently failing when XWayland is unavailable.
  - Extended `complete/bin/uwsm-app` to accept standard UWSM flags (`-t`, `-s`, `-a`, `-u`, `-d`, `-T`, `-S`) while keeping invalid options exiting 2. Covered by `docs/omarchy/tools/test_omamobile_launch.py` and `test_uwsm_launch.py`.

### Idle polling elimination & pre-cage consolidation (`5568305`)
- `complete/omdroid-clipboard.py`: switched from 20 Hz polling to event-driven `wl-paste --watch` stdout pipe in `select()` (0 Hz idle).
- `fit-x11.py` + `session-child.sh` + `start.sh`: `fit-x11.py` atomically writes `/tmp/omarchy-fit` and waits on X11 root events with a 5 s heartbeat; `session-child.sh` waits via zero-fork bash FIFO instead of spawning a second Python 3 interpreter.
- `omarchy-watch.py`: stat-cached `configured_scale()` (`monitors.lua`) and rested at `HEARTBEAT` cadence once settled with active X11 root events.
- `bin/omdroid-text-focus-cursor-run.sh`: zero-fork bash FIFO `read -t` instead of spawning `/usr/bin/sleep` every 2 s.
- `omdroid.android/{AndroidModel.js,AndroidState.qml}` + `QuickSettings.qml`: single-shot TTL expiry timer (`nextExpiryMs`) and `active: root.opened` gating.
- `omdroid-rootd.py`: 5 s steady-state accept timeout when `idle_timeout == 0`.
- `bin/omdroid-preflight.py`: consolidated three pre-cage Python processes (`net-prep`, `migrate-xwayland`, `session-portals`) into one interpreter, fast-pathed `vapoursynth-81-1` / audio symlink / combined `chmod 755`, and taught `omdroid-upgrade-vapoursynth.sh` to recognize the lazy root-broker `watcher` file.

### Android host startup & broker optimizations (`3e31f32`)
- `RootBrokerPolicy.kt` + `docs/omarchy/launch-contract.md`: enabled lazy on-demand root broker by default for `SessionKind.DESKTOP` sessions (300 s idle timeout, memory-pressure reclaim; AI sessions remain eager).
- `GuestOverlay.kt`: single `PosixFileAttributes` `lstat` checking `OWNER_EXECUTE` in the same syscall instead of separate `canExecute()` calls per script.
- `AndroidControls.kt` & `AndroidBluetooth.kt`: moved camera torch probe and periodic snapshot I/O onto a dedicated `HandlerThread("AndroidControls")` and suppressed unchanged `bluetooth.json` disk writes when idle.
- `ProotService.kt` & `LauncherActivity.kt`: moved `SessionPrep`, `UiModeFile`, `UiScaleFile`, `GuestRuntimeAccess.matchesTarget`, and `NativeAudio` off the main thread, overlapped `startXServer` with `KeyCapture`, guarded redundant `hyprDir.listFiles()` checks in `waitForDesktopReady`, and bounded `runProcess()` stdout tail to 64 KiB.

## 2. Stream 2 — Mobile Home Screen & OWL Widgets (PR #176)

- Vendored `omamobile.home` (including the pure-JS/QML `owl/` widget engine), `bin/omamobile-widget`, documentation/templates (`WIDGETS.md`, `OWL.md`, `widget-template/`, `widget-examples/`), and 105 SHA-256-verified bundled OWL widgets (`owl-widgets/`, MIT `SimonSchubert/omarchy-widgets@b63886b` + Omamobile's 7 Open-Meteo overrides) from `derekross/omamobile@b25ec787`.
- Omdroid adaptations (documented in `rootfs/overlay/etc/phoshdroid/omamobile/SOURCE.md`):
  - Guarded `inotifywait` with a one-shot `inotifyCheck` so missing `inotify-tools` does not cause a 2 s fork storm.
  - Enabled landscape/tablet edit mode with inverse-transposed drag/resize coordinates and clamped `owlDp`.
  - Wired `BatteryWidget`, `TogglesWidget`, and `OwlPhoneHost` (`android.battery`, `android.volume`, `android.modes`, `torch`, `volume`) to `omdroid.android`'s `AndroidState` (`active: root.homeShown`).
  - Defaulted `owlEnabled: android.hosted` with bundled `/etc/phoshdroid/omamobile/owl-widgets` + `owlStoreCache` fallback; defaulted `WeatherWidget` `useLocation: false` under PRoot.
  - Routed widget launches through a queued `Process` spawner (`spawnCommand`); disabled `MultiEffect` `roundClip` under software rendering or `OMDROID_LOW_MEM=1`.
  - Wired `omamobile.home` and `omamobile-widget` in `omdroid-ui.sh` (cleanly removed in desktop mode) and `package-omarchy-rootfs.sh`.
- Verified with `docs/omarchy/tools/test_mobile_widgets.py` (6/6 tests: SHA-256 + Node.js compilation of all 105 bundled `.owl` widgets, `omamobile-widget` CLI end-to-end, static invariants, mobile/desktop isolation, and `package-desktop.py --prepare-overlay`).

## 3. Stream 3 — Touch-Friendly Omdroid App Store (PR #177)

- Added `rootfs/overlay/etc/phoshdroid/omamobile/plugins/omdroid.store/`:
  - `Store.qml` + `StoreModel.js`: touch-first responsive Quickshell `PanelWindow` (1/2/3 columns, 44+ px targets, live Omarchy theme tokens, `Text.PlainText` everywhere, unmapped when closed for 0 MiB idle `wl_shm`, typed `IpcHandler`, `BackLinkClient` mobile back gesture).
  - Six tabs: **Discover** (32 ARM64-verified curated apps + categories), **Browse** (full Arch ARM + Omarchy repo search), **Web Apps** (16 curated web apps + inline Custom Web App creator), **Installed**, **Updates** (`omdroid-graphics-runtime` ABI guard), and **AUR** (live RPC v5 search + `yay` build warning).
  - Detail sheet with metadata, one-tap Install / Open / Update, two-tap Remove confirmation (protected runtime package blocklist), live progress bar, expandable log drawer, and Cancel.
  - `store-backend.py`: pure Python 3 stdlib backend reading `/var/lib/pacman/sync/{omarchy,extra,core}.db` (mtime/size cached), `/var/lib/pacman/local/*/desc`, optional AppStream XML enrichment, streaming NDJSON progress for `sudo pacman` / `yay` / `omarchy-webapp-install` (with immediate `hicolor/512x512/apps` PNG icon symlink) / `omarchy-webapp-remove` / `omamobile-launch`, serialized by `flock` and guarded against protected removals and unprotected full `-Syu`.
- Integration: `omdroid-ui.sh` links `omdroid.store`, `omdroid-store.desktop`, and `omdroid-store.svg` in **both** mobile and desktop modes (while keeping `omamobile.*` mobile-only); `complete/omdroid-menu-ext.py` registers `App Store` (`install.store`); `omdroid-store.desktop` invokes `omarchy-shell shell summon omdroid.store '{}'`, matching `opensShellSurface` so no stale launch toast appears.
- Verified with `test-store-model.cjs`, `test_store_backend.py`, and `test_store_plugin.py`.

## 4. Verification Summary

| Check | Result |
|---|---|
| `bash docs/omarchy/tools/run-guest-tests.sh` | **PASS (23/23 harnesses)** |
| `node docs/omarchy/tools/test-store-model.cjs` | **PASS** |
| `node docs/omarchy/tools/test-android-model.cjs` | **PASS** |
| `node docs/omarchy/tools/test-bluetooth-model.cjs` | **PASS** |
| `python3 docs/omarchy/tools/check-elf-pins.py` | **PASS (16/16 binaries)** |
| `python3 rootfs/package-desktop.py` + `test_startup_widgets.py` | **PASS (Omarchy 4.6.0)** |
| `./gradlew :app:lintDebug` | **PASS** |
| `./gradlew :app:test` | **PASS (Omdroid + Tensorfold unit tests)** |
| On-device APK verification | Pending — ready to build & sideload once device is attached |
