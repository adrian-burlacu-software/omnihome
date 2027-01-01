#!/usr/bin/python3
"""Keep Hyprland off X display numbers that cage skipped on Android."""
import errno
import os
from pathlib import Path
import re
import socket
import stat


def occupied(number):
    # The abstract name is shared between apps. Never connect to another
    # server. A bind conflict is sufficient to exclude this number.
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as probe:
        try:
            probe.bind(f"\0/tmp/.X11-unix/X{number}")
        except OSError as error:
            if error.errno != errno.EADDRINUSE:
                raise
            return True
    return False


def stale(lock):
    # Only reclaim a dead X server's ordinary lock in this app's private tmp.
    fd = os.open(lock, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb", buffering=0) as src:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size != 11:
            return False
        raw = src.read(12)
        if not re.fullmatch(rb" *[0-9]+\n", raw) or not 1 < int(raw) < 2**31:
            return False
        try:
            os.kill(int(raw), 0)
        except ProcessLookupError:
            return os.path.samestat(info, lock.lstat())
        return False


def reserve(display, folder=Path("/tmp")):
    match = re.fullmatch(r":([1-9][0-9]?)(?:\.0)?", display)
    if not match or int(match[1]) > 32:
        return
    for number in range(1, int(match[1])):
        lock = folder / f".X{number}-lock"
        try:
            if not occupied(number):
                continue
            if os.path.lexists(lock):
                if not stale(lock):
                    continue
                lock.unlink()
            # session-child stays alive throughout the session or execs
            # Hyprland. The next server reclaims the usual X lock on exit.
            with lock.open("xb") as out:
                out.write(f"{os.getppid():10d}\n".encode("ascii"))
            print(f"xwayland: reserved occupied display :{number}")
        except OSError as error:
            print(f"xwayland: could not reserve :{number} ({error})")


if __name__ == "__main__":
    reserve(os.environ.get("DISPLAY", ""))
