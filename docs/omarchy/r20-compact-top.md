# r20 · compressed panel top chrome & icon start/stop — report

The native Omdroid Agent control panel (`TensorFoldActivity` + `activity_tensorfold.xml`) now
compresses its four former top bands into a single **60 dp** top bar (excluding the OS status-bar
inset) with a **44 dp** visible square hairline icon button (`▶` / `■`, **48 dp** touch target), and
folds free RAM plus the selected model id into the existing `MODELS` section header row at **0 dp**
added row height.

Device installation and visual verification are the parent's step: nothing here was installed or
rendered on the phone. `rootfs/overlay/etc/phoshdroid/ai/web` was not touched.

## Before / after band heights (dp)

Line heights are calculated from the shipped JetBrains Mono 2.304 TTF `hhea` metrics
(`unitsPerEm = 1000`, `ascent = 1020`, `descent = -300`, `lineGap = 0` → exact line-height ratio
`1.320`: `10 sp` ≈ `13.2 dp`, `11 sp` ≈ `14.5 dp`) at `fontScale = 1.0`, excluding the dynamic
system status-bar inset applied to `#masthead` via `WindowInsetsCompat`.

### Top chrome (`#masthead` + `#headerDivider`)

| Band / region | Before (dp) | After (dp) | Delta |
| --- | ---: | ---: | ---: |
| `#masthead` top padding | 12.0 | 6.0 | −6.0 |
| Band 1: `OMDROID` … `AGENT · HH:MM` (`11 sp`) | ~14.5 | merged into single bar | — |
| Internal `#mastheadRule` (`10 dp` margin + `1 dp` rule) | 11.0 | removed (0.0) | −11.0 |
| Band 2: `● SESSION RUNNING · ENGINE WARM` + boxed `STOP` (`10 dp` margin + `48 dp` button) | 58.0 | merged into single bar | — |
| Band 3: `#ramLine` (`8 dp` margin + `10 sp` line) | ~21.2 | moved into `#modelsHeader` (0.0) | −21.2 |
| Band 4: `#engineLine` (`2 dp` margin + `10 sp` line) | ~15.2 | moved into `#modelsHeader` (0.0) | −15.2 |
| Compressed bar content (`max(2 × 10 sp + 4 dp = ~30.4 dp, 48 dp icon button)`) | — | 48.0 | — |
| `#masthead` bottom padding | 12.0 | 6.0 | −6.0 |
| **`#masthead` total (excl. status-bar inset)** | **~144.0** | **60.0** | **−84.0 (−58%)** |
| `#headerDivider` (`1 dp` hairline) | 1.0 | 1.0 | 0.0 |

### `MODELS` section header inside `#pickerContainer`

| Region above first model row | Before (dp) | After (dp) | Delta |
| --- | ---: | ---: | ---: |
| Inner container top padding | 16.0 | 8.0 | −8.0 |
| `#modelsHeader` (`MODELS` + `#ramLine` + `#engineLine` on left `~28.4 dp`; `wifiOnlySwitch` `minHeight = 48 dp` on right) | 48.0 | 48.0 | 0.0 |
| Bottom margin + `#modelsHeaderDivider` (`1 dp`) + bottom margin | 7.0 | 5.0 | −2.0 |
| **`#pickerContainer` header subtotal** | **71.0** | **61.0** | **−10.0** |

### Combined chrome before the first model row

| Metric | Before (dp) | After (dp) | Delta |
| --- | ---: | ---: | ---: |
| `#masthead` + `#headerDivider` (visible above `chatWebView` too) | ~145.0 | 61.0 | −84.0 |
| Total panel chrome above first model row (excl. OS status-bar inset) | ~216.0 | 122.0 | −94.0 |
| Remaining first-screenful height on a `613 dp` window (assuming `48 dp` status bar + `24 dp` nav bar) | ~325.0 | ~419.0 | +94.0 |

With an installed model row (`item_tensorfold_model.xml`) measuring ~139–167 dp, the first model row
(and the second row beneath it) sits cleanly inside the first 613 dp screenful, and the embedded
chat WebView gains ~84 dp of vertical space.

## Final row structure

