# Patches on the pinned submodules

`termux-x11/` and `termux-app/` are pinned to Omdroid's forks. The fixes Omnihome carries on
top of them live here as patches, and `.github/workflows/release.yml` applies them before every
release build. A patch that no longer applies fails the build instead of shipping without it.
To build locally with them:

```sh
for p in patches/termux-x11/*.patch; do git -C termux-x11 apply "../$p"; done
```

- `termux-x11/0001-soft-keyboard-shifted-characters.patch`: on-screen keyboards (Gboard,
  Samsung Keyboard) lost every shifted character. `aA_-` arrived as `aa--`. Termux:X11
  injects on-screen text through the X server's keysym path, and in this stack (X server,
  then cage on wlroots' X11 backend, then Hyprland) the temporary Shift that path presses
  never reaches the compositor. The new `TypeAsKeys` types each character as the key presses
  a US keyboard makes (`A` = Shift + A, `$` = Shift + 4), which is what a hardware keyboard
  sends and works end to end. Characters a US keyboard has no keys for (accents, other
  scripts, emoji) still use the text path. Hardware keyboards keep their scancodes.
  Assumes the guest's default US keymap.
