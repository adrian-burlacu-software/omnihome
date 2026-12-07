# r20 · matrix-rain loading splash with ASCII `OMDROID` — report

The native Omdroid Agent panel now presents a palette-native loading splash (`MatrixSplashView` +
`#loadingSplash` in `activity_tensorfold.xml`) from the moment `START` is accepted until the chat
WebView commits its first painted frame: low-contrast ink-on-paper matrix rain with vermilion
leading glyphs and trails surrounding a centred ASCII `OMDROID` bitmap, over the panel's existing
mono status word and start-progress footer.

Nothing here was installed or rendered on a phone. `rootfs/overlay/etc/phoshdroid/ai/web` was not
touched.

## ASCII `OMDROID` bitmap & layout table

`OmdroidAsciiLogo` defines `OMDROID` once as a `39 × 7` cell grid (`5 × 7` per letter, `3 × 7` for
`I` for uniform optical tracking, with `1`-column letter spacing that scales strictly with
`cellWidth`) and paints filled cells with `#` in JetBrains Mono Bold.

`TensorFoldSplashLayout.compute(availableWidth, availableHeight, fontMetrics, density)` targets
**76 %** of available width (within the 72–80 % band), keeps exact `logoCellAspect` (`0.6965` for
JetBrains Mono 2.304: `advancePerEm = 0.60`, `capHeightPerEm = 0.73`, `rowLead = 1.18`), enforces a
**7.0 dp** cell-height floor and **≤ 55 %** max height (and **≤ 90 %** max width), and sacrifices
rain columns and glyph variety first whenever space tightens or constraints collide.

### Four panel sizes + degenerate & edge viewports (dp, `density = 1.0`, JetBrains Mono 2.304)

| Viewport (dp) | Cell W × H (dp) | Logo origin (dp) | Logo box W × H (dp) | % W / % H | Aspect | Rain tier | Rain cols / glyphs | 7 dp floor |
| --- | --- | --- | --- | --- | ---: | --- | --- | --- |
| **360 × 640** (portrait) | `7.02 × 10.07` | `(43.2, 284.7)` | `273.6 × 70.5` | `76.0% / 11.0%` | `0.6965` | `COMPACT` | `22 / 17` | held |
| **384 × 780** (portrait) | `7.48 × 10.74` | `(46.1, 352.4)` | `291.8 × 75.2` | `76.0% / 9.6%` | `0.6965` | `COMPACT` | `24 / 17` | held |
| **411 × 840** (portrait) | `8.01 × 11.50` | `(49.3, 379.8)` | `312.4 × 80.5` | `76.0% / 9.6%` | `0.6965` | `FULL` | `37 / 29` | held |
| **890 × 613** (unfolded) | `17.34 × 24.90` | `(106.8, 219.4)` | `676.4 × 174.3` | `76.0% / 28.4%` | `0.6965` | `FULL` | `80 / 29` | held |
| **320 × 480** (degenerate) | `6.24 × 8.95` | `(38.4, 208.7)` | `243.2 × 62.7` | `76.0% / 13.1%` | `0.6965` | `SPARSE` | `12 / 5` | held |
| 240 × 480 (ultra-narrow) | `4.88 × 7.00` | `(24.9, 215.5)` | `190.2 × 49.0` | `79.2% / 10.2%` | `0.6965` | `SPARSE` | `9 / 5` | held (clamped up) |
| 890 × 220 (ultra-short) | `12.04 × 17.29` | `(210.2, 49.5)` | `469.6 × 121.0` | `52.8% / 55.0%` | `0.6965` | `SPARSE` | `34 / 5` | held (55 % cap) |
| 240 × 80 (floor/height collision) | `4.38 × 6.29` | `(34.6, 18.0)` | `170.8 × 44.0` | `71.1% / 55.0%` | `0.6965` | `SPARSE` | `9 / 5` | bounded (no clip) |

Inside `#loadingSplash` (vertical `LinearLayout`), `MatrixSplashView` takes `layout_weight="1"`
above the bottom `#progressCard` footer, so the rain canvas and centred `OMDROID` logo can never
overlap `#progressMessage`, `#progressBar`, or `#progressLogTail` even when log lines expand.

