#!/usr/bin/python3
"""One Steam game on a private fixed-size Wayland output owned by HomeWindowService."""
import errno
import fcntl
import json
import os
from pathlib import Path
import re
import socket
import stat
import subprocess
import sys
import threading
import time

import steam_arm64
import steam_game_setup
import steam_library
import steam_play
import steam_sync
import steam_windows
from steam_direct import IPC_TIMEOUT, START_TIMEOUT, publish

HYPRLAND = "/opt/omarchy-android/hyprland/bin/Hyprland"
CONFIG = Path(__file__).with_suffix(".lua")
RUNTIME = Path("/run/user/1000")
TMP = Path("/tmp")
MISSING, BUSY, DISPLAY_FAILED, TIMEOUT, FAILED = range(76, 81)
DISPLAY_FIELDS = ("WAYLAND_DISPLAY", "DISPLAY", "HYPRLAND_INSTANCE_SIGNATURE")


def reserve_x(tmp):
    # /tmp is private to this task, but Linux abstract names are shared.
    # Leave :0 to Xlorie. Never connect to or unlink another server's socket.
    folder = tmp / ".X11-unix"
    folder.mkdir(mode=0o700, exist_ok=True)
    if folder.is_symlink():
        raise ValueError("Invalid socket directory")
    for number in range(33):
        lock_path = tmp / f".X{number}-lock"
        if os.path.lexists(lock_path):
            continue
        if number:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as probe:
                try:
                    probe.bind(f"\0/tmp/.X11-unix/X{number}")
                    return
                except OSError as error:
                    if error.errno != errno.EADDRINUSE:
                        raise
        try:
            with lock_path.open("x") as lock:
                lock.write(f"{os.getpid():10d}\n")
        except FileExistsError:
            pass
    raise ValueError("No Xwayland display available")


def display_mode():
    # Private outputs are owned by Home. There is no X root to query here.
    # Earlier Home builds supplied a 60 Hz monitor even for a 30 FPS cap.
    size = os.getenv("OMARCHY_OUTPUT_WIDTH"), os.getenv("OMARCHY_OUTPUT_HEIGHT")
    if size == (None, None):
        size = "1280", "720"
    rate = os.getenv("AQ_WAYLAND_REFRESH_MHZ", "60000")
    if (size not in (("1280", "720"), ("960", "540"))
            or rate not in ("30000", "40000", "45000", "60000")
            or os.getenv("OMARCHY_REFRESH_MHZ", rate) != rate):
        raise ValueError("Invalid private display mode")
    return int(size[0]), int(size[1]), int(rate) // 1000


