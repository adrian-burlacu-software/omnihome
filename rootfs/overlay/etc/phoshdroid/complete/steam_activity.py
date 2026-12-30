"""Sample growth of Steam staging files without reading their contents.

A Steam ACF checkpoint can stay unchanged for most of a transfer. Local file
growth can confirm activity in between, but cannot measure network throughput,
decompression or completion. Never add these bytes to Steam's counters.
"""
from datetime import datetime
import heapq
import itertools
import os
import re
import stat
import tempfile
import time

import steam_library
import steam_setup_status
from steam_merged import _directory

MAX_GAMES = 4
MAX_ENTRIES = 4096
MAX_FILES = 64
SCAN_SECONDS = 0.25
SECOND = 1_000_000_000

# Example log format in ValveSoftware/steam-for-linux issue 13895.
RATE = re.compile(rb"Current download rate: ([0-9]{1,5})(?:[.,]([0-9]{1,3}))? Mbps")
MAX_LOG_AGE = 90

# Only explicit, complete transitions observed in Steam's content log.
# Running Update alone also covers setup, and Stopping is not a pause.
APP_EVENT = re.compile(rb"AppID " + steam_setup_status.NUMBER + rb" (.+)")
PHASES = {
    b"App update changed : Running Update,Preallocating,": "installing",
    b"App update changed : Running Update,Staging,": "installing",
    b"App update changed : Running Update,Committing,": "installing",
    b"App update changed : Running Update,Verifying Installed,": "verifying",
    b"App update changed : Running Update,Verifying Staged,": "verifying",
    b"App update changed : Running Update,Downloading,": "downloading",
    b"App update changed : Running Update,Downloading,Staging,": "downloading",
    b"state changed : Update Required,Update Queued, (Suspended)": "paused",
    b"state changed : Update Required,Update Queued,Update Started, (Suspended)": "paused",
    b"scheduler finished : staying in schedule (result Suspended, state 0xa)": "paused",
    b"scheduler finished : staying in schedule (result Suspended, state 0x40a)": "paused",
}


def client_activity(root, runtime):
    """Latest per-app transitions and one separate, client-wide speed report."""
    try:
        data, modified = steam_setup_status._tail(root)
        now = time.time_ns() / SECOND
        if not 0 <= now - modified <= MAX_LOG_AGE or not data.endswith(b"\n"):
            return {}, {}
        marker = runtime / ".omdroid-steam-start"
        started = 0
        managed_start = False
        for path in (marker, runtime / "omarchy-ready"):
            if os.path.lexists(path):
                info = path.lstat()
                if not stat.S_ISREG(info.st_mode):
                    return {}, {}
                started = max(started, info.st_mtime)
                if path == marker:
                    managed_start = True

        # Log time can be local. Date the last complete line by file mtime
        # and use only the difference between the two timestamps in the log.
        latest = None
        phases, seen = {}, set()
        rate = None
        barrier = False
        for line in reversed(data.splitlines()):
            entry = steam_setup_status.LINE.fullmatch(line.rstrip())
            if not entry:
                if b"Client version:" in line:
                    break
                if b"AppID" in line or b"Current download rate:" in line:
                    return {}, {}
                continue
            stamp = datetime.fromisoformat(entry[1].decode("ascii"))
            if latest is None:
                latest = stamp
            if stamp > latest:
                return {}, {}
            observed = modified - (latest - stamp).total_seconds()
            message = entry[2]
            if b"Client version:" in message:
                # A truncated tail or a legacy wrapper can still supply a speed
                # sample, but cannot override a manifest. Log stamps omit fractions.
                if (managed_start and observed >= int(started)
                        and re.fullmatch(rb"Client version: [0-9]{1,12}", message)):
                    return phases, rate or {}
                break
            if barrier or observed < started or now - observed > MAX_LOG_AGE:
                continue
            if match := APP_EVENT.fullmatch(message):
                # Never reuse a rate from before a pause or queue change.
                if rate is None:
                    rate = {}
                game = match[1].decode("ascii")
                if game not in seen:
                    # Any later event for this game supersedes an older hint,
                    # including cancellation, completion and unknown states.
                    seen.add(game)
                    if phase := PHASES.get(match[2]):
                        phases[game] = phase
            elif rate is None and message.startswith(b"Current download rate:"):
                rate = {}
                if match := RATE.fullmatch(message):
                    kbps = int(match[1]) * 1000 + int((match[2] or b"").ljust(3, b"0"))
                    if kbps > 0:
                        rate = dict(rateKbps=kbps, rateAt=int(observed))
            elif message.startswith(b"AppID ") or steam_setup_status.STOP.search(message):
                # An unattributed failure invalidates all older hints.
                barrier = True
        return {}, rate or {}
    except (OSError, ValueError):
        return {}, {}


