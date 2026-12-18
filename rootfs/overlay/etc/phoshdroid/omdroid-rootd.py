#!/usr/bin/env python3
"""omdroid-rootd: the fake-root broker behind Omdroid's `sudo`.

Started by ProotService as a SECOND proot of the session's rootfs, with `-0`
(fake root) instead of the desktop's `-i 1000:1000`. It listens on a Unix
socket under the shared /tmp and answers one request per connection:

    {"argv": [...], "cwd": "...", "env": {...}, "user": "root",
     "tty": {"rows": 40, "cols": 100} | null, "keep_env": false}

Frames, both directions: struct ">BI" (channel, length), then the payload.
    0 stdin        1 stdout       2 stderr       3 exit code (">i")
    4 window size ("rows cols", client -> broker)  5 error text

The request runs with the client's argv and cwd, a whitelisted environment,
and either the caller's terminal (a pty: bytes, window size, Ctrl+C/Z as
bytes) or plain pipes with stdin streamed. Concurrency: one thread per
connection, so a long install never blocks another `sudo`.

Nothing here grants real privilege: the whole guest is the Android app's own
uid inside its private storage. This exists so Omarchy's 70 scripts that call
`sudo` work at all.
"""
import errno
import fcntl
import hmac
import json
import os
import pwd
import queue
import re
import selectors
import signal
import socket
import stat
import struct
import subprocess
import sys
import termios
import threading
import time

CH_STDIN = 0
CH_STDOUT = 1
CH_STDERR = 2
CH_EXIT = 3
CH_WINCH = 4
CH_ERROR = 5
MAX_FRAME = 1 << 16

DEFAULT_SOCKET = "/tmp/omdroid-root/sock"
DEFAULT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
DEFAULT_TOKEN_NAME = "omdroid-root.token"
TOKEN_FILE_ENV = "OMDROID_ROOTD_TOKEN_FILE"
REQUIRE_TOKEN_ENV = "OMDROID_ROOTD_REQUIRE_TOKEN"
MIN_TOKEN_LEN = 32
MAX_TOKEN_FILE_BYTES = 4096
STRIPPED_ENV = frozenset({"OMDROID_ROOTD_TOKEN", "OMDROID_ROOTD_TOKEN_FILE"})

# Per-session secret token. When required is True, every request must present a
# matching top-level "token" field verified in constant time; missing or
# unreadable token state fails closed and refuses all requests.
TOKEN_CONFIG = {"required": False, "token": None}

def kernel_uid():
    """Our own uid as the kernel sees it, which proot -0 does not hide.

    proot fakes getuid() (0 under -0). /proc/self/status is not faked: its Uid
    line carries the real app uid, the one a client in the session proot shows
    through SO_PEERCRED. Measured on the device (Termux proot): getuid 0,
    status Uid 10323, a session client seen as 10323. SO_PEERCRED on a
    socketpair is NOT a substitute there: Termux proot rewrites it to the fake
    uid for its own tracees (it read 0), while a peer in the other proot keeps
    its real uid.
    """
    with open("/proc/self/status", encoding="ascii", errors="replace") as handle:
        for line in handle:
            if line.startswith("Uid:"):
                return int(line.split()[1])
    raise OSError("no Uid line in /proc/self/status")


# Uids whose SO_PEERCRED may connect: this app only. On the device both proots
# run as the same app uid, and SO_PEERCRED reports it unfaked while getuid()
# inside the broker answers 0, so the set holds the kernel view of our own uid
# (and getuid() for a broker started without proot). The host-side harness runs
# the client as another user while the broker is real root, so it names that uid
# with --allow-peer-uid. Nothing on the device passes that option.
PEER_UIDS = {os.getuid()}
try:
    PEER_UIDS.add(kernel_uid())
except (OSError, ValueError, IndexError):
    pass