```text
┌───────────────────────────────────────────────────────────┐
│ OMDROID                            AGENT · 07:19   ┌────┐ │  ← #masthead (60 dp)
│ ● RUNNING              qwen4-35b-a3b-iq2xxs-gguf   │ ■  │ │    48 dp touch / 44 dp square
└───────────────────────────────────────────────────────────┘
─────────────────────────────────────────────────────────────  ← #headerDivider (1 dp)
  MODELS  3.14 GiB free                      Wi-Fi only [○]    ← #modelsHeader (48 dp)
  qwen4-35b-a3b-iq2xxs-gguf
  ───────────────────────────────────────────────────────────  ← #modelsHeaderDivider (1 dp)
  [ first model row ]
```

- **Top bar (`#masthead`)**: horizontal `LinearLayout` (`paddingStart = 16 dp`, `paddingEnd = 14 dp`,
  `paddingTop = 6 dp`, `paddingBottom = 6 dp`). With `2 dp` insets on `startStopButton`, the
  visible right border of the 44 dp square aligns at `16 dp` from the window edge, matching the
  list padding below.
  - **Line 1**: `#mastheadBrand` (`OMDROID`, 10 sp JetBrains Mono bold, tracked caps `0.12`, ink) on
    the left; `#mastheadClock` (`AGENT · HH:MM`, 10 sp JetBrains Mono, tracked caps `0.12`, ink-2,
    `gravity="end"`, `ellipsize="end"`, `maxLines="1"`) right-aligned on the right.
  - **Line 2** (`4 dp` below Line 1): `#statusDot` (`●`, 10 sp, `importantForAccessibility="no"`,
    vermilion when `STARTING` or `RUNNING`, muted ink-2 when `STOPPED`) + `#statusLine` (10 sp
    tracked caps, `maxLines="1"`, strictly one of `STOPPED` / `STARTING` / `RUNNING`, never a
    sentence) on the left; `#mastheadModel` (active or selected `model.id`, 10 sp JetBrains Mono,
    ink-2, `gravity="end"`, `maxLines="1"`, `ellipsize="end"`) right-aligned directly beneath the
    live clock.
  - **Action (`#startStopButton`)**: single `MaterialButton` (`Widget.Material3.Button.OutlinedButton`),
    `48 dp × 48 dp` layout and minimum touch target, `2 dp` insets on all four sides yielding a
    **44 dp × 44 dp** visible square, `cornerRadius = 0 dp`, `strokeWidth = 1 dp`,
    `strokeColor = tf_outline`, `padding = 0 dp`, `gravity = center`, `includeFontPadding = false`,
    `app:emojiCompatEnabled = false`.
    - `STOPPED` (model selected): `▶` (`tf_glyph_start`, `onSurface` on `surface`), enabled,
      `contentDescription = "Start session"`, `stateDescription = null`.
    - `STOPPED` (no model installed): `▶` (`onSurfaceVariant` on `surfaceVariant`), disabled,
      `contentDescription = "Start session"`, `stateDescription = null`.
    - `STARTING`: `▶` (`onSurfaceVariant` on `surfaceVariant`), disabled,
      `contentDescription = "Start session"`, `stateDescription = "Starting"` via
      `ViewCompat.setStateDescription`.
    - `RUNNING`: `■` (`tf_glyph_stop`, `accentText` on `surface`), enabled,
      `contentDescription = "Stop session"`, `stateDescription = null`.
- **`MODELS` header (`#modelsHeader`)**: horizontal `LinearLayout` inside `#pickerContainer`
  - Left vertical column (`layout_weight = 1`): `#modelsHeading` (`MODELS`, 10 sp bold tracked caps)
    + `#ramLine` (`%1$.2f GiB free`, 10 sp mono, `maxLines="1"`, `ellipsize="end"`) on Line 1;
    `#engineLine` (active/selected `model.id`, 10 sp mono, `maxLines="1"`, `ellipsize="end"`) on
    Line 2 (`2 dp` below).
  - Right: `#wifiOnlySwitch` (`minHeight = 48 dp`, 10 sp mono, `switchPadding = 6 dp`).
  - Hairline below: `#modelsHeaderDivider` (`1 dp`, `tf_outline`), themed in `applyTheme()`.

## What moved where

