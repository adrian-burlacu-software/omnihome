#!/usr/bin/python3
"""Opt-in ARM64 Steam compatibility tool for the Omdroid PRoot guest."""
import fcntl
import hashlib
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import time

import steam_arm64

RELEASE = "GE-Proton11-20"
PACKAGE = RELEASE + "-aarch64"
URL = ("https://github.com/GloriousEggroll/proton-ge-custom/releases/download/"
       + RELEASE + "/" + PACKAGE + ".tar.gz")
SIZE = 683076966
SHA256 = "bc8b7ad6aba1995cd80f232e90b192dba5a56321fa753f6cedcaa60e56da9cb5"
TOOL = "omdroid-ge-11-20-arm64"
SETUP_LOCK = ".omdroid-ge-setup"
NAME = "Omdroid GE-Proton 11-20 ARM64"
LAUNCHER = Path(__file__).with_name("omdroid-proton.py")
REQUIRED = ("proton", "files/bin/wine", "files/bin/wineserver",
            "files/lib/wine/aarch64-unix/libarm64ecfex.so",
            "files/lib/wine/aarch64-unix/libwow64fex.so")

# Register a separate tool, keeping upstream files intact inside runtime/.
# The stock GE manifest requests a second Linux namespace container. Omdroid
# supplies the ARM64 libraries in its guest and launches Proton there directly.
COMPATIBILITY = f'''"compatibilitytools"
{{
    "compat_tools"
    {{
        "{TOOL}"
        {{
            "install_path" "."
            "display_name" "{NAME}"
            "from_oslist" "windows"
            "to_oslist" "linux"
        }}
    }}
}}
'''
MANIFEST = '''"manifest"
{
    "version" "2"
    "commandline" "/omdroid-proton %verb%"
    "use_sessions" "1"
    "compatmanager_layer_name" "proton"
}
'''


class SetupCancelled(Exception):
    pass


def _run(command, timeout, cancelled):
    if cancelled is None:
        return subprocess.run(command, check=True, timeout=timeout)
    # Only the private game window can request a cancellation. Stop just
    # our own downloader or unpacker before removing its staging directory.
    deadline = time.monotonic() + timeout
    with subprocess.Popen(command) as process:
        try:
            while process.poll() is None:
                if cancelled():
                    raise SetupCancelled
                if time.monotonic() >= deadline:
                    raise subprocess.TimeoutExpired(command, timeout)
                time.sleep(0.25)
            if process.returncode:
                raise subprocess.CalledProcessError(process.returncode, command)
        finally:
            if process.poll() is None:
                process.kill()


def download(path, cancelled=None):
    _run([
        "/usr/bin/curl", "-q", "--ipv4", "--fail", "--show-error", "--progress-bar",
        "--location", "--proto", "=https", "--proto-redir", "=https", "--max-redirs", "4",
        "--connect-timeout", "20", "--max-time", "1800", "--retry", "1",
        "--max-filesize", str(SIZE), "--output", str(path), URL,
    ], 3650, cancelled)


def valid_runtime(runtime):
    return (not runtime.is_symlink()
            and all(steam_arm64.regular(runtime / path) for path in REQUIRED)
            and all(os.access(runtime / path, os.X_OK) for path in REQUIRED[:3]))


def ready(target):
    try:
        return _ready(target)
    except OSError:
        return False


def _ready(target):
    marker = target / ".omdroid-ge"
    return (not target.is_symlink() and steam_arm64.regular(marker)
            and marker.stat().st_size == 64 and marker.read_bytes() == SHA256.encode()
            and valid_runtime(target / "runtime")
            and all(steam_arm64.regular(target / path) for path in
                    ("compatibilitytool.vdf", "toolmanifest.vdf", "omdroid-proton"))
            and os.access(target / "omdroid-proton", os.X_OK))


