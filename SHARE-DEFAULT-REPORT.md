# Brief F — Shared Storage On by Default & Installer Grant

Branch: `feat/share-on-by-default` (cut from `afc7338` / `v0.0.24-alpha`).

## What changed

### 1. Default shared-storage mode changed to `on`

- **`app/src/main/kotlin/com/phoshdroid/app/storage/ShareRule.kt`**: `ShareRule.normalise(stored)` now keeps explicit `"auto"` and `"off"` unchanged and returns `"on"` for `null`, `"on"`, or any unknown value.
  - `ShareRule.resolve(mode, allFilesGranted)`:
    - `"on"` (and absent / unknown) -> `true` (binds `/sdcard` even when `allFilesGranted == false`, keeping the honest partial view).
    - `"off"` -> `false`.
    - `"auto"` -> `allFilesGranted`.
  - `ShareRule.modeFor(storedMode, legacy)`: folds the legacy `bind_sdcard` boolean only when `bind_sdcard_mode` is absent; an earlier build's stored `"auto"` stays `"auto"`, while an absent preference with no legacy key resolves to `"on"`.
- **`app/src/main/res/xml/omdroid_preferences.xml`** (note: `preferences.xml` was renamed to `omdroid_preferences.xml` in an earlier round): changed `bind_sdcard_mode` from `app:defaultValue="auto"` / `app:summary="@string/share_summary_auto_no_grant"` to `app:defaultValue="on"` / `app:summary="@string/share_summary_on_granted"`.
- **`app/src/main/res/values/strings.xml`**: put `Always` (`on`) first in `share_mode_entries` / `share_mode_values`, kept `Automatic (only with all-files access)` (`auto`) and `Off` (`off`) as explicit choices, kept `share_summary_on_granted`, `share_summary_on_no_grant`, and `share_summary_off`, and prefixed `share_summary_auto_no_grant` with `Auto:`.
- **`app/src/main/kotlin/com/phoshdroid/app/SettingsFragment.kt`**: added `onResume()` to refresh the `bind_sdcard_mode` summary when returning from Android's All Files Access settings page, keeping the manual switch intact for installs without the installer.
- **`app/src/main/kotlin/com/phoshdroid/app/settings/PhoshdroidPreferences.kt`** & **`app/src/main/kotlin/com/phoshdroid/app/proot/ProotService.kt`**: updated KDoc/comments for the `on` default; `ProotService` continues to log `share: mode=$shareMode all-files=$allFiles -> bind=$bindSdcard` truthfully for every combination, including `mode=on all-files=false -> bind=true`.
- **`docs/omarchy/launch-contract.md`** (section 10): documented the new `on` default, the honest partial view without the grant, preserved `auto`/`off` modes, and the installer's `MANAGE_EXTERNAL_STORAGE` app-op grant.

### 2. Installer grants `MANAGE_EXTERNAL_STORAGE` (`docs/omarchy/tools/install.sh`)

- Kept all existing grants (`POST_NOTIFICATIONS`, `WRITE_SECURE_SETTINGS`, `WRITE_SETTINGS`).
- Added the exact `appops` grant in `grants()`:
  ```bash
  manage_storage_err=$(adb -s "$T" shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow 2>&1) || manage_storage_rc=$?
  ```
- Read-back and verification:
  - Runs `sh_ appops get "$PKG" MANAGE_EXTERNAL_STORAGE` and joins non-empty lines with `; `.
  - Marks `manage_external_storage granted=1` only when output contains `MANAGE_EXTERNAL_STORAGE: allow` (delimited by EOL, `;`, or space — avoiding false matches on error text like `not allowed`) and does **not** report a blocking `Uid mode: MANAGE_EXTERNAL_STORAGE: ignore|deny|errored`.
  - Prints `manage_external_storage granted=<0|1> manage_external_storage_op=<status>` on the existing `GRANTS` line right after `write_settings=...`.
- Graceful failure handling:
  - Non-zero exit codes, stderr/stdout refusals (e.g. `SecurityException`, `Bad mode: allow`), silent OEM no-ops (`No operations.; Default mode: default`), or a blocking `Uid mode` never abort `grants()` or fail the install (`grants()` exits `0`).
  - When `granted=0`, `GRANTS` reports `refused (rc=...: <msg>; op=...)` or the read-back op state (`unavailable` if empty), followed by two `GRANTS:` lines explaining that `~/Phone` will show only part of Android storage and giving the manual Settings path (`Settings > Apps > Omdroid > Special access > All files access > Allow` or `Omdroid Settings > Storage`).

### 3. Host-to-guest reachability check (guest untouched)

