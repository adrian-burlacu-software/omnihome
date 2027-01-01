"""Exercise the actual Omdroid tool with offline Steam and GE-Proton fixtures."""
from contextlib import ExitStack
import hashlib
import os
from pathlib import Path
import runpy
import socket
import sys
import tempfile
import unittest
from unittest.mock import patch

COMPLETE = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(COMPLETE))
import steam_arm64 as steam
import steam_compat as compat
import steam_contained as game
import steam_proton as ge
import steam_pad as pad


class SteamCompatibility(unittest.TestCase):
    def setUp(self):
        stack = self.stack = ExitStack()
        self.addCleanup(stack.close)
        self.home = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.runtime = self.home / "runtime"
        self.runtime.mkdir()
        display = stack.enter_context(socket.socket(socket.AF_UNIX))
        display.bind(str(self.runtime / "wayland-1"))
        (self.runtime / "steam-display").write_text("wayland-1\n:1\ninstance")
        self.profile = self.runtime / "omdroid-game-profile"
        self.profile.write_text("292030:auto:off")
        stack.enter_context(patch.object(compat, "RUNTIME", self.runtime))
        stack.enter_context(patch.dict(os.environ, HOME=str(self.home)))
        self.root = steam.destination()
        self.tool = self.root / "compatibilitytools.d" / ge.TOOL
        for name in ge.REQUIRED:
            path = self.tool / "runtime" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch(mode=0o700)
        for name in ("compatibilitytool.vdf", "toolmanifest.vdf", "omdroid-proton"):
            (self.tool / name).touch(mode=0o700)
        (self.tool / ".omdroid-ge").write_text(ge.SHA256)
        self.title = self.root / "steamapps/common/The Witcher 3"
        self.exe = self.title / "bin/x64_dx12/witcher3.exe"
        self.exe.parent.mkdir(parents=True)
        self.exe.write_bytes(b"fixture DX12")
        self.manifest = self.root / "steamapps/appmanifest_292030.acf"
        self.manifest.write_text('"AppState" {"appid" "292030" "buildid" "26940956" "installdir" "The Witcher 3"}')
        stack.enter_context(patch.object(compat, "WITCHER_SHA", hashlib.sha256(self.exe.read_bytes()).hexdigest()))
        self.args = ["waitforexitandrun", str(self.title / "REDprelauncher.exe")]
        self.env = dict(SteamAppId="292030", SteamGameId="292030", STEAM_COMPAT_CLIENT_INSTALL_PATH=str(self.root),
                        STEAM_COMPAT_DATA_PATH=str(self.root / "steamapps/compatdata/292030"), OMDROID_GPU="kgsl",
                        OMDROID_GAME_WINDOW="1", XDG_RUNTIME_DIR=str(self.runtime), WAYLAND_DISPLAY="wayland-1",
                        DISPLAY=":1", HYPRLAND_INSTANCE_SIGNATURE="instance", OMDROID_STEAM_IPC="/tmp/ipc",
                        LD_PRELOAD=f"{steam.IPC_LIB}:/usr/lib/libXrandr.so.2", MESA_LOADER_DRIVER_OVERRIDE="kgsl")
        steam.client_graphics(self.env)
        self.launch = runpy.run_path(str(ge.LAUNCHER))["launch"]

    def call(self, env=None, args=None):
        (self.runtime / "steam-compat").unlink(missing_ok=True)
        with patch.object(os, "execve") as execute, patch.object(os, "chdir") as cd, patch.object(sys, "path", sys.path[:]):
            self.launch(self.tool, self.args if args is None else args, self.env if env is None else env)
        execute.assert_called_once()
        exe, argv, forwarded = execute.call_args.args
        self.assertEqual(exe, str(self.tool / "runtime/proton"))
        self.assertEqual(exe, argv[0])
        return argv[1:], forwarded, cd.call_args.args[0] if cd.called else None

    def test_witcher_pad_keeps_the_dx12_profile_and_disables_only_unneeded_probes(self):
        self.stack.enter_context(patch.object(pad, "RUNTIME", self.runtime))
        (self.runtime / "steam-pad").write_bytes(pad.NEUTRAL)
        env = self.env.copy()
        pad.client(env, "292030")
        self.assertEqual(env["OMDROID_STEAM_PAD"], "steam")
        argv, target, cwd = self.call(env)
        self.assertEqual(argv, [self.args[0], str(self.exe)])
        self.assertEqual(cwd, self.exe.parent)
        self.assertEqual(target["WINEDLLOVERRIDES"], "wineusb.sys,winebth.sys,nsiproxy.sys=d")
        self.assertEqual(target["LD_PRELOAD"], f"{compat.READER}:{pad.WINE}:" + self.env["LD_PRELOAD"])
        self.assertEqual(target["OMDROID_STEAM_PAD"], "game")
        self.assertEqual(target["VKD3D_FRAME_RATE"], "60")
        self.assertEqual(target["PROTON_ENABLE_WAYLAND"], "1")
        for change in ({"OMDROID_3D_TEST": "prior"}, {"DISPLAY": ":9"}, {"WINEDLLOVERRIDES": "custom"}):
            _, result, _ = self.call(dict(env, **change))
            self.assertNotIn(str(pad.WINE), result["LD_PRELOAD"])
            self.assertNotIn("PROTON_PREFER_SDL", result)

    def test_private_frame_limits_override_witcher_defaults_and_keep_the_wine_pad(self):
        self.stack.enter_context(patch.object(pad, "RUNTIME", self.runtime))
        (self.runtime / "steam-pad").write_bytes(pad.NEUTRAL)
        env = self.env.copy()
        pad.client(env, "292030")
        for cap in ("40", "45"):
            self.profile.write_text(f"292030:{cap}:hud")
            argv, target, cwd = self.call(env)
            self.assertEqual(argv, [self.args[0], str(self.exe)])
            self.assertEqual(cwd, self.exe.parent)
            self.assertEqual(target["VKD3D_FRAME_RATE"], cap)
            self.assertEqual(target["DXVK_FRAME_RATE"], cap)
            self.assertIn("fps", target["DXVK_HUD"])
            self.assertEqual(target["OMDROID_STEAM_PAD"], "game")
            self.assertIn(str(pad.WINE), target["LD_PRELOAD"])
            _, manual, _ = self.call(dict(env, VKD3D_FRAME_RATE="50"))
            self.assertEqual(manual["VKD3D_FRAME_RATE"], "50")

    def test_repeat_launch_only_changes_the_matching_steam_command(self):
        previous = dict(self.env)
        for separator in ([], ["--"], []):
            args = [self.args[0], *separator, self.args[1]]
            argv, game_env, cwd = self.call(args=args)
            self.assertEqual(game.launch_progress(self.runtime), "profile")
            self.assertEqual(argv, [*args[:-1], str(self.exe)])
            self.assertEqual(cwd, self.exe.parent)
            self.assertEqual(game_env["OMDROID_WINE_PORTABLE"], "1")
            self.assertEqual(game_env["PROTON_ENABLE_WAYLAND"], "1")
            self.assertEqual(game_env["VKD3D_FRAME_RATE"], "60")
            self.assertIn("nsiproxy.sys=d", game_env["WINEDLLOVERRIDES"])
            self.assertEqual(game_env["MESA_LOADER_DRIVER_OVERRIDE"], "kgsl")
            self.assertEqual(game_env["LD_PRELOAD"], f"{compat.READER}:" + self.env["LD_PRELOAD"])
            for key in ("SteamAppId", "SteamGameId", "STEAM_COMPAT_CLIENT_INSTALL_PATH", "STEAM_COMPAT_DATA_PATH"):
                self.assertEqual(game_env[key], previous[key])
        self.assertEqual(previous, self.env)

    def unchanged(self, args=None, **changes):
        expected = self.args if args is None else args
        argv, env, cwd = self.call(dict(self.env, **changes), expected)
        self.assertEqual(argv, expected)
        self.assertIsNone(cwd)
        self.assertNotIn("OMDROID_WINE_PORTABLE", env)
        self.assertNotIn("nsiproxy", env["WINEDLLOVERRIDES"])

    def test_existing_tablet_option_is_identified_and_never_stacked(self):
        args = [self.args[0], str(self.exe)]
        env = dict(self.env, OMDROID_3D_TEST="legacy", LD_PRELOAD="prior.so", VKD3D_FRAME_RATE="60")
        for mode in ("", ":standard", ":portable", ":wayland"):
            self.profile.write_text("292030:30:off" + mode)
            argv, result, cwd = self.call(env, args)
            self.assertEqual(argv, args)
            self.assertIsNone(cwd)
            self.assertNotIn("OMDROID_WINE_PORTABLE", result)
            self.assertEqual(result["LD_PRELOAD"], "prior.so")
            self.assertEqual(result["VKD3D_FRAME_RATE"], "60")
            self.assertEqual(game.launch_progress(self.runtime), "option")

    def test_other_versions_files_and_custom_launches_are_not_rewritten(self):
        for args in ([], ["run", self.args[1]], ["getcompatpath", self.args[1]], self.args + ["-custom"],
                     ["waitforexitandrun", str(self.exe)], ["waitforexitandrun", "REDprelauncher.exe"]):
            self.unchanged(args)
        for change in (dict(SteamAppId="123"), dict(SteamGameId="123"), dict(OMDROID_GAME_WINDOW=""),
                       dict(OMDROID_GPU="software"), dict(PROTON_USE_WINED3D="1"), dict(OMDROID_3D_TEST="legacy"),
                       dict(WAYLAND_DISPLAY="wayland-0"), dict(DISPLAY=":5"), dict(HYPRLAND_INSTANCE_SIGNATURE="other"),
                       dict(STEAM_COMPAT_CLIENT_INSTALL_PATH=str(self.home))):
            self.unchanged(**change)
        for path in (self.exe, self.manifest, self.tool / ".omdroid-ge"):
            original = path.read_bytes()
            path.write_bytes(b"unknown")
            self.unchanged()
            path.write_bytes(original)
        real = self.home / "moved"
        self.exe.rename(real)
        self.exe.symlink_to(real)
        self.unchanged()

    def test_portable_and_wayland_are_per_game_and_never_replace_unknown_executables(self):
        args = ["waitforexitandrun", "C:/My Game/game.exe", "", "x;touch bad", "-windowed"]
        env = dict(self.env, SteamAppId="42", SteamGameId="42", LD_PRELOAD="extra.so")
        for mode in ("portable", "wayland"):
            self.profile.write_text(f"42:30:hud:{mode}")
            argv, forwarded, cwd = self.call(env, args)
            self.assertEqual(argv, args)
            self.assertEqual(game.launch_progress(self.runtime), "compat")
            self.assertEqual(forwarded.get("PROTON_ENABLE_WAYLAND"), "1" if mode == "wayland" else None)
            self.assertNotIn("nsiproxy", forwarded["WINEDLLOVERRIDES"])
            self.assertEqual(forwarded["LD_PRELOAD"], f"{compat.READER}:{steam.IPC_LIB}:/usr/lib/libXrandr.so.2:extra.so")
            self.assertEqual((forwarded["VKD3D_FRAME_RATE"], forwarded["DXVK_FRAME_RATE"]), ("30", "30"))
            self.assertIsNone(cwd)
            self.unchanged()
        self.profile.write_text("42:30:off")
        self.unchanged(args, SteamAppId="42", SteamGameId="42")
        self.assertEqual(game.launch_progress(self.runtime), "standard")

    def test_explicit_environment_settings_win_and_stale_or_invalid_markers_are_ignored(self):
        self.profile.write_text("292030:30:hud")
        settings = dict(PROTON_ENABLE_WAYLAND="0", WINEDLLOVERRIDES="custom", VKD3D_FRAME_RATE="46", DXVK_FRAME_RATE="42")
        _, env, _ = self.call(dict(self.env, **settings))
        for k, v in settings.items():
            self.assertEqual(env[k], v)
        for suffix in ("standard", "portable;cmd", "wayland\n", "", "auto"):
            self.profile.write_text("292030:auto:off:" + suffix)
            self.unchanged()
        self.profile.write_text("292030:auto:off")
        with patch.object(compat, "READER_SHA", "0"*64):
            self.unchanged()
        with patch.object(steam, "IPC_SHA", "0"*64):
            self.unchanged()
        (self.runtime / "wayland-1").unlink()
        self.unchanged()

    def test_only_progress_not_arbitrary_input_is_returned(self):
        marker = self.runtime / "steam-compat"
        for raw in (b"", b"running", b"prompt", b"compat\n", b"standard"*10):
            marker.write_bytes(raw)
            self.assertEqual(game.launch_progress(self.runtime), "waiting")
        marker.unlink()
        marker.symlink_to(self.profile)
        self.assertEqual(game.launch_progress(self.runtime), "waiting")
        marker.unlink()
        os.mkfifo(marker)
        self.assertEqual(game.launch_progress(self.runtime), "waiting")


if __name__ == "__main__":
    unittest.main(verbosity=2)
