"""Omnihome: what wakes the guest's helpers, so they react instead of polling.

Two sources next to the X connection the helpers already select() on:

- Inotify: a file the host or the user writes (the UI mode and scale, Android's bar sizes, the
  clipboard sink, a new Hyprland instance directory). Watches are on directories, so a file
  that does not exist yet, or is replaced by a rename, is still seen.
- HyprEvents: Hyprland's event socket (`.socket2.sock`), one `event>>data` line per event. Only
  the events that can move the monitor or the layers count; the rest are read and dropped.

Both expose fileno() for select() and read() that drains without blocking. Neither raises once
built: a helper that cannot have them keeps its old polling (see Inotify.create).
"""
import ctypes
import os
import socket
import struct

IN_MODIFY = 0x002
IN_ATTRIB = 0x004
IN_CLOSE_WRITE = 0x008
IN_MOVED_FROM = 0x040
IN_MOVED_TO = 0x080
IN_CREATE = 0x100
IN_DELETE = 0x200
IN_NONBLOCK = 0o4000
IN_CLOEXEC = 0o2000000
CHANGES = IN_CLOSE_WRITE | IN_MOVED_TO | IN_MOVED_FROM | IN_CREATE | IN_DELETE | IN_ATTRIB
_HEADER = struct.Struct("iIII")


class Inotify:
    """Directory watches; read() returns the (directory, name) pairs that changed."""

    def __init__(self, fd, libc):
        self.fd = fd
        self._libc = libc
        self._dirs = {}

    @classmethod
    def create(cls):
        """An Inotify, or None when the kernel (or proot) offers none."""
        try:
            libc = ctypes.CDLL(None, use_errno=True)
            libc.inotify_init1.argtypes = [ctypes.c_int]
            libc.inotify_add_watch.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_uint32]
            fd = libc.inotify_init1(IN_NONBLOCK | IN_CLOEXEC)
        except (OSError, AttributeError):
            return None
        return cls(fd, libc) if fd >= 0 else None

    def fileno(self):
        return self.fd

    def watching(self, directory):
        return directory in self._dirs.values()

    def watch(self, directory, mask=CHANGES):
        """Watch a directory once it exists. True when it is watched."""
        if self.watching(directory):
            return True
        if not os.path.isdir(directory):
            return False
        wd = self._libc.inotify_add_watch(self.fd, directory.encode(), mask)
        if wd < 0:
            return False
        self._dirs[wd] = directory
        return True

    def read(self):
        out = []
        while True:
            try:
                data = os.read(self.fd, 65536)
            except BlockingIOError:
                break
            except OSError:
                break
            if not data:
                break
            pos = 0
            while pos + _HEADER.size <= len(data):
                wd, _mask, _cookie, length = _HEADER.unpack_from(data, pos)
                pos += _HEADER.size
                name = data[pos:pos + length].split(b"\0", 1)[0].decode("utf-8", "replace")
                pos += length
                directory = self._dirs.get(wd)
                if directory is not None:
                    out.append((directory, name))
        return out


class HyprEvents:
    """Hyprland's event socket for one instance; read() returns the relevant events seen."""

    RELEVANT = frozenset((
        "monitoradded", "monitoraddedv2", "monitorremoved", "monitorremovedv2",
        "openlayer", "closelayer", "configreloaded",
    ))

    def __init__(self, runtime):
        self.runtime = runtime
        self.sig = None
        self.sock = None
        self._buf = b""

    def fileno(self):
        return self.sock.fileno() if self.sock is not None else None

    def close(self):
        if self.sock is not None:
            try:
                self.sock.close()
            except OSError:
                pass
        self.sock = None
        self._buf = b""

    def connect(self, sig):
        """Follow instance `sig` (None closes). True when connected."""
        if sig == self.sig and self.sock is not None:
            return True
        self.close()
        self.sig = sig
        if not sig:
            return False
        path = os.path.join(self.runtime, "hypr", sig, ".socket2.sock")
        try:
            sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            sock.settimeout(1.0)
            sock.connect(path)
            sock.setblocking(False)
        except OSError:
            return False
        self.sock = sock
        return True

    def read(self):
        """The relevant event names read since last time. A closed socket is dropped
        (the next connect() reopens it), and reported as a relevant change."""
        seen = set()
        if self.sock is None:
            return seen
        while True:
            try:
                data = self.sock.recv(65536)
            except BlockingIOError:
                break
            except OSError:
                data = b""
            if not data:
                self.close()
                self.sig = None
                seen.add("closed")
                break
            self._buf += data
        *lines, self._buf = self._buf.split(b"\n")
        for line in lines:
            event = line.split(b">>", 1)[0].decode("ascii", "replace")
            if event in self.RELEVANT:
                seen.add(event)
        return seen