ENV_NAME = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
# sudo's default env_reset keeps a small list; -E keeps everything. HOME,
# USER, LOGNAME and SHELL are always the target user's (see build_env).
ALLOWED_ENV = frozenset(
    {
        "PATH",
        "TERM",
        "LANG",
        "LANGUAGE",
        "LC_ALL",
        "LC_CTYPE",
        "LC_MESSAGES",
        "WAYLAND_DISPLAY",
        "DISPLAY",
        "XDG_RUNTIME_DIR",
        "XDG_SESSION_TYPE",
        "XDG_CURRENT_DESKTOP",
        "TMPDIR",
        "EDITOR",
        "VISUAL",
        "PAGER",
        "MAKEFLAGS",
        "SUDO_USER",
        "SUDO_UID",
        "SUDO_GID",
        "SUDO_COMMAND",
    }
)


# One line per request in <socket dir>/rootd.log so the user can see what ran
# as fake root and what it returned (the report's manual test reads this).
LOG = {"path": None, "size": 0}
LOG_LOCK = threading.Lock()


def set_log_path(path):
    LOG["path"] = path
    try:
        LOG["size"] = os.path.getsize(path)
    except OSError:
        LOG["size"] = 0


def log_request(label, code):
    path = LOG["path"]
    if not path:
        return
    line = "%s %s exit=%s\n" % (time.strftime("%Y-%m-%dT%H:%M:%S"), label, code)
    with LOG_LOCK:
        try:
            if LOG["size"] > (256 << 10):
                with open(path, "w"):
                    pass
                LOG["size"] = 0
            with open(path, "a", encoding="utf-8") as handle:
                handle.write(line)
            LOG["size"] += len(line)
        except OSError:
            pass


def pack(channel, payload):
    return struct.pack(">BI", channel, len(payload)) + payload


class Conn:
    """Reads the JSON line, then frames, without losing bytes across them."""

    def __init__(self, sock):
        self.sock = sock
        self.buf = bytearray()
        self.frames = []
        self.eof = False

    def read_header(self):
        while b"\n" not in self.buf:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ValueError("connection closed before the request header")
            self.buf += chunk
            if len(self.buf) > (1 << 20):
                raise ValueError("request header too large")
        line, _, rest = bytes(self.buf).partition(b"\n")
        self.buf = bytearray(rest)
        self._parse()
        return json.loads(line.decode("utf-8"))

    def _parse(self):
        while len(self.buf) >= 5:
            channel, length = struct.unpack(">BI", bytes(self.buf[:5]))
            if length > MAX_FRAME:
                raise ValueError("frame too large")
            if len(self.buf) < 5 + length:
                return
            self.frames.append((channel, bytes(self.buf[5 : 5 + length])))
            del self.buf[: 5 + length]

    def pump(self):
        chunk = self.sock.recv(MAX_FRAME)
        if not chunk:
            self.eof = True
            return False
        self.buf += chunk
        self._parse()
        return True

    def send(self, channel, payload):
        self.sock.sendall(pack(channel, payload))


def fail(conn, message, code):
    try:
        conn.send(CH_ERROR, message)
        conn.send(CH_EXIT, struct.pack(">i", code))
    except OSError:
        pass


def resolve_user(name):
    name = str(name or "root")
    try:
        return pwd.getpwnam(name)
    except KeyError:
        pass
    try:
        return pwd.getpwuid(int(name))
    except (ValueError, KeyError):
        return None


