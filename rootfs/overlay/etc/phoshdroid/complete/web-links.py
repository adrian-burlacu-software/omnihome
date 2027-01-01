#!/usr/bin/python3
"""Exchange one web URL with Android. No shell, clipboard, URL log or retry."""
import os
from pathlib import Path
import re
import socket
import struct
import sys
from urllib.parse import urlsplit

BROWSER = "/usr/share/omarchy/bin/omarchy-launch-browser"
XDG = "/usr/bin/xdg-open"
LIMIT = 8192


def valid(url):
    if (not 0 < len(url.encode("utf-8")) <= LIMIT or "\\" in url
            or any(c.isspace() or ord(c) < 32 or ord(c) == 127 for c in url)):
        return False
    try:
        parsed = urlsplit(url)
        return bool(parsed.scheme in ("http", "https") and parsed.hostname
                    and "@" not in parsed.netloc and "%" not in parsed.netloc
                    and not parsed.netloc.endswith(":") and parsed.port != 0)
    except ValueError:
        return False


def read_exact(stream, size):
    data = bytearray()
    while len(data) < size:
        chunk = stream.recv(size - len(data))
        if not chunk:
            raise OSError("incomplete reply")
        data += chunk
    return bytes(data)


def exchange(runtime, body):
    with open(runtime / "omdroid-web", "rb") as endpoint:
        name = endpoint.read(96)
    if not re.fullmatch(rb"omdroid\.web\.[0-9a-f-]{36}", name):
        raise ValueError("invalid endpoint")
    with socket.socket(socket.AF_UNIX) as stream:
        stream.settimeout(3)
        stream.connect(b"\0" + name)
        stream.sendall(struct.pack(">I", len(body)) + body)
        if body:
            return read_exact(stream, 1) == b"\x01"
        size, = struct.unpack(">I", read_exact(stream, 4))
        if not 0 < size <= LIMIT:
            raise ValueError("bad link size")
        return read_exact(stream, size).decode("utf-8")


def main(name, args):
    runtime = Path(os.environ.get("XDG_RUNTIME_DIR", "/run/user/1000"))
    if name == "web-links.py" and args == ["--receive"]:
        url = exchange(runtime, b"")
        if not valid(url):
            return 1
        # Do not recirculate an incoming URL through the Android PATH wrapper.
        os.execv(BROWSER, [BROWSER, url])
    if name not in ("xdg-open", "omarchy-launch-browser"):
        return 2
    original = XDG if name == "xdg-open" else BROWSER
    if len(args) == 1 and valid(args[0]):
        if exchange(runtime, args[0].encode("utf-8")):
            return 0
        # The host explicitly declined. Bypass the desktop-specific handler.
        original = BROWSER
    os.execv(original, [original, *args])


if __name__ == "__main__":
    try:
        sys.exit(main(Path(sys.argv[0]).name, sys.argv[1:]))
    except (OSError, ValueError):
        # Do not launch twice on an ambiguous timeout or include the URL in a traceback.
        print("Could not exchange the web link with Omdroid.", file=sys.stderr)
        sys.exit(1)
