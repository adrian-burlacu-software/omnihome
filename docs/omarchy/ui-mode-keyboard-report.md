# UI mode follows the keyboard, not the dock

Branch `feat/ui-mode-keyboard`, cut from `origin/main`. Kotlin, tests, settings, contract section 8
and this report only: no push, no PR, no version bump, no device.

## The problem

The host decided the guest UI mode with `DockStatus.desk` = "docked (any external display) OR
keyboard + pointer". On a Galaxy Z Fold the cover/inner swap looks like an external display, so
folding the phone closed wrote `desktop` into `~/.config/omdroid/ui` and the cover screen rendered
the desktop shell.

## The rule as implemented

```
desktop = physicalAlphabeticKeyboardAttached && builtinPanelDiagonalInches >= thresholdInches
```

- `physicalAlphabeticKeyboardAttached` is the existing `InputPresence.keyboard` rule: a
  non-virtual device with `SOURCE_KEYBOARD` and `KEYBOARD_TYPE_ALPHABETIC`. A tablet keyboard case
  counts (Android reports it built-in); the on-screen IME and gpio-keys do not.
- `builtinPanelDiagonalInches` is measured from the default display's real pixels and **its own**
  `xdpi`/`ydpi`. If either physical density is unusable (zero, `1.0`, a wild value outside
  50-1200 dpi), the logical `densityDpi` is used for both axes. If that is unusable too, the size
  is unknown and the mode is `mobile`.
- `thresholdInches` is the new setting, default **6.5"**, choices 6.0/6.5/7.0/7.5/8.0. A stored
  value outside 4.0-12.0 is treated as the default.
- The user's `ui-pin` (`auto`/`mobile`/`desktop`) still wins over everything: while it names a
  mode the host writes nothing and the guest applies the pin itself.
- The file is not rewritten when it already holds the rule's answer.

`DockState.decide` is unchanged in its dock role (external display selection, presentation/public
ordering, `launchDisplayId` for where the X activity launches). `DockStatus.desk` and
`DockState.desk` were deleted so nothing can mistake the old rule for the UI decision.

## Decision table (pin `auto`)

| Keyboard | Built-in diagonal | Threshold | `ui` written |
|---|---|---|---|
| yes | 7.8" (Fold inner) | 6.5" | `desktop` |
| yes | 6.3" (Fold cover) | 6.5" | `mobile` |
| yes | exactly 6.5" | 6.5" | `desktop` (`>=`) |
| no | 7.8" | 6.5" | `mobile` |
| yes | unknown (bad/absent dpi) | any | `mobile` |
| any | any | any | pin of `mobile`/`desktop`: nothing written |

A docked monitor with no keyboard is now `mobile` — this is the behaviour change the owner asked
for. A monitor does not change the panel measurement: the built-in display is still the one
measured.

## Where each piece lives

| Piece | Location |
|---|---|
| The rule (`desktop`, `mode`, `target`, threshold and log formatting) | `app/src/main/kotlin/com/phoshdroid/app/launch/UiModePolicy.kt:38` (`desktop`), `:56` (`target`), `:69`/`:75` (threshold), `:86` (`formatInches`) |
| Diagonal measurement (own dpi, densityDpi fallback, unknown) | `app/src/main/kotlin/com/phoshdroid/app/launch/DockState.kt:118` (`DockState.diagonalInches`), `:78` (`DockStatus.builtinDiagonalInches`) |
| `xdpi`/`ydpi` read from `DisplayMetrics` | `app/src/main/kotlin/com/phoshdroid/app/launch/DockStatusReader.kt:75` |
| File I/O (`apply(keyboard, diagonal, threshold)`, `writePin`) | `app/src/main/kotlin/com/phoshdroid/app/launch/UiMode.kt:83`, `:110` |
| Live monitor decision + log line | `app/src/main/kotlin/com/phoshdroid/app/DockMonitor.kt:171` (`applyUiMode`), `:200` (log), `:289`/`:297` (signature incl. built-in panel) |
| Session-start decision + log line | `app/src/main/kotlin/com/phoshdroid/app/LauncherActivity.kt:804` |
| Threshold preference (`ui_mode_threshold`) | `app/src/main/res/xml/omdroid_preferences.xml:22`; getter `app/src/main/kotlin/com/phoshdroid/app/settings/PhoshdroidPreferences.kt:114` |
| Pin control (`ui_pin`, writes the guest file) | `app/src/main/res/xml/omdroid_preferences.xml:14`; `app/src/main/kotlin/com/phoshdroid/app/SettingsFragment.kt:55` (`bindUiModePin`), `:89` (refresh) |
| Host/guest contract | `docs/omarchy/launch-contract.md` section 8 |

The pin preference is deliberately **not** persisted in SharedPreferences: it writes
`<rootfs>/home/omarchy/.config/omdroid/ui-pin` through `UiModeFile.writePin`, so the file the
guest applies and the value the settings screen shows are the same answer. The screen re-reads the
file on resume, so a pin hand-edited inside Omarchy shows up there. Before the first extraction
there is no rootfs to write, and the change is refused with a toast rather than stored where
nothing reads it.

