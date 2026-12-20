#!/usr/bin/env python3
"""Omnihome control helper: Android's Back and Home and the key bar's shortcuts, for the desktop.

Between the X server and Hyprland (cage on wlroots' X11 backend, Hyprland nested on cage)
modifiers are lost, so the host sends what needs them, and Android's Back and Home, here instead.
On-screen text goes through the IME transport (omdroid-ime.py); this helper still types text and
keys sent to it with wtype, which gives Hyprland a keymap holding the exact character.

The host (app/.../input/GuestTyping.kt) writes one line per item into the FIFO, in order:
  t <base64 utf-8>   text (no longer sent by the host)
  k <keysym name>    a key: BackSpace, Return, Left, ... (no longer sent by the host)
  b                  Android's Back: the shell's omamobile.back goes one step back (closes a
                     sheet or the drawer, else Escape to the focused app); Escape if the shell
                     does not answer
  h                  Android's Home: the desktop goes home (an empty workspace and the home
                     page), as the switcher's Home does
  s <mods> <keysym>  a shortcut from the key bar's CTRL, ALT and SUPER (mods: ctrl+alt+super,
                     shift, joined with +) on a named key: Return, Left, ...
  c <mods> <base64>  the same on a character: c super <base64 of "w">
                     Both are pressed by omnihome-vkbd.py, a virtual keyboard with real keycodes,
                     so Hyprland's bindings match and apps see Ctrl + C (wtype's keycodes are read
                     through the real layout by Hyprland's bindings; the X path loses modifiers)
Anything else is ignored. The FIFO is opened read-write so the helper never sees end-of-file and
the host can always open it while the helper runs; when the helper is gone, the host's open fails
and Termux:X11 falls back to its own path.
"""
import base64
import binascii
import fcntl
import json
import os
import re
import select
import stat
import subprocess
import sys

FIFO = os.environ.get("OMNIHOME_TYPE_FIFO", "/tmp/omdroid-host/type.fifo")
RUNTIME = os.environ.get("XDG_RUNTIME_DIR", "/run/user/1000")
WTYPE = os.environ.get("OMNIHOME_WTYPE", "wtype")
SHELL = os.environ.get("OMNIHOME_SHELL_DIR", "/usr/share/omarchy/shell")
KEY_NAME = re.compile(r"^[A-Za-z0-9_]{1,32}$")
MODS = re.compile(r"^(ctrl|alt|shift|super)(\+(ctrl|alt|shift|super)){0,3}$")
CONTROL_KEYS = {"\n": "Return", "\r": "Return", "\t": "Tab", "\b": "BackSpace"}


def log(message):
    print("omnihome-typer: " + message, file=sys.stderr, flush=True)


def ensure_fifo():
    os.makedirs(os.path.dirname(FIFO), exist_ok=True)
    try:
        st = os.lstat(FIFO)
        if stat.S_ISFIFO(st.st_mode):
            return
        os.unlink(FIFO)
    except FileNotFoundError:
        pass
    os.mkfifo(FIFO, 0o600)


def parse(line):
    """One FIFO line -> ("t", text) or ("k", name) items; nothing for anything malformed."""
    kind, _, value = line.strip().partition(" ")
    if kind == "b" and not value:
        return [("b", None)]
    if kind == "h" and not value:
        return [("h", None)]
    if kind in ("s", "c"):
        mods, _, key = value.partition(" ")
        if not MODS.match(mods):
            return []
        if kind == "s":
            return [("s", (mods, key))] if KEY_NAME.match(key) else []
        try:
            ch = base64.b64decode(key, validate=True).decode("utf-8")
        except (binascii.Error, ValueError):
            return []
        return [("s", (mods, ch))] if len(ch) == 1 and ord(ch) >= 0x20 else []
    if kind == "k" and KEY_NAME.match(value):
        return [("k", value)]
    if kind != "t":
        return []
    try:
        text = base64.b64decode(value, validate=True).decode("utf-8")
    except (binascii.Error, ValueError):
        return []
    items, run = [], []
    for ch in text:
        if ch in CONTROL_KEYS:
            if run:
                items.append(("t", "".join(run)))
                run = []
            items.append(("k", CONTROL_KEYS[ch]))
        elif ord(ch) >= 0x20 and ord(ch) != 0x7F:
            run.append(ch)
    if run:
        items.append(("t", "".join(run)))
    return items


def batches(items):
    """Consecutive items of one kind become one wtype run: texts joined, keys in sequence."""
    out = []
    for kind, value in items:
        if kind in ("b", "h", "s"):
            out.append((kind, [value]))
        elif out and out[-1][0] == kind:
            out[-1][1].append(value)
        else:
            out.append((kind, [value]))
    return [(kind, "".join(values) if kind == "t" else values) for kind, values in out]


def wtype_command(kind, value):
    if kind == "t":
        return [WTYPE, "-"], value.encode("utf-8")
    command = [WTYPE]
    for name in value:
        command += ["-k", name]
    return command, None


class Display:
    """Hyprland's own Wayland socket (cage owns another one in this session)."""

    def __init__(self):
        self.name = os.environ.get("OMNIHOME_TYPE_DISPLAY")

    def resolve(self):
        try:
            out = subprocess.run(["hyprctl", "instances", "-j"], capture_output=True, text=True, timeout=5).stdout
            for instance in json.loads(out or "[]"):
                sock = instance.get("wl_socket")
                if sock and os.path.exists(os.path.join(RUNTIME, sock)):
                    self.name = sock
                    return
        except (OSError, ValueError, subprocess.SubprocessError):
            pass
        # Fallback: the newest wayland-N socket that is not cage's wayland-0.
        names = [n for n in os.listdir(RUNTIME) if re.fullmatch(r"wayland-[1-9][0-9]*", n)]
        if names:
            self.name = max(names, key=lambda n: int(n.split("-")[1]))


