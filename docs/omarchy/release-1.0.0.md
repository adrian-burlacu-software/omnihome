# Release 1.0.0 (Omdroid)

First stable all-in-one release of **Omdroid** (`com.phoshdroid.app`), combining the mixed Android / Omarchy Home launcher, standalone Wayland Linux windows, touch-first dock terminal, Steam PC gaming (with opt-in ARM64 seccomp-BPF native game runtime and Apex SR 2 upscaling), local AI Agent (`llama.cpp` MoE expert pager + TensorFold Vulkan), and the full **Omarchy 4.6.3** desktop in a single non-debuggable, release-signed APK.

Branch `feat/v1-solidification`, cut from `origin/main` = `7b053fe` (after PR #182).

## Status table

| # | Item | Status | Proof |
|---|------|--------|-------|
| 1 | Version bump: `0.0.39-alpha` (39) → `1.0.0` (100) | PASS | `app/build.gradle.kts`: `versionCode = 100`, `versionName = "1.0.0"` |
| 2 | Release signing & manifest | PASS | `apksigner verify`: APK Signature Scheme v2, RSA-4096 (`CN=Omdroid, OU=Release, O=Phil Hauser`, cert SHA-256 `940210daa599883404a4bf2052767d3db58b0bce7f94860e323b073d8e04db62`); `aapt2`: `package='com.phoshdroid.app' versionCode='100' versionName='1.0.0'`, non-debuggable |
| 3 | `:app:assembleOmdroidRelease` & packaging checks | PASS | `omdroid-1.0.0.apk` 1,231,033,179 B; `zipalign -c -P 16` verification successful; `verify-overlay-apk.py`: 383 packaged files verified |
| 4 | `verifyBootstrapAssets`, `verifyOmdroidAssets`, `verifyOmdroidRuntimeAssets`, `validateSigningOmdroidRelease` | PASS | All Gradle asset and signing gates passed against `rootfs.bin`, `bootstrap.bin`, `desktop.bin` (Omarchy `4.6.3`), `guest-update.bin`, and `guest-runtime.properties` |
| 5 | `./gradlew :app:lintDebug :games:lintDebug` | PASS | `BUILD SUCCESSFUL` (0 errors across `omdroidDebug`, `tensorfoldDebug`, and `:games`) |
| 6 | Unit tests (`:app:test`, submodules, `-PhomePreview=true` parity) | PASS | `BUILD SUCCESSFUL`: 1,289 run / 0 failed (3 skipped) per flavor; `:termux-x11-app:testDebugUnitTest`, `:terminal-emulator:testDebugUnitTest`, and 27/27 `-PhomePreview=true` parity checks passed |
| 7 | Guest harnesses, JS models & ELF pins | PASS | `check-elf-pins.py` 22/22 PASS; `run-guest-tests.sh` 26/26 PASS; `test_home_apps.py` 20/20, `test_web_links.py` 8/8, `test_pc_games.py`, `test_steam*.py` 221/221, `rootd-selftest.py` 36/36, all 12 desktop tests, scale/watch/network/Bluetooth/store/agent/packaging/llama.cpp harnesses PASS |
| 8 | Device verification | PASS | Verified on flagship Snapdragon tablet and foldable hardware across Home, standalone Linux windows + Foot auto-IME, Dock Terminal gestures + `sudo`, Steam games + Native runtime (`OMDROID_NATIVE_OK`), Omarchy 4.6.3 desktop, and sharp square Home/Android icon rendering |
| 9 | Leak gate | PASS | Verified no local user paths, private IPs, device serials, or private keys/credentials in diff |

## Assets

| Asset | Bytes | sha256 |
|---|---|---|
| `omdroid-1.0.0.apk` | 1,231,033,179 | `96d95edf24a58596ab288097c3ccd1ffada793b909f5497f44a68917ec2b61d4` |

### Bundled images inside `omdroid-1.0.0.apk`

| Asset | Bytes | sha256 |
|---|---|---|
| `rootfs.bin` | 993,005,961 | `ad64510a5662439fb64755263b6dfdcc77fd55fdb21ad3577218d59c4e444131` |
| `guest-update.bin` | 74,476,271 | `055f188f85fa6a18bfade4abc7fddae6cdd0e1fb1c9b61dee84baa59e1192e44` |
| `bootstrap.bin` | 71,844,011 | `0aaedff7fd74f76bb0352f8f2e4f5c354531fa809eb20cd702c30610a0064fcb` |
| `desktop.bin` | 24,971,349 | `93229ef7688155a394cdeeab3cc6ee1d505b1e1825708cfe87cd16b4f8f72669` |

## Upgrade note

`v1.0.0` moves from the alpha debug keystore to a dedicated 4096-bit RSA release signing key (`94:02:10:DA:A5:99:88:34:04:A4:BF:20:52:76:7D:3D:B5:8B:0B:CE:7F:94:86:0E:32:3B:07:3D:8E:04:DB:62`). Upgrading from `0.0.x-alpha` requires backing up external files and reinstalling once; `1.0.x+` releases update in place.

## Highlights since 0.0.39-alpha

- **Unified Omdroid Home launcher as default (`#182` + `feat/v1-solidification`):**
  - Promoted the mixed Android + Linux Home launcher (borderless frosted-glass sheets, numbered pages, dock, widgets, instant search, live System Wallpaper blur / custom photo wallpaper, and layout backup) to the default `com.phoshdroid.app` build alongside the Omarchy 4.6.3 desktop.
  - Rendered all Home, Android, icon-pack, folder, dock, search, drag-preview, and widget-picker icons as sharp 90° squares, bypassing OEM adaptive masks and framing non-full-bleed icons in frosted glass.
  - Unified the four-app icon suite (**Omdroid**, **Desktop**, **Games**, **Agent**) and README for flagship hardware tiers.
- **Standalone Wayland Linux windows:**
  - Private Wayland windows via the in-process Wayland server and `libwlbridge.so` on Android GLES 3 across all GPU vendors, including standalone App Store, Foot/Neovim auto-IME, and cold standalone PulseAudio acquisition for media windows (`mpv`, `Omacut`, `Omaview`).
- **Touch-first Dock Terminal:**
  - Shared PTY relay with 4-way stepped arrow-key swipes, double-tap `Tab`, two-finger scroll/Esc/pinch font zoom, thumb-zone extra-keys bar with sticky modifiers and thumb trackpad, and live 24-theme Omarchy Day/Night sync.
- **Steam PC gaming & Native game runtime:**
  - Private 720p/540p Steam game windows with Apex SR 2 spatial upscaling, opt-in ARM64 seccomp-BPF native game runtime (`libomdroid-native.so`), generalized Windows Steam launch & one-tap GE-Proton ARM64 setup, persistent VKD3D shader cache, and Android-to-Steam/Wine controller bridging with `<60 ms` first-tap preservation.
- **Omarchy 4.6.3 desktop, docking & hardware support:**
  - Rebased desktop payload to Omarchy `4.6.3` with 24-theme Home↔Desktop live sync and dock/DeX auto-relocation fixes.
  - Widened hardware capability detection (`DeviceHardware`, `GpuBackendGuard`, `PageSizeGuard`, `RamGate`), live **Device & hardware** tier summary in Home settings, non-Adreno TensorFold guard, and automatic software fallback when KGSL is absent.
- **Dedicated release signing:**
  - Wired shared property/env release signing across `:app` and `:games` with strict fail-fast validation (`-POMDROID_REQUIRE_RELEASE_SIGNING=true`) and clean debug fallback for CI and local contributor builds.
