# R20 durability, storage and agent UX

`r20/integration` at `561e3d9`, merged from seven streams. Each landed through its own PR into
the round branch; this file records what shipped, what was measured on the device, and what is
still unproven.

Evidence labels: **measured** (command and its output), **read** (file:line), **estimated**
(basis given), **PENDING** (no device or run yet).

## Streams

| PR | Branch | What it does | Merged as |
|---|---|---|---|
| #157 | `r20/durability-engine` | Keeps the proxy alive across engine crashes; atomic `engine.status`; bounded backoff; crash cap; `engine.restart`; `SIGTERM`→`SIGKILL`; engine release on critical trim / `onLowMemory`, gated on an AI session and a 2-minute cooldown | `1bf1e86`…`d5e38d1` |
| #158 | `r20/durability-storage` | `filesDir/models/agent` and `filesDir/agent-state` bound into headless sessions only; rootfs clone excludes both (`−21.79 GiB` for Qwen4, `−28.99 GiB` for all three catalogue models); proxy fsyncs the parent dir, prunes `.tmp-*`, quarantines corrupt JSON | `0b29cc8`…`40badd0` |
| #159 | `r20/durability-standalone` | Per-variant runtime requirement (`tensorfold` = `cohort=none`, desktop unchanged); data-preserving recovery that moves an incompatible agent rootfs aside instead of dead-ending; `ModelDownloadService.onTimeout`; headless skips `HostRuntimeUpdate`; broker token; three Gradle asset gates | `0e28b3a`…`450d7d4` |
| #160 | `r20/durability-storage` | Runs the models migration at start-up (atomic rename + marker), points downloads/deletes/staging at the external dir under `AgentModelsLock.withWritable`, restores the read-only lock in `finally` | `682d0af`…`424964c` |
| #155 | `fix/mobile-launch` | Apps launch without systemd (`gtk-launch`/`uwsm-app` handling), one app grid in mobile mode, Chromium on Ozone/Wayland + SwiftShader when the guest has no X server | `92066f0` |
| #156 | `feat/agent-dark-mode` | Agent panel resolves one appearance (stored choice, else the phone) and feeds both `AppCompatDelegate.localNightMode` and the palette; web chat follows the same signal | `badb203` |
| #154 | `feat/streaming-speech` | Speaks the answer while it streams, from the first ~12 words; thinking and tool output stay silent | `561e3d9` (merge, bundle rebuilt) |

## Integration fixes (defects only the merged tree could show)

1. **`/api/status` contract.** The engine branch asserted `503` on a crash; the storage branch
   answers `200` with `{state: crashed, recoverable: true, exit_code, reason}` so the chat stays
   usable and the next message relaunches. Reconciled to `200`; only an unrecoverable crash-limit
   stop answers `503` (`OmdroidAiSupervisorTest`).
2. **Two owners of "where are the models".** `migrateModelsOnce` was not wired when #158 merged,
   so the bind and the listing both resolved an empty external tree while 21.79 GiB sat in the
   rootfs. One rule now governs both — `AgentStorageLayout.modelsAreExternalized()`: the external
   tree wins once the marker exists or weights are in it; until then the bind is withheld and the
   listing follows `~/models`. Covered in both directions.
3. **Appearance guard.** `TensorFoldBrandingTest` forbade reading the system night bit by name
   (right when paper was pinned). Replaced with the invariant that prevents the same bug now:
   the stored choice plus the system bit resolve exactly once, and both AppCompat and the palette
   consume that value.
4. **`resolveTheme` vs the boot script.** The page's first paint followed the phone when nothing
   was stored, while `resolveTheme()` fell back to paper — a dark-system user got night, then a
   light repaint. `resolveTheme` now follows the phone for `auto`/unset/unknown (`theme.ts`).

## Gates

| Gate | Result |
|---|---|
| `:app:testTensorfoldDebugUnitTest` / `:app:testOmdroidDebugUnitTest` on the merged tree | **774 / 774**, 0 failures, 2 skipped each |
| `:app:lintTensorfoldDebug` / `:app:lintOmdroidDebug` | PASS |
| `verifyBootstrapAssets`, `verifyTensorfoldRuntimeAssets`, `verifyOmdroidRuntimeAssets` | PASS; the bootstrap gate was proven by **positive control** — a real `bootstrap.bin` beside the stale manifest fails with both sides named, and the archive gate confirms `usr/bin/bash`, `usr/bin/python3` and no leaked desktop cohort in `rootfs-agent.bin` |
| Web harness `npm run verify` | **56 PASS / 0 FAIL** (streaming speech, theme, composer, exports) |
| Web harness `npm run verify:screens` | PASS, paper and night screens |
| `py_compile` on the four guest Python files, `bash -n` on `omdroid-ai.sh` and `start.sh` | PASS |

