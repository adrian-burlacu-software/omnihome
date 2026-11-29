# The text-focus state file (guest -> host)

On a phone the Android keyboard has to be summoned by hand from the extra-keys bar, because the
host cannot see whether anything inside the guest wants text input. `omdroid-text-focus` is a
passive Wayland client inside the guest session that answers that one question in a small state
file the host already has a bind mount for.

- guest: `/run/user/1000/omdroid-text-focus` (`XDG_RUNTIME_DIR`), the second producer's
  `/run/user/1000/omdroid-text-focus-a11y`, and the third producer's
  `/run/user/1000/omdroid-text-focus-cursor`
- host: `<prefix>/tmp/omarchy-runtime/omdroid-text-focus` (plus `...-a11y` and `...-cursor`)

The file is part of the host/guest interface: `docs/omarchy/launch-contract.md` section 15.

## Record format

One line, replaced atomically (temporary file plus `rename`), never edited in place:

| content | meaning |
|---|---|
| `1 <content_hint> <content_purpose>\n` | a text field has focus |
| `0\n` | nothing has text focus |

`content_hint` is the `zwp_text_input_v3` content-hint bitfield, decimal: `0x1` completion, `0x2`
spellcheck, `0x4` auto-capitalization, `0x8` lowercase, `0x10` uppercase, `0x20` titlecase, `0x40`
hidden text, `0x80` sensitive data, `0x100` latin, `0x200` multiline.

`content_purpose` is the content-purpose enum, decimal: `0` normal, `1` alpha, `2` digits, `3`
number, `4` phone, `5` url, `6` email, `7` name, `8` password, `9` pin, `10` date, `11` time, `12`
datetime, `13` terminal.

Both values are what the client sent with its `enable` request (an application that sets neither
yields `1 0 0`). They let the host pick a keyboard layout: `1 192 8` is a password field
(`hidden_text | sensitive_data`, purpose `password`), `1 0 5` a URL bar.

The writer is idempotent: an identical record is not rewritten, so a reader watching the file sees
one event per real change. A missing file means `0` (the host wipes `XDG_RUNTIME_DIR` before every
session and the sensor writes `0` as soon as it connects).

## Who writes it, who reads it

- **Guest, accessibility half**: `/etc/phoshdroid/bin/omdroid-text-focus-a11y`, source
  `rootfs/text-focus-a11y/omdroid-text-focus-a11y.c`, built by `rootfs/build-text-focus-a11y.sh`.
  It subscribes to AT-SPI `object:state-changed:focused`, keeps only text roles that are
  `ATSPI_STATE_EDITABLE`, and writes the same record shape to the `-a11y` file, with the hint and
  purpose derived from the accessible role (entry/text/document text `1 0 0`, terminal `1 0 13`,
  password text `1 192 8`). It runs inside the session bus and is supervised by
  `omdroid-text-focus-a11y-run.sh`; `docs/omarchy/ime-text-focus-host.md` has the bus setup and the
  coverage matrix.
- **Guest, text-input half**: `/etc/phoshdroid/bin/omdroid-text-focus`, source `rootfs/text-focus/omdroid-text-focus.c`,
  built by `rootfs/build-text-focus.sh` (the committed binary is in `rootfs/overlay/etc/phoshdroid/bin/`).
  It binds `zwp_input_method_manager_v2`, takes the default `wl_seat` and creates one input method.
  Hyprland then sends, in this order (Hyprland `v0.56.1`, `src/managers/input/InputMethodRelay.cpp`
  `activateIME` -> `src/managers/input/TextInput.cpp` `commitStateToIME` ->
  `src/protocols/InputMethodV2.cpp` `done`):

  ```
  activate -> surrounding_text -> text_change_cause -> content_type -> done
  ```

  The record is written on `done` (so it carries the content type that follows `activate`) and on
  `deactivate` immediately. On start and on exit (signal, lost display, fatal error) it writes `0`.
- **Guest, cursor-shape third source**: `/etc/phoshdroid/bin/omdroid-text-focus-cursor.so`,
  source `rootfs/text-focus-cursor/`, built by `rootfs/build-text-focus-cursor.sh` and loaded into
  Hyprland by `/etc/phoshdroid/bin/omdroid-text-focus-cursor-run.sh` (started from `start.sh`
  before cage execs). It watches the focused client's cursor shape across three channels and writes
  the same record format (`1 0 0\n` for an I-beam / text cursor, `0\n` otherwise, on start and on
  exit/unload) to `$XDG_RUNTIME_DIR/omdroid-text-focus-cursor` (overridable via
  `OMDROID_TEXT_FOCUS_CURSOR_PATH`). See "Cursor-shape third source (X11 and Wayland)" below.
