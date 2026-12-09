# r20 · native panel into the gallery system — report

The Android control panel that hosts the agent chat (`TensorFoldActivity` + `activity_tensorfold.xml`,
`item_tensorfold_model.xml`) now renders the same gallery / Swiss-editorial system as the chat page it
frames: paper and ink, one vermilion signal, hairlines instead of boxes, JetBrains Mono for every
label. The indigo → magenta gradient and the card drawables are deleted, not hidden.

Device verification is the parent's step: nothing here was rendered on the phone.

## Files touched

| File | Change |
| --- | --- |
| `res/layout/activity_tensorfold.xml` | Rewritten. Masthead (`masthead`, `mastheadBrand`, `mastheadClock`, `mastheadRule`), status row (`statusDot` + `statusLine` + 48 dp `startStopButton`), flat sections, hairline above the model list. `brandBanner`/`headerTitle`/`headerBar`/`progressGradientBar` gone; `progressRule` is a 1 dp hairline. |
| `res/layout/item_tensorfold_model.xml` | Rewritten as a hairline row: no card, no badge, 2 dp `modelActiveRule` at the start edge, 1 dp `modelRowDivider` at the bottom, 48 dp actions. |
| `kotlin/…/ai/TensorFoldPalette.kt` | New palette (paper/ink, charcoal/bone), new `accentText` token, rewritten contrast-pair list, `DEFAULT_IS_NIGHT = false` with the stored-preference TODO. |
| `kotlin/…/ai/TensorFoldMasthead.kt` (new) | Pure `clock(hour, minute)` → `HH:MM`, JVM-tested. |
| `kotlin/…/TensorFoldActivity.kt` | Masthead + minute-aligned live clock, flat row/section backgrounds, squared mono dialogs, accent-as-text for delete/status, status-bar icons follow the theme, `MODE_NIGHT_NO` (paper) pinned. |
| `res/values/colors_tensorfold.xml`, `res/values-night/colors_tensorfold.xml` | New tokens, incl. `tf_accent_ink`. |
| `res/values/themes_tensorfold.xml` | Primary = ink, secondary = signal, `windowLightStatusBar`/`NavigationBar` true. |
| `res/values/strings.xml` | Masthead strings, `tf_status_dot`, ready copy → “Engine warm”. |
| `res/font/jetbrains_mono_regular.ttf`, `jetbrains_mono_bold.ttf`, `jetbrains_mono.xml` (new) | JetBrains Mono 2.304, 400/700. |
| `docs/omarchy/fonts/OFL-JetBrainsMono.txt`, `README.md` (new) | Licence from the same release zip, provenance. |
| Deleted `res/drawable/` | `bg_tensorfold_gradient.xml`, `bg_model_card.xml`, `bg_model_card_selected.xml`, `bg_status_badge.xml`. |
| `app/src/test/…/TensorFoldBrandingTest.kt`, `TensorFoldMastheadTest.kt` (new) | See *Tests*. |

No id the code queries was removed: `startStopButton`, `statusLine`, `ramLine`, `engineLine`,
`pickerContainer`, `modelListContainer`, `chatWebView` and every dialog/action id are unchanged. The
three renamed ids (`brandBanner` → `masthead`, `headerTitle` → `mastheadBrand`,
`progressGradientBar` → `progressRule`) were lookups whose names described the deleted gradient; both
sides were updated.

## Palette, measured

Same tokens as `web/src/styles.css`. Ratios are WCAG 2.x from the ARGB values in
`TensorFoldPalette.kt`; body text needs 4.5:1, graphics 3:1. Every pair the panel draws is in
`uiContrastPairs()` and gated by the unit suite.

**Paper (default)**

| pair | value | ratio |
| --- | --- | --- |
| wordmark on page | `#12100e` on `#f2efe9` | **16.54:1** |
| clock / status line on page | `#5a564e` on `#f2efe9` | 6.36:1 |
| status dot (graphic) | `#e23d1b` on `#f2efe9` | 3.72:1 |
| body on surface | `#12100e` on `#f7f4ee` | 17.29:1 |
| meta on surface | `#5a564e` on `#f7f4ee` | 6.65:1 |
| selected row text / meta on surfaceVariant | `#12100e` / `#5a564e` on `#e8e5df` | 15.10:1 / 5.81:1 |
| accent as text (delete, status) on page / surface | `#b83410` on `#f2efe9` / `#f7f4ee` | 5.17:1 / 5.41:1 |
| button label on ink fill | `#f2efe9` on `#12100e` | 16.54:1 |
| notice text on notice panel | `#5a564e` on `#f7f4ee` | 6.65:1 |
| error text / hint on error panel | `#9c2b0c` / `#5a564e` on `#f0e0d8` | 5.92:1 / 5.69:1 |