## Device evidence (SM-F976B, `com.phoshdroid.tensorfold` 0.1.16-alpha / versionCode 45)

**measured**, all after installing the APK built from this tree:

- The app opens to its panel with no error: the runtime-cohort and host-prefix failures that
  opened the round are gone.
- The models migration executed: `files/models/agent/Qwen4-35B-A3B-UD-IQ2_XXS-GGUF` present,
  `files/models/.agent-models-migrated` written, the rootfs `~/models` emptied, and both
  directories locked `dr-xr-xr-x`. Free space did not change (rename, not copy) — done with
  2.73 GiB free.
- The panel lists the model as installed (`21.79 GiB on disk`) and the agent is `STOPPED`, as
  designed (nothing auto-loads a 4.5–7 GB model after the OS reaps the app).
- The APK carries the merged web bundle (`assets/guest-overlay/etc/phoshdroid/ai/web/assets/index-BiIzOX2_.js`),
  and the dex contains both `AppearancePreferences` and `ensureModelsMigrated`.
- Dark mode follows the phone: the panel painted charcoal at 23:52 (dark system) and paper at
  07:22 (light system) on the same build.

## Unverified / PENDING

- Engine start under the new supervisor on the device (crash recovery, `engine.want`, backoff cap)
  — unit-tested against the real proxy on the host, not exercised on the phone.
- Android 17 `onTrimMemory`/`onLowMemory` delivery to the foreground service, and the
  `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` promotion.
- Six-hour `dataSync` `onTimeout` callback with a live download.
- Token-carrying `sudo` end to end: the broker, proxy and `omdroid_root.py` agree on
  `omdroid-root.token` and the request field `token`, but no live `root: true` call has been made.
- The guest's `/etc/phoshdroid` overlay updates on **session start**, not on app launch: the guest
  still pointed at the previous web bundle until the next Start.

## Limitations to carry into the tool work

- **The broker token is reachable by the guest shell.** The token file sits in the guest runtime
  dir at `0600`, owned by the same uid the guest runs as, so a determined command can read it and
  present it. It stops blind socket abuse (the realistic prompt-injection shape), not a hostile
  script. The fix is to hand the broker an inherited file descriptor instead of a path.
- **"Read-only" models are DAC, not a mount.** Termux PRoot v5.1.107.102 parses only `-b host:guest`
  (no `:ro`), so the guarantee is `0555`/`0444` enforced by the kernel for the unprivileged app
  uid. It protects weights from updates, resets and accidents, not from a same-uid `chmod u+w`.
- **Download headroom** is checked at 256 MiB while a model needs gigabytes; with 2.73 GiB free no
  further model can be installed today.
- **No UI for the explicit appearance choice.** The stored preference exists
  (`AppearancePreferences`) and overrides the system, but nothing writes it yet; in practice the
  panel follows the phone.
- **The tool additions are not implemented.** `read_file`/`search_files`, `web_fetch` and
  `android_action` exist only as the cited design in `~/.hermes/cache/scratch/omdroid-agent-tools/REPORT.md`.

## Packaging note

`app/src/main/assets/host-prefix.properties` is generated beside `bootstrap.bin` by
`rootfs/build-bootstrap.sh` (a pinned PRoot source build; it needs `ANDROID_NDK_HOME` or
`--ndk`). The committed manifest is the canonical one; the 71.8 MB `bootstrap.bin` in the local
build tree is a legacy artefact kept only so the installed APK and the manifest agree. Do not
hand-edit either — regenerate the pair together, which the new asset gate enforces.

## Rollback

Nothing in this round deletes user data: models migrate by atomic rename with rollback, chat and
UI state migrate once behind a marker, and the rootfs clone excludes (rather than removes) both
trees. An incompatible agent runtime now moves the old rootfs aside to `<name>-backup-<stamp>`.
