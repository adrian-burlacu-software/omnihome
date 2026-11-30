# Avoid eager VapourSynth imports at login

The bundled Arch ARM profile hook runs `vapoursynth get-vsscript` whenever a login shell starts. This imports Python and VapourSynth just to print the VSScript library path. In the startup scheduler audit, two such children consumed about 492 ms of CPU before the desktop cover disappeared; this was CPU time, not a measured wall-time saving.

The device has VapourSynth `77-2`. The native Omarchy host checked alongside it has `81-1`, whose package profile already exports a literal library path without running Python. Both original profile files match their package-recorded SHA-256. This change backports that no-probe behavior to the pinned Android image; it does not upgrade VapourSynth. Updating the Omarchy desktop source alone does not update package-owned files in `/etc/profile.d`, which explains why the newer desktop still incurs the older hook's cost on Omdroid.

Omdroid now migrates the exact stock hook to a shell-only default for `VSSCRIPT_PATH`, using the existing `/usr/lib/libvapoursynth-script.so` link. The link resolves to the same library reported by the CLI on the tested image. This exports a path without importing Python or loading VapourSynth. Applications initialize it when they actually use it.

The migration preserves an already supplied nonempty `VSSCRIPT_PATH`, the profile's file mode, custom profile contents, user-managed profile symlinks, and newer package hooks. It skips missing profiles or missing library links. The replacement is atomic and repeat runs leave it untouched. A package reinstall that restores the known old hook is handled at the next session start.

The same helper runs during image packaging and before the first guest session login shell. It ships through the existing `bin/**` APK overlay rule, so an update reaches an existing guest without replacing its user configuration. Internal and user commands retain their existing login-shell behavior.

## Validation

- Host tests cover migration, no CLI invocation from Bash or POSIX sh, custom environment preservation, file mode, idempotence, custom/new package profiles, symlink profiles, and missing files.
- On the tablet, the package-owned stable link and `vapoursynth get-vsscript` resolve to the same library. After migration, `vspipe --version` succeeds and a one-frame 16×16 YUV420P8 script renders 384 bytes successfully. Explicitly loading the exported path with `ctypes.CDLL` succeeds and exposes `getVSScriptAPI`.
- Required `:app:lintDebug` and `:app:test` gates pass: 682 tests, zero failures/errors, two skipped.
- The generated APK overlay contains the migration helper and the startup call.

## Device timing

The comparison uses the same Samsung SM-X800 tablet, Qt 6.11.2 / Quickshell 0.3.1 and combined PR 53–56 shell candidate, changing only the profile hook. Timing logs remain enabled in both variants. The startup migration entry point is validated separately; no rebuilt APK was installed for the profile-only timing comparison, so the extra migration helper invocation is not included in these timings.

An initial timing batch was discarded after `dumpsys power` showed `mWakefulness=Dozing`. Subsequent measurements wake the display and assert `mWakefulness=Awake` before every launch. Each group has one excluded warmup followed by two measured launches; order is control, candidate, candidate, control.

| Activity to cover hidden | Stock hook | No-probe hook |
| --- | ---: | ---: |
| First pair, median | 7.506 s | 7.248 s |
| Reverse-order pair, median | 7.539 s | 7.872 s |
| All four measured launches, median | 7.506 s | 7.634 s |
| Last configured widget ready, median | 6.083 s | 5.837 s |

There is **no demonstrated wall-time improvement**: the two pair differences have opposite signs, and the pooled candidate median is 129 ms slower. All measured launches created 14 configured widgets and 11 services, with the last widget ready before cover removal. One candidate run lacks the intermediate host `session-started` log line; its Activity anchor and cover-hidden endpoint are present, so it remains in the end-to-end comparison without a fabricated intermediate phase.

A separate scheduler capture per variant confirms two Python path-discovery processes consuming **476.844 ms CPU** in the control and **zero** in the candidate. Neither trace reports positive error/data-loss statistics. The traced launches themselves were 7.515 s and 8.072 s; 506 ms of their 557 ms difference lies between the size-probe exit callback and wallpaper readiness. This identifies where the variation occurred, not its cause. Reduced probe CPU must not be presented as an equivalent reveal-time saving or a demonstrated reduction in total application CPU.

The raw logs, traces, rerunnable SQL, package provenance and full report are retained in the local `omdroid-shell-profile/vapoursynth-startup-fix/` directory. Temporary shell instrumentation is restored after validation; only the migrated VapourSynth profile is retained on the tablet. Package upgrades that replace the hook with a newer implementation are left untouched by the migration.
