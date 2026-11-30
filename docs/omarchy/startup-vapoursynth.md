# Upgrade VapourSynth to the mainline package

The pinned Android base has VapourSynth `77-2`. Its profile launches Python with `vapoursynth get-vsscript` whenever a login shell initializes. The native Omarchy host has `81-1`, whose official package already exports a literal library path. Both original profile files match their package-recorded SHA-256. Updating `/usr/share/omarchy` alone leaves this older package hook in `/etc/profile.d` untouched.

Omdroid now bundles the unmodified **Arch Linux ARM VapourSynth 81-1 package and signature**, and upgrades through pacman. This adopts the official implementation without rewriting the profile or removing multimedia functionality. The installed glibc, libgcc, libstdc++, zimg and Python satisfy its dependencies; the tested transaction upgraded only VapourSynth.

## Delivery

The signed 1.6 MiB archive lives under `rootfs/overlay/etc/phoshdroid/packages/`, with provenance and SHA-256 in its README. Both the image packager and APK overlay include that directory. The startup helper checks the package database before the first session login shell, verifies the bundled archive checksum, and invokes the existing fake-root broker to run pacman. Pacman verifies the signature and maintains package ownership, dependencies and installed-version records.

Fresh and existing guests apply this once on their first session after the update; **that first session includes the package transaction**. It requires no network download. Subsequent starts find the target pacman record and skip all subprocesses inside the helper. A removed package or a newer installed version is respected. The broker wait is bounded to five seconds when an upgrade is needed. Upgrade failures are logged, the session proceeds, and the next start can retry. The helper's optional root prefix is used to exercise the real transaction in an isolated guest fixture.

## Functional validation

- The downloaded archive's signature verifies against the pinned base image's pacman public keyring: Arch Linux ARM Build System key `68B3537F39A313B3E574D06777193F152BDBE6A6`.
- The tablet upgraded `77-2 → 81-1` through pacman, with **no other packages upgraded**. Its profile is now the exact upstream literal-path file.
- `vspipe --version` reports R81/API R4.3. Explicit Python import, VSScript library loading and filtering succeed; a one-frame 16×16 YUV420P8 script renders 384 bytes. Existing mpv and FFmpeg start successfully.
- FFmpeg's direct VapourSynth demuxer has a **pre-existing library-path limitation**, reproduced with isolated original R77 files and with R81. FFmpeg opens `libvapoursynth-script.so` rather than using `VSSCRIPT_PATH`; the VSScript configuration lookup uses the loaded path without resolving this symlink. Process-local preloading of the canonical library path makes both versions render successfully, and also works through mpv's FFmpeg demuxer. This diagnostic is not installed as a global workaround. The existing mpv binary does not compile in its native VapourSynth filter. These consumer limitations remain unchanged by the upgrade.
- The exact installer upgrades a separate copy of the old package database and files through real pacman, and subsequent invocation takes the installed-version fast path. The live package remains R81 throughout that fixture test.
- Six host tests cover the pinned payload/profile, real script control flow, repeated-start fast path, removal/newer-version preservation, corrupt payload refusal, failed-install retry and bounded broker absence.
- Required `:app:lintDebug`, `:app:test`, and `:app:syncGuestOverlay` pass: 682 JVM test executions, zero failures/errors, two skipped. The generated APK overlay includes byte-identical package, signature, helper and startup call.

## Startup evidence and limits

Samsung SM-X800, Android 16, Qt 6.11.2, Quickshell 0.3.1, combined PR 53–56 shell candidate. The display is woken and asserted Awake before each launch. Two R81 groups each have one excluded warmup followed by two measurements. Activity-to-cover-hidden results are **7.984, 8.257, 7.942 and 8.179 seconds**, median **8.082 seconds**. Last configured-widget readiness has a median of **6.082 seconds**; all four launches create 14 configured widgets and 11 services, with all widgets ready before reveal.

A separate official-Perfetto scheduler capture records **zero VapourSynth path-discovery processes**, versus two processes / **476.844 ms CPU** in the earlier R77 control capture. The R81 trace lasts 8.111 seconds from Activity to reveal and reports no positive error/data-loss statistics. CPU is clipped to the startup window using `SPAN_JOIN` and process identity uses `upid`.

There is **no demonstrated startup wall-time improvement**. Earlier R77 control medians were 7.506 seconds; R77 with a profile-only backport had 7.634 seconds and opposite-signed paired differences. The R81 launches were collected afterward, not in a fresh counterbalanced package comparison, so the apparent 576 ms difference from the earlier control cannot be attributed to the package alone. Eliminated probe CPU is not equivalent to reveal-time savings. Wallpaper readiness remains a separate investigation.

No rebuilt APK was installed during these measurements: they exercise the official installed package on the same combined shell candidate. The one-time installer was tested separately, so package-transaction time and the new startup helper invocation are excluded from the launch figures. An integrated APK first-start test remains for the next combined build.

Temporary shell instrumentation is restored: all 319 shell files match their backups. Of 634 configuration files, 633 are unchanged; R81's explicit-use validation adds a numeric cache field to `~/.config/vapoursynth/vapoursynth.toml` while preserving its existing Python/library paths. User autostarts are unchanged. The official R81 package and stock profile remain installed.

Raw logs, backups, trace, rerunnable SQL and `perfetto_analysis_report.md` are retained locally under `omdroid-shell-profile/vapoursynth-upgrade/`. The earlier profile-only experiment remains in `vapoursynth-startup-fix/` as historical evidence, superseded by this package update.
