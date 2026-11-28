# The Android keyboard follows text focus

The desktop's keyboard comes up by itself when a guest client focuses a text field, and goes away
when the field loses focus. Before this change the keyboard was only reachable from the extra-keys
bar's toggle.

Host half only: the guest sensor that writes the state file is its own stream. The interface is
fixed and documented here, not in `docs/omarchy/launch-contract.md` (that file is the guest stream's
this round).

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

- `showKeyboard()` / `hideKeyboard()`, idempotent statics: the host calls them per state record, and
  an unchanged state must never toggle the keyboard the other way. `showKeyboard()` focuses the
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

## The desktop does not reflow

The surface is the X root's size authority, so a resize while the keyboard opens changes the X
root, Hyprland reflows, and the guest's watcher can restart the shell. The activity therefore never
resizes or pans for the keyboard:

- `AndroidManifest.xml`: `android:windowSoftInputMode="stateHidden|adjustNothing"`.
- `MainActivity` sets `SOFT_INPUT_ADJUST_NOTHING` in both places that used to choose an adjust
  mode (`toggleExtraKeys`, `onWindowFocusChanged`, which between them run on create, on focus and on
  every preference change). `ADJUST_RESIZE`/`ADJUST_PAN` — the old pair, chosen by Termux:X11's
  `Reseed` preference — were the reflow. The preference stays in the submodule's settings screen but
  no longer decides anything here; the window keeps its size and the keyboard covers the bottom.
- `FullscreenWorkaround`, the fullscreen keyboard workaround that resizes the content view from a
  global layout listener, now only acts when the window actually asks for `ADJUST_RESIZE`
  (`resizesForKeyboard()`), so it stays inert under `adjustNothing` whatever `Reseed` says.

The consequence to accept: while the keyboard is up, a text field near the bottom of the desktop is
covered rather than scrolled into view. That is the price of not reflowing the whole session, and it
matches how the extra-keys bar already overlays.

## Preference

`PhoshdroidPreferences.keyboardFollowsFocus` (`keyboard_follows_focus`, default on), in a new
**Input** section of `omdroid_preferences.xml`. Off means LEAVE in both directions: the extra-keys
toggle is the only way to the keyboard again.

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

- That the watcher-driven `toggleSoftInput(SHOW_FORCED)` matches the manual button's behaviour on the
  tablet (the mechanism is the same call, but nothing here can observe it), and that the
  `isImeVisible()` gate never races a just-shown keyboard (insets land within a frame; the watcher
  reads at least 200 ms after the event).
- That `adjustNothing` keeps the X root fixed on the tablet's display with the keyboard up, and that
  `FullscreenWorkaround` really stays inert there.
- The docked and hardware-keyboard paths: both need the hardware.
