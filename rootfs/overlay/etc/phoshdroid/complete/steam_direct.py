"""Direct play in the existing desktop. The observer and Steam have different lifetimes."""
import fcntl
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time

import steam_arm64
import steam_library
from steam_windows import Watch


REQUEST = re.compile(r"play:([1-9][0-9]{0,9}):([a-f0-9]{32})(?::(auto|30|40|45|60):(hud|off))?")
START_TIMEOUT = 300
IPC_TIMEOUT = 15


def publish(path, value):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(value.encode("ascii"))
    os.replace(tmp.name, path)


def monitor(watch, client, status, detach):
    # A second invocation can exit immediately after forwarding to an existing
    # Steam client. Only the compositor can confirm a game appeared or closed.
    began = last_reply = time.monotonic()
    started = False
    prior = None
    while not os.path.lexists(detach):
        phase = watch.poll()
        now = time.monotonic()
        if phase == "unavailable":
            if now - last_reply > IPC_TIMEOUT:
                return "unavailable"
        else:
            last_reply = now
            if phase == "running":
                started = True
            if phase == "closed" and started:
                return "closed"
            if phase != prior:
                publish(status, phase)
                prior = phase
        if not started:
            if phase == "prompt":
                # Never cover login with a timeout while the user is signing in.
                began = now
            elif client.poll() not in (None, 0):
                return "failed"
            elif now - began >= START_TIMEOUT:
                return "timeout"
        time.sleep(1.0 if phase == "running" else 0.5)
    return "detached"


def run(runtime, key):
    match = REQUEST.fullmatch(key)
    if not match or int(match[1]) > 4294967295 or not runtime.is_absolute():
        raise ValueError("Invalid direct play request")
    appid, tag, cap, hud = match.groups()
    status = runtime / ("steam-direct-" + tag)
    detach = runtime / ("steam-detach-" + tag)
    profile = runtime / "omdroid-game-profile"
    os.umask(0o077)
    try:
        fd = os.open(runtime / ".steam-direct.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "r+") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                publish(status, "busy")
                return 1
            if os.path.lexists(detach):
                return 0
            if not steam_arm64.managed(steam_arm64.destination()) or appid not in dict(steam_library.games()):
                publish(status, "missing")
                return 1
            watch = Watch(appid)
            publish(status, "waiting")
            try:
                if cap and (cap != "auto" or hud == "hud"):
                    publish(profile, f"{appid}:{cap}:{hud}")
                else:
                    profile.unlink(missing_ok=True)
                # Preserve the setup/client locks, update retries and private runtime
                # for as long as Steam lives, even after the game or observer exits.
                client = subprocess.Popen(
                    ["/usr/bin/python3", str(Path(steam_arm64.__file__)), "--direct", appid],
                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                    start_new_session=True)
                result = monitor(watch, client, status, detach)
            finally:
                profile.unlink(missing_ok=True)
                detach.unlink(missing_ok=True)
            publish(status, result)
            return 0 if result in ("closed", "detached") else 1
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
        publish(status, "failed")
        return 1