## Motion, fps cap, reduced motion & lifecycle

- **Frame rate cap**: `Choreographer.getInstance()` driven with `MAX_FPS = 20`
  (`FRAME_INTERVAL_MS = 50L`, `FRAME_INTERVAL_NS = 50_000_000L`), scheduling via
  `postFrameCallbackDelayed(..., 50L)` and gating elapsed nanoseconds so frame delivery never
  exceeds 20 fps.
- **Zero draw-loop allocations**: `MatrixSplashView` reuses `rainPaint`, `logoPaint`, `boundsRect`,
  1-char `CharArray` buffers (`glyphBuf`, `logoGlyphBuf`), and per-column primitive arrays
  (`FloatArray` / `IntArray`, resized only in `onSizeChanged`), using `while` loops and integer
  bit-mixing inside `onDraw` and `stepRain`.
- **Reduced motion**: checks `Settings.Global.ANIMATOR_DURATION_SCALE` through
  `TensorFoldSplashLayout.shouldAnimate(...)`. At `0`, Choreographer never runs and the view draws
  one deterministic pre-seeded static frame (centred `OMDROID` + frozen rain).
- **Lifecycle & power**: stops Choreographer immediately on `onDetachedFromWindow`,
  `onVisibilityChanged`, `onWindowVisibilityChanged`, `TensorFoldActivity.onPause`, and
  `TensorFoldActivity.onDestroy`. Explicitly keeps `keepScreenOn = false`.

## Palette, integration & accessibility

- **Palette**: strictly uses `TensorFoldPalette` tokens via `applyPalette(colors)` (no system
  `uiMode` reads, no gradients, no off-palette neon green):
  - Ground: `colors.background` (`#F2EFE9` paper / `#0C0C0D` charcoal)
  - `OMDROID` ASCII bitmap: `colors.onSurface` (`#12100E` on `#F2EFE9` = **16.54:1**; `#EDE7DC` on
    `#0C0C0D` = **15.89:1**), isolated by a 1-cell paper clearing halo so rain never blurs letters.
  - Rain leading glyph & hot trail (steps 0–2): `colors.accent` (`#E23D1B` / `#FF5A36`) at alpha
    `205 / 115 / 62`.
  - Rain body trail (steps 3+): `colors.onSurface` tapering from alpha `46` down to `10`.
- **Handoff without flash**: `#loadingSplash` is the top layer of `#contentFrame` (above
  `#pickerContainer` and `#chatWebView`, below `#masthead` so the top bar and Stop icon button
  remain uncovered). Shown synchronously in `launchHeadlessSession` the instant Start is accepted;
  when `engineReady` becomes true, `#chatWebView` loads behind `#loadingSplash` while
  `#pickerContainer` stays `GONE`, and `hideSplash()` runs in `onPageCommitVisible` /
  `onPageFinished` for allowed local chat URLs. Any startup failure calls `showFailure(...)` which
  hides the splash and shows `#errorCard` as the last thing on screen.
- **Accessibility & focus**: `#matrixSplashView` sets `importantForAccessibility="yes"`,
  `contentDescription="@string/tf_splash_loading_cd"` (`"Loading"`), `focusable="false"`,
  `focusableInTouchMode="false"`, and `clickable="false"`.

## Files changed

