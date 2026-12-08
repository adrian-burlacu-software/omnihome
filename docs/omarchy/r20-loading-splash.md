# r20 · matrix-rain loading splash with ASCII `OMDROID` and an `AGENT` caption — report

The native Omdroid Agent panel now presents a palette-native loading splash (`MatrixSplashView` +
`#loadingSplash` in `activity_tensorfold.xml`) from the moment `START` is accepted until the chat
WebView commits its first painted frame: low-contrast ink-on-paper matrix rain with vermilion
leading glyphs and trails surrounding a centred ASCII `OMDROID` bitmap with the live-text caption
`AGENT` beneath it, over the panel's existing mono status word and start-progress footer.

Nothing here was installed or rendered on a phone. `rootfs/overlay/etc/phoshdroid/ai/web` was not
touched.

## ASCII `OMDROID` bitmap, live `AGENT` caption & the centred block

`OmdroidAsciiLogo` defines `OMDROID` once as a `39 × 7` cell grid (`5 × 7` per letter, `3 × 7` for
`I` for uniform optical tracking, with `1`-column letter spacing that scales strictly with
`cellWidth`) and paints filled cells with `#` in JetBrains Mono Bold.

`TensorFoldSplashLayout.compute(availableWidth, availableHeight, fontMetrics, density)` centres and
fits **one block**: the wordmark's seven rows, `CAPTION_GAP_CELLS = 1` cell of air, then the
caption's cap-height ink box. It targets **76 %** of available width (within the 72–80 % band),
keeps exact `logoCellAspect` (`0.6965` for JetBrains Mono 2.304: `advancePerEm = 0.60`,
`capHeightPerEm = 0.73`, `rowLead = 1.18`), enforces a **7.0 dp** cell-height floor, holds the
**block** to **≤ 55 %** of height (and the wordmark to **≤ 90 %** of width), and sacrifices rain
columns and glyph variety first whenever space tightens, the constraints collide, or the caption
floor forces the block over the height budget.

The caption is **live text, never ASCII cells**:

- `TensorFoldSplashLayout.CAPTION_TEXT = "AGENT"`, painted with `canvas.drawText` in the shipped
  JetBrains Mono **regular** weight (the wordmark is the bold ink) at `colors.onSurfaceVariant`,
  the secondary ink the masthead clock and status line already use.
- **Size** is `max(CAPTION_MIN_TEXT_SIZE_DP = 10 dp, cellHeight)`. At phone widths the cell is
  10.1–11.5 dp, so the caption lands on the panel's own tracked-caps voice (`mastheadBrand` is
  `textSize="10sp"`, `letterSpacing="0.12"`); on the unfolded viewport it scales with the mark
  (24.9 dp under the 676 dp-wide wordmark) so the relationship, not a fixed sp, is preserved.
- **Tracking** is `CAPTION_TRACKING_EM = 0.12`, the same `android:letterSpacing="0.12"` every caps
  label in the panel uses. Each glyph is drawn at `captionOriginX + i · (advance + tracking)` rather
  than through `Paint.letterSpacing`, so the painted ink box matches the measured block exactly and
  Android's trailing-tracking unit cannot bias the centring.
- **Floor outranks the budget.** When the height budget is short the wordmark's cell shrinks and
  the caption stays at its floor; if that still overruns 55 %, `blockExceedsBudget` reports it, the
  rain drops to `SPARSE`, and the block is bounded by the available height rather than clipped.
- **Quiet by construction**: `captionHeight / logoHeight = capHeightPerEm / 7 ≈ 0.104`, and
  `(captionGap + captionHeight) / logoHeight ≈ 0.247` at every viewport — the "roughly a quarter
  of the wordmark's height" the brief asks for, with the caption's ink never approaching the
  wordmark's weight.
- The 1-cell paper halo now covers the caption's ink box too, so rain can never fall through the
  `AGENT` line.

### Four panel sizes + degenerate & edge viewports (dp, `density = 1.0`, JetBrains Mono 2.304)

