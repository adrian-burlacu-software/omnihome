# Patches on the pinned submodules

`termux-x11/` and `termux-app/` are pinned to Omdroid's forks. The fixes Omnihome carries on
top of them live here as patches, and `.github/workflows/release.yml` applies them before every
release build. A patch that no longer applies fails the build instead of shipping without it.
To build locally with them:

```sh
for p in patches/termux-x11/*.patch; do git -C termux-x11 apply "../$p"; done
```

- `termux-x11/0001-soft-keyboard-shifted-characters.patch`: on-screen keyboards (Gboard,
  Samsung Keyboard) lost every shifted character. `aA_-$` arrived as `aa--4`. Shift is lost
  between the X server and Hyprland (cage on wlroots' X11 backend, Hyprland nested on cage),
  whether Termux:X11 sent text or real Shift + key presses. The patch adds `TypeAsKeys.sink`.
  The app installs `GuestTyping` there, and on-screen text, plus Backspace, Enter and arrows
  so they stay in order, goes to the guest's `omnihome-typer.py`, which types it with wtype
  straight into Hyprland: no modifier involved, so capitals, symbols, accents and emoji arrive
  as typed. Without the helper (or with modifiers held, e.g. CTRL from the special-keys bar)
  Termux:X11 sends keys itself, as key presses a US keyboard makes. Hardware keyboards keep
  their scancodes.
