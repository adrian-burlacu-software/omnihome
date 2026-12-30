#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Omnihome direct display: carry text between Android's clipboard and the desktop's.

On direct display there is no X server in the app to hold a selection Android can see, so the
two clipboards meet in two files in the runtime dir, which the app reaches as well
(direct/DirectClipboard.kt):

  omnihome-clip-in    Android -> desktop. The app writes it (by temp name and rename) when
                      Android's clipboard changes while the desktop has focus; we `wl-copy` it.
  omnihome-clip-out   desktop -> Android. `wl-paste --watch` tells us of each new selection on
                      Hyprland; we read its text and write it here, and the app puts it on
                      Android's clipboard.

Guard: a text equal to the one last carried in either direction is dropped, so a copy does not
echo back to where it came from. Text only, capped at OMDROID_CLIPBOARD_MAX bytes (1 MiB).

usage: omnihome-clipboard.py [-v]
  -v   log every carried text's size to OMDROID_CLIPBOARD_LOG (/tmp/omdroid-clipboard.log).
"""
import ctypes
import json
import os
import re
import struct
import subprocess
import sys
import threading
import time

VERBOSE = "-v" in sys.argv[1:] or bool(os.environ.get("OMDROID_CLIPBOARD_DEBUG"))
LOG_PATH = os.environ.get("OMDROID_CLIPBOARD_LOG", "/tmp/omdroid-clipboard.log")
MAX_BYTES = int(os.environ.get("OMDROID_CLIPBOARD_MAX", "1048576"))
RUNTIME = os.environ.get("XDG_RUNTIME_DIR") or "/run/user/%d" % os.getuid()
IN_NAME, OUT_NAME = "omnihome-clip-in", "omnihome-clip-out"

lock = threading.Lock()
last = None  # the text last carried, either way


def log(text, always=False):
    if not (always or VERBOSE):
        return
    try:
        with open(LOG_PATH, "a") as fh:
            fh.write("%s clipboard: %s\n" % (time.strftime("%H:%M:%S"), text))
    except OSError:
        pass


def carry(text):
    """True when [text] is new (and is now the last carried); False for an echo or nothing."""
    global last
    with lock:
        if not text or text == last:
            return False
        last = text
        return True


def hyprland_display():
    """Hyprland's Wayland socket name, once it is up."""
    while True:
        try:
            out = subprocess.run(["hyprctl", "instances", "-j"], capture_output=True, text=True, timeout=5).stdout
            for instance in json.loads(out or "[]"):
                sock = instance.get("wl_socket")
                if sock and os.path.exists(os.path.join(RUNTIME, sock)):
                    return sock
        except (OSError, ValueError, subprocess.SubprocessError):
            pass
        names = [n for n in os.listdir(RUNTIME) if re.fullmatch(r"wayland-[0-9]+", n)]
        if names and os.environ.get("WAYLAND_DISPLAY") in names:
            return os.environ["WAYLAND_DISPLAY"]
        time.sleep(1)


def write_out(text):
    tmp = os.path.join(RUNTIME, "." + OUT_NAME + ".tmp")
    with open(tmp, "w", encoding="utf-8") as fh:
        fh.write(text)
    os.replace(tmp, os.path.join(RUNTIME, OUT_NAME))


def desktop_to_android(env):
    """Each new selection on the desktop, as text, to omnihome-clip-out."""
    while True:
        try:
            watch = subprocess.Popen(["wl-paste", "--watch", "echo", "changed"], stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL, text=True, env=env)
        except OSError as e:
            log("wl-paste unavailable: %s" % e, always=True)
            return
        for _ in watch.stdout:
            try:
                got = subprocess.run(["wl-paste", "--no-newline", "--type", "text"], capture_output=True,
                                     timeout=5, env=env)
            except (OSError, subprocess.SubprocessError):
                continue
            if got.returncode != 0 or len(got.stdout) > MAX_BYTES:
                continue  # not text (an image), or too large
            text = got.stdout.decode("utf-8", "replace")
            if carry(text):
                write_out(text)
                log("desktop -> Android, %d bytes" % len(got.stdout))
        watch.wait()
        log("wl-paste --watch ended (%s); again in 2 s" % watch.returncode, always=True)
        time.sleep(2)


def android_to_desktop(env):
    """omnihome-clip-in, each time the app writes it, onto the desktop's clipboard."""
    libc = ctypes.CDLL(None, use_errno=True)
    fd = libc.inotify_init1(os.O_CLOEXEC)
    IN_MOVED_TO, IN_CLOSE_WRITE = 0x80, 0x08
    if fd < 0 or libc.inotify_add_watch(fd, RUNTIME.encode(), IN_MOVED_TO | IN_CLOSE_WRITE) < 0:
        log("inotify unavailable: errno %d" % ctypes.get_errno(), always=True)
        return
    path = os.path.join(RUNTIME, IN_NAME)
    while True:
        data = os.read(fd, 65536)
        names = []
        while data:
            _wd, _mask, _cookie, size = struct.unpack("iIII", data[:16])
            names.append(data[16:16 + size].rstrip(b"\0").decode("utf-8", "replace"))
            data = data[16 + size:]
        if IN_NAME not in names:
            continue
        try:
            with open(path, "rb") as fh:
                raw = fh.read(MAX_BYTES + 1)
        except OSError:
            continue
        if len(raw) > MAX_BYTES:
            continue
        text = raw.decode("utf-8", "replace")
        if carry(text):
            try:
                subprocess.run(["wl-copy", "--type", "text/plain;charset=utf-8"], input=raw, timeout=5, env=env,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                log("Android -> desktop, %d bytes" % len(raw))
            except (OSError, subprocess.SubprocessError) as e:
                log("wl-copy failed: %s" % e, always=True)


def main():
    env = dict(os.environ, WAYLAND_DISPLAY=hyprland_display())
    log("bridge up on %s (direct display)" % env["WAYLAND_DISPLAY"], always=True)
    threading.Thread(target=android_to_desktop, args=(env,), daemon=True).start()
    desktop_to_android(env)
    while True:  # wl-paste missing: keep the Android -> desktop half
        time.sleep(3600)


if __name__ == "__main__":
    main()
