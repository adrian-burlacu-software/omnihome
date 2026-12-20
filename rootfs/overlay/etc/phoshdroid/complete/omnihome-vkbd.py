#!/usr/bin/env python3
"""Omnihome: press a key combination in Hyprland as a real keyboard would.

wtype gives Hyprland a keyboard of its own whose keymap holds only the keys it types, numbered
from the first free keycode. Text arrives right that way, but Hyprland matches its key bindings
through the real keyboard's layout, where wtype's first keycode is Escape: SUPER + any key that
went through wtype ran SUPER + Escape (the system menu). And the X server path between Android
and Hyprland loses modifiers altogether.

This speaks the Wayland virtual-keyboard protocol (zwp_virtual_keyboard_v1) itself, in plain
Python, with a standard US keymap and the evdev keycodes a US keyboard sends. A combination
pressed this way is the same, to Hyprland and to apps, as one pressed on a hardware keyboard:
its bindings match, and an app sees Ctrl + C.

    omnihome-vkbd.py super+space       # the Omarchy menu
    omnihome-vkbd.py ctrl+c            # copy, in the focused app
    omnihome-vkbd.py super+shift+Return

A combination is modifier names (ctrl, alt, shift, super) and one key, joined with +: a
character a US keyboard has, or a key name (Return, Escape, Left, F5, ...). The typing helper
(omnihome-typer.py) calls press() for the Android key bar's CTRL, ALT and SUPER.
"""
import array
import os
import socket
import struct
import sys
import time

KEYMAP = b"""xkb_keymap {
  xkb_keycodes { include "evdev+aliases(qwerty)" };
  xkb_types { include "complete" };
  xkb_compat { include "complete" };
  xkb_symbols { include "pc+us+inet(evdev)" };
};
"""

# Modifier: (evdev keycode, mask in the keymap above).
MODIFIERS = {"shift": (42, 1), "ctrl": (29, 4), "alt": (56, 8), "super": (125, 64)}
ALIASES = {"control": "ctrl", "logo": "super", "meta": "super", "win": "super", "mod4": "super"}

# Characters on a US keyboard: (evdev keycode, needs Shift).
CHARS = {}
for row, first in (("1234567890-=", 2), ("qwertyuiop[]", 16), ("asdfghjkl;'`", 30), ("zxcvbnm,./", 44)):
    for i, c in enumerate(row):
        CHARS[c] = (first + i, False)
for row, first in (("!@#$%^&*()_+", 2), ("QWERTYUIOP{}", 16), ('ASDFGHJKL:"~', 30), ("ZXCVBNM<>?", 44)):
    for i, c in enumerate(row):
        CHARS[c] = (first + i, True)
CHARS["\\"] = (43, False)
CHARS["|"] = (43, True)
CHARS[" "] = (57, False)

NAMES = {
    "escape": 1, "esc": 1, "backspace": 14, "tab": 15, "return": 28, "enter": 28, "space": 57,
    "home": 102, "up": 103, "prior": 104, "pageup": 104, "left": 105, "right": 106, "end": 107,
    "down": 108, "next": 109, "pagedown": 109, "insert": 110, "delete": 111, "print": 99,
    "minus": 12, "equal": 13, "grave": 41, "comma": 51, "period": 52, "slash": 53,
}
for n in range(1, 11):
    NAMES["f%d" % n] = 58 + n
NAMES["f11"] = 87
NAMES["f12"] = 88


def parse(combo):
    """'super+shift+Return' -> (['super', 'shift'], keycode, shifted); ValueError if unknown."""
    parts = combo.split("+")
    # A '+' key itself: 'ctrl++'.
    if combo.endswith("++"):
        parts = parts[:-2] + ["+"]
    *mods, key = parts
    names = []
    for m in mods:
        m = ALIASES.get(m.lower(), m.lower())
        if m not in MODIFIERS:
            raise ValueError("unknown modifier: %r" % m)
        if m not in names:
            names.append(m)
    if len(key) == 1 and key in CHARS:
        code, shifted = CHARS[key]
    elif key.lower() in NAMES:
        code, shifted = NAMES[key.lower()], False
    else:
        raise ValueError("unknown key: %r" % key)
    if shifted and "shift" not in names:
        names.append("shift")
    return names, code