def _walk(folder, budget, deadline, depth=0):
    # Use descriptor-relative stats. Never open a game file or descend through
    # a link, and let an individual file disappear during the walk.
    with os.scandir(folder) as entries:
        for entry in entries:
            if not next(budget, False) or time.monotonic() >= deadline:
                return
            try:
                info = entry.stat(follow_symlinks=False)
                if stat.S_ISDIR(info.st_mode) and depth < 12:
                    with _directory(folder, entry.name) as child:
                        yield from _walk(child, budget, deadline, depth + 1)
                elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                    yield info.st_mtime_ns, info.st_dev, info.st_ino, info.st_size, info.st_blocks * 512
            except OSError:
                continue


def _growth(prior, size, allocated, modified):
    if not isinstance(prior, str):
        return 0
    parts = prior.split(":")
    if len(parts) != 3:
        return 0
    before, old_size, old_allocated = map(steam_library._number, parts)
    if None in (before, old_size, old_allocated) or modified <= before:
        return 0
    # Ignore changes to sparse logical length alone, reserved blocks alone,
    # new files and overwrites. The rate is deliberately conservative.
    return max(0, min(size - old_size, allocated - old_allocated))


def _observe(runtime, rows, staging):
    path = runtime / ".steam-growth"
    if not staging:
        path.unlink(missing_ok=True)
        return
    prior = steam_library._fields(path, "sample")
    now = time.time_ns()
    before = steam_library._number(prior.get("time")) or 0
    elapsed = now - before
    marker = runtime / ".omdroid-steam-start"
    if (not 2 * SECOND <= elapsed <= 20 * SECOND
            or (os.path.lexists(marker) and marker.lstat().st_mtime_ns > before)):
        prior.clear()

    # One shared time and metadata budget per requested shelf refresh. Keep
    # only the most recently written files, keyed by title and inode.
    deadline = time.monotonic() + SCAN_SECONDS
    budget = itertools.repeat(True, MAX_ENTRIES)
    current = {"time": now}
    for row in itertools.islice((r for r in rows if r["id"] in staging), MAX_GAMES):
        if time.monotonic() >= deadline:
            break
        game = row["id"]
        try:
            with (_directory(None, staging[game]) as apps, _directory(apps, "downloading") as root,
                  _directory(root, game) as folder):
                files = heapq.nlargest(MAX_FILES, _walk(folder, budget, deadline))
        except OSError:
            continue
        growth = 0
        for modified, device, inode, size, allocated in files:
            key = f"{game}:{device}:{inode}"
            current[key] = f"{modified}:{size}:{allocated}"
            if before <= modified <= now + SECOND:
                growth += _growth(prior.get(key), size, allocated, modified)
        if growth:
            rate = growth * SECOND // elapsed
            if 0 < rate < 2 ** 63:
                row.update(growthBps=rate, observedAt=now // SECOND)

    # This private, bounded baseline contains only numeric metadata.
    records = " ".join(f'"{key}" "{value}"' for key, value in current.items())
    tmp = tempfile.NamedTemporaryFile(dir=runtime, delete=False)
    try:
        with tmp:
            tmp.write(('"sample" { ' + records + ' }').encode("ascii"))
        os.replace(tmp.name, path)
    except OSError:
        os.unlink(tmp.name)
        raise


def observe(runtime, rows, staging):
    try:
        _observe(runtime, rows, staging)
    except OSError:
        # A staging or runtime race must not block publication of the ACF data.
        pass
