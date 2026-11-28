# The Android keyboard: a four-finger tap, and why text focus cannot drive it

Measured on the tablet: the automatic route — the keyboard coming up when a guest client focuses a
text field — cannot work here, and the keyboard is now summoned and dismissed with a four-finger
tap. The gesture is the product answer; the automatic code stays correct and inert behind a
preference that defaults to off.

Host half only: the guest sensor that writes the state file is its own stream. The interface is
fixed and documented here, not in `docs/omarchy/launch-contract.md` (that file is the guest stream's
this round).

## Device result — the automatic route is closed

The sensor and the rule work; the clients do not participate. In order:

- Hyprland in the guest *does* advertise the protocols. The sensor's `--list-globals` reports **68
  globals on `wayland-1`**, including `zwp_text_input_manager_v3 v1` and
  `zwp_input_method_manager_v2 v1`. (The 24-global list seen earlier was cage's socket;
  `wayland-omarchy` is not a socket at all.)
- Our sensor attaches and records: it bound `wayland-1`, received `activate`, and wrote `1 7 0`.
- **No installed application opts in.** Decisive test: Chromium launched with `--enable-wayland-ime`,
  a page with an autofocused `<input>`, the window kept alive, the field tapped and `abc` typed and
  visible in the box. The record stayed `0` throughout — no activate reaches an input-method client.
- One activation was seen once, `hint=0x7 purpose=0` (completion, spellcheck, autocapitalisation) —
  a search field, the shell's own Qt/Quickshell menu. It then never deactivated, leaving a stale `1`
  until the session restarted.

Every extension point (our input-method client, a Hyprland plugin hooking the same relay, anything
Omarchy-side) depends on the *client* enabling text input, so **a client-side opt-in is the only way
back to automatic**. That is why the preference below defaults to off, and why the gesture exists.

## The interface consumed

- Guest path `/run/user/1000/omdroid-text-focus`; host path
  `<prefix>/tmp/omarchy-runtime/omdroid-text-focus`. That directory is the guest's
  `XDG_RUNTIME_DIR` (`ProotCommandBuilder.runtimeDir`), and `SessionPrep` deletes it before every
  session, so no record survives a restart.
- Record: `1 <content_hint> <content_purpose>` when a text field takes focus, `0` when it loses it.
  The guest may replace the file atomically.
- Anything unreadable — missing file, empty or half-written record, unknown shape — is treated as
  `0`. "No text field" is the only safe default: it can hide a keyboard that was not wanted, never
  leave one up over a desktop nobody is typing into.

## The rule

`app/src/main/kotlin/com/phoshdroid/app/ime/ImeFocusRule.kt`, pure, and the only place the decision
lives. In order:

| preference | docked | text field | hardware keyboard | action |
|------------|--------|------------|-------------------|--------|
| off        | any    | any        | any               | LEAVE  |
| on         | yes    | any        | any               | LEAVE  |
| on         | no     | no         | any               | HIDE   |
| on         | no     | yes        | yes, not allowed  | HIDE   |
| on         | no     | yes        | no, or allowed    | SHOW   |

- **Docked leaves everything alone** rather than hiding: on a monitor the soft keyboard is not the
  natural input, and hiding on every focus change would fight the user's own toggle.
- **"allowed"** is Termux:X11's `showIMEWhileExternalConnected`; with it on, an attached hardware
  keyboard no longer blocks the soft one, which is exactly what `setExternalKeyboardConnected`
  already does inside the submodule. `MainActivity.showImeWhileExternalConnected()` exposes it so
  the host's decision and the submodule's own rule cannot disagree.
- The dock and hardware-keyboard readings are live (`DockStatusReader`), not taken at launch, so
  plugging a monitor or a keyboard mid-session takes effect.

## Watching the file

`app/src/main/kotlin/com/phoshdroid/app/ime/TextFocusWatcher.kt`, started and stopped by
`ProotService` with the session:

- `FileObserver` on the runtime dir for the file's `CREATE`, `MODIFY` and `MOVED_TO` (an atomic
  replace arrives as the last), plus one read at `start()` for a record written before the observer
  existed.
- Each event restarts a 200 ms timer and only the timer's expiry reads the file, so one write's
  burst of inotify events, and a focus bounce that settles within 200 ms, move the keyboard once.
- The callback runs on the main thread, where `InputMethodManager` and view focus belong.
- `stop()` on session end; safe twice.

## Showing and hiding

`termux-x11` (`MainActivity`), on top of `654ef17`:

- `showKeyboard()` / `hideKeyboard()`, idempotent statics: the host calls them per state record and
  the four-finger gesture calls them per tap, so a state that has not changed, or a second tap that
  should hide, must never toggle the keyboard the other way. `showKeyboard()` focuses the
  `LorieView` — which owns the activity's `InputConnection` and forwards composed text to the X
  server, unlike the extra-keys bar's text field, which only sends on its editor action — and calls
  `showSoftInput`. `hideKeyboard()` hides from the window token. Both return whether the keyboard
  ended up where asked; `isImeVisible()` reads the window's IME insets
  (`ViewCompat.getRootWindowInsets(...).isVisible(Type.ime())`) so a second call is a no-op.
