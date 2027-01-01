"""Read Linux Steam manifests. Steam owns authentication, transfers and game commands."""
import itertools
import os
from pathlib import Path
import re
import shutil
import stat

import steam_arm64

STEAM_LINK = re.compile(r"\bsteam://(?:rungameid|run)/([1-9][0-9]{0,9})(?=\s|/|$|\")")
STEAM_ID = re.compile(r"omdroid-steam-([1-9][0-9]{0,9})\.desktop")
TOKEN = re.compile(r'\s*(?:"((?:[^"\\]|\\.)*)"|([{}]))')
MAX_BYTES = 512 * 1024
FEX_APP_ID = "3127680"  # Translation tool installed by Steam on ARM64.


def _fields(path, root):
    """Small, bounded subset of text KeyValues used for library and app manifests."""
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as src:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_size > MAX_BYTES:
                return {}
            data = src.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            return {}
        return parse_fields(data.decode("utf-8-sig").strip(), root)
    except (ValueError, OSError):
        pass
    return {}


def parse_fields(text, root, openings=None):
    """For a surgical config insertion also track opening braces and reject duplicate keys."""
    stack = [{}]
    key = None
    pos = 0
    while pos < len(text):
        token = TOKEN.match(text, pos)
        if not token:
            return {}
        pos = token.end()
        value, bracket = token.groups()
        if bracket == "{":
            if key is None or len(stack) > 8:
                return {}
            stack[-1][key] = child = {}
            if openings is not None:
                openings[id(child)] = pos
            stack.append(child)
            key = None
        elif bracket == "}":
            if key is not None or len(stack) == 1:
                return {}
            stack.pop()
        elif key is None:
            key = value.lower()
            if openings is not None and key in stack[-1]:
                return {}  # Never edit a file with ambiguous keys.
        else:
            stack[-1][key] = re.sub(r'\\(["\\])', r'\1', value)
            key = None
    result = stack[0].get(root)
    if len(stack) == 1 and key is None and isinstance(result, dict):
        return result
    return {}


def libraries():
    locations = [Path.home() / part / "steamapps" for part in
                 (".local/share/Steam", ".steam/steam", ".steam/debian-installation")]
    for base in list(locations):
        for key, record in _fields(base / "libraryfolders.vdf", "libraryfolders").items():
            if not key.isdecimal():
                continue
            path = record.get("path") if isinstance(record, dict) else record
            if isinstance(path, str) and path.startswith("/") and "\0" not in path and len(path) < 1024:
                locations.append(Path(path) / "steamapps")
        if len(locations) > 3:
            break
    seen = set()
    for path in locations[:20]:
        try:
            info = path.stat()
        except OSError:
            continue
        key = info.st_dev, info.st_ino
        if stat.S_ISDIR(info.st_mode) and key not in seen:
            seen.add(key)
            yield path


def _manifests():
    for folder in libraries():
        for file in itertools.islice(folder.glob("appmanifest_*.acf"), 512):
            match = re.fullmatch(r"appmanifest_([1-9][0-9]{0,9})\.acf", file.name)
            if not match or int(match[1]) > 4294967295 or match[1] == FEX_APP_ID:
                continue
            data = _fields(file, "appstate")
            name = data.get("name")
            if (data.get("appid") != match[1] or not isinstance(name, str)
                    or "\0" in name or not 1 <= len(name.strip()) <= 100):
                continue
            name = " ".join(name.split())
            if name.startswith(("Steam Linux Runtime", "Steamworks Common Redistributables",
                                "Proton ", "Steamworks SDK Redist")):
                continue
            yield folder, match[1], name, data


def games(sizes=None):
    if not steam_arm64.managed(steam_arm64.destination()) and not shutil.which("steam"):
        return
    seen = set()
    for folder, appid, name, data in _manifests():
        directory = data.get("installdir")
        if (appid in seen or data.get("stateflags") != "4"
                or not isinstance(directory, str) or directory in ("", ".", "..")
                or "/" in directory or "\0" in directory
                or not (folder / "common" / directory).is_dir()):
            continue
        seen.add(appid)
        if sizes is not None and (size := _number(data.get("sizeondisk"))):
            sizes[appid] = size
        yield appid, name
        if len(seen) == 512:
            return


