#!/usr/bin/python3
"""Bootstrap Valve's Linux ARM64 desktop client. Steam owns updates and sign-in."""
from contextlib import contextmanager
import ctypes
import errno
import fcntl
import hashlib
import os
from pathlib import Path
import re
import secrets
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

# Valve's steam_client_linuxarm64 manifest, build 1797911173. Only the
# updater is seeded. It fetches and verifies its own full installation.
PACKAGE = "bins_linuxarm64_linuxarm64.zip.f6846a7ecec89cbb7a9902beac0da7e1a0a5918c"
ARCHIVE_SIZE = 123200357
ARCHIVE_SHA = "6d1072a20f2bb681598b620721f425a3ebcff6c38bc2a0a98f5296419ccb290d"
UPDATER = "steamrtarm64/steam"
UPDATER_SIZE = 13365680
UPDATER_SHA = "d0b8ea98aa38fafa6eec177c77cddb5980b1bb35112c7712bd8c2cc2de87b69c"
MARKER = ".omdroid-steam-arm64"
REQUEST = "steam-arm64"
LIBRARY_PAGES = {
    "steam-library": "steam://open/library/view/home",
    "steam-downloads": "steam://open/downloads",
}
GAME_ACTIONS = {
    "steam-install:": "steam://install/",
    "steam-properties:": "steam://gameproperties/",
}
GE_RESTART = ".omdroid-ge-restart"
LIBRARIES = ("libgtk-x11-2.0.so.0", "libgdk-x11-2.0.so.0", "libnm.so.0",
             "libibus-1.0.so.5", "libdbusmenu-gtk.so.4")


def destination():
    return Path.home() / ".local/share/Steam"


def library_uri(action):
    # Steam owns sign-in, licences, storage selection and the install dialog.
    # No URL, launch arguments or game name can be provided by the caller.
    if action in LIBRARY_PAGES:
        return LIBRARY_PAGES[action]
    for prefix, uri in GAME_ACTIONS.items():
        if not action.startswith(prefix):
            continue
        appid = action[len(prefix):]
        if re.fullmatch("[1-9][0-9]{0,9}", appid) and int(appid) <= 4294967295:
            return uri + appid
    raise ValueError("Invalid Steam library action.")


def desktop_command(appid=None, *, action=None):
    command = ["/usr/bin/python3", str(Path(__file__))]
    if action is not None:
        if appid is not None:
            raise ValueError("Choose one Steam action.")
        library_uri(action)
        command.extend(["--library", action])
        # A terminal would tile beside Steam for the lifetime of the client.
        if managed(destination()):
            return command
    if appid is not None:
        if not re.fullmatch("[1-9][0-9]{0,9}", appid):
            raise ValueError("Invalid Steam app ID")
        command.append(appid)
    # Keep setup progress and errors visible for a first-time download.
    return ["/usr/bin/foot", "--title=Steam Client", *command]


def regular(path):
    try:
        return stat.S_ISREG(path.lstat().st_mode)
    except FileNotFoundError:
        return False


def managed(root):
    return (not root.is_symlink() and regular(root / MARKER)
            and not (root / "steamrtarm64").is_symlink()
            and regular(root / UPDATER) and os.access(root / UPDATER, os.X_OK))


def verify(path, size, digest):
    if regular(path) and path.stat().st_size == size:
        with path.open("rb") as src:
            if hashlib.file_digest(src, "sha256").hexdigest() == digest:
                return
    raise ValueError("Steam download failed verification. No installation was made.")


def download(path):
    subprocess.run([
        "/usr/bin/curl", "-q", "--ipv4", "--fail", "--show-error", "--progress-bar",
        "--proto", "=https", "--connect-timeout", "20", "--max-time", "900",
        "--retry", "2", "--retry-max-time", "900", "--max-filesize", str(ARCHIVE_SIZE),
        "--output", str(path), "https://client-update.akamai.steamstatic.com/" + PACKAGE,
    ], check=True, timeout=1850)


def bootstrap(root):
    if managed(root):
        return
    if os.path.lexists(root):
        raise ValueError("Existing Steam folder left untouched. Check your Linux Steam installation.")
    if shutil.disk_usage(root.parent).free < 4_000_000_000:
        raise ValueError("Free 4 GB for Steam setup, then retry.")
    print("Downloading Steam for ARM64 from Valve…", flush=True)
    with tempfile.TemporaryDirectory(prefix=".steam-seed-", dir=root.parent) as folder:
        archive = Path(folder) / "download"
        download(archive)
        verify(archive, ARCHIVE_SIZE, ARCHIVE_SHA)
        stage = Path(folder) / "Steam"
        binary = stage / UPDATER
        binary.parent.mkdir(parents=True)
        with zipfile.ZipFile(archive) as package:
            info = package.getinfo(UPDATER)
            if info.file_size != UPDATER_SIZE:
                raise ValueError("Steam updater size does not match.")
            with package.open(info) as src, binary.open("xb") as out:
                shutil.copyfileobj(src, out)
        verify(binary, UPDATER_SIZE, UPDATER_SHA)
        binary.chmod(0o700)
        (stage / MARKER).touch()
        if os.path.lexists(root):
            raise ValueError("Steam folder changed during setup. Please retry.")
        stage.rename(root)