| Viewport (dp) | Cell W × H (dp) | Wordmark origin (dp) | Wordmark box W × H (dp) | % W / % H | Aspect | Rain tier | Rain cols / glyphs | 7 dp floor |
| --- | --- | --- | --- | --- | ---: | --- | --- | --- |
| **360 × 640** (portrait) | `7.02 × 10.07` | `(43.2, 276.0)` | `273.6 × 70.5` | `76.0% / 11.0%` | `0.6965` | `COMPACT` | `22 / 17` | held |
| **384 × 780** (portrait) | `7.48 × 10.74` | `(46.1, 343.1)` | `291.8 × 75.2` | `76.0% / 9.6%` | `0.6965` | `COMPACT` | `24 / 17` | held |
| **411 × 840** (portrait) | `8.01 × 11.50` | `(49.3, 369.8)` | `312.4 × 80.5` | `76.0% / 9.6%` | `0.6965` | `FULL` | `37 / 29` | held |
| **890 × 613** (unfolded) | `17.34 × 24.90` | `(106.8, 197.8)` | `676.4 × 174.3` | `76.0% / 28.4%` | `0.6965` | `FULL` | `80 / 29` | held |
| **320 × 480** (degenerate) | `6.24 × 8.95` | `(38.4, 200.5)` | `243.2 × 62.7` | `76.0% / 13.1%` | `0.6965` | `SPARSE` | `12 / 5` | held |
| 240 × 480 (ultra-narrow) | `4.88 × 7.00` | `(24.9, 208.3)` | `190.2 × 49.0` | `79.2% / 10.2%` | `0.6965` | `SPARSE` | `9 / 5` | held (clamped up) |
| 890 × 220 (ultra-short) | `9.65 × 13.86` | `(256.7, 49.5)` | `376.5 × 97.0` | `42.3% / 44.1%` | `0.6965` | `SPARSE` | `34 / 5` | held (block capped) |
| 240 × 80 (floor/height collision) | `3.51 × 5.04` | `(51.5, 16.2)` | `136.9 × 35.3` | `57.1% / 44.1%` | `0.6965` | `SPARSE` | `9 / 5` | bounded (no clip) |

The wordmark origin is the block's top edge: the block is centred, so the wordmark itself sits
`(captionGap + captionHeight) / 2` above the vertical centre (e.g. 8.7 dp at 360 × 640). On
890 × 220 the wordmark's own share drops from 55 % to 44.1 % because the caption's gap and ink are
taken out of the same budget.

### Caption and block, four panel sizes (dp, `density = 1.0`)

| Viewport (dp) | Caption size (dp) | Caption ink W × H (dp) | Gap (dp) | Block origin Y (dp) | Block H (dp) | Block % H | Caption floor | Block over 55 % |
| --- | ---: | --- | ---: | ---: | ---: | ---: | --- | --- |
| **360 × 640** | `10.07` | `35.05 × 7.35` | `10.07` | `276.04` | `87.93` | `13.7%` | held | no |
| **384 × 780** | `10.74` | `37.39 × 7.84` | `10.74` | `343.11` | `93.79` | `12.0%` | held | no |
| **411 × 840** | `11.50` | `40.02 × 8.39` | `11.50` | `369.81` | `100.38` | `12.0%` | held | no |
| **890 × 613** | `24.90` | `86.65 × 18.18` | `24.90` | `197.81` | `217.37` | `35.5%` | held | no |
| **320 × 480** | `10.00` | `34.80 × 7.30` | `8.95` | `200.54` | `78.92` | `16.4%` | held (floor) | no |
| 240 × 480 | `10.00` | `34.80 × 7.30` | `7.00` | `208.35` | `63.30` | `13.2%` | held (floor) | no |
| 890 × 220 | `13.86` | `48.23 × 10.12` | `13.86` | `49.50` | `121.00` | `55.0%` | held | no (exactly at cap) |
| 240 × 80 | `10.00` | `34.80 × 7.30` | `5.04` | `16.19` | `47.62` | `59.5%` | held (floor) | yes |

`captionTextSize` equals the cell height wherever the cell clears 10 dp, so the caption tracks the
mark instead of a fixed sp: at 320 × 480 and 240 × 480 the floor takes over and the caption is
larger than the cell (10.00 vs 8.95 / 7.00) — visible in the table as the block's floor-held rows.
Only the 240 × 80 collision (a 5.04 dp cell with a 10 dp caption) puts the block past 55 %; it is
still inside the 80 dp canvas (47.62 dp) and the rain has already dropped to `SPARSE`.

Inside `#loadingSplash` (vertical `LinearLayout`), `MatrixSplashView` takes `layout_weight="1"`
above the bottom `#progressCard` footer, so the rain canvas and the centred block can never
overlap `#progressMessage`, `#progressBar`, or `#progressLogTail` even when log lines expand.

