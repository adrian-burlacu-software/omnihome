# The text-focus state file (guest -> host)

On a phone the Android keyboard has to be summoned by hand from the extra-keys bar, because the
host cannot see whether anything inside the guest wants text input. `omdroid-text-focus` is a
passive Wayland client inside the guest session that answers that one question in a small state
file the host already has a bind mount for.

- guest: `/run/user/1000/omdroid-text-focus` (`XDG_RUNTIME_DIR`)
- host: `<prefix>/tmp/omarchy-runtime/omdroid-text-focus`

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

- **Guest**: `/etc/phoshdroid/bin/omdroid-text-focus`, source `rootfs/text-focus/omdroid-text-focus.c`,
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
- **Host**: the IME controller in `ProotService` reads the file and raises or lowers the Android
  keyboard. That side is a separate stream; this document and the contract section define the file
  only.

## How it runs

`start.sh` starts the supervisor in the background next to the ready/resize watcher, before cage
execs, so nothing blocks the session:

```bash
bash /etc/phoshdroid/omdroid-text-focus-run.sh &
```

`omdroid-text-focus-run.sh` waits for the Wayland socket (`$XDG_RUNTIME_DIR/$WAYLAND_DISPLAY`),
makes the binary executable (the APK overlay sync only marks `.sh` and `.py` files) and keeps it
alive. It logs one line per start and per state change to `/tmp/omarchy-session.log`:

```
text-focus: waiting for /run/user/1000/wayland-omarchy
omdroid-text-focus: watching /run/user/1000/omdroid-text-focus on display wayland-omarchy
omdroid-text-focus: activate
omdroid-text-focus: deactivate
text-focus: sensor exited rc=4; restarting in 2 s
```

Exit codes, and what the supervisor does with them:

| code | meaning | supervisor |
|---|---|---|
| 0 | asked to stop | stops |
| 1 | usage error, `--self-test` failure, `XDG_RUNTIME_DIR` unset | stops a hand-run; the session copy never hits it |
| 2 | no Wayland display yet | retries (it waits for the socket first, so this is a short race) |
| 3 | the compositor does not offer `zwp_input_method_manager_v2` | logs once and stops |
| 4 | the display connection was lost | the sensor reconnects in place; the supervisor restarts it if it dies |
| 5 | another input method already holds the seat | logs once and stops |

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