- **Host**: the IME controller in `ProotService` reads the state files and raises or lowers the
  Android keyboard. That side is a separate stream; note that on base `394db61`
  `TextFocusWatcher.kt` watches only `omdroid-text-focus` and `omdroid-text-focus-a11y`, so the
  host stream must include `omdroid-text-focus-cursor` in its watched set to consume the third
  file automatically.

## How it runs

`start.sh` starts the supervisor in the background next to the ready/resize watcher, before cage
execs, so nothing blocks the session:

```bash
bash /etc/phoshdroid/omdroid-text-focus-run.sh &
```

`omdroid-text-focus-run.sh` makes the binary executable (the APK overlay sync only marks `.sh` and
`.py` files) and keeps it alive; it holds no display name and waits for nothing, because the sensor
finds its compositor itself. It logs one line per start and per state change to
`/tmp/omarchy-session.log`:

```
omdroid-text-focus: using display wayland-1 (offers zwp_input_method_manager_v2)
omdroid-text-focus: watching /run/user/1000/omdroid-text-focus
omdroid-text-focus: activate
omdroid-text-focus: deactivate
text-focus: sensor exited rc=4; restarting in 2 s
```

**Which compositor it attaches to.** `WAYLAND_DISPLAY` is a fiction in this session: `start.sh`
exports `wayland-omarchy` and no socket by that name exists. cage owns `wayland-0` (the image's cage
imports only `wl_display_add_socket_auto`, and it rewrites `WAYLAND_DISPLAY` for its child), and
Hyprland takes the first free `wayland-N` from 1 upwards (`src/Compositor.cpp`, "avoid using 0"), so
`wayland-1`. The sensor therefore probes every `wayland-*` socket in `XDG_RUNTIME_DIR`, newest number
first, and keeps the first that advertises `zwp_input_method_manager_v2`; started from `start.sh` it
can find only cage for the first seconds, so it keeps looking for up to 60 s before giving up (exit
6). An explicit `--display` skips discovery.

Exit codes, and what the supervisor does with them:

| code | meaning | supervisor |
|---|---|---|
| 0 | asked to stop | stops |
| 1 | usage error, `--self-test` failure, `XDG_RUNTIME_DIR` unset | stops a hand-run; the session copy never hits it |
| 2 | the display it was told to use is not reachable yet | retries |
| 3 | the given display does not offer `zwp_input_method_manager_v2` | logs once and stops |
| 4 | the display connection was lost | the sensor reconnects in place; the supervisor restarts it if it dies |
| 5 | another input method already holds the seat | logs once and stops |
| 6 | no socket in `XDG_RUNTIME_DIR` offered the protocol in the 60 s discovery window | stops |

## Why typing is untouched

The sensor is an observer, and the protocol allows that:

- It never calls `grab_keyboard`. Hyprland forwards keys to an input method only through a grab
  (`src/managers/input/InputManager.cpp` `onKeyboardKey`: `HASIME = IME && IME->hasGrab()`), so
  every key still reaches the focused client exactly as before.
- It never sends `commit_string`, `set_preedit_string` or `delete_surrounding_text`. The only
  request it sends is `commit` with empty pending state after the `done` event, which is what the
  protocol expects the input method to answer; an empty commit applies no text, no preedit and no
  deletion (`TextInput.cpp` `updateIMEState` only acts on fields that were committed).
- It never creates a popup surface (`get_input_popup_surface`) and never requests a text-input
  rectangle, so it has no UI of its own and nothing to place.

What it observes is the text-input protocol, so it sees exactly the clients that use it: GTK3 and
GTK4 entries (nautilus, GTK dialogs), Qt 6 Wayland widgets, and Chromium's own text fields (the
omnibox). Terminals such as foot do not enable text-input-v3, and XWayland applications never
send it, so focusing a terminal does not move the file. That is a property of those clients, not
of the sensor.

## Known issue: something in the shell holds a text input