## Motion, fps cap, reduced motion & lifecycle

- **Frame rate cap**: `Choreographer.getInstance()` driven with `MAX_FPS = 20`
  (`FRAME_INTERVAL_MS = 50L`, `FRAME_INTERVAL_NS = 50_000_000L`), scheduling via
  `postFrameCallbackDelayed(..., 50L)` and gating elapsed nanoseconds so frame delivery never
  exceeds 20 fps.
- **Zero draw-loop allocations**: `MatrixSplashView` reuses `rainPaint`, `logoPaint`, `captionPaint`,
  `boundsRect`, 1-char `CharArray` buffers (`glyphBuf`, `logoGlyphBuf`, `captionGlyphBuf`), the
  caption's `captionChars` array, and per-column primitive arrays (`FloatArray` / `IntArray`,
  resized only in `onSizeChanged`), using `while` loops and integer bit-mixing inside `onDraw` and
  `stepRain`.
- **Reduced motion**: checks `Settings.Global.ANIMATOR_DURATION_SCALE` through
  `TensorFoldSplashLayout.shouldAnimate(...)`. At `0`, Choreographer never runs and the view draws
  one deterministic pre-seeded static frame (centred `OMDROID` + `AGENT` + frozen rain).
- **Lifecycle & power**: stops Choreographer immediately on `onDetachedFromWindow`,
  `onVisibilityChanged`, `onWindowVisibilityChanged`, `TensorFoldActivity.onPause`, and
  `TensorFoldActivity.onDestroy`. Explicitly keeps `keepScreenOn = false`.

## Palette, integration & accessibility

- **Palette**: strictly uses `TensorFoldPalette` tokens via `applyPalette(colors)` (no system
  `uiMode` reads, no gradients, no off-palette neon green):
  - Ground: `colors.background` (`#F2EFE9` paper / `#0C0C0D` charcoal)
  - `OMDROID` ASCII bitmap: `colors.onSurface` (`#12100E` on `#F2EFE9` = **16.54:1**; `#EDE7DC` on
    `#0C0C0D` = **15.89:1**), isolated by a 1-cell paper clearing halo so rain never blurs letters.
  - `AGENT` caption: `colors.onSurfaceVariant` (`#5A564E` on paper, `#A8A29A` on charcoal), the
    audited "status line on page" pair — AA body text in both palettes.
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
- **Accessibility & focus**: the caption is decoration-plus-name and is **painted on the canvas**,
  not a child view, so it adds no accessibility node and no focus target: `#matrixSplashView` keeps
  exactly one `contentDescription="@string/tf_splash_loading_cd"` (`"Loading"`), with
  `importantForAccessibility="yes"`, `focusable="false"`, `focusableInTouchMode="false"`, and
  `clickable="false"`.

## Files changed

| File | Change |
| --- | --- |
| `app/src/main/kotlin/com/phoshdroid/app/ai/TensorFoldSplashLayout.kt` (new) | Pure `OmdroidAsciiLogo`, `SplashFontMetrics`, `RainDensityTier`, `TensorFoldSplashLayout.compute(...)`, the caption constants (`CAPTION_TEXT`, `CAPTION_MIN_TEXT_SIZE_DP`, `CAPTION_TRACKING_EM`, `CAPTION_GAP_CELLS`) and the block/caption geometry (`captionTextSize`, `captionOriginX/Y`, `captionBaselineY`, `captionWidth/Height`, `captionLetterSpacing`, `captionGap`, `blockHeight`, `blockOriginY`, `captionFloorHeld`, `blockExceedsBudget`), 20 fps constants, and `shouldAnimate(...)`. |
| `app/src/main/kotlin/com/phoshdroid/app/ai/MatrixSplashView.kt` (new) | Choreographer-driven 20 fps Canvas view, zero draw-loop allocations, palette-only ink/paper/vermilion rain + centred ASCII logo + the live-text `AGENT` caption in secondary ink on the layout's reserved baseline, caption-aware paper halo, reduced-motion static frame, lifecycle stop. |
| `app/src/main/res/layout/activity_tensorfold.xml` | Added `#loadingSplash` (`#matrixSplashView` + `#progressCard` with `#splashStatusDot` / `#splashStatusWord`) above `#chatWebView` in `#contentFrame`. |
| `app/src/main/res/values/strings.xml` | Added `tf_splash_loading_cd` (`"Loading"`) and `tf_progress_opening_chat`. |
| `app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt` | Wired splash lifecycle (`onResume`/`onPause`/`onDestroy`), `applyTheme`, immediate show on `launchHeadlessSession`, first-paint dismissal in `onPageCommitVisible`/`onPageFinished`, and dismissal on failure/stop/idle. |
| `app/src/test/kotlin/com/phoshdroid/app/ai/TensorFoldSplashLayoutTest.kt` (new) | Pure JVM tests for the 7-letter bitmap, the caption as tracked caps live text, all 4 panel sizes + `320×480` (block centring, one-cell gap, caption floor and quarter-height relationship, 55 % block budget), rain sacrifice & collision bounds, the caption floor outranking a short height budget, density/custom metrics, 20 fps cap, and reduced motion. |
| `app/src/test/kotlin/com/phoshdroid/app/ai/TensorFoldBrandingTest.kt` | Added splash layering, focus/a11y, reduced-motion, lifecycle, and palette guards; plus the caption's masthead-voice/tracking cross-check, its single-`contentDescription`/no-child-view guard, and its AA ink pair. Kept all existing tests intact. |