- `LorieView` does not report itself as a text editor (`onCheckIsTextEditor` is not overridden), so
  `showSoftInput()` is refused for it; `showKeyboard()` therefore calls
  `toggleSoftInput(SHOW_FORCED, …)` — the call the extra-keys button has always used on this fork —
  and the `isImeVisible()` check in front of it is what makes it idempotent. Adding
  `onCheckIsTextEditor()` to `LorieView` would make every tap on the desktop a text-editor tap, so it
  stays out.
- The existing manual `toggleKeyboardVisibility()` is untouched: it is still the extra-keys bar's
  toggle and the escape hatch when the preference is off.
- Hardware keyboard: `showKeyboard()` returns false and shows nothing when
  `externalKeyboardConnected && !showIMEWhileExternalConnected`.

## The desktop dodges the keyboard

The surface is the X root's size authority, and the window now shrinks for the keyboard, so the root
shrinks with it and the desktop re-lays out above the keyboard instead of hiding behind it. (The
previous round had it the other way — `adjustNothing`, keyboard over the desktop — on the assumption
that a live root change costs a session or shell restart. The guest has handled live root changes
since the dock round, so the product decision is the resize.) Host side, the chain:

- `AndroidManifest.xml`: `android:windowSoftInputMode="stateHidden|adjustResize"` — `stateHidden`
  still keeps the keyboard closed at launch — and `MainActivity` sets `SOFT_INPUT_ADJUST_RESIZE` in
  both places that choose an adjust mode (`toggleExtraKeys`, `onWindowFocusChanged`, which between
  them run on create, on focus and on every preference change). The stock `Reseed` preference stays
  in the submodule's settings screen and does not decide this.
- `LorieView.getDimensionsFromSettings()` takes the **measured view**, never the display metrics, so
  the surface the window manager sized *is* the root. On the half-resolution path (`scaled` with
  `displayScale=200`) it halves that measured size, so a software session's root is half the
  *resized* surface and the keyboard still clears the whole desktop.
- `FullscreenWorkaround` resizes the content view from the window's visible display frame when the
  IME covers more than a quarter of it. It was gated on `ADJUST_RESIZE` last round and is live
  again: the fullscreen window (`FLAG_FULLSCREEN`, the immersive flags, content
  `fitsSystemWindows=false`) is exactly the case the platform does not reliably resize by itself
  (the bug the class exists for, linked at the top of `FullscreenWorkaround`). Its own gates hold in
  this app — `Reseed` defaults on, the launcher sets `fullscreen=true` — and it stays off under DeX.
- The extra-keys bar is an Android overlay in the same content view, anchored to its bottom; with the
  content view shrunk it ends up immediately above the keyboard, still overlaying the desktop's
  bottom row rather than shrinking it (`adjustHeightForEK` is false, as before). Nothing in the guest
  pins it: the guest's own bar is Omarchy's, at the top, and sizes itself from the screen.
- Nothing else caches a size. `TouchInputHandler` re-reads both sizes from the same surface callback
  (`handleHostSizeChanged` / `handleClientSizeChanged`), and the launcher's `DisplayGeometry`
  prediction is only the start-time `XLORIE_*` / `OMARCHY_OUTPUT_*` hint — it is never re-sent.

Guest side, the root change is an ordinary live size change (contract section 3): `fit-x11.py`
resizes cage's window to the new even-rounded root within its 1 s poll, Hyprland follows its parent,
and `omarchy-watch.py` puts the monitor back on the root if a config reload restored the start-time
mode and keeps the shell's layers in step.

## What a keyboard toggle costs

Read from the guest code; the device test below is what settles the timing.

- **A relayout per toggle, not a session restart.** `omarchy-watch.py` sees the new root
  (`root != last_root`), queries Hyprland every tick for 10 s (`HOT_S`), and `mon_is_root` goes true
  as soon as cage's window and Hyprland's monitor agree. `fit_monitor` is not needed for that — it
  exists for a config reload that puts the start-time mode back.
- **The layers are the only thing that can blink.** The bar and background must match the new logical
  size (`layers_ok`). If Quickshell re-lays them out on the monitor resize, the pass ends with
  `the desktop at WxH is whole again` and nothing restarts. If they stay stale for `STABLE_S`
  (1.5 s), the watcher runs its shell-restart remedy — capped at 3 attempts per monitor size and
  rate-limited to 6 restarts a minute, `RECOVER_WAIT` 10 s — and logs `layers do not fit ...:
  attempt N/3` first. That is the r12 stale-layer path, not the normal one; a toggle that reaches it
  is a 2-3 s shell blink.
- The root itself changes within the fit poll (`fit-x11.py` POLL 1 s) plus one frame; the Android
  side resizes on the IME inset animation.

## The four-finger gesture

