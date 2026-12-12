#!/usr/bin/env python3
"""Client side of the Omdroid fake-root broker, shared by sudo and fakeroot.

ProotService starts a second proot of the guest with `-0` (fake root) running
/etc/phoshdroid/omdroid-rootd.py. Two commands talk to it:

  sudo      - Omarchy's scripts want root; it builds a sudo-like environment.
  fakeroot  - makepkg runs its package step as `fakeroot -- bash ... makepkg -F`;
              the shim passes its own environment through, because makepkg
              expects the build environment intact (FAKEROOTKEY above all).

The wire format is one JSON request line, then frames both ways:
struct ">BI" (channel, length) and the payload.
    0 stdin   1 stdout   2 stderr   3 exit code  4 window size  5 error text

Nothing here grants real privilege: the guest is the Android app's own uid
inside its private storage.
"""
import fcntl
import json
import os
import signal
import socket
import stat
import struct
import sys
import termios
import threading
import time
import tty

CH_STDIN = 0
CH_STDOUT = 1
CH_STDERR = 2
CH_EXIT = 3
CH_WINCH = 4
CH_ERROR = 5
MAX_FRAME = 1 << 16

DEFAULT_SOCKET = "/tmp/omdroid-root/sock"
# OMDROID_ROOTD_SOCK is the general name; OMDROID_SUDO_SOCK is what the host
# harness has always set for the sudo client, so it stays supported.
SOCKET_VARS = ("OMDROID_ROOTD_SOCK", "OMDROID_SUDO_SOCK")

# Per-session broker authentication token shared with omdroid-rootd.py.
# Inside the guest, XDG_RUNTIME_DIR (/run/user/1000) is bound to
# <prefix>/tmp/omarchy-runtime, so the default guest path maps directly to
# <prefix>/tmp/omarchy-runtime/omdroid-root.token.
DEFAULT_TOKEN_NAME = "omdroid-root.token"
TOKEN_FILE_ENV = "OMDROID_ROOTD_TOKEN_FILE"
TOKEN_FIELD = "token"
MAX_TOKEN_FILE_BYTES = 4096
STRIPPED_ENV = frozenset({"OMDROID_ROOTD_TOKEN", "OMDROID_ROOTD_TOKEN_FILE"})

_UNAUTH_LOGGED = False


def socket_path():
    for name in SOCKET_VARS:
        value = os.environ.get(name)
        if value:
            return value
    return DEFAULT_SOCKET


def default_token_path(env=None):
    environ = os.environ if env is None else env
    runtime_dir = environ.get("XDG_RUNTIME_DIR") or "/run/user/1000"
    return os.path.join(runtime_dir, DEFAULT_TOKEN_NAME)


def token_path(env=None):
    environ = os.environ if env is None else env
    explicit = environ.get(TOKEN_FILE_ENV)
    if explicit:
        return explicit
    return default_token_path(environ)


def read_session_token(path=None, env=None):
    """Read the per-session root broker token without following symlinks or logging it.

    Returns `(token, status)` where `status` is `"present"`, `"absent"`, or `"unreadable"`.
    """
    target = path if path is not None else token_path(env)
    if not target:
        return None, "absent"
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(target, flags)
    except FileNotFoundError:
        return None, "absent"
    except OSError:
        return None, "unreadable"
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            return None, "unreadable"
        if st.st_size <= 0 or st.st_size > MAX_TOKEN_FILE_BYTES:
            return None, "unreadable"
        raw = os.read(fd, MAX_TOKEN_FILE_BYTES + 1)
    except OSError:
        return None, "unreadable"
    finally:
        try:
            os.close(fd)
        except OSError:
            pass
    if len(raw) > MAX_TOKEN_FILE_BYTES:
        return None, "unreadable"
    try:
        token = raw.decode("ascii").strip()
    except UnicodeDecodeError:
        return None, "unreadable"
    if not token or any(ch.isspace() or ord(ch) < 0x21 or ord(ch) > 0x7E for ch in token):
        return None, "unreadable"
    return token, "present"


def shape_request(request, token_file=None, env=None, log=None):
    """Return a copy of `request` with the top-level `"token"` field attached when available.

    - Token file present & readable: attaches top-level `"token"` (never logged).
    - Token file absent: omits `"token"` so an unauthenticated broker keeps working,
      and logs once at INFO via `log` when provided.
    - Token file unreadable/invalid: omits `"token"` so a token-requiring broker fails closed.
    Also strips secret token env vars from forwarded `env` / `env_extra` mappings.
    """
    global _UNAUTH_LOGGED
    shaped = dict(request)
    for env_key in ("env", "env_extra"):
        mapping = shaped.get(env_key)
        if isinstance(mapping, dict):
            shaped[env_key] = {k: v for k, v in mapping.items() if k not in STRIPPED_ENV}

    resolved = token_file if token_file is not None else token_path(env)
    token, status = read_session_token(path=resolved, env=env)
    if status == "present":
        shaped[TOKEN_FIELD] = token
    else:
        shaped.pop(TOKEN_FIELD, None)
        if status == "absent" and log is not None and not _UNAUTH_LOGGED:
            _UNAUTH_LOGGED = True
            log("INFO: root broker token file absent (%s); root calls are unauthenticated" % resolved)
        elif status == "unreadable" and log is not None:
            log("WARN: root broker token file unreadable (%s); omitting token" % resolved)
    return shaped