def links(root, create):
    config = Path.home() / ".steam"
    if config.is_symlink() or (config.exists() and not config.is_dir()):
        raise ValueError("Existing .steam configuration left untouched.")
    if create:
        config.mkdir(exist_ok=True)
    # ARM64 Proton loads ~/.steam/sdkarm64/steamclient.so. Never replace
    # a pre-existing sdk64 entry, including links made by Preview 10.
    for name, target in (("steam", root), ("root", root), ("sdkarm64", root / "linuxarm64")):
        link = config / name
        if os.path.lexists(link):
            if not link.is_symlink() or link.resolve() != target.resolve():
                raise ValueError("Existing Steam library links left untouched.")
        elif create:
            link.symlink_to(target)


IPC_LIB = Path(__file__).with_name("steam-ipc-arm64.so")
IPC_SIZE = 22080
IPC_SHA = "d09802df98c58e09db3399ea5d70cf0b7ad8996cf119b5be85e3b817929c0b07"


def needs_ipc():
    # An IPC_PRIVATE set with zero members is invalid and can never create a set.
    libc = ctypes.CDLL(None, use_errno=True)
    return libc.semget(0, 0, 0) == -1 and ctypes.get_errno() == errno.ENOSYS


def client_ipc(env, extra):
    if not needs_ipc():
        return
    verify(IPC_LIB, IPC_SIZE, IPC_SHA)
    state = extra / "ipc"
    state.mkdir(mode=0o700)
    env["OMDROID_STEAM_IPC"] = str(state)
    libraries = [str(IPC_LIB), "/usr/lib/libXrandr.so.2", env.get("LD_PRELOAD")]
    env["LD_PRELOAD"] = ":".join(x for x in libraries if x)


def client_graphics(env):
    # The Fold's accelerated profile can exit during Steam system discovery.
    # Use the same software client profile as our signed-out session test.
    # GE-Proton restores the original driver selection for the game.
    if not env.get("OMDROID_STEAM_IPC") or env.get("OMDROID_GPU") != "kgsl":
        return
    for key in ("MESA_LOADER_DRIVER_OVERRIDE", "LIBGL_ALWAYS_SOFTWARE", "GALLIUM_DRIVER",
                "VK_ICD_FILENAMES", "FD_KGSL_ENABLE_DMABUF", "HYPRLAND_ANDROID_DMABUF",
                "LP_NUM_THREADS", "VK_DRIVER_FILES"):
        backup = "OMDROID_GAME_" + key
        env.pop(backup, None)
        if key in env:
            env[backup] = env.pop(key)
    env.update(OMDROID_STEAM_SOFTWARE_UI="1", MESA_LOADER_DRIVER_OVERRIDE="swrast",
               LIBGL_ALWAYS_SOFTWARE="1", GALLIUM_DRIVER="llvmpipe", LP_NUM_THREADS="2")


def tcp_table_available():
    try:
        with open("/proc/net/tcp", "rb") as table:
            return bool(table.read(1))
    except OSError:
        return False


def client_tools(env, runtime, extra):
    # Steam uses lsof to identify its own local web helper. Keep the
    # system tool if present. Expose only Valve's missing dependencies.
    path = env.get("PATH", os.defpath)
    if env.get("OMDROID_STEAM_IPC") and not tcp_table_available():
        helper = Path(__file__).with_name("steam_sockets.py")
        if regular(helper) and os.access(helper, os.X_OK):
            tools = extra / "tools"
            tools.mkdir(mode=0o700)
            (tools / "lsof").symlink_to(helper)
            env["OMDROID_STEAM_OWNERS"] = env["OMDROID_STEAM_IPC"]
            env["PATH"] = os.pathsep.join(part for part in (str(tools), path) if part)
        return
    if shutil.which("lsof", path=path):
        return
    base = runtime / "pv-runtime/steam-runtime-steamrt"
    for folder in sorted(base.glob("steamrt*_platform_*/files"), reverse=True):
        tool = folder / "libexec/lsof"
        library = folder / "lib/aarch64-linux-gnu/libselinux.so.1"
        if not (regular(tool) and os.access(tool, os.X_OK) and tool.resolve().is_relative_to(runtime.resolve())):
            continue
        if not Path("/usr/lib/libselinux.so.1").exists():
            if not regular(library) or not library.resolve().is_relative_to(runtime.resolve()):
                continue
            (extra / library.name).symlink_to(library)
        (extra / tool.name).symlink_to(tool)
        env["PATH"] = os.pathsep.join(part for part in (path, str(extra)) if part)
        return