**Charcoal (wired, not reachable while paper is pinned)**

| pair | value | ratio |
| --- | --- | --- |
| wordmark on page | `#ede7dc` on `#0c0c0d` | **15.89:1** |
| clock / status line on page | `#a8a29a` on `#0c0c0d` | 7.73:1 |
| status dot (graphic) | `#ff5a36` on `#0c0c0d` | 6.30:1 |
| body on surface | `#ede7dc` on `#141416` | 14.95:1 |
| meta on surface | `#a8a29a` on `#141416` | 7.27:1 |
| selected row text / meta on surfaceVariant | `#ede7dc` / `#a8a29a` on `#1a1a1c` | 14.12:1 / 6.87:1 |
| accent as text on page / surface | `#ff5a36` on `#0c0c0d` / `#141416` | 6.30:1 / 5.93:1 |
| button label on bone fill | `#0c0c0d` on `#ede7dc` | 15.89:1 |
| error text / hint on error panel | `#ff5a36` / `#a8a29a` on `#2b1b19` | 5.31:1 / 6.52:1 |

Two deliberate cuts:

- **Accent as text.** The raw vermilion is 3.72:1 on paper — fine for the dot, a rule or a radio
  ring, not for a glyph. `tf_accent_ink` `#b83410` (5.17:1) carries the delete action and the
  in-use/downloading/not-installed row labels, exactly the cut the web skin already makes. On
  charcoal the raw signal is 6.30:1, so night uses one value.
- **Hairlines.** `ink` at 14% composited to a solid (`#d3d0ca` light, `#2c2b2a` night); 1.34:1 and
  1.38:1 against the page. Structure, not text — no AA claim is made for them, as in the web skin.

## Layout

- **Masthead** — `OMDROID` left in 11 sp bold, `AGENT · 21:04` right in 11 sp regular, both in
  JetBrains Mono, all caps, `letterSpacing 0.12`. The clock ticks on the next minute boundary only
  while the activity is resumed. One hairline beneath, then the status row: `●` in vermilion
  (`importantForAccessibility="no"` — the text beside it says the same thing) and
  `SESSION RUNNING · ENGINE WARM` in ink-2, tracked caps. The Start/Stop action sits at the end of
  that row as a flat ink button, 48 dp minimum, caps 11 sp — it is the only emphasis when the
  session is stopped, so there is no headline above it.
- **Model rows** — hairline-separated list entries. No card, no fill except the selected row
  (`surfaceVariant`) and no badge: status is 9 sp tracked caps, accent-as-text where it is a live
  signal, ink-2 otherwise. The selected model also carries a 2 dp vermilion rule at its start edge
  and an accent radio ring. Download/delete/cancel buttons keep their ids and behaviour at 48 dp.
- **Sections** — progress, error and no-models panels are flat fills; the old 3 dp gradient progress
  strip is a 1 dp hairline. No rounded corners remain outside the progress indicator itself.
- **Dialogs** — squared, one hairline border, mono title/message/buttons, positive action in
  accent-as-text. Still built from the live activity context (existing lifecycle test unchanged).

## What the brief names that has no native surface

Items 3 and 4 of the brief describe controls that exist only inside the WebView page, which stream B
owns (`r20-COMMON.md`, “Owns / Must not touch”; this brief: “do not touch the WebView sources”):

- **“Segmented strip of cards (My / Agents / AutoRun-…)”** — there is no such strip in the native
  panel. `activity_tensorfold.xml` before this change was masthead + status + model list only; the
  labels exist nowhere in the repository except the web bundle's own auto-run tag and banner
  (`Sidebar.tsx`, `AutoRunBanner.tsx`), not as a native tab strip. Its closest native analogue — the
  model picker — is what got the treatment: hairline-separated rows, tracked small caps, one live
  mark, no filled pills, no gradient tiles, no shadows.
- **“Chat title row … sliders and download icons move into the overflow sheet”** — that row is
  `rootfs/overlay/etc/phoshdroid/ai/web/src/components/HeaderBar.tsx` (title at `topbar__title`,
  `SlidersHorizontal` settings button, `Download` export popover). Today it is 15 px bold
  (`styles.css:658`) with both buttons inline; the brief's target (13–14 sp medium, one overflow
  control) is a stream B change. Untouched here.

