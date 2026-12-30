"""Publish display metadata for the Android library on demand, outside the watcher."""
import fcntl
import itertools
import json
import os
from pathlib import Path
import re
import secrets
import stat
import tempfile
import time

import steam_activity
import steam_arm64
import steam_library
import steam_merged
import steam_proton
import steam_setup_status

STEAM_BASE = 76561197960265728
PROC = Path("/proc")


def profile(root):
    """A last-used profile is not evidence of a live login. Never guess between users."""
    if (root / "config").is_symlink():
        return None
    users = steam_library._fields(root / "config/loginusers.vdf", "users")
    recent = [(key, user) for key, user in users.items() if isinstance(user, dict)
              and (user.get("mostrecent") == "1" or len(users) == 1 and "mostrecent" not in user)]
    if len(recent) != 1 or not re.fullmatch("[1-9][0-9]{16}", recent[0][0]):
        return None
    key, user = recent[0]
    number = int(key) - STEAM_BASE
    if not 0 < number <= 4294967295:
        return None
    # Do not substitute a login name or identifier for a missing display nickname.
    name = user.get("personaname")
    if not isinstance(name, str) or name.casefold() == str(user.get("accountname", "")).casefold():
        name = ""
    return str(number), " ".join(name.split())[:48] or "Steam profile"


def client_open(root):
    # The existing wrapper holds this lock while Steam starts and runs.
    try:
        fd = os.open(root.parent / ".omdroid-client.lock", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        try:
            if stat.S_ISREG(os.fstat(fd).st_mode):
                try:
                    fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
                except BlockingIOError:
                    return True
        finally:
            os.close(fd)
    except OSError:
        pass
    return False


def _process(pid, name, parent=None):
    # Read just the first fields of status. PRoot can leave a live process in
    # tracing stop (t) between syscalls. A zombie or stopped process cannot serve.
    try:
        with (PROC / pid / "status").open("rb", buffering=0) as src:
            status = src.read(512)
    except OSError:
        return False
    return (status.startswith(b"Name:\t" + name + b"\n")
            and re.search(rb"(?m)^State:\s+[RSDt]\s", status) is not None
            and (parent is None or b"\nPPid:\t" + parent + b"\n" in status))


def _client_started(pid):
    # The updater already owns the PID and FIFO during verification. The
    # actual ARM64 client launches its own web helper after verification.
    # Android may lack task/*/children, and any Steam thread can spawn it.
    if not _process(pid, b"steam"):
        return False
    parent = pid.encode("ascii")
    with os.scandir(PROC) as entries:
        for entry in itertools.islice(entries, 2048):
            if entry.name.isdecimal() and _process(entry.name, b"steamwebhelper", parent):
                return True
    return False


def control_ready(runtime, root, created=None):
    """Check the managed client at both snapshot time and command delivery."""
    if not os.getenv("DISPLAY") or not steam_arm64.managed(root) or not client_open(root):
        return False
    try:
        steam_arm64.links(root, False)
        stamp = (runtime / ".omdroid-steam-start").lstat()
        pipe = (Path.home() / ".steam/steam.pipe").lstat()
        when = time.time_ns() if created is None else created
        if (not stat.S_ISREG(stamp.st_mode) or not stat.S_ISFIFO(pipe.st_mode)
                or stamp.st_mtime_ns > when or pipe.st_mtime_ns > when):
            return False
        # A restart may reuse the FIFO but must rewrite the PID file.
        # Never open the pipe, or follow a link in place of the PID file.
        fd = os.open(Path.home() / ".steam/steam.pid", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb", buffering=0) as record:
            info = os.fstat(fd)
            if (not stat.S_ISREG(info.st_mode) or not 0 < info.st_size <= 11
                    or not stamp.st_mtime_ns <= info.st_mtime_ns <= when):
                return False
            pid = re.fullmatch(rb"([1-9][0-9]{0,9})\n?", record.read(12))
        return pid is not None and _client_started(pid[1].decode("ascii"))
    except (ValueError, OSError, RuntimeError):
        return False


def write(path, record):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(json.dumps(record, ensure_ascii=False, separators=(",", ":")).encode())
    os.replace(tmp.name, path)


def update(runtime, rescan):
    root = steam_arm64.destination()
    managed = steam_arm64.managed(root)
    user = profile(root) if managed else None
    titles = runtime / "steam-titles.json"
    status = runtime / "steam-shelf.json"
    previous = steam_library._fields(runtime / ".steam-scan", "scan")
    # The private scan key stays in the guest. Only a random revision joins the
    # two Android files, so an account change cannot reuse the previous titles.
    revision = previous.get("revision")
    cached = (user and previous.get("user") == user[0] and isinstance(revision, str)
              and re.fullmatch("[0-9a-f]{32}", revision) and steam_arm64.regular(titles))
    running = managed and client_open(root)
    setup, prior = steam_setup_status.scan(root, runtime, running, user[0] if user else None) if managed else ([], [])
    staging = {} if running else None
    phases, rate = steam_activity.client_activity(root, runtime) if running else ({}, {})
    downloads = list(steam_library.downloads(staging, phases)) if managed else []
    steam_activity.observe(runtime, downloads, staging)
    current = dict(version=1, managed=managed, running=running,
                   controlReady=running and control_ready(runtime, root),
                   setup=setup, previous=prior, ge=steam_proton.setup_status(root, runtime) if managed else "missing",
                   profile=user[1] if user else None, revision=revision if cached else None,
                   downloads=downloads)
    if staging:
        current.update(rate)
    write(status, current)
    if not cached:
        titles.unlink(missing_ok=True)
        (runtime / ".steam-scan").unlink(missing_ok=True)
    if not user or (cached and not rescan):
        return
    games = steam_merged.library(root, user[0])
    if profile(root) != user:
        # Steam switched profiles during the potentially slow metadata scan.
        current.update(profile=None, revision=None, previous=[])
        write(status, current)
        titles.unlink(missing_ok=True)
        (runtime / ".steam-scan").unlink(missing_ok=True)
        return
    revision = secrets.token_hex(16)
    write(titles, dict(revision=revision, games=games))
    # Reuse the bounded KeyValues reader. Only locally validated numbers and hex.
    with tempfile.NamedTemporaryFile(dir=runtime, delete=False) as tmp:
        tmp.write(f'"scan" {{ "user" "{user[0]}" "revision" "{revision}" }}'.encode("ascii"))
    os.replace(tmp.name, runtime / ".steam-scan")
    write(status, dict(current, revision=revision))


def run(runtime):
    os.umask(0o077)
    fd = os.open(runtime / ".steam-scan.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        request = runtime / "refresh-steam-shelf"
        if not steam_arm64.regular(request):
            return
        force = runtime / "refresh-steam-titles"
        rescan = steam_arm64.regular(force)
        try:
            update(runtime, rescan)
        finally:
            if rescan:
                force.unlink(missing_ok=True)
            request.unlink(missing_ok=True)
            if steam_arm64.regular(force):
                # A full refresh arrived during a progress-only poll.
                try:
                    request.touch(exist_ok=False)
                except FileExistsError:
                    pass


if __name__ == "__main__":
    run(Path(os.environ["XDG_RUNTIME_DIR"]))