def environment(root, extra):
    runtime = root / "steamrtarm64"
    # Supply only missing SONAMEs from Valve's own ARM64 Steam Runtime.
    # Keep the guest's libc, X11, Mesa and Vulkan drivers.
    for name in LIBRARIES:
        if (Path("/usr/lib") / name).exists():
            continue
        candidates = sorted(runtime.glob(
            "pv-runtime/steam-runtime-steamrt/steamrt*_platform_*/files/lib/aarch64-linux-gnu/" + name + ".*"))
        if candidates and regular(candidates[-1]):
            (extra / name).symlink_to(candidates[-1])
    env = os.environ.copy()
    # The optional bundled nghttp2 has an older ABI than Arch libcurl.
    paths = [env.get("LD_LIBRARY_PATH"), extra, runtime]
    client_ipc(env, extra)
    client_graphics(env)
    client_tools(env, runtime, extra)
    env.update(STEAMROOT=str(root), STEAMEXE="steam", STEAM_RUNTIME="0",
               SDL_VIDEODRIVER="x11", SDL_VIDEO_DRIVER="x11", GDK_BACKEND="x11",
               LD_LIBRARY_PATH=":".join(str(p) for p in paths if p))
    return env


@contextmanager
def display_lock(root, exclusive=False):
    # Steam forwards launches to its first instance. Keep every Desktop invocation
    # (including queue commands) on that display, or reserve one private display.
    fd = os.open(root.parent / ".omdroid-contained.lock",
                 os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    with os.fdopen(fd, "r+") as lock:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ValueError("Invalid Steam display lock")
        mode = fcntl.LOCK_EX if exclusive else fcntl.LOCK_SH
        fcntl.flock(lock, mode | fcntl.LOCK_NB)
        yield


def run(root, appid=None, *, direct=False, action=None, exclusive=False):
    if exclusive and not direct:
        raise ValueError("A private Steam window requires a game.")
    root.parent.mkdir(parents=True, exist_ok=True)
    with display_lock(root, exclusive):
        return _run(root, appid, direct, action, exclusive)


def _run(root, appid, direct, action, exclusive):
    if action is not None:
        if direct or appid is not None:
            raise ValueError("Choose one Steam action.")
        library_uri(action)
    if direct and appid is None:
        raise ValueError("Direct play requires an installed game.")
    if not os.getenv("DISPLAY"):
        raise ValueError("Steam needs Xwayland in Omarchy Desktop.")
    if appid is not None:
        import steam_library
        if (not re.fullmatch("[1-9][0-9]{0,9}", appid) or not managed(root)
                or not any(i == appid for i, _ in steam_library.games())):
            raise ValueError("Game is no longer installed in Steam.")
    fd = os.open(root.parent / ".omdroid-steam.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        links(root, False)
        bootstrap(root)
        links(root, True)
        (root / "logs").mkdir(exist_ok=True)
        if direct:
            import steam_proton
            steam_proton.refresh_launcher(root)
    # A second tap during slow startup used to create another stuck updater.
    # Keep this separate from the setup lock so tool installation stays available.
    fd = os.open(root.parent / ".omdroid-client.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as client:
        instance = None
        desktop_owner = False
        try:
            fcntl.flock(client, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            if exclusive or os.getenv("OMDROID_GAME_WINDOW") == "1":
                raise
            # Steam accepts requests through a second invocation only
            # once its command pipe exists. Never read or write that pipe here.
            try:
                ready = stat.S_ISFIFO((Path.home() / ".steam/steam.pipe").lstat().st_mode)
            except FileNotFoundError:
                ready = False
            if not ready:
                if appid is None:
                    raise RuntimeError("Steam is open or starting. Wait for its window, then retry.")
                raise RuntimeError("Steam is still starting. Wait for its window, then retry.")
            if appid is None and action is None:
                # A client started silently may have no visible window to return to.
                return launch(root, None, reopen=True)
        else:
            # A new client scans compatibility tools. Forwarding an action to
            # an existing client must not clear its pending restart.
            desktop_owner = (not exclusive and os.getenv("OMDROID_HOME") == "1"
                             and "OMDROID_GAME_WINDOW" not in os.environ)
            runtime = os.getenv("XDG_RUNTIME_DIR")
            if runtime and os.path.isabs(runtime):
                try:
                    (Path(runtime) / GE_RESTART).unlink(missing_ok=True)
                    with tempfile.NamedTemporaryFile(dir=runtime, delete=False) as stamp:
                        pass
                    os.replace(stamp.name, Path(runtime) / ".omdroid-steam-start")
                    if not exclusive:
                        instance = Path(runtime) / ".omdroid-steam-instance"
                        with tempfile.NamedTemporaryFile(dir=runtime, delete=False) as live:
                            live.write(secrets.token_hex(16).encode("ascii"))
                        os.replace(live.name, instance)
                except OSError:
                    pass
        try:
            # Never replace a live client's mapped pad when forwarding another
            # request. The first Desktop process may start from any library URI.
            if desktop_owner:
                return launch(root, appid, direct=direct, action=action, desktop_owner=True)
            if action is not None:
                return launch(root, None, action=action)
            if direct:
                return launch(root, appid, direct=True)
            launch(root, appid)
        finally:
            # Only the original client owns this record. Clear it before
            # releasing the lock, even when a launch failed or Steam crashed.
            if instance is not None:
                instance.unlink(missing_ok=True)


def client_tempdir():
    # A game window adds home-<16 hex>/tmp to the Android path for /tmp.
    # PRoot relocates overlong Unix socket names, hiding ipc/owner-* from
    # steam_sockets.py. Keep the full random suffix and a private directory.
    prefix = "s-" if os.getenv("OMDROID_GAME_WINDOW") == "1" else "omdroid-steam-"
    return tempfile.TemporaryDirectory(prefix=prefix)


def launch(root, appid, *, direct=False, reopen=False, action=None, desktop_owner=False):
    print("Starting Steam. Keep Desktop open while Steam updates. Sign in only if the Steam window appears.", flush=True)
    args = [str(root / UPDATER)]
    if action is None:
        args.append("-silent" if direct else "-bigpicture")
    args.append("-cef-disable-gpu")
    if action is not None:
        args.append(library_uri(action))
    if reopen:
        args.append("steam://open/bigpicture")
    if appid:
        args.append("steam://rungameid/" + appid)
    # Steam updates itself and returns 42 when its new executable is ready.
    # Re-discover libraries after every update, including the first install.
    for _ in range(4):
        if not managed(root):
            raise ValueError("Steam updater unavailable. Check your Steam installation.")
        with client_tempdir() as libs:
            env = environment(root, Path(libs))
            pad_enabled = False
            if desktop_owner or (direct and env.get("OMDROID_GAME_WINDOW") == "1"):
                import steam_pad
                pad_enabled = steam_pad.client(env, None if desktop_owner else appid, desktop=desktop_owner)
            try:
                code = subprocess.run(args, cwd=root, env=env,
                                      stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                      stderr=subprocess.DEVNULL).returncode
            finally:
                if pad_enabled:
                    steam_pad.clear_ready()
        if code != 42:
            if code == -11:
                raise RuntimeError("Steam exited unexpectedly (SIGSEGV). Your installation was left in place.")
            if code != 0:
                raise RuntimeError(f"Steam exited ({code}). Check ~/.local/share/Steam/logs in Desktop.")
            return
    raise RuntimeError("Steam requested repeated restarts. Close Steam and retry.")


def main(argv):
    library = len(argv) == 2 and argv[0] == "--library"
    try:
        os.umask(0o077)
        if library:
            run(destination(), action=argv[1])
        elif len(argv) == 2 and argv[0] == "--direct":
            run(destination(), argv[1], direct=True)
        elif len(argv) <= 1:
            run(destination(), *argv)
        else:
            raise ValueError("Unexpected Steam arguments.")
        return 0
    except BlockingIOError:
        print("Steam setup is already running.", flush=True)
    except subprocess.SubprocessError:
        print("Steam download interrupted. Check your network and retry.", flush=True)
    except (OSError, ValueError, RuntimeError, KeyError, zipfile.BadZipFile) as error:
        print("Steam:", error, flush=True)
    if sys.stdin.isatty():
        try:
            input("Press Enter to close…")
        except EOFError:
            pass
    elif library:
        try:
            subprocess.run(["/usr/bin/notify-send", "Omdroid Games",
                            "Couldn’t open Steam. Open Steam Client, finish setup or sign in, then retry."],
                           check=False, timeout=5)
        except (OSError, subprocess.SubprocessError):
            pass
    return 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