Measured on the tablet: at rest the record sits at `1 7 0` and never returns to `0` (hint `0x7` is
`completion | spellcheck | auto_capitalization`, purpose `normal`). Something in the Omarchy shell
holds one text input enabled permanently — the `omarchy-menu` layer surface is the visible
candidate — and Hyprland relays exactly one input method's worth of state, so the shell's input is
what the sensor sees. `--identify` cannot name it: input-method-unstable-v2 carries no client id,
no surface and no seat focus, and its hint/purpose match an ordinary empty field. Until this is
understood, a host should not raise the keyboard on `1` alone.

## Running it by hand (device proof)

An install whose APK does not carry the sensor yet needs the binary in the guest first. The
extracted tree's `/tmp` is the host's `<prefix>/tmp`, which the live session sees as `/tmp`:

```bash
export TABLET_SERIAL=<adb serial>
docs/omarchy/tools/gpush.sh rootfs/overlay/etc/phoshdroid/bin/omdroid-text-focus /tmp/omdroid-text-focus
```

`gpush.sh` copies over adb and leaves the file at 644, so chmod it in the guest. A hand test from
`/tmp` is enough; with the APK carrying the sensor, `start.sh` starts it from
`/etc/phoshdroid/bin/omdroid-text-focus`.

Then, in a guest terminal (foot):

```bash
chmod 755 /tmp/omdroid-text-focus && /tmp/omdroid-text-focus --verbose
```

and in a second terminal, or from the host with
`docs/omarchy/tools/gx.sh 'cat /run/user/1000/omdroid-text-focus'`:

```bash
cat /run/user/1000/omdroid-text-focus
```

Focus a Chromium address bar, a nautilus search field or any GTK/Qt entry: the file flips to
`1 <hint> <purpose>`; leave the field and it returns to `0`. Typing in the field must keep working
throughout.

Two diagnostics write nothing. `--identify` logs, per activate, what the protocol reveals — hint and
purpose by name, whether `surrounding_text` arrived and how many bytes, the change cause — and says
plainly that it cannot name the client:

```bash
/tmp/omdroid-text-focus --identify
```

`--list-globals` prints every global a display announces with a final `total=<n>`; it is how a
socket that belongs to the wrong compositor is told apart:

```bash
/tmp/omdroid-text-focus --list-globals --display wayland-1
```

A session started from an APK that already carries this sensor runs one copy, and Hyprland allows
one input method per seat, so a second copy exits `5` (`unavailable`). Stop the supervised copy
first, then run it by hand:

```bash
pkill -f omdroid-text-focus-run.sh; pkill -x omdroid-text-focus
```

## Build and self-test

```bash
./rootfs/build-text-focus.sh            # imports the guest image as an arm64 container
./rootfs/build-text-focus.sh --keep     # leaves the builder container for the next run
```

The script installs gcc into the container on first use (the image ships none), generates the
protocol code with the image's `wayland-scanner`, compiles with `-Wall -Wextra -Werror`, and runs
the freshly built aarch64 binary with `--self-test` inside the image under qemu-user before copying
it into the tree. The same self-test runs anywhere:

```bash
rootfs/overlay/etc/phoshdroid/bin/omdroid-text-focus --self-test
self-test: PASS (record writer: create, idempotent repeat, atomic replace, deactivate, no temp file left)
```

It needs no compositor: it exercises the record writer the sensor uses (create, identical repeat
not rewritten, atomic inode replacement, deactivate record, no temporary file left).

## Limits

- One input method per seat: with `fcitx5` or another IME running in the guest, the sensor gets
  `unavailable` and stops (exit 5). It does not take the seat away from an IME.
- Observation only: the sensor raises and lowers a keyboard, it never composes text. A real IME in
  the guest would need its own client.
- Clients that do not speak `zwp_text_input_v3` (terminals, XWayland) are invisible to it.
- XWayland apps reach Hyprland over X, so even a GTK app there is not observed.

## Cursor-shape third source (X11 and Wayland)

XWayland in the pinned guest image (`xorg-xwayland 24.1.13-1`) has zero `zwp_text_input_v3`
strings and zero `wp_cursor_shape_v1` strings, and the AT-SPI route has not yet fired on a device,
leaving X11 applications (Brave, Chromium on X11, Electron, older X11 toolkits) invisible to both
prior sensors. The cursor-shape plugin closes that gap by treating an I-beam cursor on the focused
client as a text-focus signal and writing `$XDG_RUNTIME_DIR/omdroid-text-focus-cursor` in the exact
same record shape (`1 0 0\n` / `0\n`, atomic temp-file + `rename`, no rewrite when unchanged,
`0\n` on start and on exit/unload).

