# Brief B — Resize at IME Animation Start (`ANIM-REPORT`)

Branch: `feat/ime-anim-start` (parent commit `ba2383a`, `termux-x11` submodule branch `feat/ime-anim-start` at `ccc3034`).

## Summary of changes

- **`termux-x11/app/src/main/java/com/termux/x11/utils/ImeResizePolicy.java`** (new, pure JVM):
  - `Tracker` state machine driving the bottom IME inset across `onPrepare` -> end-state `onApplyWindowInsets` -> `onStart` -> `onProgress` -> `onEnd`, plus settled-inset and legacy visible-frame fallback selection.
  - Pure helpers: `shouldResizeForInsets`, `shouldUseLegacyFallback`, `isImeAnimation`, `clampBottomInset` (preserving `MIN_USABLE_HEIGHT_PX = 128`, matching `fit-x11.py`'s 64 px minimum after half-resolution division), `targetSurfaceHeight`, `computeLegacyFallbackBottom`, `resolveScreenSize`, and `resolveResizedScreenSize`.
- **`termux-x11/app/src/main/java/com/termux/x11/utils/FullscreenWorkaround.java`**:
  - Registers `ViewCompat.setOnApplyWindowInsetsListener` paired with `ViewCompat.setWindowInsetsAnimationCallback` (`DISPATCH_MODE_CONTINUE_ON_SUBTREE`) for `WindowInsetsCompat.Type.ime()` on the root content `FrameLayout` that owns `LorieView` and the extra-keys bar.
  - On animation start (`onPrepare` -> end-state `onApplyWindowInsets` -> `onStart`, frame 0), applies the animation's final IME bottom inset as bottom padding on the root content view instead of waiting ~250-300 ms for `getWindowVisibleDisplayFrame` to settle.
  - Keeps `mRootContent` `MATCH_PARENT` with bottom padding so its `@android:color/black` background covers the area behind the rising keyboard (avoiding light-theme flashes), rotations/display moves never stick on a stale fixed height, `LorieView` re-measures to `containerHeight - bottomInset` and fires `surfaceChanged` -> `sendWindowChange` immediately, and the bottom-anchored extra-keys bar (`terminal_toolbar_view_pager`) and summon button (`extra_keys_button`) sit directly above the keyboard.
  - Ignores per-frame `onProgress` ticks so the X root is never spammed mid-slide; reconciles cancelled or retargeted animations in `onEnd`.
  - Logs one line per real size change under tag `Phoshdroid`: `ime-resize: bottom=<px> surface=<px> container=<px> src=<anim-start|window-insets|legacy-fallback>`.
  - Adds `onConfigurationChanged()` to clear transient animation counters and re-request insets across rotation/fold/display moves.
- **`termux-x11/app/src/main/java/com/termux/x11/LorieView.java`**:
  - Delegates `getDimensionsFromSettings()` to `ImeResizePolicy.resolveScreenSize(getMeasuredWidth(), getMeasuredHeight(), ...)`, preserving exact behavior while ensuring the half-resolution path (`scaled`, `displayScale=200`) halves the *resized* measured surface.
- **`termux-x11/app/src/main/java/com/termux/x11/MainActivity.java`**:
  - Retains the `FullscreenWorkaround` instance and forwards `onConfigurationChanged()`.
  - Attaches `makeSureHelpersAreVisibleAndInScreenBounds()` to `frm`'s layout changes so mouse/stylus helper buttons clamp inside the keyboard-shrunk frame.
- **Unit tests**:
  - `app/src/test/kotlin/com/termux/x11/utils/ImeResizePolicyTest.kt` (19 JUnit 5 tests with backtick sentence names).
  - `termux-x11/app/src/test/java/com/termux/x11/utils/ImeResizePolicyTest.java` (8 JUnit 4 tests).
- **Docs**:
  - Updated `docs/omarchy/ime-text-focus-host.md` ("The desktop dodges the keyboard"). `docs/omarchy/launch-contract.md` §15 is unchanged. `omarchy-watch.py` and `complete/` were not touched.

## Requirements check

1. **Exact X root parity**: `mRootContent` bottom padding equals the unconsumed `Type.ime()` bottom inset, so `LorieView`'s measured height is `containerHeight - bottomInset` (e.g. `3200x1971` minus `700 px` keyboard -> `3200x1271`), identical to today's settled root. Ancestor-consumed insets (`rootImeBottom - dispatchedImeBottom`) are never double-subtracted.
2. **Half-resolution path**: `LorieView.getDimensionsFromSettings()` -> `ImeResizePolicy.resolveScreenSize` divides the resized surface (`3200x1271` at `displayScale=200` -> `1600x635`, not pre-keyboard `1600x985`; returns to `1600x985` on close).
3. **Extra-keys bar position**: `terminal_toolbar_view_pager` (`layout_gravity="bottom|center"`) and `extra_keys_button` (`layout_gravity="bottom|end"`) are direct children of `mRootContent`, so `paddingBottom` places them directly above the keyboard.
4. **No session restart / no shell kill**: No lifecycle or guest watcher changes; `omarchy-watch.py` and `complete/` untouched.
5. **Fail-open fallback without animation callbacks**:
   - `ViewCompat.setWindowInsetsAnimationCallback` registration is wrapped in `try/catch (Throwable)`; if registration fails or an OEM never fires animation callbacks (e.g., animations disabled or non-animating OEM IME), `ViewCompat.setOnApplyWindowInsetsListener` still handles settled `Type.ime()` insets directly (`src=window-insets`).
   - If an OEM delivers neither animation callbacks nor `Type.ime()` insets (so `hasObservedImeInsets()` remains `false`), the existing `ViewTreeObserver.OnGlobalLayoutListener` + `getWindowVisibleDisplayFrame` path (`> rootHeight / 4`, computing `containerHeight - usableHeightNow` so cutouts/ancestor padding are not double-subtracted) takes over (`src=legacy-fallback`).
   - Whenever an animation is active or `Type.ime()` insets have been observed, the legacy global-layout path yields so stale pre-settlement visible-frame readings during an open or close animation cannot revert the animation-start resize.

## Gate totals (from XML reports)

- `:termux-x11-app:testDebugUnitTest`: **13 tests, 0 failures, 0 errors, 0 skipped** (2 suites: `HardwareKeyWatchTest` 5, `ImeResizePolicyTest` 8).
- `:app:test`:
  - `testDebugUnitTest`: **315 tests, 0 failures, 0 errors, 1 skipped** (37 suites; new `ImeResizePolicyTest`: 19 tests, 0 failures, 0 errors, 0 skipped; the 1 skipped test is the pre-existing `AssetExtractorTest.extracts the real image when OMDROID_IMAGE names it()`).
  - `testReleaseUnitTest`: **315 tests, 0 failures, 0 errors, 1 skipped** (37 suites).
- `:app:lintDebug`: **0 errors, 38 warnings** (0 issues on any modified or added file).
- `:app:assembleDebug`: **BUILD SUCCESSFUL** (`app/build/outputs/apk/debug/app-debug.apk`, 33M; old APK deleted before assemble).

## Unproven (requires device verification)

- Real-device timing measurement (`adb logcat -s Phoshdroid:*` comparing `ime: ... action=SHOW|HIDE` vs `ime-resize: ... src=anim-start` and guest monitor refit timestamps) on Android 12-16 devices (e.g. HyperOS tablet and foldable) — no device/adb was available in this environment.
- Confirming on both target OEMs whether `onApplyWindowInsets` fires in frame 0 between `onPrepare` and `onStart` (`src=anim-start` in 0 frames) vs relying on `onStart` bounds (1 frame) or settled-inset fallback (`src=window-insets` / `src=legacy-fallback`).
- Visual verification of the `SurfaceView` resize during the 250-300 ms slide, the extra-keys bar position above the keyboard, half-resolution (`software` GPU mode) rendering during keyboard open/close, and cancelled mid-flight IME animations on device.
