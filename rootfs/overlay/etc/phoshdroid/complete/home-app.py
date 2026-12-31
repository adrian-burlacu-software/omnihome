#!/usr/bin/env python3
"""Resolve Android Home selections against the current Linux application registry."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import tempfile

import steam_library
import steam_arm64

import gi
gi.require_version("GdkPixbuf", "2.0")
from gi.repository import GdkPixbuf, Gio, GLib

try:
    from gi.repository import GioUnix
except ImportError:
    # Older GLib exposes DesktopAppInfo directly through Gio.
    GioUnix = Gio


ID = re.compile(r"[A-Za-z0-9_+.-]{1,180}\.desktop")
ALIAS = "omdroid-index-"
EXCLUDE = {
    "omdroid-games.desktop", "omdroid-workspace.desktop",
    "omdroid-phone-terminal.desktop", "omdroid-follow-agent.desktop",
    "foot-server.desktop", "footclient.desktop",
}
# The legacy window field identifies the ten known fast-path clients.
# Every other visible desktop entry is resolved at the time of the launch.
WINDOW_APPS = {
    **{name + ".desktop": name for name in ("omacalc", "omawrite", "plain", "folio", "foot", "hype", "signed")},
    "org.gnome.Papers.desktop": "papers",
    "org.gnome.Evince.desktop": "evince",
    "nvim.desktop": "nvim",
}


def public_id(raw):
    if (ID.fullmatch(raw) and raw != "vector-run.desktop" and not raw.startswith(ALIAS)
            and not steam_library.STEAM_ID.fullmatch(raw)):
        return raw
    # Linux desktop filenames (including Steam shortcuts) can contain spaces.
    return ALIAS + hashlib.sha256(raw.encode("utf-8")).hexdigest() + ".desktop"


def installed():
    for app in Gio.AppInfo.get_all():
        raw = app.get_id()
        if raw and raw.endswith(".desktop") and raw not in EXCLUDE and app.should_show():
            yield public_id(raw), app


def is_game(app):
    return ("Game" in (app.get_categories() or "").split(";")
            or bool(steam_library.STEAM_LINK.search(app.get_commandline() or "")))


def can_window(app):
    exe = Path(app.get_executable() or "").name
    if WINDOW_APPS.get(app.get_id()) != exe or is_game(app) or app.get_boolean("DBusActivatable"):
        return False
    if app.get_id() == "nvim.desktop":
        # GIO may choose an X11 terminal. Only the known, argument-free
        # Neovim launch is supported in our own Wayland terminal.
        return (app.get_boolean("Terminal") and app.get_commandline() == "nvim %F"
                and not app.get_string("Path") and Path("/usr/bin/foot").is_file())
    return not app.get_boolean("Terminal")


def label(app):
    name = " ".join(app.get_name().split())[:90]
    exe = Path(app.get_executable() or "").name
    if exe == "omarchy-launch-webapp" or exe.startswith("omarchy-webapp-handler-"):
        return name + " (Web)"
    if app.get_id() in ("org.gnome.Papers.desktop", "org.gnome.Evince.desktop"):
        return WINDOW_APPS[app.get_id()].title()
    return name


def icon_candidates(app):
    # Only look up icon names inside Linux's icon directories. Never send
    # paths across to Android, even for a .desktop with an absolute Icon.
    icon = app.get_icon()
    if not isinstance(icon, Gio.ThemedIcon):
        return
    key = icon.get_names()[0]
    if not re.fullmatch(r"[\w.+-]{1,120}", key):
        return
    for share in (GLib.get_user_data_dir(), *GLib.get_system_data_dirs()):
        theme = Path(share) / "icons/hicolor"
        if theme.is_dir():
            yield theme / "scalable/apps" / (key + ".svg")
            for size in (64, 128, 48, 256, 32):
                yield theme / f"{size}x{size}/apps" / (key + ".png")
        yield Path(share) / "pixmaps" / (key + ".png")
    stem = app.get_id().removesuffix(".desktop")
    if re.fullmatch(r"[\w .+-]{1,120}", stem):
        yield Path(GLib.get_user_data_dir()) / "applications/icons" / (stem + ".png")


def icon_data(app):
    for path in icon_candidates(app):
        try:
            info = path.stat()
            if not stat.S_ISREG(info.st_mode) or not 0 < info.st_size <= 1024 * 1024:
                continue
            pixbuf = GdkPixbuf.Pixbuf.new_from_file_at_scale(str(path), 64, 64, True)
            ok, data = pixbuf.save_to_bufferv("png", [], [])
            if ok and len(data) <= 18 * 1024:
                return base64.b64encode(data).decode("ascii")
        except (GLib.Error, OSError):
            continue


def catalog():
    entries = []
    icon_budget = 1024 * 1024
    shortcuts = set()
    sizes = {}
    games = dict(steam_library.games(sizes))
    managed = steam_arm64.managed(steam_arm64.destination())
    for key, app in sorted(installed(), key=lambda pair: label(pair[1]).casefold())[:512]:
        entry = dict(id=key, name=label(app), game=is_game(app), window=can_window(app))
        icon = icon_data(app) if icon_budget else None
        if icon and len(icon) <= icon_budget:
            entry["icon"] = icon
            icon_budget -= len(icon)
        steam = steam_library.STEAM_LINK.search(app.get_commandline() or "")
        if steam:
            shortcuts.add(steam[1])
            entry["steam"] = True
            if managed and steam[1] in games:
                entry["steamId"] = steam[1]
        entries.append(entry)
    if len(entries) < 512:
        for appid, name in games.items():
            if appid not in shortcuts:
                entries.append(dict(id=f"omdroid-steam-{appid}.desktop", name=name,
                                    game=True, steam=True, window=False))
                if managed:
                    entries[-1]["steamId"] = appid
            if len(entries) == 512:
                break
    for entry in entries:
        if entry.get("steamId") in sizes:
            entry["steamBytes"] = sizes[entry["steamId"]]
    return json.dumps(entries, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def publish(runtime):
    data = catalog()
    with tempfile.NamedTemporaryFile(dir=runtime, delete=False) as tmp:
        tmp.write(data)
    os.replace(tmp.name, runtime / "home-apps.json")
    (runtime / "refresh-home-games").unlink(missing_ok=True)


def consume(runtime, token):
    if not re.fullmatch(r"[0-9a-f]{24}", token):
        raise ValueError("Bad request token")
    path = runtime / (".home-app-" + token)
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        try:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                raise ValueError("Bad request file")
            return os.read(fd, 192).decode("ascii").removesuffix("\n")
        finally:
            os.close(fd)
    finally:
        path.unlink(missing_ok=True)


# Explicit routes only. Never derive paths or arguments from the request string.
PROFILES = {
    "steam-1148350-auto": "auto",
    "steam-1148350-software": "software",
    "steam-1148350-gles2": "opengles2",
}


class WindowError(RuntimeError):
    """Stable exit codes for Android. Never display guest stderr in a task."""

    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


# Use adapters only for matching commands in the current, visible registry.
# A replaced entry goes through the normal GIO launcher, with its own arguments.
FOOT = "/usr/bin/foot"
QUICKSHELL = "/usr/bin/quickshell"
STORE_WINDOW = Path(__file__).resolve().parents[1] / "omamobile/plugins/omdroid.store/StoreWindow.qml"
STORE_EXEC = "omarchy-shell shell summon omdroid.store '{}'"
MEDIA = {
    "imv.desktop": "imv %F",
    "omaview.desktop": "omaview open %F",
    "omacut.desktop": "omacut %f",
    "omasnap.desktop": "omasnap %f",
    "mpv.desktop": "mpv --player-operation-mode=pseudo-gui -- %U",
}
IMAGE_SUFFIXES = {
    "image/png": ".png", "image/jpeg": ".jpg", "image/gif": ".gif", "image/webp": ".webp",
    "image/bmp": ".bmp", "image/tiff": ".tif", "image/avif": ".avif", "image/heif": ".heif",
}


def media_input():
    # A private copy staged by Android. Never use the provider's filename or a supplied path.
    path = Path(os.environ.get("XDG_RUNTIME_DIR", "")) / "input"
    try:
        if not path.is_absolute():
            raise ValueError
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as stream:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                raise ValueError
            data = stream.read(8192)
        if not data:
            raise ValueError
        kind, _ = Gio.content_type_guess(None, data)
        mime = Gio.content_type_get_mime_type(kind)
        # Omaview sends extensionless PNGs to its video decoder.
        suffix = IMAGE_SUFFIXES.get(mime)
        if suffix:
            path = path.rename(path.with_suffix(suffix))
        return path, mime
    except (OSError, ValueError) as error:
        raise WindowError(75, "Select a readable media file") from error


def direct_entry(app):
    # GIO can pick a terminal which requires X11, or try session-wide D-Bus activation.
    # Rewrite those fields in memory. GIO still handles argument quoting, field expansion,
    # the working directory and child tracking. Never run the Exec line through a shell.
    terminal = app.get_boolean("Terminal")
    if not terminal and not app.get_boolean("DBusActivatable"):
        return app
    command = app.get_commandline()
    if not command or not app.get_filename():
        raise WindowError(74, "This entry requires desktop activation")
    if re.search(r"%(?![%fFuUic])", command.replace("%%", "")):
        # %k has no reliable expansion for an in-memory entry.
        raise WindowError(74, "Unsupported desktop entry field code")
    data = GLib.KeyFile()
    data.load_from_file(app.get_filename(), GLib.KeyFileFlags.NONE)
    group = "Desktop Entry"
    data.set_boolean(group, "DBusActivatable", False)
    data.set_boolean(group, "Terminal", False)
    data.set_string(group, "Exec", (FOOT + " -- " if terminal else "") + command)
    launchable = GioUnix.DesktopAppInfo.new_from_keyfile(data)
    if not launchable:
        raise WindowError(74, "Cannot launch the registered command")
    return launchable


def window_entry(app):
    key = app.get_id()
    command = app.get_commandline() or ""
    exe = Path(app.get_executable() or "").name
    # The desktop's browser wrappers can inject flags unsafe for app windows.
    if (exe in {"chromium", "chromium-proot", "chromium-browser", "omarchy-launch-webapp"}
            or exe.startswith("omarchy-webapp-handler-")
            or re.search(r"(?<![\w.-])chromium(?:-browser|-proot)?(?![\w.-])", command)
            or "--no-sandbox" in command or "--disable-gpu-sandbox" in command):
        raise WindowError(74, "Open web shortcuts through Android")
    media, mime = media_input() if key in MEDIA else (None, None)
    if not app.get_string("Path") and not app.get_boolean("DBusActivatable"):
        if app.get_boolean("Terminal"):
            if key == "nvim.desktop" and can_window(app):
                os.execv(FOOT, ["foot", "/usr/bin/nvim"])
            if key == "btop.desktop" and command == "btop":
                os.execv(FOOT, ["foot", "/usr/bin/btop"])
        elif key == "lstopo.desktop" and command == "lstopo":
            os.execv(FOOT, ["foot", "--hold", "/usr/bin/lstopo", "--of", "console"])
        elif (key == "Disk Usage.desktop"
              and command == 'xdg-terminal-exec --app-id=TUI.float -e bash -c "dua i /"'):
            # The stock image has du but no dua. Scope the report to the user's home.
            os.execv(FOOT, ["foot", "--hold", "/usr/bin/du", "-h", "--max-depth=1", str(Path.home())])
        elif key == "Docker.desktop" and command == "xdg-terminal-exec --app-id=TUI.tile -e omarchy-launch-docker-tui":
            if not Path("/usr/bin/lazydocker").is_file() or not Path("/var/run/docker.sock").is_socket():
                raise WindowError(72, "Docker needs lazydocker and the Docker service")
            os.execv(FOOT, ["foot", "/usr/bin/lazydocker"])
        elif key == "qvidcap.desktop" and command == "qvidcap":
            if not Path("/dev/video0").is_char_device():
                raise WindowError(73, "V4L2 capture needs a Linux video device")
        elif key == "omdroid-store.desktop" and command == STORE_EXEC:
            if not Path(QUICKSHELL).is_file() or not Path(STORE_WINDOW).is_file():
                raise WindowError(74, "App Store standalone window is unavailable")
            os.environ["OMDROID_STORE_STANDALONE"] = "1"
            os.execv(QUICKSHELL, ["quickshell", "-p", str(STORE_WINDOW)])
        elif media and command == MEDIA[key]:
            if key == "omasnap.desktop":
                os.execv("/usr/bin/omasnap", ["omasnap", str(media)])
            if key == "omacut.desktop":
                os.execv("/usr/bin/omacut", ["omacut", str(media)])
            if key == "mpv.desktop" or mime.startswith(("audio/", "video/")):
                os.environ.update(SDL_VIDEODRIVER="wayland", SDL_RENDER_DRIVER="software")
                os.execv("/usr/bin/mpv", ["mpv", "--vo=sdl", "--force-window=yes", "--", str(media)])
            os.execv("/usr/bin/omaview", ["omaview", "open", str(media)])
    if exe == "omarchy-shell":
        raise WindowError(74, "This entry requires Omarchy Desktop")
    return direct_entry(app), [media.as_uri()] if media else []


def launch(key, window):
    if not window and key.startswith("play:"):
        import steam_direct
        return steam_direct.run(Path(os.environ["XDG_RUNTIME_DIR"]), key)
    if key == "steam-setup-ge":
        if window:
            raise ValueError("GE-Proton setup needs a Desktop request")
        import steam_proton
        return steam_proton.main(home=True)
    if (key == steam_arm64.REQUEST or key in steam_arm64.LIBRARY_PAGES
            or key.startswith(tuple(steam_arm64.GAME_ACTIONS))):
        if window:
            raise ValueError("Steam needs a Desktop request")
        args = steam_arm64.desktop_command(action=None if key == steam_arm64.REQUEST else key)
        os.execv(args[0], args)
    if key in PROFILES and not window:
        runner = Path(__file__).with_name("steam_play.py")
        os.execv("/usr/bin/python3", ["python3", str(runner), PROFILES[key]])

    installed_game = steam_library.STEAM_ID.fullmatch(key)
    if installed_game:
        if window:
            raise ValueError("Steam games need a Desktop request")
        args = steam_library.command(installed_game[1])
        os.execv(args[0], args)
    if key == "vector-run.desktop" or (key == "vector-run" and not window):
        os.environ["QT_QPA_PLATFORM"] = "wayland"
        os.environ.setdefault("QT_QUICK_BACKEND", "software")
        game = Path(__file__).with_name("VectorRun.qml")
        os.execv("/usr/bin/qml6", ["qml6", str(game)])
    if not ID.fullmatch(key):
        raise ValueError("Bad desktop ID")
    app = next((a for k, a in installed() if k == key), None)
    if app is None:
        if window:
            raise WindowError(76, "Application is no longer installed or visible")
        raise ValueError("Application is no longer installed or visible")
    shortcut = steam_library.managed_shortcut(app.get_commandline())
    if shortcut:
        if window:
            raise ValueError("Steam games need a Desktop request")
        args = steam_library.command(shortcut)
        os.execv(args[0], args)
    if not window:
        if not app.launch([], None):
            raise RuntimeError("Application launch failed")
        return 0
    app, uris = window_entry(app)
    # Keep the per-window D-Bus session and PRoot alive as long as the app.
    pids = []
    started = app.launch_uris_as_manager(
        uris, None, GLib.SpawnFlags.SEARCH_PATH | GLib.SpawnFlags.DO_NOT_REAP_CHILD,
        None, None, lambda _app, pid, _data: pids.append(pid), None,
    )
    if not started or not pids:
        raise WindowError(74, "No window process started")
    statuses = [os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]) for pid in pids]
    return 1 if any(statuses) else 0


def main():
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--catalog", action="store_true")
    mode.add_argument("--publish", action="store_true")
    mode.add_argument("--consume", metavar="TOKEN")
    mode.add_argument("--window", metavar="ID")
    args = parser.parse_args()
    try:
        if args.window is not None:
            return launch(args.window, True)
        if args.catalog:
            sys.stdout.buffer.write(catalog())
        elif args.publish:
            publish(Path(os.environ["XDG_RUNTIME_DIR"]))
        else:
            return launch(consume(Path(os.environ["XDG_RUNTIME_DIR"]), args.consume), False)
    except (ValueError, OSError, GLib.Error, RuntimeError) as error:
        print("Omdroid Home:", error, file=sys.stderr)
        if args.consume:
            subprocess.run(["notify-send", "Omdroid Home", "Could not open the app. Check its Desktop entry."],
                           check=False, timeout=5)
        if args.window is not None:
            return error.status if isinstance(error, WindowError) else 74
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