## Log lines

Both lines now carry the measurement, one decimal (`?` when unknown):

```
dock: ui mobile kept (unchanged) kb=1 in=6.3 thr=6.5 mouse=0
launch: ui desktop written (desktop) kb=1 in=7.8 thr=6.5 mouse=0
```

`kb=` is the physical alphabetic keyboard, `in=` the built-in panel diagonal, `thr=` the setting
the rule used. The built-in panel's shape is part of `DockMonitor`'s change signature, so a
fold/unfold re-evaluates the mode even when Android reports no external display.

## Tests (JUnit 5, backtick names)

`./gradlew :app:test` — **2024 tests, 0 failed, 8 skipped** (skips are pre-existing). The three
touched suites:

- `com.phoshdroid.app.launch.UiModePolicyTest` — **18/18 PASS**: `the fold cover with a keyboard
  stays mobile`, `the fold inner panel with a keyboard is desktop`, `the fold inner panel without a
  keyboard stays mobile`, `an external monitor without a keyboard stays mobile`, `an unknown
  diagonal keeps mobile`, `a diagonal exactly at the threshold is desktop`, `a higher threshold
  turns the same panel back to mobile`, `a pin of mobile wins over a keyboard on the inner panel`,
  `a pin of desktop wins over no keyboard on the cover`, `a file already holding the target is not
  rewritten`, `an auto pin and an unknown file writes the rule's answer`, `the threshold defaults
  when unset or nonsense`, `inches are logged with one decimal or a question mark`, `a panel is
  measured from its own xdpi and ydpi`, `zero or nonsense physical dpi falls back to densityDpi`,
  `an unusable density leaves the size unknown`, `no display or a zero dimension leaves the size
  unknown`, `the fold cover and inner panels measure on opposite sides of the default`.
- `com.phoshdroid.app.launch.UiModeTest` — **18/18 PASS**: `no pin follows the keyboard and screen
  rule`, `the default pin is auto even when the file is missing or garbage`, `a pin stops the host
  writing anything`, `an unchanged mode is not rewritten`, `an unknown mode file is replaced by the
  rule`, `apply creates the config dir and writes desktop for a keyboard on the inner panel`,
  `apply keeps mobile when the keyboard is gone`, `a cover panel with a keyboard is mobile even on
  the first start`, `an unknown diagonal keeps mobile`, `a second apply with the same state writes
  nothing`, `a pinned mode is never overwritten by a rule change`, `a pinned desktop survives a
  mobile rule`, `a pin of auto is not a pin`, `a missing mode file is written explicitly on the
  first start`, `the written file is one clean line with no temp left behind`, `the outcome names
  the mode just written, not the one it replaced`, `a pinned outcome names the pin the guest
  applies`, `writePin stores the normalised pin the settings screen chooses`.
- `com.phoshdroid.app.launch.DockStateTest` — **24/24 PASS**: the dock-targeting tests are
  unchanged; the desk-predicate tests were rewritten for the new split and renamed (for example
  `external display alone docks without inputs`, `keyboard and mouse are read as input presence
  without docking`, `charging stand desk mode alone does not dock and is not desktop`).

## Gates

- `./gradlew :app:test` — **BUILD SUCCESSFUL**, 2024 tests, 0 failures, 8 skipped.
- `./gradlew :app:lintDebug` — **BUILD SUCCESSFUL**. Reports: `lint-results-omdroidDebug.txt`
  **0 errors, 67 warnings**; `lint-results-tensorfoldDebug.txt` **4 errors, 69 warnings**, and the
  four errors are exactly the known `ForegroundServiceType` ones (`ModelDownloadService.kt:178`,
  `:349`, `ProotService.kt:162`, `:239`). Nothing in the new or changed files appears in either
  report.
- `:app:assembleOmdroidDebug` — **not run**: this worktree has no generated guest assets
  (`app/src/main/assets/rootfs.bin` / `bootstrap.bin` are gitignored and absent), and the brief
  leaves the build to the parent.

## Not verified on a device

- **The Fold's reported diagonal is not measured yet.** The cover/inner values in the tests (6.3"
  and 7.8") are the owner's description; the device's own `xdpi`/`ydpi` are only known from the
  new `in=` field in the next `dock: ui` log line. If the inner panel reports just under 6.5", the
  setting can lower the threshold to 6.0 without a code change.
- `DisplayMetrics.xdpi`/`ydpi` on the SM-F976B are unverified; the fallback path is unit-tested but
  not seen on that device. A zero/nonsense value keeps mobile, so the worst case is a phone that
  never enters desktop mode until the threshold is set from the log.
- The settings screen itself (pin control, threshold list) was not exercised on a device or
  emulator; only the underlying file writes and preference reads are unit-tested.
- The live change path is unchanged in design (the guest watcher restarts only the shell on a mode
  change), but no session was run to observe it with the new rule.
- A fold/unfold now re-evaluates the mode via the built-in panel signature; that event was not
  observed on a foldable.
