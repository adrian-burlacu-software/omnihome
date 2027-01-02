"""Fixed profiles inside Omdroid GE-Proton. Steam keeps the session and prefix."""
import hashlib
import os
from pathlib import Path
import re
import stat
import tempfile

import steam_arm64
import steam_library
import steam_pad
import steam_proton

RUNTIME = Path("/run/user/1000")
READER = Path(__file__).with_name("wine-portable-arm64.so")
READER_SHA = "27606bf749b0d26ec660e7cd8195f3292c7145988efa8117b878f920baa48fea"
WITCHER_SHA = "6d0d60127b4fdd9b06d7f4027350bcb2386c1d4b3369424bb41b5510ed5fa534"
WITCHER_ID = "292030"
WITCHER_BUILD = "26940956"


def matches(path, digest, limit):
    if path.resolve() != path:
        return False
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as file:
        info = os.fstat(fd)
        return (stat.S_ISREG(info.st_mode) and 0 < info.st_size <= limit
                and hashlib.file_digest(file, "sha256").hexdigest() == digest)


def private_display(env):
    if env.get("OMDROID_GAME_WINDOW") != "1" or env.get("XDG_RUNTIME_DIR") != str(RUNTIME):
        return False
    fd = os.open(RUNTIME / "steam-display", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as source:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            return False
        wayland, x, signature = source.read(256).decode("ascii").split("\n")
    return (re.fullmatch(r"wayland-[0-9]{1,3}", wayland) and wayland == env.get("WAYLAND_DISPLAY")
            and (RUNTIME / wayland).is_socket() and x == env.get("DISPLAY")
            and re.fullmatch(r":[1-9][0-9]{0,2}(?:\.0)?", x)
            and signature == env.get("HYPRLAND_INSTANCE_SIGNATURE"))


def witcher_command(root, args):
    # Recognise only Steam's default launcher in the reviewed build. Never
    # guess an executable from a library title, user arguments or a directory scan.
    apps = root / "steamapps"
    game = apps / "common/The Witcher 3"
    if args[1:] not in ([str(game / "REDprelauncher.exe")], ["--", str(game / "REDprelauncher.exe")]):
        return None
    manifest = steam_library._fields(apps / f"appmanifest_{WITCHER_ID}.acf", "appstate")
    if (manifest.get("appid") != WITCHER_ID or manifest.get("buildid") != WITCHER_BUILD
            or manifest.get("installdir") != game.name):
        return None
    exe = game / "bin/x64_dx12/witcher3.exe"
    if matches(exe, WITCHER_SHA, 256 * 1024 * 1024):
        return exe
    return None


def _wayland_socket(env):
    runtime = env.get("XDG_RUNTIME_DIR", "")
    wayland = env.get("WAYLAND_DISPLAY", "")
    if not runtime or not os.path.isabs(runtime) or not re.fullmatch(r"wayland-[0-9]{1,3}", wayland):
        return False
    return (Path(runtime) / wayland).is_socket()


def _build_compat_env(env, *, wayland):
    # Keep explicit settings, including the earlier tablet launcher. The
    # portable reader must never be stacked with a second implementation.
    if "OMDROID_WINE_PORTABLE" in env or not matches(READER, READER_SHA, 64 * 1024):
        return None
    preload = [str(READER)]
    inherited = env.get("LD_PRELOAD", "")
    if env.get("OMDROID_STEAM_IPC"):
        ipc = steam_arm64.IPC_LIB
        if not matches(ipc, steam_arm64.IPC_SHA, steam_arm64.IPC_SIZE):
            return None
        entries = re.split(r"[\s:]+", inherited)
        preload.extend(lib for lib in (str(ipc), "/usr/lib/libXrandr.so.2") if lib not in entries)
    if inherited:
        preload.append(inherited)
    launch = dict(env, OMDROID_WINE_PORTABLE="1", LD_PRELOAD=":".join(preload))
    if wayland:
        launch.setdefault("PROTON_ENABLE_WAYLAND", "1")
        launch.setdefault("DISABLE_WINE_WAYLAND_STEAM_OVERLAY_LAYER", "1")
    launch.setdefault("VKD3D_SHADER_CACHE_PATH", str(Path.home() / ".cache"))
    return launch


def prepare_desktop(tool, args, env):
    """Enable portable PE loading (and Wayland when present) for Desktop Steam on Adreno."""
    root = steam_arm64.destination()
    appid = env.get("SteamAppId")
    if (not args or args[0] != "waitforexitandrun" or not appid or env.get("SteamGameId", appid) != appid
            or env.get("STEAM_COMPAT_CLIENT_INSTALL_PATH") != str(root)
            or tool != root / "compatibilitytools.d" / steam_proton.TOOL
            or not steam_proton.ready(tool)):
        return env
    if env.get("OMDROID_GPU") != "kgsl" or env.get("PROTON_USE_WINED3D") == "1" or "OMDROID_3D_TEST" in env:
        return env
    launch = _build_compat_env(env, wayland=_wayland_socket(env))
    return env if launch is None else launch


def prepare(tool, args, env, mode):
    """Return a complete plan or leave Steam's command and environment intact."""
    root = steam_arm64.destination()
    appid = env.get("SteamAppId")
    if (not args or args[0] != "waitforexitandrun" or not appid or env.get("SteamGameId", appid) != appid
            or env.get("STEAM_COMPAT_CLIENT_INSTALL_PATH") != str(root)
            or tool != root / "compatibilitytools.d" / steam_proton.TOOL
            or not steam_proton.ready(tool) or not private_display(env)):
        return args, env, None, None
    if appid == WITCHER_ID and "OMDROID_3D_TEST" in env:
        return args, env, None, "option"
    env = steam_pad.game(env)
    standard = args, env, None, "standard"
    if mode == "standard" or env.get("OMDROID_GPU") != "kgsl" or env.get("PROTON_USE_WINED3D") == "1":
        return standard
    if mode not in ("auto", "portable", "wayland"):
        return standard
    exe = witcher_command(root, args) if mode == "auto" and appid == WITCHER_ID else None

    launch = _build_compat_env(env, wayland=(mode != "portable"))
    if launch is None:
        return standard
    if exe is None:
        return args, launch, None, "compat"
    # This game's startup blocked on Wine's interface query on Android.
    # Do not disable that driver for other games or override a custom DLL list.
    overrides = launch.get("WINEDLLOVERRIDES")
    if (overrides == "winebus.sys,wineusb.sys,winebth.sys=d" or
            (launch.get("OMDROID_STEAM_PAD") == "game" and overrides == "wineusb.sys,winebth.sys=d")):
        launch["WINEDLLOVERRIDES"] = overrides.removesuffix("=d") + ",nsiproxy.sys=d"
    launch.setdefault("VKD3D_FRAME_RATE", "60")
    return [*args[:-1], str(exe)], launch, exe.parent, "profile"


def report(phase):
    # Progress only. Never disclose paths, account details or command lines.
    with tempfile.NamedTemporaryFile(dir=RUNTIME, delete=False) as tmp:
        tmp.write(phase.encode("ascii"))
    os.replace(tmp.name, RUNTIME / "steam-compat")
