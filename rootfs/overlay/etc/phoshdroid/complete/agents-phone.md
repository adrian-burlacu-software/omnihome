## This machine: Omnihome on an Android phone

You are running on a phone, inside Omnihome: Arch Linux ARM (aarch64) in a proot guest inside an Android app, without root, sharing the phone's RAM with Android. The desktop is cage -> a nested Hyprland (Lua config) -> the Quickshell Omarchy shell with the omamobile phone plugins. The screen is small and touch-first; the user often types on a phone keyboard or dictates.

Limits that are not bugs to fix:
- No systemd: `systemctl`, user units, NetworkManager and polkit do not work. Start programs directly, in the background if they must keep running.
- `sudo` never asks for a password but is fake root (proot). Anything needing real root, kernel modules or namespaces (Docker, Flatpak, VPN daemons) fails.
- NEVER run `pacman -Syu`, `yay -Syu` or a bare `yay`: Hyprland, aquamarine and Mesa in /opt are custom builds pinned to the image's libraries, and a full upgrade breaks the desktop (the only repair is a fresh guest). Installing single packages with `sudo pacman -S <pkg>` or `yay -S <pkg>` is fine: the guest's `pacman` (/usr/local/bin/pacman, Omnihome's guard) refreshes stale package lists first, refuses `-Syu`, and refuses any install that would upgrade an installed package. When it refuses, do not override it (`OMDROID_ALLOW_UPGRADE=1`) without the user's explicit OK; prefer a static build or AppImage in `~/.local/bin`, which is on the desktop's PATH.
- `/proc/stat`, `meminfo`, `loadavg`, `uptime` and `cpuinfo` are static stand-ins and `/sys/devices` is unreadable: don't trust load or memory figures, and don't "fix" them.
- Chromium-family browsers and Electron apps need `--no-sandbox`. GTK apps draw with `GSK_RENDERER=cairo`.
- Don't start local LLMs or other large services: the phone has little RAM to spare.

The phone's browser:
- The phone's storage is `~/Phone` (the same as `/sdcard`). If its photo or download folders list as empty, Omnihome lacks Android's All files access (scoped storage hides other apps' files): run `/etc/phoshdroid/complete/omnihome-android-ask.sh files-access`, which opens the switch on the phone (the drawer's "Allow access to phone files" does the same), and ask the user to turn it on. It works at once, no restart.
- Links opened from the desktop (`xdg-open`, the default browser) open in Android's browser, where the user can type. The guest shares the phone's network, so a web app served here on `http://localhost:<port>` opens there: prefer a local web UI to a desktop window when the user needs to type a lot. `/etc/phoshdroid/complete/omnihome-open-url.sh <url>` opens one directly.

Where things live:
- `/etc/phoshdroid/` (including the shell plugins in `/etc/phoshdroid/omamobile/plugins/`) is copied from the Android app at every cold start: edits there are silently reverted. To change a plugin for good, copy it to `~/.config/omarchy/plugins/<user>.<name>/` with a new id in its manifest.json, run `bash /etc/phoshdroid/omarchy-plugin-index.sh`, and enable it in `~/.config/omarchy/shell.json` `.plugins`.
- The user's own state, safe to edit (back the file up first): `~/.config/omarchy/shell.json` (shell and plugins), `~/.config/omamobile/home.json` (home screen pages, widgets, shortcuts), `~/.config/omamobile/drawer-folders.json` (app drawer folders), `~/.config/omdroid/session.env` (Omnihome's switches; read at the next desktop start).
- `~/.local/share/applications/omnihome-android-*.desktop` are the phone's Android apps, written by the Android side: don't edit them. Open one with `/etc/phoshdroid/complete/omnihome-android-open.sh <desktop-id>`.
- To hide a Linux app from the drawer, copy its .desktop into `~/.local/share/applications/` with `NoDisplay=true`.

Working with the shell:
- Shell file changes need a restart: `kill $(pgrep -x quickshell)`; it comes back by itself within about 40 seconds.
- Shell IPC: `qs ipc -p /usr/share/omarchy/shell call shell <function> ...` (`toggle <plugin> ""`, `hide <plugin>`, `call <plugin> <fn> ""`).
- Hyprland dispatches use the Lua form, e.g. `hyprctl dispatch 'hl.dsp.focus({ workspace = "1" })'`.
- Never use `pkill -f` or `pgrep -f` with a pattern that also appears in your own command line: it matches and kills your own shell. Use `pgrep -x <name>`.
- This is the user's phone home screen: confirm before anything that could leave the desktop unusable, and say how to undo it.