| File | Change |
| --- | --- |
| `app/src/main/kotlin/com/phoshdroid/app/ai/TensorFoldSplashLayout.kt` (new) | Pure `OmdroidAsciiLogo`, `SplashFontMetrics`, `RainDensityTier`, `TensorFoldSplashLayout.compute(...)`, 20 fps constants, and `shouldAnimate(...)`. |
| `app/src/main/kotlin/com/phoshdroid/app/ai/MatrixSplashView.kt` (new) | Choreographer-driven 20 fps Canvas view, zero draw-loop allocations, palette-only ink/paper/vermilion rain + centred ASCII logo, reduced-motion static frame, lifecycle stop. |
| `app/src/main/res/layout/activity_tensorfold.xml` | Added `#loadingSplash` (`#matrixSplashView` + `#progressCard` with `#splashStatusDot` / `#splashStatusWord`) above `#chatWebView` in `#contentFrame`. |
| `app/src/main/res/values/strings.xml` | Added `tf_splash_loading_cd` (`"Loading"`) and `tf_progress_opening_chat`. |
| `app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt` | Wired splash lifecycle (`onResume`/`onPause`/`onDestroy`), `applyTheme`, immediate show on `launchHeadlessSession`, first-paint dismissal in `onPageCommitVisible`/`onPageFinished`, and dismissal on failure/stop/idle. |
| `app/src/test/kotlin/com/phoshdroid/app/ai/TensorFoldSplashLayoutTest.kt` (new) | Pure JVM tests for the 7-letter bitmap, all 4 panel sizes + `320×480`, rain sacrifice & collision bounds, density/custom metrics, 20 fps cap, and reduced motion. |
| `app/src/test/kotlin/com/phoshdroid/app/ai/TensorFoldBrandingTest.kt` | Added splash layering, focus/a11y, reduced-motion, lifecycle, and palette guards; kept all existing tests intact. |

## Gates

```bash
rm -f app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk
./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug
```

`BUILD SUCCESSFUL in 34s`:

- **`:app:test`** (parsed from `app/build/test-results/**/TEST-*.xml`):
  - `testOmdroidDebugUnitTest`: **85 suites, 720 tests, 0 failures, 0 errors, 2 skipped**
  - `testTensorfoldDebugUnitTest`: **85 suites, 720 tests, 0 failures, 0 errors, 2 skipped**
  - **Total**: **170 suites, 1440 tests, 0 failures, 0 errors, 4 skipped**
  - The 4 skips are two pre-existing environment assumptions run once per flavour:
    1. `AssetExtractorTest.extracts the real image when OMDROID_IMAGE names it`:
       `Assumption failed: OMDROID_IMAGE not set`
    2. `DesktopUpdateTest.installs the generated pinned release archive`:
       `Assumption failed: Run rootfs/package-desktop.py to build the pinned payload`
- **`:app:lintDebug`**: **0 errors** across both `omdroidDebug` and `tensorfoldDebug` (0 lint
  findings on `MatrixSplashView.kt` and `TensorFoldSplashLayout.kt`).
- **`:app:assembleTensorfoldDebug`**: produced
  `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk` (**89,351,523 bytes**);
  `unzip -l` verified `res/font/jetbrains_mono.xml`, `jetbrains_mono_regular.ttf`, and
  `jetbrains_mono_bold.ttf` are packaged inside.

## Not verified without a device render

- **Visual readability of the `#`-cell `OMDROID` logo on hardware**: the 39×7 bitmap proportions,
  1-cell clearing halo, and `capHeight * 1.18` row lead are mathematically verified from TTF
  metrics, not photographed at 360/384/411 dp portrait or 890×613 unfolded.
- **Rain contrast and visual weight on physical screens**: alpha levels (`205 / 115 / 62` vermilion
  heads/trails, `46 → 10` ink body) were chosen for low-contrast texture on `#F2EFE9` paper but not
  judged on an actual OLED/LCD panel.
- **Live 20 fps motion and `ANIMATOR_DURATION_SCALE == 0`**: Choreographer cadence, shimmer pace,
  real GPU/CPU frame cost, and toggling Animator Duration Scale to Off in Developer Options were
  not run on hardware.
- **Zero-flash WebView handoff timing**: dismissal in `onPageCommitVisible` / `onPageFinished`
  ensures `#pickerContainer` is never shown between start and chat, but actual WebView first-paint
  timing on Android System WebView requires a real device launch.
- **TalkBack traversal**: `importantForAccessibility="yes"`, `contentDescription="Loading"`, and
  `focusable="false"` were not exercised with live TalkBack focus stepping.
- **Real-device `#progressLogTail` height**: coexistence of the 4-line log tail with the rain
  canvas at `890×613` unfolded and `360 dp` portrait was calculated, not screenshotted.
