#!/usr/bin/env python3
"""Reuse successful persistent setup only while its inputs AND outputs match.

Small configuration files are hashed on every call, including user edits that
keep a file's size/mtime. Symlink identities and executable availability are
checked too. No process lifecycle, runtime socket or plugin index is cached.
OMDROID_SETUP_CACHE=0 restores the uncached path for comparisons/recovery.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile


def record(path, content=True):
    path = Path(path)
    try:
        info = path.lstat()
    except FileNotFoundError:
        return [str(path), "missing"]
    if stat.S_ISLNK(info.st_mode):
        target = hashlib.sha256(path.read_bytes()).hexdigest() if content and path.is_file() else None
        return [str(path), "link", os.readlink(path), path.exists(), os.access(path, os.X_OK), target]
    if stat.S_ISREG(info.st_mode):
        value = hashlib.sha256(path.read_bytes()).hexdigest() if content else [info.st_size, info.st_mtime_ns]
        return [str(path), "file", stat.S_IMODE(info.st_mode), value]
    return [str(path), "other", info.st_mode]


def context(kind, script):
    env = os.environ
    home = Path(env.get("HOME", "/home/omarchy"))
    config = home / ".config"
    state = home / ".local/state/omdroid"
    files = {script, Path(__file__).resolve()}
    links = set()
    commands = []
    eligible = env.get("OMDROID_SETUP_CACHE", "1") != "0"
    directory = Path(env.get("OMDROID_COMPLETE_DIR", str(script.parent)))
    binary = Path(env.get("OMDROID_COMPLETE_BIN", "/usr/local/bin"))
    usrbin = Path(env.get("OMDROID_COMPLETE_USRBIN", "/usr/bin"))
    omarchy_bin = Path(env.get("OMDROID_COMPLETE_OMARCHY_BIN", "/usr/share/omarchy/bin"))
    marker = omarchy_bin.parent / "omdroid-platform"
    eligible = eligible and marker.is_file()
    files.add(marker)
    files.update(directory.glob("*.py"))
    files.update(directory.glob("*.sh"))
    files.update(directory.joinpath("bin").glob("*"))
    files.update(config / p for p in ("hypr/looknfeel.lua", "omarchy/extensions/omarchy-menu.jsonc", "brave-flags.conf"))
    flags_dir = Path(env.get("XDG_CONFIG_HOME") or str(config))
    files.update(flags_dir / p for p in ("brave-flags.conf", "chromium-flags.conf"))
    files.update(state / "complete" / p for p in ("stay-awake.ours", "editor.ours"))
    files.update(home / ".local/state/omarchy" / p for p in ("indicators/stay-awake", "defaults/editor"))
    browsers = ("brave", "chromium", "google-chrome-stable", "microsoft-edge-stable", "vivaldi-stable", "opera")
    links.update(usrbin / name for name in browsers)
    links.update(binary / name for name in (*browsers, "omarchy-system-lock", "omarchy-system-logout",
                 "omarchy-system-reboot", "omarchy-system-shutdown", "systemctl", "omdroid-session",
                 "xdg-terminal-exec", "omarchy-default-terminal", "omdroid-codex"))
    links.add(omarchy_bin / "omarchy-default-terminal")
    links.add(Path(env.get("OMDROID_COMPLETE_REAL_XTE", "/usr/bin/xdg-terminal-exec")))
    commands = [env.get("OMDROID_COMPLETE_NVIM", "nvim"), env.get("OMDROID_COMPLETE_NANO", "nano"), "brave", "bash"]
    # Capture both command resolution and executable permissions, including a
    # package installed later or a PATH override used by a test/developer.
    resolved = [(command, shutil.which(command)) for command in commands]
    links.update(Path(path) for _, path in resolved if path)
    switches = {key: value for key, value in env.items()
                if key.startswith("OMDROID_") and key != "OMDROID_SESSION_ENV_READ"}
    switches.update({key: env.get(key, "") for key in ("HOME", "PATH", "OMARCHY_PATH", "XDG_CONFIG_HOME")})
    snapshot = [1, switches, resolved, [record(path) for path in sorted(files)],
                [record(path, False) for path in sorted(links)]]
    digest = hashlib.sha256(json.dumps(snapshot, sort_keys=True).encode()).hexdigest()
    return eligible, state / ("setup-" + kind + ".sha256"), digest


def main():
    kind, script_arg = sys.argv[1:]
    if kind != "complete":
        raise ValueError("unknown setup kind")
    script = Path(script_arg).resolve()
    cache = None
    try:
        eligible, cache, before = context(kind, script)
        if eligible and cache.is_file() and cache.read_text().strip() == before:
            print("setup: " + kind + " unchanged", flush=True)
            return 0
    except (OSError, ValueError) as error:
        eligible = False
        print("setup: checking " + kind + " failed; running setup: " + str(error), flush=True)
    result = subprocess.run(["bash", str(script)]).returncode
    if result == 0 and eligible:
        try:
            _, cache, after = context(kind, script)
            cache.parent.mkdir(parents=True, exist_ok=True)
            fd, temporary = tempfile.mkstemp(prefix=".setup-", dir=cache.parent)
            try:
                with os.fdopen(fd, "w") as output:
                    output.write(after + "\n")
                os.replace(temporary, cache)
            finally:
                if os.path.exists(temporary):
                    os.unlink(temporary)
        except OSError as error:
            print("setup: cannot cache " + kind + ": " + str(error), flush=True)
    elif cache is not None:
        try:
            cache.unlink(missing_ok=True)
        except OSError:
            pass
    return result


if __name__ == "__main__":
    sys.exit(main())