## Type and licence

JetBrains Mono **2.304**, unchanged from the upstream release zip
(`JetBrainsMono-2.304.zip`), `fonts/ttf/JetBrainsMono-Regular.ttf` and `…-Bold.ttf` → 274 kB + 278 kB
in `res/font`, declared as a family (`jetbrains_mono.xml`, weights 400/700). The same release is what
the chat page vendors as woff2, so panel and page share one face. Licence: SIL OFL 1.1,
`docs/omarchy/fonts/OFL-JetBrainsMono.txt`, provenance in `docs/omarchy/fonts/README.md`. Weight 700
is used for the wordmark and model names; nothing asks for a third weight.

Paper is pinned with `AppCompatDelegate.MODE_NIGHT_NO` (`TensorFoldPalette.DEFAULT_IS_NIGHT = false`),
independent of the system setting. `values-night` stays wired and colour-checked behind the named
constant, with a TODO to feed it from a stored preference when one exists.

## Gates

```
./gradlew :app:assembleTensorfoldDebug :app:test :app:lintDebug
BUILD SUCCESSFUL
```

- `:app:test` — **1314 tests, 0 failures, 0 errors, 4 skipped** across both flavours (158 suites).
  The four skips are the pre-existing environment assumptions (“Run rootfs/package-desktop.py …”,
  “OMDROID_IMAGE not set”), not tests this change touched.
- `:app:lintDebug` — clean, both flavours (no errors).
- `:app:assembleTensorfoldDebug` — `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk`,
  89,164,448 bytes; `res/font/jetbrains_mono_{regular,bold}.ttf` are inside the APK.

## Tests

- Added `the panel renders no gradient and no card drawable` — asserts no `<gradient>` in either
  panel layout, the four drawables are gone, and `brandGradient`/`GradientDrawable.Orientation` are
  absent from the activity. This is the regression gate for brief item 1.
- Added `native palette is the chat page's gallery token set` — the six defining hexes
  (`--paper`/`--ink`/`--accent`, light and night) must be present in the shipped web skin and equal
  the native tokens exactly.
- Added `TensorFoldMastheadTest` — clock padding and range.
- Replaced the old cross-surface hex loop in `chat page honours prefers-color-scheme…`: it pinned
  every old palette hex into `qwen-demo-server.py`'s legacy fallback page, which no longer describes
  the shipped skin. The dependency-free and `prefers-color-scheme` assertions stay; the hex parity
  moved to the shipped web skin above. No assertion was dropped without a replacement; the two
  reference ratios (5.09/3.24 on the gradient) became the paper/ink, accent-ink and charcoal/bone
  ratios.

## Not verified

- **No device render.** The layout is compiled and lint-clean, but nothing was installed or
  screenshotted; the ink-on-paper hierarchy, the status-row wrap at 320–360 dp and the 48 dp action
  rows are reasoned, not seen.
- **The live clock on a real device**: minute alignment is arithmetic, the handler is not
  power-profiled.
- **WebView seam**: the panel is paper while the page follows its own `prefers-color-scheme`; on a
  phone in system dark mode the native chrome is paper and the page could render charcoal. Pinning
  the app to paper does not pin the WebView's CSS preference — worth checking in the parent's render.
- **Dialog chrome on the device**: squared background + mono typeface are set through the window
  background and view lookups; Material's own insets/ripple were not viewed.
- **Voice strip**: native code passes the bridge through unchanged; its visual state lives in the
  web page.

## Left half-done / out of scope

- ~~The standalone launcher icon still carries the old indigo → magenta gradient
  (`app/src/tensorfold/res/drawable/ic_tensorfold_brand_background.xml`, pinned by an existing test).
  Not the panel, so untouched; it is now the only gradient left in the Agent product.~~
  **Closed** by the launcher-icon round (`docs/brand/REPORT.md`, concept d): both the Omdroid icon and
  the standalone `tensorfold` flavour's three declarations now use the halftone disc, and
  `ic_tensorfold_brand_*` is deleted. No gradient is left in the Agent product.
- Brief items 3 and 4 as written are web-owned (see above) — they need a stream B pass.
- PR: https://github.com/zweck/omdroid/pull/136 (`feat/panel-art-direction` → `r20/integration`),
  draft-free and green on the three gates above.