def build_env(req, pw):
    sent = req.get("env") or {}
    keep = bool(req.get("keep_env"))
    env = {}
    if isinstance(sent, dict):
        for key, value in sent.items():
            if not isinstance(key, str) or not isinstance(value, str):
                continue
            if not ENV_NAME.match(key) or key in STRIPPED_ENV:
                continue
            if keep or key in ALLOWED_ENV:
                env[key] = value
    env["HOME"] = pw.pw_dir
    env["USER"] = pw.pw_name
    env["LOGNAME"] = pw.pw_name
    env["SHELL"] = pw.pw_shell or "/bin/bash"
    env.setdefault("PATH", DEFAULT_PATH)
    env.setdefault("TERM", "dumb")
    # `sudo VAR=value cmd` assignments apply to that command only, exactly as
    # sudo does it; they are not subject to the env_reset whitelist.
    extra = req.get("env_extra") or {}
    if isinstance(extra, dict):
        for key, value in extra.items():
            if (
                isinstance(key, str)
                and isinstance(value, str)
                and ENV_NAME.match(key)
                and key not in STRIPPED_ENV
            ):
                env[key] = value
    return env


def spawn(argv, cwd, env, pw, **kwargs):
    extra = {}
    if pw.pw_uid != os.getuid():
        extra["user"] = pw.pw_uid
    if pw.pw_gid != os.getgid():
        extra["group"] = pw.pw_gid
    return subprocess.Popen(
        argv,
        cwd=cwd,
        env=env,
        close_fds=True,
        **extra,
        **kwargs,
    )


def spawn_error(conn, argv, exc):
    name = argv[0]
    if isinstance(exc, FileNotFoundError):
        code = 127
        message = "sudo: %s: command not found\n" % name
    elif isinstance(exc, PermissionError):
        code = 126
        message = "sudo: %s: Permission denied\n" % name
    else:
        code = 126
        reason = getattr(exc, "strerror", None) or str(exc)
        message = "sudo: unable to execute %s: %s\n" % (name, reason)
    log_request(name, code)
    fail(conn, message.encode(), code)


def exit_status(returncode):
    if returncode is None:
        return 1
    if returncode < 0:
        return 128 + (-returncode)
    return returncode


def run_pipes(conn, argv, cwd, env, pw):
    try:
        proc = spawn(
            argv,
            cwd,
            env,
            pw,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
    except OSError as exc:
        spawn_error(conn, argv, exc)
        return

    out, err, inp = proc.stdout, proc.stderr, proc.stdin
    assert out is not None and err is not None and inp is not None
    lock = threading.Lock()
    state = {"out": True, "err": True}
    done = threading.Event()

    def send(channel, payload):
        with lock:
            conn.send(channel, payload)

    def pump(fd, channel, key):
        try:
            while True:
                data = os.read(fd, MAX_FRAME)
                if not data:
                    break
                send(channel, data)
        except OSError:
            pass
        finally:
            state[key] = False
            if not state["out"] and not state["err"]:
                done.set()

    pumps = [
        threading.Thread(target=pump, args=(out.fileno(), CH_STDOUT, "out"), daemon=True),
        threading.Thread(target=pump, args=(err.fileno(), CH_STDERR, "err"), daemon=True),
    ]
    for thread in pumps:
        thread.start()

    # stdin goes through a queue so a program that never reads it cannot block
    # the socket loop (sudo sleep 100 with a pipe full of input).
    writes = queue.Queue()

    def writer():
        while True:
            item = writes.get()
            if item is None:
                try:
                    inp.close()
                except OSError:
                    pass
                return
            try:
                inp.write(item)
                inp.flush()
            except (BrokenPipeError, ValueError, OSError):
                pass

    threading.Thread(target=writer, daemon=True).start()

    conn.sock.settimeout(0.5)
    client_eof = False
    stdin_closed = False
    while not done.is_set():
        if not client_eof:
            try:
                if not conn.pump():
                    client_eof = True
            except socket.timeout:
                pass
            except OSError:
                client_eof = True
        # Frames can already be parsed when the header arrived (a pipe-full of
        # stdin usually comes before the first recv), so always drain first.
        while conn.frames:
            channel, payload = conn.frames.pop(0)
            if channel == CH_STDIN:
                writes.put(payload)
        if client_eof and not stdin_closed:
            stdin_closed = True
            writes.put(None)
        if client_eof:
            # stdin is closed; the command may still be working (a pacman
            # install after `echo y | sudo pacman -S`), so wait for its
            # output to end rather than for the client.
            if done.wait(0.2):
                break
            if proc.poll() is not None and done.wait(0.5):
                break

    # Once the client stops sending, stdin is closed and the command sees EOF.
    try:
        writes.put(None)
    except Exception:
        pass
    if not done.wait(2.0):
        try:
            proc.kill()
        except OSError:
            pass
    try:
        returncode = proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        proc.kill()
        returncode = proc.wait()
    for thread in pumps:
        thread.join(timeout=0.5)
    code = exit_status(returncode)
    log_request(argv[0], code)
    try:
        conn.send(CH_EXIT, struct.pack(">i", code))
    except OSError:
        pass


def set_winsize(fd, rows, cols):
    try:
        fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))
    except OSError:
        pass


