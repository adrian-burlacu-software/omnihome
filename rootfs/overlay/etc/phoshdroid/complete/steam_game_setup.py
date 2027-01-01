"""One-time, user-confirmed GE-Proton setup for Windows Steam games before Steam starts."""
import hashlib
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import time

import steam_arm64
import steam_compat as compat
from steam_direct import publish
import steam_library
import steam_proton as ge

BUSY, INSTALL_FAILED, SELECTION_FAILED, CUSTOM_TOOL = 77, 81, 82, 83
CHOICES = ("ge-select", "ge-install", "ge-skip")
CONFIG_LIMIT = 2 * 1024 * 1024
APPID = re.compile(r"[1-9][0-9]{0,9}")


def _snapshot(path):
    # Steam owns this file. Reject indirect files, including linked parents.
    if path.resolve() != path:
        raise ValueError
    fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW)
    with os.fdopen(fd, "rb") as src:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= CONFIG_LIMIT:
            raise ValueError
        data = src.read(CONFIG_LIMIT + 1)
        if len(data) != info.st_size or b"\x00" in data:
            raise ValueError
        return (info.st_dev, info.st_ino, info.st_ctime_ns, stat.S_IMODE(info.st_mode), data)


def _mapping(data, appid):
    """Never serialize Steam's other settings. Return the exact insertion point."""
    if not isinstance(appid, str) or not APPID.fullmatch(appid) or int(appid) > 0xffffffff:
        raise ValueError
    text = data.decode("utf-8-sig")
    positions = {}
    node = steam_library.parse_fields(text.rstrip(), "installconfigstore", positions)
    for key in ("software", "valve", "steam"):
        node = node.get(key)
        if not isinstance(node, dict):
            raise ValueError
    mapping = node.get("compattoolmapping", {})
    legacy = node.get("toolmapping", {})
    if not isinstance(mapping, dict) or not isinstance(legacy, dict):
        raise ValueError
    # A user's own tool (including an old ToolMapping) takes precedence.
    for table in (mapping, legacy):
        if appid in table:
            entry = table[appid]
            if not isinstance(entry, dict) or not isinstance(entry.get("name"), str):
                raise ValueError
            return entry["name"], None
    # If Omdroid GE-Proton is already Steam's global default, no per-game edit is needed.
    global_entry = mapping.get("0")
    if isinstance(global_entry, dict) and global_entry.get("name") == ge.TOOL:
        return ge.TOOL, None
    create = "compattoolmapping" not in node
    offset = positions[id(node if create else mapping)]
    block = [
        '\t' * 5 + f'"{appid}"',
        '\t' * 5 + '{',
        '\t' * 6 + f'"name"\t\t"{ge.TOOL}"',
        '\t' * 6 + '"config"\t\t""',
        '\t' * 6 + '"priority"\t\t"250"',
        '\t' * 5 + '}',
    ]
    if create:
        block = ['\t' * 4 + '"CompatToolMapping"', '\t' * 4 + '{', *block, '\t' * 4 + '}']
    newline = "\r\n" if "\r\n" in text else "\n"
    # Preserve BOM, whitespace, line endings and unrelated bytes exactly.
    offset = len(data) - len(text[offset:].encode())
    return None, data[:offset] + newline.join(["", *block]).encode() + data[offset:]


def _select(path, appid, original, updated, busy, cancelled):
    if len(updated) > CONFIG_LIMIT or _mapping(updated, appid)[0] != ge.TOOL:
        return SELECTION_FAILED
    with tempfile.TemporaryDirectory(dir=path.parent, prefix=".omdroid-ge-") as stage:
        target = Path(stage) / "config.vdf"
        with target.open("xb") as output:
            output.write(updated)
            output.flush()
            os.fchmod(output.fileno(), original[3] & 0o777)
            os.fsync(output.fileno())
        if busy():
            return BUSY
        if _snapshot(path) != original:
            return SELECTION_FAILED
        if cancelled():
            return 0
        os.replace(target, path)
        if _snapshot(path)[-1] != updated:
            return SELECTION_FAILED
    return None


def _choice(runtime, prompt, cancelled):
    markers = {key: runtime / ("steam-" + key) for key in CHOICES}
    if any(os.path.lexists(path) for path in markers.values()):
        raise ValueError
    publish(runtime / "steam-contained", prompt)
    while not cancelled():
        answers = [key for key, path in markers.items() if os.path.lexists(path)]
        if answers:
            if len(answers) != 1 or answers[0] not in (prompt, "ge-skip"):
                raise ValueError
            marker = markers[answers[0]]
            info = marker.lstat()
            if not stat.S_ISREG(info.st_mode) or info.st_size or info.st_nlink != 1:
                raise ValueError
            marker.unlink()
            return answers[0]
        time.sleep(0.2)
    return None


