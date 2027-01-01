#!/usr/bin/env python3
"""Install and run the reviewed Linux +steam build of The Powder Toy in Omdroid."""
import argparse
from dataclasses import dataclass
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import socket
import stat
import subprocess
import sys
import tempfile
import time

APP = "1148350"
TITLE = "The Powder Toy"
GAME = "powder+steam-x86_64"
ROOT = Path.home() / ".local/share/omdroid/games" / APP
RUNTIME = Path(os.getenv("XDG_RUNTIME_DIR", "/run/user/1000"))
RENDERERS = ("auto", "software", "opengles2")


@dataclass(frozen=True)
class Download:
    name: str
    label: str
    url: str
    size: int
    sha: str
    # Packages are checked before unpacking, then the exact extracted file is checked.
    members: tuple = ()
    extracted_sha: str = ""


FILES = (
    Download(
        GAME, TITLE,
        "https://github.com/The-Powder-Toy/The-Powder-Toy/releases/download/"
        "v100.1.400/powder-v100.1.400%2Bsteam-x86_64-linux-gnu",
        7650720, "180047b7fecc0776a0e12af5f8826f080c9b193d66b94064f1c0db3699cf9a9a",
    ),
    Download(
        "box64", "Box64",
        "https://deb.debian.org/debian/pool/main/b/box64/box64_0.4.3-3+dfsg-1_arm64.deb",
        3620708, "136cf47a54345d180cdcdb61ac320717d50047d6c0d13ca5e3f6335cd7e1bdbf",
        ("data.tar.xz", "./usr/bin/box64"),
        "280f847c366ee73c59642d70d71f2644fe36c4ca8427efb337857cd3e8dbc218",
    ),
    Download(
        "libmvec.so.1", "Linux maths library",
        "https://archive.archlinux.org/packages/g/glibc/glibc-2.44+r78+gfcfb867c58ab-1-x86_64.pkg.tar.zst",
        10882312, "b6db2293b5c5dde6e0fe2c7e1f916b01a2dd3775f089640d8f8aa7c891057ae0",
        ("usr/lib/libmvec.so.1",),
        "f17388b58d07316cd20fd1c433378c932e9ccd54f796ba47e1016055e79a6546",
    ),
)


def save(path, data):
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as temp:
        json.dump(data, temp)
    os.replace(temp.name, path)


