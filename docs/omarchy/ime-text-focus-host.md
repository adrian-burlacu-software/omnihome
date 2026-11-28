# The Android keyboard and desktop text focus

The Android keyboard opens when a desktop application focuses a text field and closes when that
field loses focus. Nothing is tapped to make it happen, and it works the same on any Android device
because the whole chain is host-side: a guest sensor reports text focus, a watcher reads it, a pure
rule decides, and the X view asks Android for its own soft keyboard.

The chain in one line:

```
guest: omdroid-text-focus (zwp_input_method_manager_v2 client)
   -> $XDG_RUNTIME_DIR/omdroid-text-focus          ("1 <hint> <purpose>" or "0")
host:  TextFocusWatcher -> ImeFocusRule + HardwareKeyboardUse -> MainActivity.showKeyboard()
   -> the Android window resizes, the X root shrinks, the desktop dodges the keyboard
```

## What changed in this round

The previous round measured "no installed application opts in" and concluded the automatic route
could not work; the keyboard was then summoned with a four-finger tap. **Both of those are gone.**
The measurement was taken while the sensor had died with its proot (its own restart loop did not
exist yet), so it was reading a state file nothing was writing. Re-measured on the tablet:

- Chromium 151 (Arch ARM build) binds `zwp_text_input_manager_v3` and creates `zwp_text_input_v3`
  objects.
- Launched with `--ozone-platform=wayland --enable-wayland-ime`, opening its window drove the
  sensor's record `0 -> 1 4 0` (hint 4 = auto-capitalisation, purpose normal), and clicking the
  page drove it back to `0`.
- The compositor's relay works, the sensor works, and the browser opts in **once the flag is set**
  — and we control how the browser is launched.

So the gesture is removed (the recogniser, its tests and its preference), the sensor ships, the
browser is given the flag, and `keyboard_follows_focus` defaults to **on**.

## The sensor (guest side)

`omdroid-text-focus` — a passive Wayland client that binds `zwp_input_method_manager_v2`, takes the
default `wl_seat`, and writes one line to `$XDG_RUNTIME_DIR/omdroid-text-focus`. It never calls
`grab_keyboard`, so Hyprland keeps routing every key to the focused client, and it never commits a
string or a preedit: the only state it sends is empty. Records are replaced by temp file plus
`rename`, only when the content changes.

- Guest path `/run/user/1000/omdroid-text-focus`; host path
  `<prefix>/tmp/omarchy-runtime/omdroid-text-focus` — the guest's `XDG_RUNTIME_DIR`, which
  `ProotCommandBuilder.runtimeDir` names and `SessionPrep` deletes before every session, so no
  record survives a restart.
- Record: `1 <content_hint> <content_purpose>` when a text field takes focus, `0` when it loses it.
- Anything unreadable — missing file, empty or half-written record, unknown shape — parses to `0`.
  "No text field" is the only safe default: it can hide a keyboard that was not wanted, never leave
  one up over a desktop nobody is typing into.

Source `rootfs/text-focus/omdroid-text-focus.c`, built by `rootfs/build-text-focus.sh`, committed
binary in `rootfs/overlay/etc/phoshdroid/bin/`, supervisor
`rootfs/overlay/etc/phoshdroid/omdroid-text-focus-run.sh` started by `start.sh` before cage execs.
The supervisor finds the compositor itself (it probes every `wayland-*` socket, because
`WAYLAND_DISPLAY` in this session names a socket that does not exist), restarts the sensor on a lost
connection (exit 2/4) and stops on the fatal ones: 3 no `zwp_input_method_manager_v2`, 5 another
input method holds the seat, 6 no compositor offering the protocol. `--identify` and
`--list-globals` are the diagnostics. The state file is host/guest interface:
`docs/omarchy/launch-contract.md` section 15; the guest half is `docs/omarchy/ime-text-focus.md`.

## Making the browser opt in

The flag goes into Chromium's own flags file, not into our wrapper, because the desktop entry runs
`Exec=/usr/bin/chromium %U` by absolute path and `/usr/local/bin/chromium` (the `chromium-proot`
link that turns the sandbox off) cannot shadow an absolute path. That left the flags file as the one
place every launch path reads — dock, menu, `omarchy-launch-browser`, terminal.

How it was checked, from the image itself:

- `tar -tv` on `app/src/main/assets/rootfs.bin` lists `./usr/bin/chromium` as a 67,672-byte ELF: it
  is **Arch's Chromium launcher**, compiled rather than a shell script.
- `strings` on that binary prints its own help: `Chromium launcher %s -- for Chromium help, see
  'man %s'`, `Custom flags are read in order from the following files:` and the two paths it joins
  from `/etc` and `$XDG_CONFIG_HOME` (falling back to `$HOME/.config`) with the basename
  `chromium-flags.conf`.
