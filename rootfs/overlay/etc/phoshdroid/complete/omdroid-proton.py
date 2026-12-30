#!/usr/bin/python3
"""Installed as a Steam compatibility tool entry point beside runtime/proton."""
import os
from pathlib import Path
import re
import stat
import sys


def apply_profile(env):
    # Steam may already have been running before the user tapped Play.
    # Only read this session's short record for this specific game.
    runtime = Path(env.get("XDG_RUNTIME_DIR", ""))
    appid = env.get("SteamAppId") or env.get("SteamGameId")
    if not runtime.is_absolute() or not appid or env.get("PROTON_USE_WINED3D") == "1":
        return
    try:
        fd = os.open(runtime / "omdroid-game-profile", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        try:
            if not stat.S_ISREG(os.fstat(fd).st_mode):
                return
            raw = os.read(fd, 64)
        finally:
            os.close(fd)
    except OSError:
        return
    match = re.fullmatch(rb"([1-9][0-9]{0,9}):(auto|30|60):(hud|off)", raw)
    if not match or match[1].decode() != appid:
        return
    if match[2] != b"auto":
        env.setdefault("DXVK_FRAME_RATE", match[2].decode())
    if match[3] == b"hud":
        env.setdefault("DXVK_HUD", "devinfo,fps,frametimes,compiler")


def game_environment(source):
    env = source.copy()
    # Restore only the graphics variables set aside for the Steam UI.
    if env.pop("OMDROID_STEAM_SOFTWARE_UI", None) == "1":
        for key in ("MESA_LOADER_DRIVER_OVERRIDE", "LIBGL_ALWAYS_SOFTWARE", "GALLIUM_DRIVER",
                    "VK_ICD_FILENAMES", "FD_KGSL_ENABLE_DMABUF", "HYPRLAND_ANDROID_DMABUF",
                    "LP_NUM_THREADS", "VK_DRIVER_FILES"):
            original = env.pop("OMDROID_GAME_" + key, None)
            if original is None:
                env.pop(key, None)
            else:
                env[key] = original
    # Use wineserver synchronization. Skip device probes that blocked startup in PRoot.
    # The Android controller profile generates keyboard and mouse input.
    for key in ("PROTON_NO_ESYNC", "PROTON_NO_FSYNC", "PROTON_NO_NTSYNC", "PROTONFIXES_DISABLE"):
        env.setdefault(key, "1")
    env.setdefault("WINEDLLOVERRIDES", "winebus.sys,wineusb.sys,winebth.sys=d")
    # Keep DXVK available to the Adreno profile. Use WineD3D on software Mesa.
    if env.get("OMDROID_GPU") != "kgsl":
        env.setdefault("PROTON_USE_WINED3D", "1")
    apply_profile(env)
    return env


if __name__ == "__main__":
    if not os.getenv("STEAM_COMPAT_DATA_PATH") or not os.getenv("STEAM_COMPAT_CLIENT_INSTALL_PATH"):
        sys.exit("Select Omdroid GE-Proton in the game’s Steam Compatibility settings.")
    # Steam owns the prefix, working directory, game command line and session.
    proton = str(Path(__file__).resolve().parent / "runtime/proton")
    os.execve(proton, [proton, *sys.argv[1:]], game_environment(os.environ))