def run_pty(conn, argv, cwd, env, pw, spec):
    try:
        rows = int(spec.get("rows") or 24)
        cols = int(spec.get("cols") or 80)
    except (TypeError, ValueError):
        rows, cols = 24, 80
    try:
        master, slave = os.openpty()
    except OSError as exc:
        # No pty in this sandbox: fall back to pipes rather than fail the
        # command outright. Interactive prompts still work for line readers.
        run_pipes(conn, argv, cwd, env, pw)
        return

    set_winsize(slave, rows, cols)
    controlling = {"ok": True}

    def preexec():
        # A failure here is reported back through Popen and handled by the retry
        # below: the flag must be set in the PARENT, never in this forked child.
        os.setsid()
        fcntl.ioctl(0, termios.TIOCSCTTY, 0)

    try:
        try:
            proc = spawn(
                argv,
                cwd,
                env,
                pw,
                stdin=slave,
                stdout=slave,
                stderr=slave,
                preexec_fn=preexec,
            )
        except OSError:
            # proot refuses setsid in some configurations; retry without a
            # controlling terminal and signal the child ourselves below.
            controlling["ok"] = False
            proc = spawn(argv, cwd, env, pw, stdin=slave, stdout=slave, stderr=slave)
    except OSError as exc:
        os.close(slave)
        os.close(master)
        spawn_error(conn, argv, exc)
        return
    finally:
        try:
            os.close(slave)
        except OSError:
            pass

    lock = threading.Lock()
    closed = {"master": False, "sock": False}

    def send(channel, payload):
        with lock:
            conn.send(channel, payload)

    def pump_master():
        try:
            while True:
                data = os.read(master, MAX_FRAME)
                if not data:
                    break
                send(CH_STDOUT, data)
        except OSError:
            pass
        finally:
            closed["master"] = True

    threading.Thread(target=pump_master, daemon=True).start()

    conn.sock.settimeout(0.5)
    while not closed["master"]:
        try:
            if not conn.pump():
                closed["sock"] = True
                break
        except socket.timeout:
            pass
        except OSError:
            closed["sock"] = True
            break
        while conn.frames:
            channel, payload = conn.frames.pop(0)
            if channel == CH_STDIN:
                try:
                    os.write(master, payload)
                except OSError:
                    break
                if not controlling["ok"]:
                    for byte, sig in ((b"\x03", signal.SIGINT), (b"\x1a", signal.SIGTSTP)):
                        if byte in payload:
                            try:
                                os.kill(proc.pid, sig)
                            except OSError:
                                pass
            elif channel == CH_WINCH:
                try:
                    r, c = payload.decode("ascii").split()
                    set_winsize(master, int(r), int(c))
                except (ValueError, UnicodeDecodeError):
                    pass
        if proc.poll() is not None and closed["master"]:
            break

    try:
        returncode = proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        if not closed["sock"]:
            returncode = None
        else:
            proc.kill()
            returncode = proc.wait()
    try:
        os.close(master)
    except OSError:
        pass
    if returncode is None:
        return
    code = exit_status(returncode)
    log_request(argv[0], code)
    try:
        conn.send(CH_EXIT, struct.pack(">i", code))
    except OSError:
        pass