- `rootfs/` was not modified.
- Traced host -> guest path:
  1. `ProotService.onStartCommand` reads `prefs.bindSdcardMode` (`"on"` by default), evaluates `bindSdcard = ShareRule.resolve(shareMode, allFiles)` (`true`), and passes `bindSdcard` to `ProotDistroManager.login(...)` and `startBroker()`.
  2. `ProotCommandBuilder.buildCommand(...)` adds `-b /sdcard:/home/omarchy/Phone` and `-b /sdcard:/sdcard` when `bindSdcard = true`.
  3. `ProotCommandBuilder.buildEnvironment(...)` exports `OMARCHY_SHARE=storage` when `bindSdcard = true`.
  4. Guest `start.sh` executes `/etc/phoshdroid/share/session-start.sh`, which on `OMARCHY_SHARE=storage` adds `file:///home/omarchy/Phone Omdroid Phone` to `~/.config/gtk-3.0/bookmarks`.
  5. Reverse direction (`OmdroidDocumentsProvider`, authority `com.phoshdroid.app.documents`) remains registered in `AndroidManifest.xml` to expose `/home/omarchy` to Android's Files app independently of `OMARCHY_SHARE`.

## Verification

### Unit tests, lint, and debug build

Executed under the brief's `GRADLE_USER_HOME` and `flock` after deleting any prior debug APK:

- `:app:test` — **BUILD SUCCESSFUL**
  - `testDebugUnitTest` (from `app/build/test-results/testDebugUnitTest/TEST-*.xml`): **37 suites, 321 tests, 0 failures, 0 errors, 1 skipped** (`AssetExtractorTest`: real-image test skipped when `OMDROID_IMAGE` is unset).
  - `testReleaseUnitTest` (from `app/build/test-results/testReleaseUnitTest/TEST-*.xml`): **37 suites, 321 tests, 0 failures, 0 errors, 1 skipped**.
  - `ShareRuleTest`: **5/5 passed** (absent/unknown -> `on`, `on` without grant -> `true`, stored `auto` -> `auto` following grant, explicit `off` -> `false`, legacy boolean fold & tri-state precedence).
  - `ProotCommandBuilderTest`: **11/11 passed** (including 2 new tests verifying `OMARCHY_SHARE=storage` and `/sdcard` binds when `bindSdcard=true`, and their absence when `bindSdcard=false`).
- `:app:lintDebug` — **0 errors**, 38 pre-existing warnings (`app/build/reports/lint-results-debug.xml`; 0 new warnings in modified lines).
- `:app:assembleDebug` — **BUILD SUCCESSFUL**, produced `app/build/outputs/apk/debug/app-debug.apk` (33M; gitignored `rootfs.bin`/`bootstrap.bin` assets are not present in this worktree).

### Shell verification

- `bash -n docs/omarchy/tools/install.sh` — **PASS** (exit 0).
- `shellcheck` — not installed on this host.
- Mock-`adb` subshell harness exercised `grants()` across 6 scenarios (success `allow`, exit-255 `SecurityException`, exit-0 `Error: Bad mode: allow`, silent OEM `No operations. / Default mode: default`, blocking `Uid mode: ignore` alongside package `allow`, and already-allowed `Uid mode: allow` with refused `appops set`): every case printed the expected `GRANTS` output and returned exit `0`.

## Commits

- `76b92f5` — `feat(launcher): default shared storage mode to on`
- `177d101` — `build: grant MANAGE_EXTERNAL_STORAGE app-op in install.sh`
- *(next commit)* — `docs: add Brief F shared-storage default report`

## Not verified without a device

- Running `docs/omarchy/tools/install.sh` against a live Android device to confirm `adb shell appops set com.phoshdroid.app MANAGE_EXTERNAL_STORAGE allow` succeeds on target ROMs and flips `Environment.isExternalStorageManager()` to `true` from the fresh-install `No operations / Default mode: default` state. Note from `docs/omarchy/r11-shared-drive.md`: if a user previously denied All Files Access in Android Settings (leaving `Uid mode: MANAGE_EXTERNAL_STORAGE: ignore`), package-only `appops set` does not override uid mode (`appops set --uid` would be needed); `grants()` detects that `Uid mode` state and reports `granted=0` with the manual fallback instead of reporting a false positive.
- On-device fresh-install cold start confirming logcat `share: mode=on all-files=true -> bind=true` (and `mode=on all-files=false -> bind=true` without grant), full vs partial `~/Phone` contents, Nautilus `Omdroid Phone` bookmark in `~/.config/gtk-3.0/bookmarks`, Settings `onResume()` summary refresh after granting in system Settings, and Android Files app access via `OmdroidDocumentsProvider`.
