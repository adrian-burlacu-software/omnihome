#!/usr/bin/python3
"""Installed as a Steam compatibility tool entry point beside runtime/proton."""
import os
from pathlib import Path
import re
import resource
import stat
import sys

ESYNC_MIN_NOFILE = 8192
ESYNC_TARGET_NOFILE = 524288


def _esync_nofile_limit():
    try:
        soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    except (OSError, ValueError):
        return 0
    if hard == resource.RLIM_INFINITY:
        return ESYNC_TARGET_NOFILE
    return max(soft, min(hard, ESYNC_TARGET_NOFILE))


def _raise_nofile_for_esync():
    try:
        soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
        target = ESYNC_TARGET_NOFILE if hard == resource.RLIM_INFINITY else min(hard, ESYNC_TARGET_NOFILE)
        if soft < target:
            resource.setrlimit(resource.RLIMIT_NOFILE, (target, hard))
            soft, _ = resource.getrlimit(resource.RLIMIT_NOFILE)
        return soft
    except (OSError, ValueError):
        try:
            return resource.getrlimit(resource.RLIMIT_NOFILE)[0]
        except (OSError, ValueError):
            return 0


def read_profile(env):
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
    match = re.fullmatch(rb"([1-9][0-9]{0,9}):(auto|30|40|45|60):(hud|off)(?::(standard|portable|wayland))?", raw)
    if not match or match[1].decode() != appid:
        return
    return match


def apply_profile(env):
    match = read_profile(env)
    if not match:
        return
    if match[2] != b"auto":
        env.setdefault("DXVK_FRAME_RATE", match[2].decode())
        if env.get("OMDROID_GAME_WINDOW") == "1":
            env.setdefault("VKD3D_FRAME_RATE", match[2].decode())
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
    # Use eventfd ESYNC under the Native runtime when the fd limit allows it;
    # keep wineserver sync under PRoot. FSYNC (futex_waitv) and NTSYNC stay off.
    if env.get("OMDROID_RUNTIME") != "native" or _esync_nofile_limit() < ESYNC_MIN_NOFILE:
        env.setdefault("PROTON_NO_ESYNC", "1")
    for key in ("PROTON_NO_FSYNC", "PROTON_NO_NTSYNC", "PROTONFIXES_DISABLE"):
        env.setdefault(key, "1")
    # GE-Proton's bundled FEX Config.json enables live ProfileStats output to /tmp.
    env.setdefault("FEX_PROFILESTATS", "0")
    env.setdefault("WINEDLLOVERRIDES", "winebus.sys,wineusb.sys,winebth.sys=d")
    # Keep DXVK available to the Adreno profile. Use WineD3D on software Mesa.
    if env.get("OMDROID_GPU") != "kgsl":
        env.setdefault("PROTON_USE_WINED3D", "1")
    apply_profile(env)
    return env


def launch(tool, args, source):
    env = game_environment(source)
    game_window = env.get("OMDROID_GAME_WINDOW") == "1"
    match = read_profile(env) if game_window else None
    if match or (not game_window and args and args[0] == "waitforexitandrun"):
        # Installed wrappers live outside the overlay. Load the current
        # reviewed profiles from the APK, never from the game directory.
        sys.path.insert(0, "/etc/phoshdroid/complete")
        try:
            import steam_compat
            if match:
                mode = (match[4] or b"auto").decode()
                command, settings, cwd, phase = steam_compat.prepare(tool, args, env, mode)
                if cwd is not None:
                    os.chdir(cwd)
                args, env = command, settings
                if phase:
                    steam_compat.report(phase)
            else:
                env = steam_compat.prepare_desktop(tool, args, env)
        except (ImportError, OSError, ValueError, RuntimeError):
            pass  # Older overlays and unrecognised builds keep Steam's own route.
    if env.get("OMDROID_RUNTIME") == "native" and env.get("PROTON_NO_ESYNC") != "1":
        if _raise_nofile_for_esync() < ESYNC_MIN_NOFILE:
            env.setdefault("PROTON_NO_ESYNC", "1")
    proton = str(tool / "runtime/proton")
    os.execve(proton, [proton, *args], env)


if __name__ == "__main__":
    if not os.getenv("STEAM_COMPAT_DATA_PATH") or not os.getenv("STEAM_COMPAT_CLIENT_INSTALL_PATH"):
        sys.exit("Select Omdroid GE-Proton in the game’s Steam Compatibility settings.")
    launch(Path(__file__).resolve().parent, sys.argv[1:], os.environ)