### How it observes cursors without `CFunctionHook`

Disassembly of `/opt/omarchy-android/hyprland/bin/Hyprland` (`_ZN13CFunctionHook4hookEv`) shows
that `CFunctionHook::hook()` is a 2-instruction stub (`mov w0, #0; ret`) on aarch64. The plugin
therefore uses zero binary trampolines and subscribes solely to Hyprland's public `CSignalT`
events, with a re-entrancy guard and zero per-frame hooks or hot-path heap allocations:

1. **Wayland `wp_cursor_shape_v1`** (`PROTO::cursorShape->m_events.setShape`): matches
   `WP_CURSOR_SHAPE_DEVICE_V1_SHAPE_TEXT` (`9`, `text`) and
   `WP_CURSOR_SHAPE_DEVICE_V1_SHAPE_VERTICAL_TEXT` (`10`, `vertical-text`) for Wayland-native
   clients (Qt 6, GTK4, Chromium/Electron on Wayland, Quickshell).
2. **Wayland `wl_pointer::set_cursor` SHM buffer** (`g_pSeatManager->m_events.setCursor` plus the
   cursor surface's `commit` and `destroy` signals): `/usr/local/bin/Xwayland` runs with `-shm`, so
   every XWayland cursor arrives as an `Aquamarine::BUFFER_TYPE_SHM` pixel buffer (and legacy
   Wayland clients such as GTK3 use the same path). At `pluginInit`, the plugin parses all sizes of
   `text`, `vertical-text`, `xterm`, `ibeam`, and `text_cursor` from the guest's installed Xcursor
   themes (`Adwaita` ships 6 sizes each for `text` and `vertical-text` = 12 hashes, verified against
   all 33 non-text cursor files in `Adwaita` with 0 collisions) and compares incoming SHM cursor
   buffers via 64-bit FNV-1a hash with zero allocations.
3. **Async XWayland XFixes cursor name** (`xfixes_watcher.cpp`): a dedicated worker thread connects
   to XWayland's X11 `DISPLAY` (skipping `PHOSHDROID_XDISPLAY`, i.e. `:0` Xlorie), pre-interns the
   canonical I-beam atom names (`text`, `vertical-text`, `xterm`, `ibeam`, `i-beam`, `text_cursor`,
   `caret`, and the legacy `028006030e0e7ebffc7f7070c0600140` alias) once, and listens for
   `XCB_XFIXES_CURSOR_NOTIFY` (`ev->name` is carried inline in the event, so zero X11 roundtrips
   happen per cursor change). It communicates back to Hyprland's `wl_event_loop` via a lock-free
   `std::atomic` and a non-blocking pipe, so Hyprland's main thread never calls blocking XCB I/O and
   cannot deadlock XWayland. This catches X11 apps whose cursor pixels were scaled or themed outside
   `Adwaita` but still named via `XFixesSetCursorName` (including `libXcursor` and `XCreateFontCursor`).

### Focus rules and coverage

- **Only the focused client drives focus**: cursor changes from background/unfocused clients are
  cached but never raise `1 0 0\n` unless keyboard focus moves to that client while the pointer is
  on it (handling tap-to-focus into an unfocused window where `setCursor` arrives just before
  `keyboard.focus`).
- **Hiding the cursor while typing holds state**: a NULL `set_cursor` surface or an all-transparent
  SHM buffer does not drop `1 0 0\n` back to `0\n`, so apps that hide the pointer on keypress do not
  dismiss the Android keyboard mid-sentence.
- **Any visible non-text cursor, focus change, compositor exit, or plugin unload** writes `0\n`.
- **Coverage gaps**:
  - Cursor shape cannot distinguish password fields or URL bars, so every match emits `1 0 0\n`
    (normal text field; when a11y or `zwp_text_input_v3` also fires, those carry richer hints).
  - X11 clients that render a completely custom unnamed bitmap cursor outside the installed theme
    and without `XFixesSetCursorName` are not matched.
  - Under direct touch (`touchMode = "3"`), a client that consumes XI2 touch without triggering
    pointer motion or a cursor update may not change the cursor shape; this must be checked on a
    device (see `X11-FOCUS-REPORT.md`).
  - Terminals or custom toolkits that keep a default arrow cursor do not trigger it.

### Hard disable switch and supervision

- **Env switch**: set `OMDROID_TEXT_FOCUS_CURSOR=0` in `~/.config/omdroid/session.env` to turn the
  third sensor off completely. It is checked in three places: `start.sh` skips launching the
  supervisor, `omdroid-text-focus-cursor-run.sh` exits 0 without calling `hyprctl`, and
  `pluginInit()` registers zero listeners and starts zero threads even if loaded by hand.
- **Supervision**: `/etc/phoshdroid/bin/omdroid-text-focus-cursor-run.sh` waits up to 60 s for the
  newest `$XDG_RUNTIME_DIR/hypr/*/.socket.sock`, loads `/etc/phoshdroid/bin/omdroid-text-focus-cursor.so`
  via `/opt/omarchy-android/hyprland/bin/hyprctl plugin load`, stops immediately on fatal ABI or
  permission errors (resetting the state file to `0\n`), and watches for Hyprland restarts (such as
  the KGSL-to-software fallback). Placing both the `.so` and supervisor under `/etc/phoshdroid/bin/`
  keeps `rootfs/package-omarchy-rootfs.sh` and `app/build.gradle.kts` (`bin/**`) in lockstep.

### ABI fragility (read before upgrading Hyprland or the bundle)

Hyprland plugins run in-process inside the compositor and link directly against its C++ ABI and
internal headers. **A plugin crash takes Hyprland and the entire guest session down with it**, and
Hyprland refuses any `.so` whose ABI hash does not match byte for byte:

| Property | Pinned value in `omarchy-android-aarch64-0.1.1.bundle.tar` |
|---|---|
| Target binary | `/opt/omarchy-android/hyprland/bin/Hyprland` (NOT `/usr/bin/Hyprland`) |
| Hyprland version | `v0.56.1-1-g5c897c03`, commit `5c897c03500d98ff6be4d04663a6217f25601a62` |
| Version ABI string | `5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6` |
| Compiler | `g++ (GCC) 16.1.1 20260430` (exact match with Hyprland's `.comment` section) |
| Header pkg-config | `/opt/omarchy-android/hyprland/share/pkgconfig/hyprland.pc` |

- Stock `/usr/bin/Hyprland` in the same image is commit `5c9377c15f85c50648f35ca5a213754f95b93ca0`
  and has a different ABI string; compiling against `/usr/share/pkgconfig/hyprland.pc` produces a
  plugin that `/opt/omarchy-android/hyprland/bin/Hyprland` rejects at load time.
- Any upstream bundle update, Hyprland patch/rebuild, or `aquamarine`/`hyprutils`/`hyprgraphics`/
  `hyprcursor`/`hyprlang`/`libstdc++` ABI bump invalidates the committed `.so`. Re-run
  `./rootfs/build-text-focus-cursor.sh` against the updated image whenever any of those change.
- If a stale `.so` is ever paired with a newer Hyprland, `CPluginSystem::loadPluginInternal`
  rejects `__hyprland_api_get_client_hash()` before `pluginInit` executes, and the supervisor logs
  the fatal error, writes `0\n`, and exits cleanly without crashing the compositor.

### Build and in-image self-test

```bash
./rootfs/build-text-focus-cursor.sh            # builds in arm64 guest container, runs all 3 gates
./rootfs/build-text-focus-cursor.sh --keep     # keeps the builder container for iteration
```

The build script compiles against `/opt/omarchy-android/hyprland/share/pkgconfig/hyprland.pc` with
`-std=c++23 -Wall -Wextra -Werror` and passes three in-image gates under qemu-user before copying
the `.so` into `rootfs/overlay/etc/phoshdroid/bin/`: (1) standalone harness `--self-test` (record
writer, Adwaita theme hashes with 0 false positives, state machine), (2) `--probe-plugin` (`dlopen`
metadata check verifying `pluginAPIVersion() == "0.1"`, exact ABI string match, and
`OMDROID_TEXT_FOCUS_CURSOR=0` init/exit), and (3) zero unresolved strong dynamic symbols against
`/opt/omarchy-android/hyprland/bin/Hyprland` and the image's runtime libraries.
