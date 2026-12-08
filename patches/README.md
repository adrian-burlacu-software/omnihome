# Patches on the pinned submodules

`termux-x11/` and `termux-app/` are pinned to Omdroid's forks. The fixes Omnihome carries on
top of them live here as patches, and `.github/workflows/release.yml` applies them before every
release build. A patch that no longer applies fails the build instead of shipping without it.
To build locally with them:

```sh
for p in patches/termux-x11/*.patch; do git -C termux-x11 apply "../$p"; done
```

- `termux-x11/0001-soft-keyboard-shifted-characters.patch`: on-screen keyboards (Gboard,
  Samsung Keyboard) send a shifted character as its base key plus a Shift state. With
  `preferScancodes` on, Termux:X11 forwarded only the base key, so `$`, `_` and capitals
  arrived as `4`, `-` and lowercase. Soft keys that carry a printable character now go
  through the text path, which presses the modifiers the character needs. Hardware
  keyboards keep their scancodes.
