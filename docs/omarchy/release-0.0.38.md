# Release 0.0.38-alpha (Omdroid Desktop)

Desktop catch-up release carrying Omarchy 4.6.0, the signed `omdroid-graphics-runtime` `20261216-1` cohort (rebuilt from pinned sources and published as [`graphics-runtime-20261216-1`](https://github.com/zweck/omdroid/releases/tag/graphics-runtime-20261216-1) to resolve #129), staged guest migration, signed overlay OTA, low-spec desktop tuning, live guest DNS/timezone sync, Android-backed mobile quick settings, desktop-update space precheck & diagnostics, real-hardware 0.0.37 migration & mobile launcher fixes, and the restored green Android-head-in-Omarchy-square desktop launcher icon.

Branch `release/0.0.38`, cut from `origin/main` = `8f331b7` (after PR #173).

## Status table

| # | Item | Status | Proof |
|---|------|--------|-------|
| 1 | Version bump: desktop 37 → 38 | PASS | `app/build.gradle.kts`: `versionCode = 38`, `versionName = "0.0.38-alpha"` |
| 2 | Signed graphics runtime published (`#129`) | PASS | Release [`graphics-runtime-20261216-1`](https://github.com/zweck/omdroid/releases/tag/graphics-runtime-20261216-1), fingerprint `0A207E92949308CEDC89CF3D05531843B49A734E`, 12/15 ELFs byte-identical to `20261202-2`, 55 ABI dependency constraints |
| 3 | `./rootfs/package-omarchy-rootfs.sh` | PASS | 656 registered packages, `omdroid-graphics-runtime-20261216-1` (936 files / 0 altered), `rootfs.bin` 992,210,702 B, `guest-update.bin` 74,476,271 B, `desktop.bin` 24,930,217 B |
| 4 | `:app:assembleOmdroidDebug` | PASS | `BUILD SUCCESSFUL in 42s`; `aapt2` `versionCode='38' versionName='0.0.38-alpha'`; `omdroid-0.0.38-alpha.apk` 1,253,182,858 B |
| 4b | `verifyBootstrapAssets`, `verifyOmdroidAssets`, `verifyOmdroidRuntimeAssets` | PASS | All three Gradle asset gates passed against `rootfs.bin`, `bootstrap.bin`, `desktop.bin`, `guest-update.bin`, and `guest-runtime.properties` |
| 5 | `./gradlew :app:lintDebug` | PASS | `BUILD SUCCESSFUL` |
| 6 | `./gradlew :app:test` | PASS | `BUILD SUCCESSFUL` across `omdroid` and `tensorfold` debug unit tests |
| 7 | Guest harnesses & ELF pins | PASS | `run-guest-tests.sh` 19/19 PASS; `test_guest_update_plan.py` 19/19 OK; `check-elf-pins.py` 16/16 PASS |
| 8 | Device verification (0.0.37 → 4.6.0 migration & app launch) | PASS | Verified on real Android hardware: staged 376-package signed migration completed and confirmed (`phase=confirmed`), Omarchy 4.6.0 desktop booted, and apps launched via `omamobile-launch` |
| 9 | Leak gate | PASS | Verified no local user paths, private IPs, device serials, or private keys in diff |

## Assets

| Asset | Bytes | sha256 |
|---|---|---|
| `omdroid-0.0.38-alpha.apk` | 1,253,182,858 | `e780501bf4b7178c9ca3128937dd2d3e6f655e674293bdb7604a8d9ae31b1245` |

### Bundled images inside `omdroid-0.0.38-alpha.apk`

| Asset | Bytes | sha256 |
|---|---|---|
| `rootfs.bin` | 992,210,702 | `e5dd33388f25773e0e5fda368b16f37a649df612cbd4f519e42eb1a7da4a5b5b` |
| `guest-update.bin` | 74,476,271 | `055f188f85fa6a18bfade4abc7fddae6cdd0e1fb1c9b61dee84baa59e1192e44` |
| `bootstrap.bin` | 71,844,011 | `0aaedff7fd74f76bb0352f8f2e4f5c354531fa809eb20cd702c30610a0064fcb` |
| `desktop.bin` | 24,930,217 | `a85e4cb9378815ffde0acf3ae2f33410d605be7a28b84915d802317e9edf1b6a` |

## Highlights since 0.0.37-alpha

- **Omarchy 4.6.0 & signed `20261216-1` graphics cohort**: Hyprland 0.57.2, aquamarine 0.16.0, Android Mesa 27 (KGSL/freedreno + zink + virgl + llvmpipe), titlebars 0.7.2, and text-focus-cursor, with published signed graphics release inputs so clean local builds work out of the box (#129).
- **Safe staged guest migration**: Upgrades existing 0.0.37 guests on a verified clone without overwriting user data, including automatic repair of pre-#71 duplicate local pacman entries (`vapoursynth`), retirement of unowned `quickshell-check.hook`, and copyable migration `transaction.log` diagnostics.
- **Mobile UX & quick settings**: Live volume slider, torch toggle, soft-keyboard trigger, and Wi-Fi SSID in mobile quick settings (#172); fixed `omamobile-launch` PATH lookup so all apps launch cleanly under Omarchy 4.6.0.
- **Reliability & performance**: Live guest DNS and timezone sync across Wi-Fi/cellular/VPN/zone changes (#171), desktop-update free-space precheck and actionable errors (#170, #105), low-spec device tuning (#167), skipped redundant startup cover (#83), signed guest-script overlay OTA (#166), and committed ELF hash-pin enforcement (#169).
- **Desktop launcher icon**: Restored Concept A (Android head inside the Omarchy square) in Android green (`#3DDC84` on `#1A1B26`).