def write_all(fd, data):
    while data:
        written = os.write(fd, data)
        data = data[written:]


def terminal_size(fd=0):
    try:
        rows, cols = struct.unpack("HHHH", fcntl.ioctl(fd, termios.TIOCGWINSZ, b"\x00" * 8))[:2]
    except OSError:
        return 0, 0
    return rows or 24, cols or 80


def tty_spec():
    """The window size to ask the broker for, or None when stdin is no tty."""
    if not os.isatty(0):
        return None
    rows, cols = terminal_size(0)
    return {"rows": rows, "cols": cols}


class Screen:
    """Raw mode on the caller's terminal, restored on every exit path."""

    def __init__(self):
        self.saved = None
        self.resized = False

    def enter(self):
        if not os.isatty(0):
            return
        try:
            self.saved = termios.tcgetattr(0)
            tty.setraw(0)
        except termios.error:
            self.saved = None

    def leave(self):
        if self.saved is None:
            return
        try:
            termios.tcsetattr(0, termios.TCSAFLUSH, self.saved)
        except termios.error:
            pass
        self.saved = None

    def window_size(self):
        rows, cols = terminal_size(0)
        return "%d %d" % (rows, cols)


def _connect_with_wake(target_path):
    """Connect to the broker socket, waking an on-demand host broker if its watcher is active."""
    client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    client.settimeout(2.0)
    try:
        client.connect(target_path)
        return client
    except OSError:
        client.close()

    if os.environ.get("OMDROID_ROOTD_WAKE", "1") == "0":
        return None
    directory = os.path.dirname(target_path)
    if not directory or not os.path.exists(os.path.join(directory, "watcher")):
        return None

    wake_file = os.path.join(directory, "wake")
    try:
        with open(wake_file, "wb") as handle:
            handle.write(b"1\n")
    except OSError:
        return None

    try:
        timeout = float(os.environ.get("OMDROID_ROOTD_WAKE_TIMEOUT", "5.0"))
    except ValueError:
        timeout = 5.0
    deadline = time.monotonic() + max(0.2, timeout)
    while time.monotonic() < deadline:
        client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        client.settimeout(2.0)
        try:
            client.connect(target_path)
            return client
        except OSError:
            client.close()
        time.sleep(0.05)
    return None


def relay(request, prog, path=None):
    """Send one request to the broker, relay its frames, return the exit code."""
    target_path = path or socket_path()
    client = _connect_with_wake(target_path)
    if client is None:
        sys.stderr.write(
            "%s: the root broker is not running (start the Omdroid session)\n" % prog
        )
        return 1
    client.settimeout(None)

    screen = Screen()

    def restore_and_exit(signum, _frame):
        screen.leave()
        raise SystemExit(128 + signum)

    def mark_resized(_signum, _frame):
        screen.resized = True

    for signum in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT, signal.SIGQUIT):
        signal.signal(signum, restore_and_exit)
    signal.signal(signal.SIGWINCH, mark_resized)

    payload = shape_request(request)
    screen.enter()
    exit_code = 1
    try:
        client.sendall(json.dumps(payload).encode("utf-8") + b"\n")
        send_lock = threading.Lock()

        def send_frame(channel, payload):
            with send_lock:
                client.sendall(struct.pack(">BI", channel, len(payload)) + payload)

        # stdin is pumped from its own thread: a fd that cannot be polled (a
        # regular file, /dev/null: epoll answers EPERM) must not break the
        # client, and a program that never reads stdin must not block us.
        def pump_stdin():
            while True:
                try:
                    chunk = os.read(0, MAX_FRAME)
                except OSError:
                    chunk = b""
                if not chunk:
                    break
                try:
                    send_frame(CH_STDIN, chunk)
                except OSError:
                    return
            try:
                client.shutdown(socket.SHUT_WR)
            except OSError:
                pass

        threading.Thread(target=pump_stdin, daemon=True).start()

        client.settimeout(0.25)
        buffer = bytearray()
        frames = []

        def parse_frames():
            while len(buffer) >= 5:
                channel, length = struct.unpack(">BI", bytes(buffer[:5]))
                if length > MAX_FRAME:
                    raise OSError("oversized frame")
                if len(buffer) < 5 + length:
                    return
                frames.append((channel, bytes(buffer[5 : 5 + length])))
                del buffer[: 5 + length]

        done = False
        while not done:
            try:
                chunk = client.recv(MAX_FRAME)
            except socket.timeout:
                chunk = None
            except OSError:
                chunk = b""
            if chunk is not None:
                if not chunk:
                    break
                buffer += chunk
                parse_frames()
                while frames:
                    channel, payload = frames.pop(0)
                    if channel == CH_STDOUT:
                        write_all(1, payload)
                    elif channel == CH_STDERR:
                        write_all(2, payload)
                    elif channel == CH_ERROR:
                        write_all(2, payload)
                    elif channel == CH_EXIT:
                        exit_code = struct.unpack(">i", payload[:4])[0]
                        done = True
                        break
            if screen.resized:
                screen.resized = False
                try:
                    send_frame(CH_WINCH, screen.window_size().encode("ascii"))
                except OSError:
                    pass
    finally:
        screen.leave()
    return exit_code