def setup_status(root, runtime):
    """The lock survives a failed setup. Only a live owner means installing."""
    try:
        if not steam_arm64.managed(root):
            return "missing"
        lock = runtime / SETUP_LOCK
        attempted = os.path.lexists(lock)
        if attempted:
            fd = os.open(lock, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as stream:
                if not stat.S_ISREG(os.fstat(fd).st_mode):
                    return "failed"
                try:
                    fcntl.flock(stream, fcntl.LOCK_SH | fcntl.LOCK_NB)
                except BlockingIOError:
                    return "installing"
        tools = root / "compatibilitytools.d"
        if tools.is_symlink():
            return "failed"
        if not ready(tools / TOOL):
            return "failed" if attempted or os.path.lexists(tools / TOOL) else "missing"
        if steam_arm64.regular(runtime / steam_arm64.GE_RESTART):
            from steam_sync import client_open
            if client_open(root):
                return "restart"
        return "ready"
    except OSError:
        return "failed"


# Only update an unmodified Omdroid launcher from the earlier previews.
# Leave Valve files, GE-Proton, custom launchers and prefixes alone.
PRIOR_LAUNCHERS = {
    "bca82f279df12ce60267769db7248384137bedc76b8348d6ff1db817d880d4f3",  # Home 11.28
    "5f0b5f66cb1e02ec94303e65affc43ae68433741341daf2f550721f8d9c6189b",  # Home 11.27
    "71565cdbef6bd208bfe1f042ae782fa3bdd010860308f3119710c16c01da7d38",  # Home 11.20
    "fba09e7266405a357c53a2341ab0811650de6d140ae20de152c4bff0d7372e83",  # Home 11.12
    "b4cef006fe6e97c418c1f4f3a6a4a4ec11a9266724fbeb37a642dd80bffd8d54",
    "d1fb3ca7007775a79cce68ffbd169a1d6b5784d5cdd07722921913dc5165672d",
}


def refresh_launcher(root):
    tools = root / "compatibilitytools.d"
    target = tools / TOOL
    if tools.is_symlink() or not ready(target):
        return
    launcher = target / "omdroid-proton"
    info = launcher.lstat()
    if info.st_size > 8192 or hashlib.sha256(launcher.read_bytes()).hexdigest() not in PRIOR_LAUNCHERS:
        return
    with tempfile.TemporaryDirectory(dir=target) as stage:
        copy = Path(stage) / "launcher"
        shutil.copyfile(LAUNCHER, copy)
        copy.chmod(0o700)
        current = launcher.lstat()
        if os.path.samestat(current, info) and current.st_ctime_ns == info.st_ctime_ns:
            os.replace(copy, launcher)


def install(root, runtime_dir=None, *, cancelled=None):
    if not steam_arm64.managed(root):
        raise ValueError("Open Steam Client in Omdroid first and let it finish updating.")
    tools = root / "compatibilitytools.d"
    target = tools / TOOL
    # Serialize setup with the existing Steam bootstrap. Publish the tool only
    # after verification, extraction and manifest creation have all succeeded.
    fd = os.open(root.parent / ".omdroid-steam.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if tools.is_symlink():
            raise ValueError("Existing Steam tool directory link left untouched.")
        tools.mkdir(exist_ok=True)
        if os.path.lexists(target):
            if ready(target):
                refresh_launcher(root)
                return
            raise ValueError("Existing compatibility tool left untouched. Check " + str(target))
        if shutil.disk_usage(root).free < 4_000_000_000:
            raise ValueError("Free 4 GB for setup, plus space for the game and its Windows prefix.")
        with tempfile.TemporaryDirectory(dir=root, prefix=".omdroid-ge-") as temp:
            archive = Path(temp) / "download"
            print("Downloading GE-Proton for ARM64 from GitHub…", flush=True)
            if cancelled is None:
                download(archive)
            else:
                download(archive, cancelled)
            print("Checking GE-Proton…", flush=True)
            steam_arm64.verify(archive, SIZE, SHA256)
            stage = Path(temp) / "tool"
            stage.mkdir()
            print("Unpacking Wine and FEX. Keep Desktop open…", flush=True)
            if cancelled and cancelled():
                raise SetupCancelled
            _run(["/usr/bin/bsdtar", "-xzf", str(archive), "--no-same-owner",
                  "--no-same-permissions", "-C", str(stage), PACKAGE], 1800, cancelled)
            runtime = stage / PACKAGE
            if not valid_runtime(runtime):
                raise ValueError("Incomplete GE-Proton runtime. No tool installed.")
            runtime.rename(stage / "runtime")
            (stage / "compatibilitytool.vdf").write_text(COMPATIBILITY)
            (stage / "toolmanifest.vdf").write_text(MANIFEST)
            shutil.copyfile(LAUNCHER, stage / "omdroid-proton")
            (stage / "omdroid-proton").chmod(0o700)
            (stage / ".omdroid-ge").write_text(SHA256)
            if tools.is_symlink() or os.path.lexists(target):
                raise ValueError("Steam tool directory changed. Please retry.")
            if runtime_dir is not None:
                from steam_sync import client_open
                notice = runtime_dir / steam_arm64.GE_RESTART
                if client_open(root) and not steam_arm64.regular(notice):
                    notice.touch(mode=0o600, exist_ok=False)
            if cancelled and cancelled():
                raise SetupCancelled
            stage.rename(target)


def _notify(message):
    try:
        subprocess.run(["/usr/bin/notify-send", "Omdroid Games", message],
                       check=False, timeout=3)
    except (OSError, subprocess.SubprocessError):
        pass


def setup(root, runtime, home=False):
    if not steam_arm64.managed(root):
        raise ValueError("Open Steam Client in Omdroid first and let it finish updating.")
    fd = os.open(runtime / SETUP_LOCK, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    with os.fdopen(fd, "r+") as lock:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ValueError("Could not record GE-Proton setup.")
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if home:
            _notify("Setting up GE-Proton. Keep Desktop open and check progress in Games → Steam Library.")
        install(root, runtime)


def main(*, home=False):
    os.umask(0o077)
    try:
        root = steam_arm64.destination()
        runtime = os.getenv("XDG_RUNTIME_DIR")
        if runtime and os.path.isabs(runtime):
            setup(root, Path(runtime), home)
        elif home:
            raise ValueError("Open Desktop before starting setup.")
        else:
            install(root)
        if home:
            _notify("GE-Proton installed. If Steam was running, exit and reopen it. "
                    "Select Omdroid GE-Proton in the game’s Compatibility settings.")
        print(NAME + " is installed. Fully exit Steam and reopen it.\n"
              "In Library, choose a Windows game → Properties → Compatibility.\n"
              "Force a specific tool, select " + NAME + ", then install or play.")
        return 0
    except BlockingIOError:
        print("Another Steam setup is already running.")
        if home:
            _notify("Steam setup is already running. Check Steam Library before retrying.")
        return 1
    except subprocess.SubprocessError:
        print("GE-Proton download or extraction interrupted. Check the network and storage, then retry.")
    except (OSError, ValueError) as error:
        print("GE-Proton setup failed.", error)
    if home:
        _notify("GE-Proton setup failed. Check Steam setup, your network and 4 GB free space, then retry.")
    return 1


if __name__ == "__main__":
    result = main()
    if sys.stdin.isatty():
        try:
            input("Press Enter to close…")
        except EOFError:
            pass
    raise SystemExit(result)