- The image already ships `./home/omarchy/.config/chromium-flags.conf` (792 bytes: Omarchy's
  defaults, with the Android GPU path's `--use-gl=angle --use-angle=vulkan` additions) and
  `./usr/share/omarchy/config/chromium-flags.conf` (the upstream Omarchy copy).

`rootfs/overlay/etc/phoshdroid/complete/omdroid-chromium-flags.py` keeps a marked block in that
file (`apply` / `remove`, idempotent, reversible), and the complete hook's browser section runs it
once per session. `syncGuestOverlay` and the packager already carry `complete/**`, so it reaches an
installed APK on the next cold start without an image repack.

**The flag needs the Wayland platform to do anything.** The image's file pins
`--ozone-platform=x11`, and an X11 Chromium cannot reach `zwp_text_input_v3` at all: the image's
Xwayland has no text-input bridge (no `zwp_text_input_v3` in its strings, checked the same way). So
`OMDROID_CHROMIUM_WAYLAND=1` in `~/.config/omdroid/session.env` also parks those platform lines and
adds `--ozone-platform=wayland` — the configuration the tablet measurement used. It is **off by
default** because it changes how the browser renders (the image's ANGLE/Vulkan flags were tuned on
the XWayland path), and nobody has watched a Chromium window render that way on the device yet. With
it off, the browser is unchanged and the rest of the chain still works: the shell's own search field
is a Wayland client and opts in on its own.

## Watching the file (host side)

`app/src/main/kotlin/com/phoshdroid/app/ime/TextFocusWatcher.kt`, started and stopped by
`ProotService` with the session:

- `FileObserver` on the runtime dir for the file's `CREATE`, `MODIFY` and `MOVED_TO` (an atomic
  replace arrives as the last), plus one read at `start()` for a record written before the observer
  existed.
- Each event restarts a 200 ms timer and only the timer's expiry reads the file, so one write's
  burst of inotify events, and a focus bounce that settles within 200 ms, move the keyboard once.
- The callback runs on the main thread, where `InputMethodManager` and view focus belong.
- `stop()` on session end; safe twice.

## The rule

`app/src/main/kotlin/com/phoshdroid/app/ime/ImeFocusRule.kt`, pure, and the only place the decision
lives. In order:

| preference | docked | text field | hardware keyboard in use | action |
|------------|--------|------------|--------------------------|--------|
| off        | any    | any        | any                      | LEAVE  |
| on         | yes    | any        | any                      | LEAVE  |
| on         | no     | no         | any                      | HIDE   |
| on         | no     | yes        | yes, not allowed         | HIDE   |
| on         | no     | yes        | no, or allowed           | SHOW   |

- **Docked leaves everything alone** rather than hiding: on a monitor the soft keyboard is not the
  natural input, and hiding on every focus change would fight the user's own toggle.
- **"allowed"** is Termux:X11's `showIMEWhileExternalConnected`; with it on, a hardware keyboard no
  longer blocks the soft one, which is exactly what `setExternalKeyboardConnected` already does
  inside the submodule. `MainActivity.showImeWhileExternalConnected()` exposes it so the host's
  decision and the submodule's own rule cannot disagree.
- The dock state is read live (`DockStatusReader`), so plugging a monitor in mid-session takes
  effect.

## Only when it is needed: a keyboard that has typed, not one that is attached

`app/src/main/kotlin/com/phoshdroid/app/ime/HardwareKeyboardUse.kt`, pure, 7 JVM cases in
`HardwareKeyboardUseTest`. The rule is *has a hardware keyboard produced a key recently*, not *is
one attached* — attachment is wrong in both directions on real hardware:

- **A foldable's pogo keyboard** can type while `Configuration.keyboard` keeps reporting no keys, so
  "nothing attached" would show a soft keyboard over hands already typing on it.
- **A stale Bluetooth pairing** stays reported as attached while it sits in a drawer, so "something
  attached" would deny the soft keyboard for a keyboard nobody is touching.

Where the key-down reading comes from: the keys the desktop itself receives.
`HardwareKeyWatch` (submodule, `com.termux.x11.utils`) records `SystemClock.uptimeMillis()` for an
accepted key-down and `MainActivity.lastHardwareKeyDownUptime()` is the reading the host uses. It is
fed from the two places every physical key passes — `LorieView.dispatchKeyEvent` for the focused
view and `MainActivity.handleKey` for the accessibility interceptor while docked — and accepts only
a first press of a real alphabetic, non-virtual keyboard (`DockedInput.isDesktopKeyboard`), so the
extra-keys bar's synthesized keys, an IME, volume and media buttons and a held key's repeats never
count. Its 5 JVM cases are `HardwareKeyWatchTest` in the submodule.

The window is 5 minutes (`HardwareKeyboardUse.RECENT_MS`) and the rule **fails open**: a keyboard
attached but not typed on since the session started does not keep the soft keyboard away. A soft
keyboard you did not want is one tap from gone; one that was suppressed cannot be reached.

## Raising and lowering the keyboard

`termux-x11` (`MainActivity`, `LorieView`), on top of `654ef17`:

