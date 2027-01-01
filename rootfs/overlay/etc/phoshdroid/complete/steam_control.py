"""Short-lived native Home requests for an already running managed Steam client."""
import fcntl
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import time

import steam_activity
import steam_arm64 as client
import steam_library
import steam_setup_status
import steam_sync as sync
import steam_windows


def read(path, limit):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as src:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_size > limit:
            raise ValueError("Invalid file")
        data = src.read(limit + 1)
        if len(data) > limit:
            raise ValueError("Oversized file")
        return data.decode(), info.st_mtime_ns


def idle_desktop(action, runtime, root):
    # Never forward a reviewed exit request to a replacement client. A
    # private task holds the exclusive display lock, even when hidden.
    stamp = read(runtime / ".omdroid-steam-instance", 32)[0]
    if not re.fullmatch("[0-9a-f]{32}", stamp) or action != "exit:" + stamp:
        return False
    windows = steam_windows._clients()
    if windows is None or len(windows) > 128:
        return False
    checked = set()
    for window in windows.values():
        cls = window["class"].lower()
        if cls.startswith("steam_app_") or set(window.get("tags", ())) & {"game", "steam-game"}:
            return False
        if cls in steam_windows.STEAM:
            if steam_windows._prompt(window, contained=True):
                return False
        elif window["pid"] not in checked:
            if steam_windows._steam_id(window["pid"]) is not False:
                return False
            checked.add(window["pid"])
    phases, _ = steam_activity.client_activity(root, runtime)
    # An update-only checkpoint can also be an active download whose
    # progress hint expired. Allow only a complete install or a known pause.
    if any(row["phase"] != "paused" for row in steam_library.downloads(phases=phases)):
        return False
    account = sync.profile(root)
    pending, _ = steam_setup_status.scan(root, runtime, True, account[0] if account else None)
    return not pending


def command(action, runtime, root):
    if action.startswith("exit:"):
        if not idle_desktop(action, runtime, root):
            raise ValueError("Desktop is in use")
        return ["-shutdown"]
    if action in ("pause", "resume"):
        return ["+app_download_enable", "0" if action == "pause" else "1"]
    match = re.fullmatch("install:([1-9][0-9]{0,9}):([0-9a-f]{32})", action)
    if not match or int(match[1]) > 0xffffffff:
        raise ValueError("Unknown action")
    appid, revision = match.groups()
    # Native approval is for one title on this profile only. Never switch accounts,
    # start an update over an existing game, select tools or accept a licence.
    scan = steam_library._fields(runtime / ".steam-scan", "scan")
    titles = json.loads(read(runtime / "steam-titles.json", 9 * 1024 * 1024)[0])
    user = sync.profile(root)
    if (not user or scan.get("user") != user[0] or scan.get("revision") != revision
            or not isinstance(titles, dict) or titles.get("revision") != revision
            or not isinstance(titles.get("games"), dict) or appid not in titles["games"]
            or any(os.path.lexists(folder / f"appmanifest_{appid}.acf") for folder in steam_library.libraries())):
        raise ValueError("Refresh library")
    # Steam can queue setup before the first appmanifest appears, even
    # between the Android review and the final tap.
    setup, _ = steam_setup_status.scan(root, runtime, True, user[0])
    if any(item["id"] == appid for item in setup):
        raise ValueError("Already queued")
    return ["+app_install", appid]


def forward(runtime, action, created):
    root = client.destination()
    with client.display_lock(root):
        return _forward(runtime, action, created, root)


def _forward(runtime, action, created, root):
    if not sync.control_ready(runtime, root, created):
        return False
    args = command(action, runtime, root)
    with tempfile.TemporaryDirectory(prefix="omdroid-forward-") as tmp:
        env = client.environment(root, Path(tmp))
        # This is only a second invocation. Never bootstrap, retry an updater,
        # write Steam's pipe, or keep a request for the next session.
        if args == ["-shutdown"] and not idle_desktop(action, runtime, root):
            return False
        if (not sync.control_ready(runtime, root, created)
                or not 0 <= time.time_ns() - created <= 12_000_000_000):
            return False
        result = subprocess.run([str(root / client.UPDATER), *args], cwd=root, env=env,
                                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, timeout=8)
        if result.returncode != 0:
            return False
        if args == ["-shutdown"]:
            # The updater returning 0 is only a request. A Cloud prompt
            # can keep Steam open. Never kill it or retry in the background.
            for _ in range(48):
                if not sync.client_open(root):
                    return True
                time.sleep(0.25)
            return False
        return True


def run(runtime):
    os.umask(0o077)
    fd = os.open(runtime / ".steam-control.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        marker = runtime / "steam-control"
        if not os.path.lexists(marker):
            return
        # Claim before invoking Steam, even if the worker exits unexpectedly.
        claimed = runtime / ".steam-control-claimed"
        os.replace(marker, claimed)
        try:
            raw, created = read(claimed, 96)
            tag, action = raw.split(" ", 1)
            if not re.fullmatch("[0-9a-f]{32}", tag):
                return
        except (OSError, ValueError):
            return
        finally:
            claimed.unlink(missing_ok=True)
        try:
            sent = forward(runtime, action, created)
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
            sent = False
        # Delivery is not proof that Steam paused, resumed or installed anything.
        sync.write(runtime / "steam-control-result", dict(tag=tag, sent=sent))


if __name__ == "__main__":
    run(Path(os.environ["XDG_RUNTIME_DIR"]))
