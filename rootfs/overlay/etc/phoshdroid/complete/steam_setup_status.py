"""Transient Steam setup hints before its first appmanifest. Never operate the queue."""
from contextlib import contextmanager, ExitStack
from datetime import datetime
import os
import re
import stat
import time

import steam_library

MAX_LOG = 256 * 1024
MAX_ROWS = 32
STALL = 90
EXPIRE = 30 * 60
HISTORY = 24 * 60 * 60
TOOLS = {"1493710": "standard", "4427310": "arm64"}
# Known common dependencies plus every required app encountered in the log.
COMPONENTS = set(TOOLS) | {steam_library.FEX_APP_ID, "228980", "1070560", "1391110", "1628350", "4183110"}
NUMBER = rb"([1-9][0-9]{0,9})"
LINE = re.compile(rb"\[([0-9-]{10} [0-9:]{8})\] (.+)")
QUEUED = re.compile(rb"AppID " + NUMBER + rb" state changed : Update Required,Update Queued,(?:Update Running,)?")
MISSING = re.compile(rb"WARNING: BStartUpdateDepotsJob: " + NUMBER + rb" missing required app " + NUMBER
                     + rb" - trying to install now but may be too late\.")
APP = re.compile(rb"\bAppID " + NUMBER + rb"\b", re.I)
STOP = re.compile(rb"\b(?:cancel|fail|error|paus|abort|uninstall|stopp)", re.I)


@contextmanager
def _directory(*parts):
    with ExitStack() as stack:
        parent = None
        for name in parts:
            parent = os.open(name, os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW, dir_fd=parent)
            stack.callback(os.close, parent)
        yield parent


def _tail(root):
    with _directory(root, "logs") as logs:
        fd = os.open("content_log.txt", os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=logs)
        with os.fdopen(fd, "rb") as log:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError("Invalid log")
            start = max(0, info.st_size - MAX_LOG)
            data = os.pread(fd, info.st_size - start, start)
            if len(data) != info.st_size - start or info.st_mtime_ns != os.fstat(fd).st_mtime_ns:
                raise ValueError("Log changed")
            # Discard a potentially partial line at the start of the bounded tail.
            return (data.partition(b"\n")[2] if start else data), info.st_mtime


def _sessions(data):
    """Retain only unresolved, explicitly queued dependency warnings in the last two launches."""
    active, previous, queued = {}, {}, set()
    components = COMPONENTS.copy()
    latest = None
    for line in data.splitlines():
        match = LINE.fullmatch(line.rstrip())
        if not match:
            if b"Client version:" in line:
                # A damaged boundary must never join two client launches.
                active, previous, queued, latest = {}, {}, set(), None
            continue
        stamp, message = match.groups()
        if message.startswith(b"Client version:"):
            previous, active, queued = active, {}, set()
            latest = None
            if not re.fullmatch(rb"Client version: [0-9]{1,12}", message):
                previous.clear()
                continue
        elif latest is None:
            continue
        latest = datetime.fromisoformat(stamp.decode("ascii"))
        if match := QUEUED.fullmatch(message):
            game = match[1].decode("ascii")
            previous.pop(game, None)
            active.pop(game, None)
            if int(game) <= 0xffffffff:
                queued.add(game)
        elif match := MISSING.fullmatch(message):
            game, dep = (value.decode("ascii") for value in match.groups())
            components.add(dep)
            previous.pop(game, None)
            if game in queued and int(dep) <= 0xffffffff:
                # Steam can request more than one dependency for a game.
                # A subsequent generic runtime must not erase a Proton warning.
                tool = TOOLS.get(dep) or (active[game][1] if game in active else "other")
                active[game] = (latest, tool)
        elif match := APP.search(message):
            # Any subsequent activity on this game supersedes the warning.
            game = match[1].decode("ascii")
            previous.pop(game, None)
            active.pop(game, None)
            if b"state changed" in message or STOP.search(message):
                queued.discard(game)
        elif STOP.search(message):
            # An unattributable cancellation or failure makes the hint unsafe.
            queued.clear()
            active.clear()
            previous.clear()
    return latest, active, previous, components


def _visible(root, account, ids):
    if not ids or not account or not re.fullmatch("[1-9][0-9]{0,9}", account):
        return []
    with _directory(root, "userdata", account, "config", "librarycache") as cache:
        result = []
        for game in ids:
            try:
                info = os.stat(game + ".json", dir_fd=cache, follow_symlinks=False)
                if stat.S_ISREG(info.st_mode):
                    result.append(game)
            except OSError:
                continue
        return result


def _has_manifest(folders, game):
    for folder in folders:
        try:
            (folder / f"appmanifest_{game}.acf").lstat()
            return True
        except FileNotFoundError:
            continue
        except OSError:
            return True
    return False


def scan(root, runtime, running, account):
    """Only canonical game IDs and fixed status values leave this module."""
    if not running and not account:
        return [], []
    try:
        data, modified = _tail(root)
        idle = time.time() - modified
        if not 0 <= idle <= HISTORY:
            return [], []
        latest, current, prior, components = _sessions(data)
        if latest is None or not (current or prior):
            return [], []
        # Steam can hold the client lock before it writes its first log entry.
        # After an APK upgrade, the last desktop's log is history in this interval.
        # The client marker is absent on older wrappers. The desktop marker
        # still rules out a preceding session during the first upgrade.
        markers = (runtime / ".omdroid-steam-start", runtime / "omarchy-ready")
        if not running or any(os.path.lexists(path) and path.lstat().st_mtime > modified for path in markers):
            current, prior = {}, current
        folders = tuple(steam_library.libraries())

        def eligible(events, limit):
            for game, (stamp, tool) in list(events.items())[-MAX_ROWS:]:
                # Compare stamps only to one another. Steam's timezone may differ
                # from the guest's. A live stall requires actual log inactivity.
                delta = (latest - stamp).total_seconds()
                if (game not in components and 0 <= delta and delta + idle <= limit
                        and not _has_manifest(folders, game)):
                    yield game, tool, delta + idle

        phase = "stalled" if idle >= STALL else "preparing"
        live = [dict(id=game, phase=phase, tool=tool) for game, tool, _ in eligible(current, EXPIRE)]
        history = [game for game, tool, age in eligible(prior, HISTORY) if tool == "standard" and age >= STALL]
    except (OSError, ValueError):
        return [], []
    try:
        return live, _visible(root, account, history)
    except OSError:
        return live, []