def back():
    """True when the shell took the Back (omamobile.back's back(), the same as its edge swipe)."""
    try:
        done = subprocess.run(
            ["qs", "ipc", "-p", SHELL, "call", "shell", "call", "omamobile.back", "back", ""],
            capture_output=True, text=True, timeout=5)
    except (OSError, subprocess.SubprocessError) as e:
        log("back: shell unreachable: %s" % e)
        return False
    if done.returncode != 0:
        log("back: shell exit %d: %s" % (done.returncode, done.stderr.strip()[:200]))
    return done.returncode == 0


def hyprland_instance():
    """Hyprland's instance signature: the helper may start before the session exports it."""
    sig = os.environ.get("HYPRLAND_INSTANCE_SIGNATURE")
    if sig:
        return sig
    try:
        out = subprocess.run(["hyprctl", "instances", "-j"], capture_output=True, text=True, timeout=5).stdout
        for instance in json.loads(out or "[]"):
            if instance.get("instance"):
                return instance["instance"]
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return None


def home():
    """Android's Home: an empty workspace, then the home page (Launcher.qml's goHome)."""
    sig = hyprland_instance()
    env = dict(os.environ, HYPRLAND_INSTANCE_SIGNATURE=sig) if sig else None
    for command in (
        ["hyprctl", "dispatch", 'hl.dsp.focus({ workspace = "empty" })'],
        ["qs", "ipc", "-p", SHELL, "call", "shell", "call", "omamobile.home", "goHome", ""],
    ):
        try:
            done = subprocess.run(command, env=env, capture_output=True, text=True, timeout=5)
        except (OSError, subprocess.SubprocessError) as e:
            log("home: %s: %s" % (command[0], e))
            continue
        if done.returncode != 0:
            log("home: %s exit %d: %s" % (command[0], done.returncode, done.stderr.strip()[:200]))


_vkbd = None


def vkbd():
    """omnihome-vkbd.py beside this helper, loaded once (-I keeps the script's directory off the path)."""
    global _vkbd
    if _vkbd is None:
        import importlib.util
        path = os.environ.get("OMNIHOME_VKBD", os.path.join(os.path.dirname(os.path.abspath(__file__)), "omnihome-vkbd.py"))
        spec = importlib.util.spec_from_file_location("omnihome_vkbd", path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        _vkbd = module
    return _vkbd


def shortcut(display, mods, key):
    """A key bar shortcut: the virtual keyboard first, wtype with -M if that fails."""
    combo = mods + "+" + key
    for attempt in (0, 1):
        if display.name is None or attempt == 1:
            display.resolve()
        try:
            vkbd().press(combo, display.name)
            return
        except ValueError as e:
            log("shortcut %s: %s; through wtype" % (combo, e))
            break
        except Exception as e:  # a protocol or connection failure: once more on a fresh display
            log("shortcut %s: %s" % (combo, e))
    command = [WTYPE]
    for m in mods.split("+"):
        command += ["-M", {"super": "logo"}.get(m, m)]
    command += ["-k", key] if len(key) > 1 else ["-"]
    try:
        subprocess.run(command, input=key.encode() if len(key) == 1 else None, capture_output=True, timeout=10,
                       env=dict(os.environ, WAYLAND_DISPLAY=display.name or ""))
    except (OSError, subprocess.SubprocessError) as e:
        log("shortcut %s: wtype failed: %s" % (combo, e))


def run(display, kind, value):
    if kind == "s":
        for mods, key in value:
            shortcut(display, mods, key)
        return
    if kind == "h":
        home()
        return
    if kind == "b":
        for _ in value:
            if not back():
                run(display, "k", ["Escape"])
        return
    command, stdin = wtype_command(kind, value)
    for attempt in (0, 1):
        if display.name is None or attempt == 1:
            display.resolve()
        if display.name is None:
            log("no Hyprland display yet")
            return
        env = dict(os.environ, WAYLAND_DISPLAY=display.name, LC_ALL="C.UTF-8")
        try:
            done = subprocess.run(command, input=stdin, env=env, capture_output=True, timeout=10)
        except (OSError, subprocess.SubprocessError) as e:
            log("wtype failed: %s" % e)
            return
        if done.returncode == 0:
            return
        log("wtype exit %d on %s: %s" % (done.returncode, display.name, done.stderr.decode(errors="replace").strip()))


def main():
    lock = open(os.path.join(RUNTIME, "omnihome-typer.lock"), "w")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        log("already running")
        return 3
    ensure_fifo()
    fd = os.open(FIFO, os.O_RDWR | os.O_NOFOLLOW)
    display = Display()
    pending = b""
    while True:
        chunk = os.read(fd, 65536)
        # Take whatever else is already queued, so fast typing becomes few wtype runs.
        while select.select([fd], [], [], 0)[0]:
            more = os.read(fd, 65536)
            if not more:
                break
            chunk += more
        pending += chunk
        *lines, pending = pending.split(b"\n")
        if len(pending) > 65536:
            pending = b""
        items = []
        for line in lines:
            items += parse(line.decode("ascii", errors="replace"))
        for kind, value in batches(items):
            run(display, kind, value)


if __name__ == "__main__":
    sys.exit(main())