def _stock(tool):
    if tool.resolve() != tool or not ge.ready(tool):
        return False
    for name, expected in (("compatibilitytool.vdf", ge.COMPATIBILITY.encode()),
                           ("toolmanifest.vdf", ge.MANIFEST.encode())):
        if not compat.matches(tool / name, hashlib.sha256(expected).hexdigest(), len(expected)):
            return False
    launcher = tool / "omdroid-proton"
    if launcher.stat().st_size > 8192:
        return False
    digest = hashlib.sha256(launcher.read_bytes()).hexdigest()
    return digest in ge.PRIOR_LAUNCHERS or digest == hashlib.sha256(ge.LAUNCHER.read_bytes()).hexdigest()


def _windows_manifest(folder, appid):
    manifest = steam_library._fields(folder / f"appmanifest_{appid}.acf", "appstate")
    directory = manifest.get("installdir")
    if (manifest.get("appid") != appid or manifest.get("stateflags") != "4"
            or not isinstance(directory, str) or directory in ("", ".", "..")
            or "/" in directory or "\0" in directory
            or not (folder / "common" / directory).is_dir()):
        return False
    # Steam writes platform_override_source="windows" and platform_override_dest="linux"
    # when installing Windows depots on Linux, leaving native Linux builds untouched.
    for section in ("mountedconfig", "userconfig"):
        config = manifest.get(section)
        if (isinstance(config, dict)
                and config.get("platform_override_source") == "windows"
                and config.get("platform_override_dest") == "linux"):
            return True
    return False


def _eligible(root, appid):
    if not steam_arm64.managed(root) or not compat.matches(compat.READER, compat.READER_SHA, 64 * 1024):
        return False
    if appid == compat.WITCHER_ID:
        game = root / "steamapps/common/The Witcher 3"
        if (steam_arm64.regular(game / "REDprelauncher.exe")
                and compat.witcher_command(root, ["waitforexitandrun", str(game / "REDprelauncher.exe")]) is not None):
            return True
    return any(_windows_manifest(folder, appid) for folder in steam_library.libraries())


def prepare(root, runtime, appid, mode, busy):
    """Caller owns the exclusive display lock. None continues, 0 cancels."""
    if (not isinstance(appid, str) or not APPID.fullmatch(appid) or int(appid) > 0xffffffff
            or mode != "auto" or os.getenv("OMDROID_GPU") != "kgsl"
            or os.getenv("OMDROID_GAME_WINDOW") != "1" or os.getenv("PROTON_USE_WINED3D") == "1"):
        return None
    try:
        if not _eligible(root, appid):
            return None
    except (OSError, ValueError, RuntimeError):
        return None  # Unknown build or executable keeps the previous Steam route.
    status = runtime / "steam-contained"
    path = root / "config/config.vdf"
    tool = root / "compatibilitytools.d" / ge.TOOL

    def cancelled():
        return steam_arm64.regular(runtime / "steam-close")

    try:
        original = _snapshot(path)
        selected, updated = _mapping(original[-1], appid)
        if selected is not None and selected != ge.TOOL:
            return None
        if tool.parent.is_symlink():
            return CUSTOM_TOOL
        missing = not os.path.lexists(tool)
        if not missing:
            if not _stock(tool):
                return CUSTOM_TOOL
            if selected == ge.TOOL:
                return None  # Normal direct play refreshes a known old wrapper.
        prompt = "ge-install" if missing else "ge-select"
        choice = _choice(runtime, prompt, cancelled)
        if choice is None or cancelled():
            return 0
        if choice == "ge-skip":
            return None
        if busy():
            return BUSY
        if _snapshot(path) != original or not _eligible(root, appid):
            return SELECTION_FAILED
        if missing:
            publish(status, "ge-download")
            try:
                ge.install(root, cancelled=cancelled)
            except ge.SetupCancelled:
                return 0
            except (ValueError, OSError, subprocess.SubprocessError):
                return INSTALL_FAILED
        publish(status, "ge-setup")
        if cancelled():
            return 0
        if not _stock(tool):
            return CUSTOM_TOOL
        if not _eligible(root, appid) or _snapshot(path) != original:
            return SELECTION_FAILED
        if updated is not None:
            return _select(path, appid, original, updated, busy, cancelled)
        return None
    except (ValueError, OSError, RuntimeError):
        return SELECTION_FAILED