## Gates

```bash
rm -f app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk
./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug
```

`BUILD SUCCESSFUL in 7s`. Both flavours' unit-test results were parsed from
`app/build/test-results/**/TEST-*.xml`:

- **`:app:test`**:
  - `testOmdroidDebugUnitTest`: **85 suites, 723 tests, 0 failures, 0 errors, 2 skipped**
  - `testTensorfoldDebugUnitTest`: **85 suites, 723 tests, 0 failures, 0 errors, 2 skipped**
  - **Total**: **170 suites, 1446 tests, 0 failures, 0 errors, 4 skipped** — 6 more than before this
    change (`TensorFoldSplashLayoutTest` 5 → 7 tests, `TensorFoldBrandingTest` 17 → 18, per flavour).
  - The 4 skips are the same two pre-existing environment assumptions run once per flavour:
    1. `AssetExtractorTest.extracts the real image when OMDROID_IMAGE names it`:
       `Assumption failed: OMDROID_IMAGE not set`
    2. `DesktopUpdateTest.installs the generated pinned release archive`:
       `Assumption failed: Run rootfs/package-desktop.py to build the pinned payload`
- **`:app:lintDebug`**: **0 errors** across both `omdroidDebug` and `tensorfoldDebug`; 101 warnings
  (`omdroidDebug`) / 103 (`tensorfoldDebug`), all pre-existing categories (`SmallSp` on the panel's
  existing `10sp`/`9sp` labels, `UseKtx`, `UnusedResources`, version nags). **0 findings on
  `MatrixSplashView.kt`, `TensorFoldSplashLayout.kt` or their tests** (`grep -c` over both lint XML
  reports returns `0`).
- **`:app:assembleTensorfoldDebug`**: produced
  `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk`
  (**89,357,531 bytes**, `sha256 6b0c0a540bff7210c0b22fb12d66e8f186ce398393c1117d132ec25430478204`);
  the package carries the new code (`MatrixSplashView` and the `AGENT` constant resolve in
  `classes22.dex`) and `res/font/jetbrains_mono.xml` plus the regular and bold TTFs.

## Not verified without a device render

- **Visual readability of the `#`-cell `OMDROID` logo and the `AGENT` caption on hardware**: the
  39×7 bitmap proportions, the caption's regular-weight secondary ink, the one-cell gap and the
  `capHeight / 7` relationship are mathematically verified from TTF metrics, not photographed at
  360/384/411 dp portrait or 890×613 unfolded.
- **The caption's optical centre and tracking against a real font rasteriser**: the pure layout
  centres the caption on its computed ink width (`5 × advance + 4 × tracking`) and the view draws
  each glyph at that advance, but no frame was rendered, so sub-pixel tracking placement and the
  caption's apparent weight next to the bold wordmark are unjudged.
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
  `focusable="false"` were not exercised with live TalkBack focus stepping. The caption adds no
  node by construction, but that was not confirmed with TalkBack's own focus order.
- **Real-device `#progressLogTail` height**: coexistence of the 4-line log tail with the rain
  canvas and the wordmark-plus-caption block at `890×613` unfolded and `360 dp` portrait was
  calculated, not screenshotted.
