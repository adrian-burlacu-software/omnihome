# Patches on the pinned submodules

`termux-x11/` and `termux-app/` are pinned to Omdroid's forks. The fixes Omnihome carries on
top of them live here as patches. CI and `.github/workflows/release.yml` apply them, in order,
before building, and a patch that no longer applies fails the build instead of shipping without
it. To build locally with them:

```sh
for p in patches/termux-x11/*.patch; do git -C termux-x11 apply "../$p"; done
```

Each patch is written against the tree the ones before it leave, so apply them in order. They
target the `lorie/` layout of Termux:X11 that Omdroid 0.0.39 pins (`10bbe3b`).

- `0001-keyboard-button-without-key-bar`: with the special-keys bar turned off (Omnihome
  Settings > Input, the default), the keyboard button is the Android keyboard's own toggle.
- `0002-desktop-started-without-the-launcher-goes-through-it` (issue #11): Android can start
  the desktop's activity in a fresh process with no session behind it (Samsung's "app updated,
  Open", a restored task); it then goes through the app's launcher instead of staying black.
  The launcher sets `MainActivity.handedOver` before it hands over.
- `0003-keyboard-button-and-keyboard-visibility`: with the special keys on, the button brings
  up the keys and the Android keyboard together, and dismisses both; `MainActivity.keyboardVisible()`
  for the app's keyboard controls.
- `0004-desktop-control-sink` (issue #7): modifiers are lost between the X server and Hyprland
  (cage on wlroots' X11 backend, Hyprland nested on cage), so the special-keys bar's CTRL, ALT
  and SUPER stay on the bar, and the next key or character goes to the desktop as a shortcut
  through `TypeAsKeys.sink`. The app installs `GuestTyping` there, which hands it to the guest's
  `omnihome-typer.py`; that presses it with a virtual keyboard of real keycodes
  (`omnihome-vkbd.py`). On-screen text itself goes through Omdroid's IME bridge
  (`ImeEditSink`), not this sink.
- `0005-back-button-is-the-desktops-back`: Android's Back is a "desktop back" action. The
  keyboard goes down if it is up, else the desktop takes one step back through its shell
  (`TypeAsKeys.Sink.back`, the helper's `b` line), else Escape.
- `0006-desktop-under-transparent-android-bars`: with Android's bars on and "Wallpaper behind
  Android's bars" set (`DesktopUnderBars.enabled`), the window draws under transparent bars and
  the display cutout. Only the keyboard and the key bar shrink the X view; what the bars and
  cutout cover of it goes to `DesktopUnderBars.listener`, and the guest keeps windows and panels
  clear of it. The key bar and its button ride above the navigation bar.
- `0007-keyboard-button-above-the-android-keyboard`: the window is not resized for the Android
  keyboard, so the keyboard button also goes up by the keyboard's height; with both keyboards
  up it sat hidden behind the Android one.

The 0.1.x/0.2.x line (branch `release-0.1`) carried older versions of these for the `app/`
layout Omdroid 0.0.37 pinned, including a wtype path for on-screen text that Omdroid's IME
bridge now replaces.
