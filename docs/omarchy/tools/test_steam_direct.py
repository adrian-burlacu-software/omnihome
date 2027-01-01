#!/usr/bin/python3
"""Direct play with a disposable private Steam installation, no network and no game."""
from contextlib import ExitStack
import fcntl
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_arm64 as client
import steam_direct as direct
import steam_proton


def load(name):
    spec = importlib.util.spec_from_file_location(name, GUEST / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


home = load("home-app")
wrapper = load("omdroid-proton")


class Direct(unittest.TestCase):
    def setUp(self):
        stack = self.stack = ExitStack()
        self.addCleanup(stack.close)
        self.work = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        previous = os.umask(0o077)
        self.addCleanup(os.umask, previous)
        stack.enter_context(patch.dict(os.environ, {"HOME": str(self.work), "DISPLAY": ":7",
                            "XDG_RUNTIME_DIR": str(self.work), "PATH": "/usr/bin"}, clear=True))
        self.root = client.destination()
        updater = self.root / client.UPDATER
        updater.parent.mkdir(parents=True)
        updater.touch(mode=0o700)
        (self.root / client.MARKER).touch()
        apps = self.root / "steamapps"
        (apps / "common/Sample").mkdir(parents=True)
        self.manifest = apps / "appmanifest_311560.acf"
        self.manifest.write_text('"AppState" {"appid" "311560" "name" "Sample" "StateFlags" "4" "installdir" "Sample" "SizeOnDisk" "69810855672"}')
        self.tag = "a" * 32
        self.request = "play:311560:" + self.tag + ":30:hud"
        self.status = self.work / ("steam-direct-" + self.tag)
        self.detach = self.work / ("steam-detach-" + self.tag)
        self.profile = self.work / "omdroid-game-profile"

    def test_only_managed_current_manifests_get_play_including_aliased_shortcuts(self):
        marker = self.work / "refresh-home-games"
        marker.touch()
        with patch.object(home, "installed", return_value=[]):
            home.publish(self.work)
            self.assertFalse(marker.exists())
            row, = json.loads((self.work / "home-apps.json").read_text())
            self.assertEqual(row["steamId"], "311560")
            self.assertEqual(row["steamBytes"], 69810855672)
        app = Mock()
        app.get_commandline.return_value = "steam steam://rungameid/311560"
        app.get_executable.return_value = "steam"
        app.get_categories.return_value = "Game;"
        app.get_id.return_value = "Sample Game.desktop"
        app.get_name.return_value = "Sample"
        with patch.object(home, "installed", return_value=[(home.public_id(app.get_id()), app)]):
            row, = json.loads(home.catalog())
            self.assertEqual(row["steamId"], "311560")
            self.assertEqual(row["steamBytes"], 69810855672)
            self.manifest.unlink()
            row, = json.loads(home.catalog())
            self.assertNotIn("steamId", row)
        with patch.object(subprocess, "Popen") as launch:
            self.assertEqual(home.launch(self.request, False), 1)
            self.assertEqual(self.status.read_text(), "missing")
            launch.assert_not_called()

    def test_no_raw_commands_untrusted_game_ids_or_window_requests(self):
        with patch.object(subprocess, "Popen") as launch:
            for value in ("0", "01", "4294967296", "１２", "-1", "../etc", "1;id", "1\n"):
                with self.assertRaises(ValueError):
                    home.launch(self.request.replace("311560", value), False)
            for bad in (self.request + "\n", self.request + ":x", self.request.replace(self.tag, "../link"),
                        self.request.replace("30:", "999:"), self.request.replace("hud", "cmd")):
                with self.assertRaises(ValueError):
                    home.launch(bad, False)
            with self.assertRaises(ValueError):
                home.launch(self.request, True)
            launch.assert_not_called()

    def test_cold_silent_and_normal_client_are_separate_and_retry_updates(self):
        with patch.object(client, "environment", return_value={}), patch.object(subprocess, "run") as invoke:
            invoke.side_effect = [Mock(returncode=42), Mock(returncode=0), Mock(returncode=0)]
            self.assertEqual(client.main(["--direct", "311560"]), 0)
            for call in invoke.call_args_list:
                self.assertEqual(call.args[0], [str(self.root / client.UPDATER), "-silent",
                                               "-cef-disable-gpu", "steam://rungameid/311560"])
            self.assertEqual(invoke.call_count, 2)
            client.run(self.root)
            self.assertIn("-bigpicture", invoke.call_args.args[0])
            self.assertNotIn("-silent", invoke.call_args.args[0])
            self.manifest.unlink()
            with self.assertRaises(ValueError):
                client.run(self.root, "311560", direct=True)
            self.assertEqual(invoke.call_count, 3)

    def test_running_client_reopens_or_forwards_only_with_fifo(self):
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock, patch.object(client, "launch") as launch:
            fcntl.flock(lock, fcntl.LOCK_EX)
            with self.assertRaises(RuntimeError):
                client.run(self.root, "311560", direct=True)
            launch.assert_not_called()
            os.mkfifo(self.work / ".steam/steam.pipe")
            client.run(self.root, "311560", direct=True)
            launch.assert_called_once_with(self.root, "311560", direct=True)
            client.run(self.root)
            launch.assert_called_with(self.root, None, reopen=True)

    def test_warm_sender_exits_zero_before_game_and_profile_is_removed_on_close(self):
        phases = iter(["waiting", "prompt", "running", "transition", "running", "closed"])
        observed = []
        def poll():
            self.assertEqual(self.profile.read_text(), "311560:30:hud")
            observed.append(self.status.read_text())
            return next(phases)
        with patch.object(direct, "Watch") as watch, patch.object(subprocess, "Popen") as launch, \
                patch.object(direct.time, "sleep"):
            watch.return_value.poll.side_effect = poll
            launch.return_value.poll.return_value = 0
            self.assertEqual(home.launch(self.request, False), 0)
            self.assertEqual(launch.call_count, 1)
            self.assertEqual(launch.call_args.args[0], ["/usr/bin/python3", client.__file__, "--direct", "311560"])
            self.assertTrue(launch.call_args.kwargs["start_new_session"])
            self.assertEqual(observed, ["waiting", "waiting", "prompt", "running", "transition", "running"])
            self.assertEqual(self.status.read_text(), "closed")
            self.assertFalse(self.profile.exists())
            launch.return_value.terminate.assert_not_called()

    def test_timeout_crash_and_compositor_loss_never_report_game_closed(self):
        for phase, rc, expected in (("waiting", -11, "failed"), ("waiting", 0, "timeout"),
                                    ("unavailable", None, "unavailable")):
            with patch.object(direct, "Watch") as watch, patch.object(subprocess, "Popen") as launch, \
                    patch.object(direct.time, "monotonic", side_effect=[0, 400]):
                launch.return_value.poll.return_value = rc
                watch.return_value.poll.return_value = phase
                self.assertEqual(home.launch(self.request, False), 1)
                self.assertEqual(self.status.read_text(), expected)
                self.assertFalse(self.profile.exists())

    def test_repeated_tap_and_early_detach_cannot_spawn_another_game(self):
        with patch.object(subprocess, "Popen") as launch:
            with (self.work / ".steam-direct.lock").open("w") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                self.assertEqual(home.launch(self.request, False), 1)
                self.assertEqual(self.status.read_text(), "busy")
            self.detach.touch()
            self.assertEqual(home.launch(self.request, False), 0)
            launch.assert_not_called()

    def test_dxvk_settings_do_not_leak_to_steam_or_other_games(self):
        self.profile.write_text("311560:30:hud")
        env = dict(os.environ, SteamAppId="311560", OMDROID_GPU="kgsl")
        result = wrapper.game_environment(env)
        self.assertEqual(result["DXVK_FRAME_RATE"], "30")
        self.assertEqual(result["DXVK_HUD"], "devinfo,fps,frametimes,compiler")
        self.assertNotIn("DXVK_HUD", env)
        manual = wrapper.game_environment(dict(env, DXVK_FRAME_RATE="41", DXVK_HUD="fps"))
        self.assertEqual((manual["DXVK_FRAME_RATE"], manual["DXVK_HUD"]), ("41", "fps"))
        for overrides in (dict(SteamAppId="0"), dict(SteamAppId="311561"), dict(OMDROID_GPU="software"),
                          dict(PROTON_USE_WINED3D="1"), dict(XDG_RUNTIME_DIR="relative")):
            self.assertNotIn("DXVK_HUD", wrapper.game_environment(dict(env, **overrides)))
        self.profile.write_text("311560:30:hud;id")
        self.assertNotIn("DXVK_HUD", wrapper.game_environment(env))
        self.profile.unlink()
        os.mkfifo(self.profile)
        self.assertNotIn("DXVK_HUD", wrapper.game_environment(env))
        self.profile.unlink()
        self.profile.symlink_to(self.manifest)
        self.assertNotIn("DXVK_FRAME_RATE", wrapper.game_environment(env))

    def test_new_manual_caps_reach_desktop_dxvk_without_changing_its_display(self):
        env = dict(os.environ, SteamAppId="311560", OMDROID_GPU="kgsl")

        def monitor(*args):
            self.assertEqual(self.profile.read_text(), f"311560:{cap}:hud")
            profile = wrapper.game_environment(env)
            self.assertEqual(profile["DXVK_FRAME_RATE"], cap)
            self.assertNotIn("VKD3D_FRAME_RATE", profile)
            self.assertNotIn("OMDROID_GAME_MODE", profile)
            return "closed"

        with patch.object(direct, "Watch"), patch.object(subprocess, "Popen"), \
                patch.object(direct, "monitor", side_effect=monitor):
            for cap in ("40", "45"):
                self.assertEqual(home.launch(self.request.replace(":30:", f":{cap}:"), False), 0)
                self.assertFalse(self.profile.exists())
            for cap in ("match", "41", "45;cmd"):
                with self.assertRaises(ValueError):
                    home.launch(self.request.replace(":30:", f":{cap}:"), False)

    def test_only_a_known_managed_wrapper_can_be_refreshed(self):
        target = self.root / "compatibilitytools.d" / steam_proton.TOOL
        target.mkdir(parents=True)
        exe = target / "omdroid-proton"
        exe.write_bytes(b"previous")
        old = hashlib.sha256(exe.read_bytes()).hexdigest()
        with patch.object(steam_proton, "PRIOR_LAUNCHERS", {old}):
            steam_proton.refresh_launcher(self.root)
            self.assertEqual(exe.read_bytes(), b"previous")
            with patch.object(steam_proton, "ready", return_value=True):
                steam_proton.refresh_launcher(self.root)
                self.assertEqual(exe.read_bytes(), steam_proton.LAUNCHER.read_bytes())
                self.assertTrue(os.access(exe, os.X_OK))
                exe.write_text("user changes")
                steam_proton.refresh_launcher(self.root)
                self.assertEqual(exe.read_text(), "user changes")


if __name__ == "__main__":
    unittest.main(verbosity=2)