class Wayland:
    """Just enough of the Wayland wire protocol for one virtual keyboard."""

    def __init__(self, display=None):
        runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/%d" % os.getuid())
        name = display or os.environ.get("WAYLAND_DISPLAY", "wayland-0")
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(5)
        self.sock.connect(name if name.startswith("/") else os.path.join(runtime, name))
        self.next_id = 2
        self.buf = b""
        self.globals = {}

    def new_id(self):
        i = self.next_id
        self.next_id += 1
        return i

    def send(self, obj, opcode, payload=b"", fds=()):
        msg = struct.pack("<II", obj, ((8 + len(payload)) << 16) | opcode) + payload
        if fds:
            self.sock.sendmsg([msg], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, array.array("i", fds))])
        else:
            self.sock.sendall(msg)

    @staticmethod
    def string(s):
        b = s.encode() + b"\0"
        return struct.pack("<I", len(b)) + b + b"\0" * (-len(b) % 4)

    def events(self):
        while True:
            while len(self.buf) >= 8:
                obj, word = struct.unpack("<II", self.buf[:8])
                size = word >> 16
                if len(self.buf) < size:
                    break
                payload, self.buf = self.buf[8:size], self.buf[size:]
                yield obj, word & 0xFFFF, payload
            chunk = self.sock.recv(65536)
            if not chunk:
                raise ConnectionError("the compositor closed the connection")
            self.buf += chunk

    def roundtrip(self, registry=None):
        """wl_display.sync, then wait for its done; collects globals and fails on protocol errors."""
        callback = self.new_id()
        self.send(1, 0, struct.pack("<I", callback))
        for obj, opcode, payload in self.events():
            if obj == 1 and opcode == 0:  # wl_display.error
                _, code = struct.unpack("<II", payload[:8])
                n = struct.unpack("<I", payload[8:12])[0]
                raise RuntimeError("protocol error %d: %s" % (code, payload[12:12 + n - 1].decode(errors="replace")))
            if obj == registry and opcode == 0:  # wl_registry.global
                name, n = struct.unpack("<II", payload[:8])
                interface = payload[8:8 + n - 1].decode()
                self.globals[interface] = (name, struct.unpack("<I", payload[8 + n + (-n % 4):][:4])[0])
            if obj == callback and opcode == 0:  # wl_callback.done
                return

    def bind(self, registry, interface, version):
        if interface not in self.globals:
            raise RuntimeError("the compositor has no %s" % interface)
        name, offered = self.globals[interface]
        new = self.new_id()
        self.send(registry, 0, struct.pack("<I", name) + self.string(interface)
                  + struct.pack("<II", min(version, offered), new))
        return new


def press(combo, display=None):
    """Press and release one combination; raises on an unknown key or a compositor failure."""
    mods, code = parse(combo)
    wl = Wayland(display)
    try:
        registry = wl.new_id()
        wl.send(1, 1, struct.pack("<I", registry))  # wl_display.get_registry
        wl.roundtrip(registry)
        seat = wl.bind(registry, "wl_seat", 1)
        manager = wl.bind(registry, "zwp_virtual_keyboard_manager_v1", 1)
        keyboard = wl.new_id()
        wl.send(manager, 0, struct.pack("<II", seat, keyboard))  # create_virtual_keyboard
        fd = os.memfd_create("omnihome-keymap")
        try:
            os.write(fd, KEYMAP + b"\0")
            wl.send(keyboard, 0, struct.pack("<II", 1, len(KEYMAP) + 1), fds=[fd])  # keymap, xkb_v1
        finally:
            os.close(fd)
        wl.roundtrip()

        def key(k, state):
            wl.send(keyboard, 1, struct.pack("<III", int(time.monotonic() * 1000) & 0xFFFFFFFF, k, state))

        def modifiers(mask):
            wl.send(keyboard, 2, struct.pack("<IIII", mask, 0, 0, 0))

        mask = 0
        for m in mods:
            mask |= MODIFIERS[m][1]
            key(MODIFIERS[m][0], 1)
            modifiers(mask)
        key(code, 1)
        key(code, 0)
        for m in reversed(mods):
            mask &= ~MODIFIERS[m][1]
            key(MODIFIERS[m][0], 0)
            modifiers(mask)
        wl.send(keyboard, 3)  # destroy
        wl.roundtrip()
    finally:
        wl.sock.close()


def main(argv):
    if len(argv) < 2 or argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        return 0 if len(argv) >= 2 else 1
    display = os.environ.get("OMNIHOME_VKBD_DISPLAY")
    for combo in argv[1:]:
        try:
            press(combo, display)
        except (ValueError, OSError, RuntimeError, ConnectionError) as e:
            print("omnihome-vkbd: %s: %s" % (combo, e), file=sys.stderr)
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