def upgrade_command(argv):
    """Recognize a full upgrade so legacy unregistered graphics stay protected."""
    names = {os.path.basename(argv[0]), os.path.basename(argv[0]).split("-")[0]}
    if "pacman" not in names:
        return None
    for arg in argv[1:]:
        if not arg.startswith("-") or arg == "-":
            continue
        if arg == "--sysupgrade":
            return arg
        letters = arg.lstrip("-")
        if "S" in letters and "u" in letters:
            return arg
        if letters.startswith("u"):
            return arg
    return None


def managed_graphics():
    """Pacman can enforce the custom graphics ABI only after it owns the package."""
    try:
        return subprocess.run(
            ["/usr/bin/pacman", "-Qq", "omdroid-graphics-runtime"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            timeout=10, check=False,
        ).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


def refuse_upgrade(conn, why):
    log_request("pacman " + why, 1)
    fail(
        conn,
        (
            "pacman: %s would upgrade the whole guest, and Omdroid pins its desktop\n"
            "  (Hyprland, aquamarine and Mesa in /opt) to the image's libraries: an\n"
            "  upgrade can stop the desktop from starting. Install single packages:\n"
            "    sudo pacman -S <package>\n"
            "  Nothing was changed. Set OMDROID_ALLOW_UPGRADE=1 to run it anyway.\n" % why
        ).encode(),
        1,
    )


def run(conn, req):
    argv = req.get("argv")
    if (
        not isinstance(argv, list)
        or not argv
        or not all(isinstance(item, str) and item for item in argv)
        or "\x00" in "".join(argv)
    ):
        log_request("?", 1)
        fail(conn, b"omdroid-rootd: bad request: argv\n", 1)
        return
    pw = resolve_user(req.get("user") or "root")
    if pw is None:
        log_request(argv[0], 1)
        fail(conn, ("sudo: unknown user: %s\n" % req.get("user")).encode(), 1)
        return
    if os.environ.get("OMDROID_ALLOW_UPGRADE") != "1":
        sent = req.get("env") or {}
        allowed = isinstance(sent, dict) and sent.get("OMDROID_ALLOW_UPGRADE") == "1"
        if not allowed:
            why = upgrade_command(argv)
            if why and not managed_graphics():
                refuse_upgrade(conn, why)
                return
    cwd = req.get("cwd") or pw.pw_dir
    if not isinstance(cwd, str) or not os.path.isdir(cwd):
        cwd = pw.pw_dir
    env = build_env(req, pw)
    spec = req.get("tty")
    if isinstance(spec, dict):
        run_pty(conn, argv, cwd, env, pw, spec)
    else:
        run_pipes(conn, argv, cwd, env, pw)


def default_token_path():
    runtime_dir = os.environ.get("XDG_RUNTIME_DIR") or "/run/user/1000"
    return os.path.join(runtime_dir, DEFAULT_TOKEN_NAME)


def load_token_file(path):
    """Read and validate a 0600 per-session token file without following symlinks."""
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    fd = os.open(path, flags)
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise ValueError("token path is not a regular file")
        if stat.S_IMODE(st.st_mode) & 0o077:
            raise ValueError("token file must be mode 0600 (no group/other access)")
        if st.st_uid not in PEER_UIDS:
            raise ValueError("token file owner uid %d is not allowed" % st.st_uid)
        if st.st_size <= 0 or st.st_size > MAX_TOKEN_FILE_BYTES:
            raise ValueError("token file size is out of bounds")
        raw = os.read(fd, MAX_TOKEN_FILE_BYTES + 1)
    finally:
        os.close(fd)
    token = raw.decode("ascii").strip()
    if len(token) < MIN_TOKEN_LEN or any(
        ch.isspace() or ord(ch) < 0x21 or ord(ch) > 0x7E for ch in token
    ):
        raise ValueError("session token is too short or contains invalid characters")
    return token


def configure_token(token_file=None, require_token=False):
    """Load the per-session token when configured or present; fail closed on errors."""
    env_file = os.environ.get(TOKEN_FILE_ENV) or None
    env_require = os.environ.get(REQUIRE_TOKEN_ENV) == "1"
    explicit_path = token_file or env_file
    must_require = bool(require_token or env_require or explicit_path)
    if explicit_path:
        target = explicit_path
    else:
        candidate = default_token_path()
        if os.path.lexists(candidate):
            target = candidate
            must_require = True
        else:
            target = None
    if not must_require:
        TOKEN_CONFIG["required"] = False
        TOKEN_CONFIG["token"] = None
        return None
    TOKEN_CONFIG["required"] = True
    TOKEN_CONFIG["token"] = None
    if not target:
        raise ValueError("session token required but no token file exists")
    TOKEN_CONFIG["token"] = load_token_file(target)
    return target


def verify_token(req):
    """Constant-time check of the request's per-session token."""
    if not TOKEN_CONFIG["required"]:
        return True
    expected = TOKEN_CONFIG["token"]
    if not isinstance(expected, str) or len(expected) < MIN_TOKEN_LEN:
        return False
    if not isinstance(req, dict):
        return False
    provided = req.get("token")
    if not isinstance(provided, str) or not provided:
        return False
    return hmac.compare_digest(provided, expected)


def verify_peer(sock):
    """Verify the connecting peer's kernel UID via SO_PEERCRED; fail closed on error."""
    try:
        cred = sock.getsockopt(
            socket.SOL_SOCKET, socket.SO_PEERCRED, struct.calcsize("3i")
        )
        _pid, peer_uid, _peer_gid = struct.unpack("3i", cred)
    except (OSError, struct.error) as exc:
        return (
            False,
            "refused peer: SO_PEERCRED failed: %s" % exc,
            b"omdroid-rootd: peer credentials unavailable\n",
        )
    if peer_uid not in PEER_UIDS:
        return (
            False,
            "refused peer uid %d, accepts %s" % (peer_uid, sorted(PEER_UIDS)),
            b"omdroid-rootd: peer is not this app\n",
        )
    return True, None, None


def handle(sock):
    conn = Conn(sock)
    try:
        peer_ok, log_msg, err_bytes = verify_peer(sock)
        if not peer_ok:
            log_request(log_msg, 1)
            fail(conn, err_bytes, 1)
            return
        try:
            req = conn.read_header()
        except (ValueError, json.JSONDecodeError) as exc:
            fail(conn, ("omdroid-rootd: bad request: %s\n" % exc).encode(), 1)
            return
        if not isinstance(req, dict):
            log_request("refused malformed request", 1)
            fail(conn, b"omdroid-rootd: bad request: expected JSON object\n", 1)
            return
        if not verify_token(req):
            log_request("refused request: invalid or missing session token", 1)
            fail(conn, b"omdroid-rootd: unauthorized request\n", 1)
            return
        run(conn, req)
    except (BrokenPipeError, ConnectionResetError):
        pass
    except OSError:
        pass
    finally:
        try:
            sock.close()
        except OSError:
            pass


def main(argv):
    import argparse

    parser = argparse.ArgumentParser(description="Omdroid fake-root broker")
    parser.add_argument("--socket", default=DEFAULT_SOCKET)
    parser.add_argument(
        "--allow-peer-uid",
        type=int,
        action="append",
        default=[],
        help="also accept this peer uid (host harness only; the device never passes it)",
    )
    parser.add_argument(
        "--token-file",
        default=None,
        help="path to 0600 per-session secret token file; requires every request to present it",
    )
    parser.add_argument(
        "--require-token",
        action="store_true",
        default=False,
        help="fail closed unless a valid per-session secret token is loaded",
    )
    parser.add_argument(
        "--idle-timeout",
        type=float,
        default=None,
        help="exit cleanly after this many idle seconds (0 disables; defaults to OMDROID_ROOTD_IDLE_TIMEOUT)",
    )
    args = parser.parse_args(argv)
    PEER_UIDS.update(args.allow_peer_uid)

    if args.idle_timeout is not None:
        idle_timeout = max(0.0, float(args.idle_timeout))
    else:
        try:
            idle_timeout = max(0.0, float(os.environ.get("OMDROID_ROOTD_IDLE_TIMEOUT", "0")))
        except ValueError:
            idle_timeout = 0.0

    try:
        token_source = configure_token(args.token_file, args.require_token)
    except (OSError, ValueError, UnicodeDecodeError) as exc:
        sys.stderr.write("omdroid-rootd: failed to load session token: %s\n" % exc)
        raise SystemExit(1)

    directory = os.path.dirname(args.socket)
    if directory:
        os.makedirs(directory, mode=0o700, exist_ok=True)
        os.chmod(directory, 0o700)
    set_log_path(os.path.join(directory or ".", "rootd.log"))
    try:
        os.unlink(args.socket)
    except FileNotFoundError:
        pass

    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    server.bind(args.socket)
    os.chmod(args.socket, 0o600)
    # The socket this broker made. Leaving removes the path only while it is still
    # this one: the next session's broker unlinks a stale path and binds its own
    # there, and a slow-dying broker must not take that one away.
    mine = os.stat(args.socket)
    server.listen(16)
    print(
        "root-broker ready pid=%d socket=%s log=%s token=%s"
        % (os.getpid(), args.socket, LOG["path"], "required" if token_source else "none"),
        flush=True,
    )

    reclaim_path = os.path.join(directory or ".", "reclaim")
    state_lock = threading.Lock()
    state = {"active": 0, "last_activity": time.monotonic()}

    def unlink_own_socket():
        try:
            now = os.stat(args.socket)
            if (now.st_dev, now.st_ino) == (mine.st_dev, mine.st_ino):
                os.unlink(args.socket)
        except OSError:
            pass

    def stop(_signum, _frame):
        # The session is going away (or the broker is being stopped): remove our
        # socket so no stale path outlives the broker, then leave without touching
        # whatever a running command is doing.
        unlink_own_socket()
        os._exit(0)

    def handle_tracked(client_sock):
        try:
            handle(client_sock)
        finally:
            with state_lock:
                state["active"] -= 1
                state["last_activity"] = time.monotonic()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    # Periodic poll lets us honour graceful memory-pressure reclaim and optional
    # idle timeout without interrupting any active sudo/makepkg command.
    # Keep steady-state wakeups low (<= 0.2 Hz) when idle_timeout is off or long.
    poll_s = 5.0 if idle_timeout <= 0 else min(5.0, max(0.25, float(idle_timeout) / 4.0))
    server.settimeout(poll_s)

    while True:
        try:
            client, _addr = server.accept()
        except socket.timeout:
            with state_lock:
                active_now = state["active"]
                idle_for = time.monotonic() - state["last_activity"]
            if active_now == 0:
                reclaim = os.path.exists(reclaim_path)
                timed_out = idle_timeout > 0 and idle_for >= idle_timeout
                if reclaim or timed_out:
                    reason = "reclaim" if reclaim else ("idle %.0fs" % idle_for)
                    if reclaim:
                        try:
                            os.unlink(reclaim_path)
                        except OSError:
                            pass
                    unlink_own_socket()
                    print("root-broker exiting cleanly (%s)" % reason, flush=True)
                    return 0
            continue
        except OSError as exc:
            if exc.errno == errno.EINTR:
                continue
            raise
        client.settimeout(None)
        with state_lock:
            state["active"] += 1
            state["last_activity"] = time.monotonic()
        threading.Thread(target=handle_tracked, args=(client,), daemon=True).start()


if __name__ == "__main__":
    main(sys.argv[1:])