Tap the desktop with four fingers, briefly, without moving them: the Android keyboard opens. Tap
the same way again and it closes. It drives the same idempotent pair the automatic route used
(`showKeyboard()` / `hideKeyboard()`), with the direction decided when the last finger lifts —
`MainActivity.isKeyboardVisible()` up means dismiss, down means summon — so a stale reading can only
repeat the current state.

- **Why four fingers.** It is the only count this fork's touch handling does not claim:
  `mouseButtonFromPointerCount` maps one, two and three fingers to left, right and middle click and
  returns `BUTTON_UNDEFINED` from four upwards, and `onScroll` holds the cursor still from three
  fingers up. A two-finger tap is already a right click and a three-finger tap a middle click; a
  two-finger tap was the first choice and had to be given up.
- **The bounds** live in `KeyboardGestureRecognizer`, a pure class with 13 JVM tests and no Android
  imports (`:termux-x11-app:testDebugUnitTest`): four fingers down within one gesture, no longer
  than Android's long-press timeout (500 ms), and the first finger never travelling further than
  twice the scaled touch slop (four fingers wobble more than one). The travelling finger is followed
  by pointer id, not by index, because the indices renumber the moment one finger lifts — reading
  the new occupant's position would reject a tap that never moved. A four-finger swipe therefore
  stays with the desktop, and so does a four-finger hold.
- **It does not disturb the touch paths.** `TouchInputHandler` feeds the recogniser after the input
  strategy and the gesture detectors have seen each event, and consumes nothing: touchMode 3 direct
  touch and the zero-motion `XI_TouchUpdate` dedup behave exactly as before. In direct-touch mode
  the guest also receives the four-finger touch itself, for which Hyprland and the applications
  have no binding.
- The preference is `keyboardGesture` in the submodule, default on, surfaced as the **Four-finger
  tap for the keyboard** row in the app's Input settings. The gesture path reads it at gesture time,
  so turning it off in the settings screen takes effect immediately.

## Preference

Both rows live in the **Input** section of `omdroid_preferences.xml`:

- `keyboard_gesture`, default **on**: the four-finger tap. It is written through to the submodule's
  `keyboardGesture` — a generated `BooleanPreference` in `Prefs.java`, so the write is a
  `putBoolean` into the file Termux:X11 actually reads (`<package>_preferences`, the same one
  `LauncherActivity` writes `touchMode` and `showIMEWhileExternalConnected` into). The settings
  screen reads that key when it opens, so the switch always shows what the submodule will do.
- `keyboard_follows_focus`, default **off**: `PhoshdroidPreferences.keyboardFollowsFocus`. It only
  fires in clients that use `zwp_text_input_v3`, and none installed here do, so it does nothing
  today; off means LEAVE in both directions, and the code stays for a client that opts in. The
  default only applies where nothing was ever stored, so an install that already toggled it keeps
  its choice.

## Evidence for the device pass

One line per settled record, tag `Phoshdroid`:

```
ime: focus=1 hint=text purpose=text action=SHOW kbd=0 docked=0 ok=true
ime: focus=0 hint= purpose= action=HIDE kbd=0 docked=0 ok=true
```

`ok` is the submodule's answer: for HIDE, whether the keyboard ended up down; for SHOW, whether the
show was requested at all (`toggleSoftInput` reports nothing synchronously, so a show that the IME
then ignores still reads `ok=true` — the visible keyboard is the real check). `kbd` and `docked` are
the live readings. With the preference off, `action=LEAVE` and no `ok` field.

## Not verified without a device

- **The gesture itself.** That four fingers on the tablet's screen arrive as `ACTION_DOWN` plus
  three `ACTION_POINTER_DOWN`s with the window focused, that the recogniser's time and slop bounds
  feel right, and that the keyboard then actually appears. The keyboard is the check, not the code
  path: `showKeyboard()` logs `suppressed, hardware keyboard attached` when
  `showIMEWhileExternalConnected` is off and a hardware keyboard is connected, which is the one
  expected reason for a recognised tap to show nothing.
- That a keyboard toggle really shrinks the X root and the desktop dodges it: that the fullscreen
  window resizes at all (the `FullscreenWorkaround` path), that a software half-resolution session
  halves the *resized* surface, and that the desktop is fully clear of the keyboard once it settles.
- **What a toggle costs on the tablet** (see "What a keyboard toggle costs"): whether the layers
  re-fit by themselves — `the desktop at WxH is whole again` in `/tmp/omarchy-watch.log` — or the
  watcher restarts the shell (`layers do not fit ...: attempt 1/3`). Two toggles in quick succession
  are worth watching too: each root change resets the per-size attempt counter, and the restart is
  rate-limited to 6 a minute.
- That the watcher-driven `toggleSoftInput(SHOW_FORCED)` matches the manual button's behaviour on the
  tablet (the mechanism is the same call, but nothing here can observe it), and that the
  `isImeVisible()` gate never races a just-shown keyboard (insets land within a frame; the watcher
  reads at least 200 ms after the event).
- The docked and hardware-keyboard paths: both need the hardware.
