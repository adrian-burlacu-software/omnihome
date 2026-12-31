"""One Android gamepad for Home Desktop or a private game. No Steam settings edits."""
import hashlib
import os
from pathlib import Path
import re
import stat
import struct
import tempfile

RUNTIME = Path("/run/user/1000")
CLIENT = Path(__file__).with_name("steam-pad-arm64.so")
WINE = Path(__file__).with_name("steam-pad-wine-arm64.so")
WINE_SDL = Path(__file__).with_name("steam-pad-sdl2-arm64.so")
WINE_SDL_SHA = "fc8b6b3dbe918c64cce46582f8e5f56dfe1691310407878d97abbcb8f8ace835"
CLIENT_SHA = "c4f23759475ba6217118b33b3cbf14ac08a74937ef02c6524ff81534e0a0395b"
WINE_SHA = "06746b95b61950942266cac382486896cf0d2e5a888a5b51eb16b19d92826a3d"
NEUTRAL = struct.pack("<III4h2HII", 0x3144504f, 2, 0, 0, 0, 0, 0, 0, 0, 0, 2)


def verified(path, digest):
    if path.resolve() != path:
        return False
    fd = os.open(path, os.O_NOFOLLOW | os.O_NONBLOCK | os.O_RDONLY)
    with os.fdopen(fd, "rb") as stream:
        info = os.fstat(fd)
        return (stat.S_ISREG(info.st_mode) and 0 < info.st_size < 128 * 1024 and
                hashlib.file_digest(stream, "sha256").hexdigest() == digest)


def clear_ready():
    # This marker belongs to the client process, not the longer-lived Desktop.
    try:
        (RUNTIME / "steam-pad-ready").unlink(missing_ok=True)
    except OSError:
        pass  # An unusable diagnostic path must not prevent Steam from starting.


def client(env, appid, *, desktop=False):
    """Prepare the owning client only. Desktop never selects a Wine application."""
    if env.get("XDG_RUNTIME_DIR") != str(RUNTIME):
        return
    if desktop:
        if appid is not None or env.get("OMDROID_HOME") != "1" or "OMDROID_GAME_WINDOW" in env:
            return
    elif (env.get("OMDROID_GAME_WINDOW") != "1" or not appid
          or not re.fullmatch(r"[1-9][0-9]{0,9}", appid)):
        return
    clear_ready()
    try:
        (RUNTIME / "steam-pad-input").unlink(missing_ok=True)
        fd = os.open(RUNTIME / "steam-pad", os.O_NOFOLLOW | os.O_NONBLOCK | os.O_RDONLY)
        with os.fdopen(fd, "rb") as stream:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                return
            raw = stream.read(33)
            if len(raw) != 32 or raw[:4] != NEUTRAL[:4]:
                return
        if not verified(CLIENT, CLIENT_SHA):
            return
        with tempfile.NamedTemporaryFile(dir=RUNTIME, delete=False) as output:
            output.write(NEUTRAL)
        os.replace(output.name, RUNTIME / "steam-pad-out")
    except OSError:
        return
    if desktop:
        env.pop("OMDROID_STEAM_PAD_APP", None)
    else:
        env["OMDROID_STEAM_PAD_APP"] = appid
    env.update(OMDROID_STEAM_PAD="steam",
               SDL_JOYSTICK_DISABLE_UDEV="1", SDL_HIDAPI_JOYSTICK_DISABLE_UDEV="1",
               SDL_HIDAPI_LIBUSB="0", SDL_HIDAPI_UDEV="0",
               SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS="1",
               LD_PRELOAD=":".join(filter(None, (str(CLIENT), env.get("LD_PRELOAD")))))
    return True


def game(env):
    """Switch only the matching managed tool to Wine's private SDL backend."""
    if (env.get("OMDROID_STEAM_PAD") != "steam" or not env.get("SteamAppId")
            or env.get("OMDROID_STEAM_PAD_APP") != env["SteamAppId"]
            or env.get("WINEDLLOVERRIDES") != "winebus.sys,wineusb.sys,winebth.sys=d"):
        return env
    try:
        if not verified(WINE, WINE_SHA) or not verified(WINE_SDL, WINE_SDL_SHA):
            return env
        for name in ("steam-pad", "steam-pad-out"):
            info = (RUNTIME / name).lstat()
            if not stat.S_ISREG(info.st_mode) or info.st_size != len(NEUTRAL):
                return env
    except OSError:
        return env
    inherited = re.split(r"[\s:]+", env.get("LD_PRELOAD", ""))
    libs = [str(WINE)] + [p for p in inherited if p and p not in (str(CLIENT), str(WINE))]
    return dict(env, OMDROID_STEAM_PAD="game", LD_PRELOAD=":".join(libs),
                SDL_JOYSTICK_HIDAPI="0", SDL_JOYSTICK_LINUX_CLASSIC="0",
                SDL_HIDAPI_LIBUSB="0", SDL_HIDAPI_UDEV="0",
                PROTON_DISABLE_HIDRAW="1", PROTON_PREFER_SDL="1",
                SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS="1",
                WINEDLLOVERRIDES="wineusb.sys,winebth.sys=d")