def notify(message):
    try:
        subprocess.Popen(["/usr/bin/notify-send", "-t", "5000", TITLE, message],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except OSError:
        pass


def status(phase, message, driver="", profile="", selection="", *, silent=False):
    print("Omdroid Games:", phase, message, flush=True)
    if not silent and not os.getenv("OMDROID_GAME_WINDOW") and phase in ("failed", "setup", "starting"):
        notify(message)
    try:
        save(RUNTIME / "steam-play.json",
             dict(appid=APP, phase=phase, message=message, driver=driver,
                  profile=profile, selection=selection))
    except OSError as error:
        print("Game status unavailable:", error, file=sys.stderr)


def matches(path, digest):
    try:
        info = path.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_size > 32 * 1024 * 1024:
            return False
        with path.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest() == digest
    except FileNotFoundError:
        return False


class SetupCancelled(Exception):
    pass


def setup_command(command, timeout, task, **options):
    if task is None:
        subprocess.run(command, check=True, timeout=timeout, **options)
        return
    # Only the short-lived downloader or extractor writes to the temporary
    # directory. Cancel it promptly, leaving verified files and saves alone.
    with subprocess.Popen(command, **options) as child:
        deadline = time.monotonic() + timeout
        try:
            while child.poll() is None:
                if task.cancelled():
                    raise SetupCancelled
                if time.monotonic() >= deadline:
                    raise subprocess.TimeoutExpired(command, timeout)
                try:
                    child.wait(timeout=0.4)
                except subprocess.TimeoutExpired:
                    pass
            if child.returncode:
                raise subprocess.CalledProcessError(child.returncode, command)
        finally:
            if child.poll() is None:
                child.kill()


def install(item, task=None):
    destination = ROOT / item.name
    digest = item.extracted_sha or item.sha
    mode = 0o600 if item.name == "libmvec.so.1" else 0o700
    if matches(destination, digest):
        destination.chmod(mode)
        return
    status("setup", f"Downloading {item.label}…")
    with tempfile.TemporaryDirectory(dir=ROOT) as temp:
        path = Path(temp) / "download"
        try:
            setup_command([
                "/usr/bin/curl", "-q", "--ipv4", "--fail", "--silent", "--show-error", "--location",
                "--proto", "=https", "--connect-timeout", "15", "--max-time", "150",
                "--retry", "2", "--retry-max-time", "150", "--max-filesize", str(item.size),
                "--output", str(path), item.url,
            ], timeout=315, task=task)
        except subprocess.SubprocessError as error:
            if getattr(error, "returncode", None) == 6:
                raise RuntimeError("DNS lookup failed. Reconnect to the network and retry.") from error
            raise RuntimeError(f"Could not download {item.label}. Check the network and retry.") from error
        if path.stat().st_size != item.size or not matches(path, item.sha):
            raise RuntimeError(f"{item.label} failed verification. Download discarded.")
        # Never extract paths or run package scripts. Only copy the reviewed member bytes.
        for index, member in enumerate(item.members):
            extracted = Path(temp) / str(index)
            with extracted.open("xb") as stream:
                setup_command(["/usr/bin/bsdtar", "-xOf", str(path), member],
                              stdout=stream, timeout=75, task=task)
            path = extracted
        if item.members and not matches(path, digest):
            raise RuntimeError(f"Could not verify the extracted {item.label}.")
        path.chmod(mode)
        os.replace(path, destination)


def gpu_available():
    if os.getenv("OMDROID_GPU") != "kgsl" or not os.access("/dev/kgsl-3d0", os.R_OK | os.W_OK):
        return ""
    try:
        probe = subprocess.run(["/usr/bin/eglinfo", "-B", "-p", "wayland"], text=True,
                               capture_output=True, timeout=12, check=True, errors="replace")
    except (OSError, subprocess.SubprocessError):
        return ""
    match = re.search(r"^OpenGL ES profile renderer: (.+)$", probe.stdout, re.MULTILINE)
    name = match[1].lower() if match else ""
    if re.search(r"adreno|freedreno|\bfd[0-9]{3}", name) and not re.search(
            "llvmpipe|softpipe|swiftshader", name):
        return name
    return ""


def fingerprint(gpu):
    # Avoid hashing the entire graphics stack on every tap. A package upgrade, display
    # change, new kernel or different set of verified downloads invalidates this hint.
    drivers = []
    for path in [Path("/usr/lib/libwayland-client.so.0"),
                 *sorted(Path("/opt/omarchy-android/mesa/root/usr/lib").glob("libgallium*.so*"))]:
        if path.is_file():
            info = path.stat()
            drivers.append((path.name, info.st_size, info.st_mtime_ns))
    data = [1, APP, [d.extracted_sha or d.sha for d in FILES], gpu, drivers,
            os.uname().release, os.sysconf("SC_PAGE_SIZE"),
            os.getenv("OMDROID_GPU"), os.getenv("OMDROID_GPU_SOURCE"),
            os.getenv("OMARCHY_OUTPUT_WIDTH"), os.getenv("OMARCHY_OUTPUT_HEIGHT")]
    return hashlib.sha256(json.dumps(data).encode()).hexdigest()


def choose(renderer, gpu, key):
    choices = []
    if gpu:
        choices.append(("kgsl", "opengles2"))
    # An explicit desktop GPU setting must survive per-game fallback.
    if os.getenv("OMDROID_GPU") != "kgsl" or os.getenv("OMDROID_GPU_SOURCE") == "auto":
        choices.extend([("software", "software"), ("software", "opengles2")])
    if not choices:
        raise RuntimeError("Adreno graphics unavailable. Set Desktop graphics to Auto.")
    if renderer != "auto":
        choices = [pair for pair in choices if pair[1] == renderer]
        if not choices:
            raise RuntimeError("This renderer needs software graphics. Set Desktop graphics to Auto.")
        return choices[:1], "manual"
    try:
        path = ROOT / "last-good.json"
        info = path.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_size > 2048:
            return choices, "auto"
        record = json.loads(path.read_bytes())
        pair = record["driver"], record["profile"]
        if (record["fingerprint"] == key and record["test"] == "visible-sdl"
                and pair in choices):
            choices.sort(key=lambda item: item != pair)
            return choices, "last-good"
    except (OSError, ValueError, TypeError, KeyError):
        pass
    return choices, "auto"


def game_env(driver, renderer):
    env = dict(os.environ, SDL_VIDEODRIVER="wayland", SDL_VIDEO_DRIVER="wayland",
               SDL_RENDER_DRIVER=renderer, SDL_LOGGING="*=info", BOX64_LOG="1",
               BOX64_EMULATED_LIBS="libmvec.so.1", BOX64_LD_LIBRARY_PATH=str(ROOT))
    if driver == "software":
        env.update(MESA_LOADER_DRIVER_OVERRIDE="swrast", LIBGL_ALWAYS_SOFTWARE="1",
                   GALLIUM_DRIVER="llvmpipe")
        for key in ("VK_DRIVER_FILES", "VK_ICD_FILENAMES", "FD_KGSL_ENABLE_DMABUF"):
            env.pop(key, None)
    return env


def game_window(pid):
    path = RUNTIME / "hypr" / os.environ["HYPRLAND_INSTANCE_SIGNATURE"] / ".socket.sock"
    try:
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
            sock.settimeout(2)
            sock.connect(str(path))
            sock.sendall(b"j/clients")
            with sock.makefile("rb") as stream:
                clients = json.loads(stream.read(2 * 1024 * 1024))
        return next((w for w in clients if w.get("pid") == pid and w.get("mapped")
                     and w.get("title") == TITLE), {})
    except (OSError, ValueError, AttributeError, TypeError):
        return None


def created_renderer():
    with (ROOT / "game.log").open("rb") as log:
        matches = re.findall(rb"^INFO: Created renderer: (\w+)", log.read(128 * 1024), re.MULTILINE)
    return matches[-1].decode("ascii") if matches else ""


def play(driver, renderer, selection, key, task=None):
    action = "Retrying" if selection == "retry" else "Starting"
    name = "OpenGL ES 2" if renderer == "opengles2" else "software rendering"
    status("starting", f"{action} with {name}…", driver, renderer, selection)
    play_dir = ROOT / "saves"
    play_dir.mkdir(mode=0o700, exist_ok=True)
    cmd = [str(ROOT / "box64"), str(ROOT / GAME), "disable-network", "disable-bluescreen", "scale:1"]
    with tempfile.NamedTemporaryFile(dir=ROOT, delete=False) as log:
        os.replace(log.name, ROOT / "game.log")
        game = subprocess.Popen(cmd, cwd=play_dir, env=game_env(driver, renderer),
                                stdout=log, stderr=subprocess.STDOUT)
    deadline = time.monotonic() + 90
    seen = False
    window = None
    confirmed = ""
    visible_since = None
    while time.monotonic() < deadline:
        if game.poll() is not None:
            # Box64 may return zero on an unresolved symbol. A window is mandatory.
            if not seen or task is not None:
                return False
            break
        window = game_window(game.pid)
        if window:
            seen = True
        if window and window.get("visible") and window.get("acceptsInput"):
            visible_since = visible_since or time.monotonic()
            if time.monotonic() - visible_since >= 1.5 and game.poll() is None:
                # SDL can silently choose a different renderer. Never advertise or
                # remember the requested one in that case. Leave this game playable.
                try:
                    if created_renderer() == renderer:
                        confirmed = renderer
                        save(ROOT / "last-good.json", dict(fingerprint=key, test="visible-sdl",
                                                           driver=driver, profile=renderer))
                except OSError as error:
                    print("Game profile unavailable:", error, file=sys.stderr)
                message = f"Running with {name}" if confirmed else "Running · renderer unconfirmed"
                status("running", message, driver, confirmed, selection)
                if task is not None:
                    task.present(game, window)
                break
        else:
            visible_since = None
        time.sleep(0.35)
    else:
        # Never stop a game that already had a window, even if the player hid it.
        if not seen and window is not None:
            game.terminate()
            try:
                game.wait(timeout=5)
            except subprocess.TimeoutExpired:
                game.kill()
                game.wait()
            return False
        # An unresponsive compositor does not establish that the game failed.
        # A private task cannot switch to the desktop to recover a hidden window.
        if task is not None:
            raise TimeoutError("No visible game window on the private display.")
        status("starting", "Waiting for the game window…", driver, "", selection)
    code = game.wait()
    if code not in (0, -signal.SIGTERM):
        raise RuntimeError(f"Game stopped unexpectedly ({code}). Try a different renderer.")
    status("closed", "Game closed", driver, confirmed, selection)
    return True


def main(renderer, task=None):
    if not os.getenv("HYPRLAND_INSTANCE_SIGNATURE"):
        raise RuntimeError("Start Omarchy Desktop before launching the game.")
    ROOT.mkdir(parents=True, mode=0o700, exist_ok=True)
    fd = os.open(ROOT / ".play.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    with os.fdopen(fd, "r+") as lock:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise RuntimeError("Invalid game lock.")
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            if task is not None:
                raise
            notify("The game is already starting or running.")
            return
        status("setup", "Checking game files…", silent=True)
        for item in FILES:
            if task is not None and task.cancelled():
                return
            install(item, task)
        gpu = gpu_available()
        key = fingerprint(gpu)
        choices, selection = choose(renderer, gpu, key)
        for driver, profile in choices:
            if task is not None and task.cancelled():
                return
            if play(driver, profile, selection, key, task):
                return
            selection = "retry"
        raise RuntimeError("No game window opened. Try Auto or check game.log in the game folder.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("renderer", nargs="?", default="auto", choices=RENDERERS)
    args = parser.parse_args()
    os.umask(0o077)
    try:
        main(args.renderer)
    except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
        print(exc, file=sys.stderr)
        status("failed", str(exc) if isinstance(exc, RuntimeError) else
               "Unable to prepare the game. Check free space and retry.")
        sys.exit(1)