| Item | Before | After |
| --- | --- | --- |
| `#mastheadRule` | Internal 1 dp divider between old Bands 1 and 2 | Removed from `activity_tensorfold.xml` and `TensorFoldActivity.kt` |
| `#ramLine` | Band 3 inside `#masthead` (`Free RAM: %1$.2f GiB / %2$.2f GiB total`) | Folded into `#modelsHeader` beside `MODELS` (`%1$.2f GiB free`) |
| `#engineLine` | Band 4 inside `#masthead` (`%1$s · chat server %2$s`) | Folded into `#modelsHeader` beneath `MODELS` (active/selected `model.id`); also refreshed on model row click so it never lags the selection |
| `#mastheadModel` | Did not exist | Added in `#masthead` Line 2 right-aligned beneath `#mastheadClock` so the active/selected `model.id` stays visible when `chatWebView` hides `#pickerContainer` |
| `#modelsHeader`, `#modelsHeaderDivider` | Anonymous `LinearLayout` and `View` above `#modelListContainer` | Named ids so `#modelsHeaderDivider` is themed in `applyTheme()` and verified by tests |
| `#startStopButton` | Wide `minWidth = 88 dp` filled/stroked word button (`START` / `STOP`) in Band 2 | Single 44 dp visible square (48 dp touch target) hairline icon button (`▶` / `■`) at the right edge of `#masthead` |
| `#statusLine` strings | 8 sentence strings (`Session running · Engine warm`, `Preparing guest environment…`, `Session stopped (exit %1$d)`, `Engine did not answer in time`, etc.) | Single-word enum `TensorFoldSessionStatus` (`STOPPED` / `STARTING` / `RUNNING`) written in one place (`updateSessionBar()`); detailed progress, exit codes, and timeouts remain in `#progressMessage`, `#progressLogTail`, and `#errorText` |
| `tf_error_stopped` | Fallback headline reused `tf_status_stopped` when exit code was `Int.MIN_VALUE` | Dedicated error string (`Omdroid Agent session stopped unexpectedly.`) so `#errorText` remains descriptive while `tf_status_stopped` is one word |

All other controls and ids — `#openChatButton`, `#progressCard`/`#progressRule`/`#progressMessage`/
`#progressBar`/`#progressLogTail`, `#errorCard`/`#errorText`/`#errorCopyHint`, `#noModelsCard`/
`#noModelsText`, `#wifiOnlySwitch`, `#modelListContainer`, the entire `#voiceSection`/`#voiceRow`
and voice sheet, `#thermalNotice`, `#chatWebView`, and every `item_tensorfold_model.xml` id — are
unchanged and remain reachable.

## Palette, contrast, and typography

No palette hexes changed. Paper remains pinned via `TensorFoldPalette.DEFAULT_IS_NIGHT = false`,
`AppCompatDelegate.MODE_NIGHT_NO`, fixed `Theme.Material3.Light.NoActionBar` parent (no DayNight),
zero gradients, hairlines only, and `isAppearanceLightStatusBars = !isNight`.

Relevant WCAG 2.1 ratios from `TensorFoldPalette.kt` (all gated by `uiContrastPairs()`):

| Pair | Light (paper) | Dark (charcoal, wired) | Gate |
| --- | --- | --- | --- |
| Wordmark on page (`onSurface` on `background`) | `#12100E` on `#F2EFE9` = **16.54:1** | `#EDE7DC` on `#0C0C0D` = **15.89:1** | ≥ 4.5:1 |
| Clock / status / model id / RAM on page (`onSurfaceVariant` on `background`) | `#5A564E` on `#F2EFE9` = **6.36:1** | `#A8A29A` on `#0C0C0D` = **7.73:1** | ≥ 4.5:1 |
| Live status dot (graphic, `accent` on `background`) | `#E23D1B` on `#F2EFE9` = **3.72:1** | `#FF5A36` on `#0C0C0D` = **6.30:1** | ≥ 3.0:1 |
| Stopped status dot (`onSurfaceVariant` on `background`) | `#5A564E` on `#F2EFE9` = **6.36:1** | `#A8A29A` on `#0C0C0D` = **7.73:1** | ≥ 3.0:1 |
| Start glyph `▶` enabled (`onSurface` on `surface`) | `#12100E` on `#F7F4EE` = **17.29:1** | `#EDE7DC` on `#141416` = **14.95:1** | ≥ 4.5:1 |
| Stop glyph `■` enabled (`accentText` on `surface`) | `#B83410` on `#F7F4EE` = **5.41:1** | `#FF5A36` on `#141416` = **5.93:1** | ≥ 4.5:1 |
| Disabled / `STARTING` glyph `▶` (`onSurfaceVariant` on `surfaceVariant`) | `#5A564E` on `#E8E5DF` = **5.81:1** | `#A8A29A` on `#1A1A1C` = **6.87:1** | ≥ 4.5:1 |