# Steam EAppState bits. See github.com/SteamRE/open-steamworks, AppsCommon.h.
UPDATE_REQUIRED = 1 << 1
FILES_DAMAGED = (1 << 5) | (1 << 7)
RUNNING = 1 << 8
PAUSED = 1 << 9
STARTED = 1 << 10
UNINSTALLING = 1 << 11
VALIDATING = 1 << 17
ADDING_FILES = 1 << 18
PREALLOCATING = 1 << 19
DOWNLOADING = 1 << 20
STAGING = 1 << 21
COMMITTING = 1 << 22


def _number(value):
    if isinstance(value, str) and re.fullmatch("[0-9]{1,19}", value):
        n = int(value)
        if n <= 9223372036854775807:
            return n
    return None


def _counters(done, total):
    done, total = _number(done), _number(total)
    return (done, total) if done is not None and total is not None and done <= total else (0, 0)


def _progress(data):
    flags = _number(data.get("stateflags"))
    if flags is None or flags > 4294967295 or flags & UNINSTALLING:
        return None
    done, total = _counters(data.get("bytesdownloaded"), data.get("bytestodownload"))
    if flags & PAUSED:
        phase = "paused"
    elif flags & VALIDATING:
        # Network and staging totals cannot tell us how much has been checked.
        return "verifying", 0, 0
    elif flags & DOWNLOADING and (not flags & STAGING or done < total):
        phase = "downloading"
    elif flags & (ADDING_FILES | PREALLOCATING | STAGING | COMMITTING):
        phase = "installing"
    elif flags & RUNNING:
        phase = "downloading" if total and done < total else "installing"
    elif flags & UPDATE_REQUIRED and _number(data.get("scheduledautoupdate")):
        phase = "queued"
    elif flags & (STARTED | FILES_DAMAGED):
        # UpdateStarted alone can persist after a failed or interrupted download.
        phase = "incomplete"
    elif flags & UPDATE_REQUIRED:
        phase = "update"
    else:
        return None
    if phase == "installing" or (done == total and flags & STAGING):
        done, total = _counters(data.get("bytesstaged"), data.get("bytestostage"))
    return phase, done, total


def downloads(staging=None, phases=None):
    """Last checkpoint written by managed Steam. A zero total is indeterminate."""
    if not steam_arm64.managed(steam_arm64.destination()):
        return
    seen = set()
    for folder, appid, name, data in _manifests():
        if appid in seen:
            continue
        progress = _progress(data)
        if progress is None:
            continue
        phase, done, total = progress
        # Steam can persist only UpdateRequired or UpdateRequired|Started
        # throughout a transfer. Refine these ambiguous flags only, keeping
        # the saved byte counters and all explicit ACF states authoritative.
        if phases and data["stateflags"] in ("2", "1026") and phase in ("update", "incomplete"):
            phase = phases.get(appid, phase)
            if phase == "verifying":
                done, total = 0, 0  # Download bytes cannot measure verification.
        seen.add(appid)
        # Only an active download can be sampled. Keep paths out of the public snapshot.
        if (staging is not None and phase == "downloading"
                and not int(data["stateflags"]) & PREALLOCATING and (not total or done < total)):
            staging[appid] = folder
        yield dict(id=appid, name=name, phase=phase, done=done, total=total)
        if len(seen) == 512:
            return


def managed_shortcut(commandline):
    # A Steam-created desktop shortcut shadows the manifest in both catalogues.
    # Use the same revalidated ARM64 path for it, preserving its icon and pin.
    match = STEAM_LINK.search(commandline or "")
    if match and steam_arm64.managed(steam_arm64.destination()):
        return match[1]
    return None


def command(appid):
    if not any(ident == appid for ident, _ in games()):
        raise ValueError("Steam game is no longer installed")
    if steam_arm64.managed(steam_arm64.destination()):
        return steam_arm64.desktop_command(appid)
    client = shutil.which("steam")
    if not client:
        raise ValueError("Steam game is no longer installed")
    return [client, "steam://rungameid/" + appid]