def nested_display(runtime, parent, compositor):
    width, height, hz = display_mode()
    deadline = time.monotonic() + 60
    address = runtime / "steam-display"
    while compositor.poll() is None and time.monotonic() < deadline:
        if steam_arm64.regular(runtime / "steam-close"):
            return False
        if steam_arm64.regular(address):
            fd = os.open(address, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as source:
                wayland, display, signature = source.read(256).decode("ascii").split("\n")
            if (wayland == parent or not re.fullmatch(r"wayland-[0-9]{1,3}", wayland)
                    or not re.fullmatch(r":[1-9][0-9]{0,2}(?:\.0)?", display)
                    or not re.fullmatch(r"[A-Za-z0-9_-]{1,100}", signature)):
                return False
            if ((runtime / wayland).is_socket()
                    and (TMP / ".X11-unix" / ("X" + display[1:].split(".")[0])).is_socket()):
                os.environ.update(zip(DISPLAY_FIELDS, (wayland, display, signature)))
                try:
                    outputs = json.loads(steam_windows._request("j/monitors"))
                    if (isinstance(outputs, list) and len(outputs) == 1 and isinstance(outputs[0], dict)
                            and (outputs[0].get("width"), outputs[0].get("height"), outputs[0].get("scale"))
                            == (width, height, 1)):
                        actual = outputs[0].get("refreshRate", hz)
                        if type(actual) in (int, float) and abs(actual - hz) <= 0.5:
                            return True
                except (OSError, ValueError):
                    pass  # IPC can come up just after the startup hook.
        time.sleep(0.25)
    return False


def other_client(root):
    # A manually launched client need not hold Home's advisory locks.
    if steam_sync.client_open(root):
        return True
    for path in (Path.home() / ".steam/steam.pid", root / "steam.pid"):
        if steam_arm64.regular(path):
            fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as record:
                pid = re.fullmatch(rb"([1-9][0-9]{0,9})\n?", record.read(12))
            if pid and steam_sync._process(pid[1].decode("ascii"), b"steam"):
                return True
    return False


class Client(threading.Thread):
    """Keep Steam's normal updater, setup lock and client lock through its exit."""

    def __init__(self, root, appid):
        super().__init__(daemon=True)
        self.root = root
        self.appid = appid
        self.result = FAILED

    def run(self):
        # The supervisor holds display_lock for both the launch and the later
        # shutdown invocation. Never forward the game to another client.
        try:
            if other_client(self.root):
                self.result = BUSY
                return
            steam_arm64._run(self.root, self.appid, direct=True, action=None, exclusive=True)
            self.result = 0
        except BlockingIOError:
            self.result = BUSY
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
            self.result = FAILED

    def shutdown(self, runtime):
        # Use Steam's own shutdown (including Cloud prompts). Do not send a
        # process signal, write to the command FIFO or start another updater.
        if not self.is_alive() or not steam_sync.control_ready(runtime, self.root):
            return False
        with steam_arm64.client_tempdir() as tmp:
            env = steam_arm64.environment(self.root, Path(tmp))
            if not self.is_alive() or not steam_sync.control_ready(runtime, self.root):
                return False
            try:
                command = [str(self.root / steam_arm64.UPDATER), "-shutdown"]
                return subprocess.run(command, cwd=self.root, env=env, stdin=subprocess.DEVNULL,
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=8).returncode == 0
            except (OSError, subprocess.SubprocessError):
                return False


def close_window(window):
    steam_windows._request('/eval local w = hl.get_active_window() '
                           f'if w and w.address == "{window["address"]}" and w.pid == {window["pid"]} '
                           'then hl.dispatch(hl.dsp.window.close()) end')


def close_game(watch):
    # Only offer a normal window close to the game we have presented. A
    # newly focused launcher, sign-in or save dialog needs the user's input.
    for key, window in (steam_windows._clients() or {}).items():
        if (key in watch.presented and window.get("focusHistoryID") == 0
                and window.get("visible") and not steam_windows._prompt(window, contained=True)):
            close_window(window)
            return


def launch_progress(runtime):
    # The managed Proton tool can confirm launch before a window is mapped.
    # This signal must never count as a game frame or hide an interactive prompt.
    try:
        fd = os.open(runtime / "steam-compat", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as stream:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                return "waiting"
            mode = stream.read(12)
        if mode in (b"profile", b"compat", b"standard", b"option"):
            return mode.decode("ascii")
    except OSError:
        pass
    return "waiting"


def monitor(runtime, compositor, client, watch):
    status = runtime / "steam-contained"
    close = runtime / "steam-close"
    started = reply = time.monotonic()
    prior = None
    result = 0
    while client.is_alive():
        if compositor.poll() is not None:
            return DISPLAY_FAILED
        phase = watch.poll()
        now = time.monotonic()
        if phase == "unavailable":
            if not watch.running and now - reply >= IPC_TIMEOUT:
                result = DISPLAY_FAILED
                break
        else:
            reply = now
            if phase == "closed":
                break
            if phase == "prompt":
                started = now  # Sign-in and Steam Guard have no countdown.
            message = launch_progress(runtime) if phase == "waiting" else phase
            if message != prior:
                publish(status, message)
                prior = message
            if steam_arm64.regular(close):
                close.unlink()
                if not watch.running:
                    break
                if phase == "running":
                    try:
                        close_game(watch)
                    except (OSError, ValueError):
                        pass  # A missing reply is never permission to kill the game.
        if not watch.running and now - started >= START_TIMEOUT:
            result = TIMEOUT
            break
        client.join(0.75 if phase == "running" else 0.4)
    if not client.is_alive():
        return client.result or (0 if watch.running else FAILED)

    prior = "closing"
    publish(status, prior)
    deadline = time.monotonic() + 30
    sent = False
    while client.is_alive():
        if compositor.poll() is not None:
            return DISPLAY_FAILED
        phase = watch.poll()
        visible = phase in ("prompt", "running")
        if visible:
            deadline = time.monotonic() + 30
        message = phase if visible else "closing"
        if message != prior:
            publish(status, message)
            prior = message
        if steam_arm64.regular(close):
            close.unlink()
            sent = False
        if not sent:
            sent = client.shutdown(runtime)
            if not sent and time.monotonic() >= deadline:
                return result or FAILED
        # Once Steam accepts the request, let it finish its own sync or
        # surface a dialog. Never impose a deadline on a Cloud decision.
        client.join(1)
    return result or client.result


class PowderWindow:
    """The reviewed Powder Toy build uses Box64 directly, without a Steam client."""

    def __init__(self, runtime, compositor):
        self.close = runtime / "steam-close"
        self.status = runtime / "steam-contained"
        self.compositor = compositor

    def cancelled(self):
        if self.compositor.poll() is not None:
            raise RuntimeError("Private compositor closed")
        return steam_arm64.regular(self.close)

    def present(self, process, window):
        # steam_play already matched the PID, title and mapped state for 1.5 s.
        # Check every field interpolated in Hyprland's Lua requests as well.
        if (type(window.get("pid")) is not int or window["pid"] != process.pid
                or not isinstance(window.get("address"), str)
                or not steam_windows.ADDRESS.fullmatch(window["address"])):
            raise RuntimeError("Invalid game window")
        steam_windows._present(window, window)
        publish(self.status, "running")
        while process.poll() is None:
            if self.cancelled():
                self.close.unlink()
                try:
                    close_window(window)
                except (OSError, ValueError):
                    pass  # Let the game continue if the IPC reply was lost.
            try:
                process.wait(timeout=0.5)
            except subprocess.TimeoutExpired:
                continue
        publish(self.status, "closing")


def powder(runtime, compositor, renderer):
    try:
        steam_play.main(renderer, task=PowderWindow(runtime, compositor))
        return 0
    except steam_play.SetupCancelled:
        return 0
    except BlockingIOError:
        return BUSY
    except TimeoutError:
        return TIMEOUT
    except (OSError, RuntimeError, subprocess.SubprocessError):
        return FAILED


def _apply_software_gpu_env():
    """Switch the private game display and child Proton launch to software Mesa."""
    os.environ["OMDROID_GPU"] = "software"
    os.environ["OMARCHY_GPU_MODE"] = "software"
    os.environ["MESA_LOADER_DRIVER_OVERRIDE"] = "swrast"
    os.environ["LIBGL_ALWAYS_SOFTWARE"] = "1"
    os.environ["GALLIUM_DRIVER"] = "llvmpipe"
    os.environ["PROTON_USE_WINED3D"] = "1"
    for key in ("VK_ICD_FILENAMES", "FD_KGSL_ENABLE_DMABUF", "HYPRLAND_ANDROID_DMABUF"):
        os.environ.pop(key, None)


def _start_compositor(runtime, parent, width, height, hz):
    """Start private Hyprland; in automatic KGSL mode retry once in software if it crashes on boot."""
    address = runtime / "steam-display"
    for attempt in range(2):
        if attempt > 0:
            address.unlink(missing_ok=True)
        os.environ["OMDROID_GAME_MODE"] = f"{width}x{height}@{hz}.000"
        compositor = subprocess.Popen([HYPRLAND, "--config", str(CONFIG)], stdin=subprocess.DEVNULL)
        ready = nested_display(runtime, parent, compositor)
        if ready or steam_arm64.regular(runtime / "steam-close"):
            return compositor, ready
        can_fallback = (
            attempt == 0
            and os.getenv("OMDROID_GPU") == "kgsl"
            and os.getenv("OMDROID_GPU_SOURCE") == "auto"
            and os.getenv("OMDROID_GPU_FALLBACK", "1") != "0"
            and compositor.poll() not in (None, 0)
        )
        if not can_fallback:
            return compositor, False
        _apply_software_gpu_env()
    return compositor, False


def launch(runtime, root, appid, cap, hud, mode="auto"):
    status = runtime / "steam-contained"
    parent = os.environ["WAYLAND_DISPLAY"]
    if not re.fullmatch(r"wayland-[0-9]{1,3}", parent) or not (runtime / parent).is_socket():
        return DISPLAY_FAILED
    width, height, hz = display_mode()
    if appid == "powder" and (width, height, hz) != (1280, 720, 60):
        return DISPLAY_FAILED
    if appid != "powder" and other_client(root):
        return BUSY
    if steam_arm64.regular(runtime / "steam-close"):
        return 0
    if root is not None:
        result = steam_game_setup.prepare(root, runtime, appid, mode, lambda: other_client(root))
        if result is not None:
            return result
    publish(status, "starting")
    reserve_x(TMP)
    os.environ.pop("DISPLAY", None)
    os.environ.pop("HYPRLAND_INSTANCE_SIGNATURE", None)
    os.environ["AQ_WAYLAND_SWAPCHAIN"] = "2"
    # The Android server binds a socket without libwayland's advisory lock.
    # Reserve it while Hyprland picks the inner server name.
    fd = os.open(runtime / (parent + ".lock"), os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "r+") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            pass  # A libwayland parent already holds this lock.
        compositor, ready = _start_compositor(runtime, parent, width, height, hz)
        profile = runtime / "omdroid-game-profile"
        try:
            if steam_arm64.regular(runtime / "steam-close"):
                return 0
            if not ready:
                return DISPLAY_FAILED
            publish(status, "waiting")
            if appid == "powder":
                return powder(runtime, compositor, cap)
            suffix = "" if mode == "auto" else ":" + mode
            publish(profile, f"{appid}:{cap}:{hud}{suffix}")
            watch = steam_windows.Watch(appid, contained=True)
            client = Client(root, appid)
            client.start()
            return monitor(runtime, compositor, client, watch)
        finally:
            profile.unlink(missing_ok=True)
            (runtime / "steam-compat").unlink(missing_ok=True)
            # This PRoot tree belongs only to this document. Never look up
            # other compositors by name, PID file, or another runtime folder.
            if compositor.poll() is None:
                compositor.terminate()
                try:
                    compositor.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    compositor.kill()
                    compositor.wait()


def main(args):
    if os.getenv("OMDROID_GAME_WINDOW") != "1" or os.getenv("XDG_RUNTIME_DIR") != str(RUNTIME):
        return DISPLAY_FAILED
    os.umask(0o077)
    try:
        if args == ["--display"]:
            publish(RUNTIME / "steam-display", "\n".join(os.environ[key] for key in DISPLAY_FIELDS))
            return 0
        if len(args) == 3 and args[0] == "powder" and args[1] in steam_play.RENDERERS and args[2] == "off":
            return launch(RUNTIME, None, *args)
        if (len(args) not in (3, 4) or (len(args) == 4 and args[3] not in ("standard", "portable", "wayland"))
                or not re.fullmatch(r"[1-9][0-9]{0,9}", args[0]) or int(args[0]) > 0xffffffff
                or args[1] not in ("auto", "30", "40", "45", "60") or args[2] not in ("hud", "off")):
            return MISSING
        root = steam_arm64.destination()
        if not steam_arm64.managed(root) or args[0] not in dict(steam_library.games()):
            return MISSING
        with steam_arm64.display_lock(root, exclusive=True):
            return launch(RUNTIME, root, *args)
    except BlockingIOError:
        return BUSY
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError):
        return DISPLAY_FAILED


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