- **Font & licence**: JetBrains Mono **2.304** (`res/font/jetbrains_mono_{regular,bold}.ttf`, SIL
  OFL 1.1 in `docs/omarchy/fonts/OFL-JetBrainsMono.txt`). Direct TTF `cmap` inspection confirmed
  both weights include `▶` (`U+25B6`), `■` (`U+25A0`), `●` (`U+25CF`), and `·` (`U+00B7`).
- **Out-of-scope asset still on old palette**: the standalone launcher icon
  `app/src/tensorfold/res/drawable/ic_tensorfold_brand_background.xml` still carries the
  indigo-to-magenta gradient (pinned by an existing test and outside panel scope).

## Gates

```bash
rm -f app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk
./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug
```

`BUILD SUCCESSFUL in 1m 34s`:

- **`:app:test`** (parsed from `app/build/test-results/**/TEST-*.xml`):
  - `testOmdroidDebugUnitTest`: **83 suites, 700 tests, 0 failures, 0 errors, 2 skipped**
  - `testTensorfoldDebugUnitTest`: **83 suites, 700 tests, 0 failures, 0 errors, 2 skipped**
  - **Total**: **166 suites, 1400 tests, 0 failures, 0 errors, 4 skipped**
  - The 4 skips are two pre-existing environment assumptions run once per flavour:
    1. `AssetExtractorTest.extracts the real image when OMDROID_IMAGE names it`:
       `Assumption failed: OMDROID_IMAGE not set`
    2. `DesktopUpdateTest.installs the generated pinned release archive`:
       `Assumption failed: Run rootfs/package-desktop.py to build the pinned payload`
- **`:app:lintDebug`**: **0 errors** on both `omdroidDebug` and `tensorfoldDebug` (no new
  `UnusedResources`, `RtlSymmetry`, `ContentDescription`, or touch-target warnings on touched files).
- **`:app:assembleTensorfoldDebug`**: produced
  `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk` (**89,298,275 bytes**);
  `unzip -l` confirmed `res/font/jetbrains_mono.xml`, `jetbrains_mono_regular.ttf`, and
  `jetbrains_mono_bold.ttf` are packaged inside.

## Tests added

No existing test was weakened or removed. New pure-JVM tests:

- `TensorFoldMastheadTest`:
  - `startStopState maps stopped, starting and running onto single-word statuses and mono glyphs`
  - `every session status label is a single word, never a sentence`
- `TensorFoldBrandingTest`:
  - `compressed masthead is one bar with a single 44 dp square icon button and a11y descriptions`
  - `status row prints one word only and never a sentence`
  - `MODELS section header folds free RAM and selected model id alongside the Wi-Fi switch`
  - `every previously reachable control and status surface keeps its view id`

## Not verified (requires device render)

- **Visual hierarchy and spacing on hardware**: the 60 dp two-line masthead, alignment of the 44 dp
  square button against the 16 dp list edge, and visual weight of the folded `MODELS` header are
  calculated from XML and TTF metrics, not viewed on a screen.
- **Narrow widths (320–360 dp) and accessibility font scaling (>1.0×)**: truncation/ellipsizing of
  long model ids (`qwen4-35b-a3b-iq2xxs-gguf`), `#ramLine`, and `#wifiOnlySwitch` under live
  font scaling was reasoned from advance widths, not photographed.
- **Glyph rendering and optical centering**: `▶` (`U+25B6`) and `■` (`U+25A0`) are present in
  JetBrains Mono and `app:emojiCompatEnabled="false"` is set, but actual optical centering inside
  the 44 dp `MaterialButton` and OEM font-fallback behaviour (ensuring `▶` never renders as an
  emoji) require a device render.
- **Live accessibility announcements**: `contentDescription` (`Start session` / `Stop session`),
  `ViewCompat.setStateDescription` (`Starting`), and the 48 dp touch-target ergonomics were not
  exercised with TalkBack on a phone.
- **Real-device window insets and 613 dp first-screenful fit**: actual status-bar/cutout heights,
  the live minute-aligned clock, dialog chrome, and the native-panel / WebView seam were not
  rendered on hardware.
- **Source-guard limits**: XML/source assertions prevent the known palette-split, sentence-status,
  and dropped-id regressions, but cannot prove runtime pixel colours or measured view bounds.
