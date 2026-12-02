# Round 21 — TensorFold branding

## What this round changes

The headless TensorFold screen now looks like TensorFold instead of a generic Material template, has a
light and a dark theme that follow the system, and the duplicate icon is gone.

## The duplicate icon

`com.phoshdroid.app` declared a second launcher entry labelled **TensorFold**, and the standalone flavour
was also labelled **TensorFold** — two identical icons on the home screen. The in-app entry is now
**Omdroid AI**; the standalone app keeps **TensorFold**. Both keep their own adaptive icon.

## Palette

Taken from TensorFold's own assets (`assets/tensorfold-logo.png`, `app/mobile/assets/icon.png`,
`app/src/assets/tensorfold-mark.png`): a neon indigo → magenta sweep over near-black navy. Tokens live once
in `TensorFoldPalette.kt` and are mirrored by `values/colors_tensorfold.xml` and
`values-night/colors_tensorfold.xml`, with a JVM test asserting the three agree.

| token | dark | light |
|---|---|---|
| background | `#05071F` | `#F6F7FC` |
| surface | `#10142F` | `#FFFFFF` |
| surfaceVariant | `#1B2145` | `#EDEFFA` |
| primary | `#4C5BF5` | `#2336B8` |
| primaryContainer | `#232B7A` | `#DFE4FF` |
| accent | `#E85D9E` | `#B02E6E` |
| onSurface | `#E8EAF6` | `#0B1030` |
| onSurfaceVariant | `#A9B0D0` | `#4A5170` |
| outline | `#2B3260` | `#C9CFE8` |
| errorSurface / onErrorSurface | `#2A1226` / `#FFD6E5` | `#FDECF2` / `#7A103D` |

The gradient is used only where no body text sits on it: the header banner, the progress bar, and the chat
page's top rule. Contrast is a test, not a judgement: every shipped text pair clears 4.5:1 (body) and 3:1
(large) in both themes, asserted in `TensorFoldBrandingTest`.

The **Not installed** rows no longer use alpha (which would erode contrast); they use a recessed `background`
fill, an `outline` stroke and `onSurfaceVariant` text with the accent on the badge.

## Light, dark, and the status bar

`Theme.Material3.DayNight` with `MODE_NIGHT_FOLLOW_SYSTEM`; the screen repaints in place when the system
theme changes, no restart.

On targetSdk 35 Android forces edge-to-edge, so `window.statusBarColor` is a no-op — and the first build
hard-coded white status icons, which left a white clock on a near-white strip in light mode (caught in a
device screenshot, not by the build). The fix is the one the brand wants anyway: the gradient now extends
behind the status bar (inset padding on the banner, per-region insets for header and content), so white
icons sit on the gradient in **both** themes, and the navigation bar follows the theme over `background`.

## The chat page

`qwen-demo-server.py` honours `prefers-color-scheme` with the same tokens — a light app opens a light page.
Still stdlib only, no remote assets. Both copies (overlay and `docs/omarchy/tech-demos/qwen/`) are updated;
`ai-mode-test.sh` continues to assert they match except the one-line header.

## The standalone icon

An original adaptive icon: indigo → magenta gradient background, a folded-facet mark in white, legible at
48 dp and monochrome-safe. TensorFold's own logo artwork is not used.

## Gates

`:app:test` (439 tests per variant, 0 failures), `:app:lintDebug`, `:app:assembleDebug`,
`:app:assembleTensorfoldDebug`, and `ai-mode-test.sh` (11/11) — all pass.

## Verified on the fold

Light and dark both captured from the device after installing the built APKs: gradient behind the status
bar, white clock and icons readable, header title clear of the bar, no content under the navigation bar,
system night mode restored to `auto` afterwards.

## Not verified

- A live chat page in the WebView under each theme: the page carries `prefers-color-scheme` and the
  stylesheet is exercised by the harness, but a light/dark capture of a running conversation needs an
  engine start and a model answer, which this round did not spend the heat on.
- Colour-blindness simulation and the wide-gamut appearance on other panels.