- `showKeyboard()` / `hideKeyboard()`, idempotent statics: the host calls them per state record, so
  a state that has not changed must never toggle the keyboard the other way. `showKeyboard()`
  focuses the `LorieView` — which owns the activity's `InputConnection` and forwards composed text to
  the X server, unlike the extra-keys bar's text field, which only sends on its editor action — and
  then asks with `InputMethodManager.showSoftInput(view, 0)`. `hideKeyboard()` hides from the window
  token. `isImeVisible()` reads the window's IME insets
  (`ViewCompat.getRootWindowInsets(...).isVisible(Type.ime())`), which is what makes a second call a
  no-op.
- **`LorieView.onCheckIsTextEditor()` returns true**, which is what lets `showSoftInput` answer at
  all: `InputMethodManager` refuses a view that does not report itself as a text editor. That is the
  portable request — the platform's own text-focus path rather than a forced toggle. When it
  returns false (no window focus at that instant, an IME that declines), `showKeyboard()` falls back
  to `toggleSoftInput(SHOW_FORCED, ...)`, the call the extra-keys button has always used on this
  fork.
- The existing manual `toggleKeyboardVisibility()` is untouched: it is still the extra-keys bar's
  toggle and the way to the keyboard in a terminal.
- Hardware keyboard: `showKeyboard()` returns false and shows nothing when
  `externalKeyboardConnected && !showIMEWhileExternalConnected`.

## The desktop dodges the keyboard

The surface is the X root's size authority, and the window shrinks for the keyboard, so the root
shrinks with it and the desktop re-lays out above the keyboard instead of hiding behind it. (An
earlier round had it the other way — `adjustNothing`, keyboard over the desktop — on the assumption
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
  IME covers more than a quarter of it. The fullscreen window (`FLAG_FULLSCREEN`, the immersive
  flags, content `fitsSystemWindows=false`) is exactly the case the platform does not reliably
  resize by itself (the bug the class exists for, linked at the top of `FullscreenWorkaround`). Its
  own gates hold in this app — `Reseed` defaults on, the launcher sets `fullscreen=true` — and it
  stays off under DeX.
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

## Preference

One row, in the **Input** section of `omdroid_preferences.xml`: `keyboard_follows_focus`, default
**on** (`PhoshdroidPreferences.keyboardFollowsFocus`). It is the whole mechanism's switch: off means
LEAVE in both directions, and the keyboard then only moves when the extra-keys bar's button or
another Android app asks for it. Off is the right choice for a user who types mostly in terminals;
the summary says so. The default only applies where nothing was ever stored, so an install that
already toggled it keeps its choice.

## Evidence for the device pass

One line per settled record, tag `Phoshdroid`:

```
ime: focus=1 hint=0 purpose=0 action=SHOW kbd=0 typed=-1s docked=0 ok=true
ime: focus=0 hint= purpose= action=HIDE kbd=1 typed=12s docked=0 ok=true
```

`kbd` is `HardwareKeyboardUse` (a keyboard in use, not merely attached) and `typed` is the age of
the last hardware key-down in seconds (`-1` when none has been seen this session), so one line
settles why the keyboard did or did not move. `ok` is the submodule's answer: for HIDE, whether the
keyboard ended up down; for SHOW, whether the show was requested at all (`showSoftInput` and the
toggle report nothing synchronously, so a show that the IME then ignores still reads `ok=true` — the
visible keyboard is the real check). `docked` is the live dock reading. With the preference off,
`action=LEAVE` and no `ok` field.

## Not verified without a device

- **That `showSoftInput(view, 0)` is accepted on the tablet.** It is the portable request and the
  view now reports itself as a text editor, but only the device can say whether the IME raises the
  keyboard on the first call; the fallback's log line
  (`showKeyboard: showSoftInput declined, falling back to the toggle`) is what a failed first call
  leaves behind, and the visible keyboard is the check either way.
- That a keyboard toggle really shrinks the X root and the desktop dodges it: that the fullscreen
  window resizes at all (the `FullscreenWorkaround` path), that a software half-resolution session
  halves the *resized* surface, and that the desktop is fully clear of the keyboard once it settles.
- **What a toggle costs on the tablet** (see "What a keyboard toggle costs"): whether the layers
  re-fit by themselves — `the desktop at WxH is whole again` in `/tmp/omarchy-watch.log` — or the
  watcher restarts the shell (`layers do not fit ...: attempt 1/3`). Two toggles in quick succession
  are worth watching too: each root change resets the per-size attempt counter, and the restart is
  rate-limited to 6 a minute.
- **The browser half.** Whether a Chromium in this image renders correctly with
  `OMDROID_CHROMIUM_WAYLAND=1` (the flag is live only then), and whether the record follows its text
  fields. The shell's own search field is the client that needs no switch at all.
- The docked path and the hardware-keyboard window: both need the hardware.

## Next round (deliberately not built)

The Hyprland-IPC active-window fallback: ask Hyprland for the focused window (`hyprctl -j
activewindow`) and consult a list of known text-entry apps, so terminals and applications that never
opt in get the keyboard too. It is a heuristic where this round is a signal, so it belongs on top of
a proven chain, not instead of one. The state file stays the source for any client that does opt in;
nothing here would need to change for the fallback to feed the same `ImeFocusRule`.
