#!/usr/bin/python3
"""Private Steam game task. No real game, display, network or Steam account."""
from contextlib import ExitStack
import errno
import fcntl
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"))
import steam_arm64 as steam
import steam_contained as game
import steam_sync
import steam_windows as windows


class SteamContained(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.addCleanup(os.umask, os.umask(0o077))
        self.work = Path(self.stack.enter_context(tempfile.TemporaryDirectory()))
        self.runtime = self.work / "runtime"
        self.runtime.mkdir()
        self.tmp = self.work / "tmp"
        (self.tmp / ".X11-unix").mkdir(parents=True)
        self.status = self.runtime / "steam-contained"
        self.close = self.runtime / "steam-close"
        self.profile = self.runtime / "omdroid-game-profile"
        self.stack.enter_context(patch.object(game, "RUNTIME", self.runtime))
        self.stack.enter_context(patch.object(game, "TMP", self.tmp))
        self.stack.enter_context(patch.dict(os.environ, {
            "HOME": str(self.work), "PATH": "/usr/bin", "OMDROID_GAME_WINDOW": "1",
            "XDG_RUNTIME_DIR": str(self.runtime), "WAYLAND_DISPLAY": "wayland-0",
        }, clear=True))
        self.root = steam.destination()
        updater = self.root / steam.UPDATER
        updater.parent.mkdir(parents=True)
        updater.touch(mode=0o700)
        (self.root / steam.MARKER).touch()
        (self.root / "steamapps/common/Sample").mkdir(parents=True)
        self.manifest = self.root / "steamapps/appmanifest_123.acf"
        self.manifest.write_text('"AppState" {"appid" "123" "name" "Sample" "StateFlags" "4" "installdir" "Sample"}')
        self.args = ["123", "60", "hud"]
        self.compositor = Mock()
        self.compositor.poll.return_value = None
        self.client = Mock(result=0)
        self.client.is_alive.return_value = True
        self.client.shutdown.return_value = True

    def bind(self, path):
        sock = self.stack.enter_context(socket.socket(socket.AF_UNIX, socket.SOCK_STREAM))
        sock.bind(str(path))

    def test_no_untrusted_commands_or_missing_installs(self):
        with patch.object(subprocess, "Popen") as spawn:
            for appid in ("0", "01", "4294967296", "-1", "１２", "12\n", "../etc", "123;echo"):
                self.assertEqual(game.main([appid, "auto", "off"]), game.MISSING)
            for suffix in ([], ["30", "hud", "extra"], ["30", "off;id"], ["59", "off"]):
                self.assertEqual(game.main(["123", *suffix]), game.MISSING)
            self.manifest.write_text(self.manifest.read_text().replace('"4"', '"1026"'))
            self.assertEqual(game.main(self.args), game.MISSING)
            self.manifest.unlink()
            self.assertEqual(game.main(self.args), game.MISSING)
            del os.environ["OMDROID_GAME_WINDOW"]
            self.assertEqual(game.main(self.args), game.DISPLAY_FAILED)
            spawn.assert_not_called()

    def test_busy_or_pre_cancelled_never_forwards_or_starts_a_display(self):
        self.bind(self.runtime / "wayland-0")
        with patch.object(subprocess, "Popen") as spawn:
            with steam.display_lock(self.root):
                self.assertEqual(game.main(self.args), game.BUSY)
            with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                self.assertEqual(game.main(self.args), game.BUSY)
            (self.root / "steam.pid").write_text("413\n")
            with patch.object(steam_sync, "_process", return_value=True) as process:
                self.assertEqual(game.main(self.args), game.BUSY)
                process.assert_called_once_with("413", b"steam")
            (self.root / "steam.pid").unlink()
            self.close.touch()
            self.assertEqual(game.main(self.args), 0)
            spawn.assert_not_called()

    def test_reserve_x_skips_busy_names_without_changing_any_existing_lock(self):
        (self.tmp / ".X1-lock").write_text("other")
        with patch.object(socket, "socket") as factory:
            bind = factory.return_value.__enter__.return_value.bind
            bind.side_effect = [OSError(errno.EADDRINUSE, "busy"), None]
            game.reserve_x(self.tmp)
        self.assertEqual((self.tmp / ".X1-lock").read_text(), "other")
        self.assertEqual(int((self.tmp / ".X0-lock").read_text()), os.getpid())
        self.assertEqual(int((self.tmp / ".X2-lock").read_text()), os.getpid())
        self.assertFalse((self.tmp / ".X3-lock").exists())

    def test_refuses_parent_or_malformed_display_addresses_and_wrong_size(self):
        record = self.runtime / "steam-display"
        for fields in (("wayland-0", ":1", "ok"), ("wayland-1", ":0", "ok"),
                       ("wayland-1", ":1", "../bad"), ("wayland-1", ":1;id", "ok")):
            record.write_text("\n".join(fields))
            self.assertFalse(game.nested_display(self.runtime, "wayland-0", self.compositor))
        self.bind(self.runtime / "wayland-1")
        self.bind(self.tmp / ".X11-unix/X1")
        record.write_text("wayland-1\n:1\nsignature")
        self.compositor.poll.side_effect = [None, 1]
        with patch.object(windows, "_request", return_value=b'[{"width":3200,"height":2136,"scale":1}]'), \
                patch.object(game.time, "sleep"):
            self.assertFalse(game.nested_display(self.runtime, "wayland-0", self.compositor))

    def test_performance_output_must_match_the_game_before_steam_starts(self):
        self.bind(self.runtime / "wayland-0")
        self.bind(self.runtime / "wayland-2")
        self.bind(self.tmp / ".X11-unix/X4")
        (self.runtime / "steam-display").write_text("wayland-2\n:4\ninstance")

        def ipc(command):
            if command == "j/monitors":
                return json.dumps([dict(width=960, height=540, scale=1, refreshRate=hz)]).encode()
            self.assertEqual(command, "j/clients")
            return b"[]"

        def monitor(runtime, compositor, client, watch):
            self.assertEqual(self.profile.read_text(), f"123:{hz}:off")
            self.assertEqual(os.environ["OMDROID_GAME_MODE"], f"960x540@{hz}.000")
            client.join(timeout=2)
            self.assertFalse(client.is_alive())
            return client.result

        with patch.object(game, "reserve_x"), patch.object(windows, "_request", side_effect=ipc), \
                patch.object(subprocess, "Popen", return_value=self.compositor), \
                patch.object(steam, "launch") as start, patch.object(game, "monitor", side_effect=monitor):
            for hz in (30, 40, 45, 60):
                rate = str(hz * 1000)
                os.environ.update(OMARCHY_OUTPUT_WIDTH="960", OMARCHY_OUTPUT_HEIGHT="540",
                                  OMARCHY_REFRESH_MHZ=rate, AQ_WAYLAND_REFRESH_MHZ=rate, WAYLAND_DISPLAY="wayland-0")
                self.assertEqual(game.main(["123", str(hz), "off"]), 0)
                self.assertFalse(self.profile.exists())
            self.assertEqual(start.call_count, 4)
            hz = 40  # Compositor reports the wrong refresh for the requested 60 Hz mode.
            os.environ["WAYLAND_DISPLAY"] = "wayland-0"
            self.compositor.poll.side_effect = [None, 1, 1]
            with patch.object(game.time, "sleep"):
                self.assertEqual(game.main(["123", "60", "off"]), game.DISPLAY_FAILED)
            self.assertEqual(start.call_count, 4)

    def test_private_display_rejects_unknown_modes_and_keeps_powder_at_720p(self):
        self.bind(self.runtime / "wayland-0")
        with patch.object(subprocess, "Popen") as spawn:
            for width, height, rate in (("1280", "540", "60000"), ("960", "540", "59000"),
                                        ("960;cmd", "540", "40000"), ("1280", "720", "45000\n")):
                os.environ.update(OMARCHY_OUTPUT_WIDTH=width, OMARCHY_OUTPUT_HEIGHT=height, AQ_WAYLAND_REFRESH_MHZ=rate)
                self.assertEqual(game.main(self.args), game.DISPLAY_FAILED)
            os.environ.update(OMARCHY_OUTPUT_WIDTH="960", OMARCHY_OUTPUT_HEIGHT="540", AQ_WAYLAND_REFRESH_MHZ="60000")
            self.assertEqual(game.main(["powder", "auto", "off"]), game.DISPLAY_FAILED)
            os.environ["OMARCHY_REFRESH_MHZ"] = "40000"
            self.assertEqual(game.main(self.args), game.DISPLAY_FAILED)
            spawn.assert_not_called()

    def test_only_own_nested_display_is_used_and_released(self):
        self.bind(self.runtime / "wayland-0")
        self.bind(self.runtime / "wayland-2")
        self.bind(self.tmp / ".X11-unix/X4")
        with patch.dict(os.environ, WAYLAND_DISPLAY="wayland-2", DISPLAY=":4", HYPRLAND_INSTANCE_SIGNATURE="instance"):
            self.assertEqual(game.main(["--display"]), 0)
        def ipc(command):
            if command == "j/monitors":
                return b'[{"width":1280,"height":720,"scale":1}]'
            self.assertEqual(command, "j/clients")
            return b"[]"
        def monitor(runtime, compositor, client, watch):
            self.assertIs(compositor, self.compositor)
            self.assertEqual(watch.appid, "123")
            self.assertEqual(self.status.read_text(), "waiting")
            self.assertEqual(self.profile.read_text(), "123:60:hud")
            self.assertEqual([os.getenv(k) for k in game.DISPLAY_FIELDS], ["wayland-2", ":4", "instance"])
            with self.assertRaises(BlockingIOError), steam.display_lock(self.root):
                self.fail("Desktop should not be able to take a private display")
            client.join(timeout=2)
            self.assertFalse(client.is_alive())
            return client.result
        with patch.object(game, "reserve_x"), patch.object(windows, "_request", side_effect=ipc), \
                patch.object(subprocess, "Popen", return_value=self.compositor) as spawn, \
                patch.object(steam, "launch") as start, patch.object(game, "monitor", side_effect=monitor):
            self.assertEqual(game.main(self.args), 0)
            start.assert_called_once_with(self.root, "123", direct=True)
            spawn.assert_called_once_with([game.HYPRLAND, "--config", str(game.CONFIG)], stdin=subprocess.DEVNULL)
        self.compositor.terminate.assert_called_once()
        self.compositor.kill.assert_not_called()
        self.assertFalse(self.profile.exists())
        with steam.display_lock(self.root):
            pass

    def test_android_can_discover_web_helper_sockets_on_launch_and_shutdown(self):
        # PRoot translates the guest /tmp bind before calling bind(2). If the
        # result is too long, the socket disappears from the owner-* listing.
        android_tmp = Path("/data/user/0/com.phoshdroid.home/files/usr/tmp/home-0123456789abcdef/tmp")
        client = game.Client(self.root, "123")
        with (patch.object(steam, "needs_ipc", return_value=True),
              patch.object(steam, "tcp_table_available", return_value=False),
              patch.object(steam_sync, "control_ready", return_value=True),
              patch.object(client, "is_alive", return_value=True),
              patch.object(subprocess, "run", return_value=Mock(returncode=0)) as run):
            steam.launch(self.root, "123", direct=True)
            self.assertTrue(client.shutdown(self.runtime))
        self.assertEqual(run.call_count, 2)
        for call in run.call_args_list:
            owners = Path(call.kwargs["env"]["OMDROID_STEAM_OWNERS"])
            relative = owners.relative_to(tempfile.gettempdir())
            # Largest Linux PID and last retry in steam-runtime/loopback.c.
            path = android_tmp / relative / "owner-4194304-31"
            self.assertLess(len(os.fsencode(path)), 108, str(path))
            self.assertFalse(owners.parent.exists())

    def test_explicit_close_targets_only_the_presented_foreground_game_and_preserves_cloud_prompt(self):
        self.close.touch()
        watch = Mock(running=True, presented={("0xabc", 215, "id")})
        watch.poll.side_effect = ["running", "transition", "closed", "closed", "prompt"]
        window = dict(address="0xabc", pid=215, stableId="id", title='Sample"; hl.exec_cmd("bad")',
                      mapped=True, visible=True, focusHistoryID=0, size=[1280, 720])
        window["class"] = "steam_app_123"
        commands = []
        phases = []
        def ipc(command):
            if command == "j/clients":
                return json.dumps([window]).encode()
            commands.append(command)
        def tick(seconds):
            phases.append(self.status.read_text())
            if phases[-1] == "prompt":
                self.client.is_alive.return_value = False
        self.client.join.side_effect = tick
        with patch.object(windows, "_request", side_effect=ipc):
            self.assertEqual(game.monitor(self.runtime, self.compositor, self.client, watch), 0)
            window.update(pid=216)
            game.close_game(watch)
        self.assertEqual(phases, ["running", "transition", "closing", "prompt"])
        command, = commands
        for term in ('w.address == "0xabc"', "w.pid == 215", "hl.dsp.window.close()"):
            self.assertIn(term, command)
        self.assertNotIn("bad", command)
        self.client.shutdown.assert_called_once()
        self.assertFalse(self.close.exists())

    def test_proton_start_is_not_gameplay_and_prompts_take_priority(self):
        (self.runtime / "steam-compat").write_text("profile")
        phases = []
        watch = Mock(running=False)
        watch.poll.side_effect = ["waiting", "prompt", "waiting"]
        def tick(_):
            phases.append(self.status.read_text())
            if len(phases) == 3:
                self.client.is_alive.return_value = False
        self.client.join.side_effect = tick
        self.assertEqual(game.monitor(self.runtime, self.compositor, self.client, watch), game.FAILED)
        self.assertEqual(phases, ["profile", "prompt", "profile"])
        self.client.shutdown.assert_not_called()

    def test_private_compatibility_is_scoped_to_the_launch_and_cleared_after_failure(self):
        self.bind(self.runtime / "wayland-0")
        def monitor(runtime, compositor, client, watch):
            self.assertTrue(watch.contained)
            self.assertEqual(self.profile.read_text(), f"123:60:hud:{mode}")
            (runtime / "steam-compat").write_text("compat")
            client.join(timeout=2)
            return game.FAILED
        with patch.object(game, "reserve_x"), patch.object(game, "nested_display", return_value=True), \
                patch.object(subprocess, "Popen", return_value=self.compositor), \
                patch.object(steam, "launch"), patch.object(game, "monitor", side_effect=monitor), \
                patch.object(windows, "_clients", return_value={}):
            for mode in ("standard", "portable", "wayland"):
                os.environ.update(WAYLAND_DISPLAY="wayland-0", DISPLAY=":1")
                self.assertEqual(game.main([*self.args, mode]), game.FAILED)
                self.assertFalse(self.profile.exists())
                self.assertFalse((self.runtime / "steam-compat").exists())
            for mode in ("auto", "--display", "portable;id", "wayland\n"):
                self.assertEqual(game.main([*self.args, mode]), game.MISSING)

    def test_startup_timeout_and_ipc_loss_request_a_graceful_shutdown_but_never_report_success(self):
        for phase, expected in (("waiting", game.TIMEOUT), ("unavailable", game.DISPLAY_FAILED)):
            self.client.is_alive.return_value = True
            self.client.join.side_effect = lambda _: setattr(self.client.is_alive, "return_value", False)
            watch = Mock(running=False)
            watch.poll.return_value = phase
            with patch.object(game.time, "monotonic", side_effect=[0, 500, 500]):
                self.assertEqual(game.monitor(self.runtime, self.compositor, self.client, watch), expected)
            self.assertEqual(self.status.read_text(), "closing")

    def test_powder_accepts_only_fixed_renderers_and_needs_no_steam_installation(self):
        self.bind(self.runtime / "wayland-0")
        self.manifest.unlink()
        with patch.object(game, "reserve_x"), patch.object(game, "nested_display", return_value=True), \
                patch.object(subprocess, "Popen", return_value=self.compositor) as spawn, \
                patch.object(game.steam_play, "main") as play, patch.object(steam, "destination") as lookup:
            for profile in ("auto", "software", "opengles2"):
                self.assertEqual(game.main(["powder", profile, "off"]), 0)
                self.assertEqual(play.call_args.args, (profile,))
                self.assertIsInstance(play.call_args.kwargs["task"], game.PowderWindow)
                self.assertFalse(self.profile.exists())
            for args in (["30", "off"], ["auto", "hud"], ["software;id", "off"], ["auto"]):
                self.assertEqual(game.main(["powder", *args]), game.MISSING)
            self.assertEqual(spawn.call_count, 3)
            lookup.assert_not_called()

    def test_powder_uses_the_same_desktop_lock_and_checked_setup(self):
        powder = game.steam_play
        os.environ["HYPRLAND_INSTANCE_SIGNATURE"] = "private"
        with patch.object(powder, "ROOT", self.work), patch.object(powder, "RUNTIME", self.runtime), \
                patch.object(powder, "install") as install, patch.object(powder, "notify") as notify, \
                patch.object(powder, "play", side_effect=[False, True]) as play:
            with (self.work / ".play.lock").open("w") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                self.assertEqual(game.powder(self.runtime, self.compositor, "auto"), game.BUSY)
                install.assert_not_called()
            self.assertEqual(game.powder(self.runtime, self.compositor, "auto"), 0)
            self.assertEqual([call.args[0] for call in install.call_args_list], list(powder.FILES))
            self.assertEqual([call.args[:3] for call in play.call_args_list], [
                ("software", "software", "auto"), ("software", "opengles2", "retry")])
            notify.assert_not_called()

    def test_cancelling_a_powder_download_only_discards_unverified_bytes(self):
        powder = game.steam_play
        os.environ["HYPRLAND_INSTANCE_SIGNATURE"] = "private"
        prior = self.work / "saves"
        prior.mkdir()
        (prior / "previous").write_text("preserve")
        (self.work / powder.GAME).write_bytes(b"prior")
        def run(command):
            self.close.touch()
            Path(command[command.index("--output") + 1]).write_bytes(b"unfinished")
            return handle
        with patch.object(powder, "ROOT", self.work), patch.object(powder, "RUNTIME", self.runtime), \
                patch.object(subprocess, "Popen") as spawn, patch.object(powder, "play") as play:
            handle = spawn.return_value
            handle.__enter__.return_value.poll.return_value = None
            spawn.side_effect = run
            before = set(self.work.iterdir())
            self.assertEqual(game.powder(self.runtime, self.compositor, "auto"), 0)
            handle.__enter__.return_value.kill.assert_called_once()
            self.assertEqual(set(self.work.iterdir()) - before, {self.work / ".play.lock"})
            self.assertEqual((prior / "previous").read_text(), "preserve")
            self.assertEqual((self.work / powder.GAME).read_bytes(), b"prior")
            play.assert_not_called()

    def test_powder_only_reveals_the_confirmed_game_and_requests_a_normal_window_close(self):
        task = game.PowderWindow(self.runtime, self.compositor)
        process = Mock(pid=43)
        process.poll.side_effect = [None, 0]
        window = dict(address="0x123", pid=43, title="The Powder Toy")
        commands = []
        def request(command):
            commands.append(command)
            if "fullscreen" in command:
                self.close.touch()
            else:
                self.assertEqual(self.status.read_text(), "running")
        with patch.object(windows, "_request", side_effect=request):
            task.present(process, window)
            with self.assertRaises(RuntimeError):
                task.present(process, dict(window, address='0x123" or true'))
        self.assertEqual(self.status.read_text(), "closing")
        self.assertFalse(self.close.exists())
        self.assertEqual(len(commands), 2)
        self.assertIn("fullscreen", commands[0])
        self.assertIn("w.pid == 43", commands[1])
        self.assertIn("window.close()", commands[1])
        process.terminate.assert_not_called()

    def test_shutdown_requires_managed_live_client_at_both_checks(self):
        client = game.Client(self.root, "123")
        with patch.object(client, "is_alive", return_value=True), patch.object(steam, "environment", return_value={}), \
                patch.object(steam_sync, "control_ready", side_effect=[False, True, False, True, True]), \
                patch.object(subprocess, "run", return_value=Mock(returncode=0)) as invoke:
            self.assertFalse(client.shutdown(self.runtime))
            self.assertFalse(client.shutdown(self.runtime))
            invoke.assert_not_called()
            self.assertTrue(client.shutdown(self.runtime))
            self.assertEqual(invoke.call_args.args[0], [str(self.root / steam.UPDATER), "-shutdown"])

    def test_auto_kgsl_compositor_crash_falls_back_once_to_software(self):
        os.environ.update({
            "OMDROID_GPU": "kgsl",
            "OMDROID_GPU_SOURCE": "auto",
            "VK_ICD_FILENAMES": "/opt/omarchy-android/mesa/freedreno_icd.json",
            "FD_KGSL_ENABLE_DMABUF": "1",
            "HYPRLAND_ANDROID_DMABUF": "1",
        })
        crashed = Mock()
        crashed.poll.return_value = 1
        healthy = Mock()
        healthy.poll.return_value = None
        with patch.object(subprocess, "Popen", side_effect=[crashed, healthy]) as spawn, \
                patch.object(game, "nested_display", side_effect=[False, True]):
            compositor, ready = game._start_compositor(self.runtime, "wayland-0", 1280, 720, 60)
        self.assertTrue(ready)
        self.assertIs(compositor, healthy)
        self.assertEqual(spawn.call_count, 2)
        self.assertEqual(os.environ["OMDROID_GPU"], "software")
        self.assertEqual(os.environ["GALLIUM_DRIVER"], "llvmpipe")
        self.assertEqual(os.environ["PROTON_USE_WINED3D"], "1")
        self.assertNotIn("VK_ICD_FILENAMES", os.environ)
        self.assertNotIn("FD_KGSL_ENABLE_DMABUF", os.environ)
        self.assertNotIn("HYPRLAND_ANDROID_DMABUF", os.environ)

    def test_explicit_kgsl_setting_never_falls_back_to_software(self):
        os.environ.update({"OMDROID_GPU": "kgsl", "OMDROID_GPU_SOURCE": "setting"})
        crashed = Mock()
        crashed.poll.return_value = 1
        with patch.object(subprocess, "Popen", return_value=crashed) as spawn, \
                patch.object(game, "nested_display", return_value=False):
            compositor, ready = game._start_compositor(self.runtime, "wayland-0", 1280, 720, 60)
        self.assertFalse(ready)
        self.assertIs(compositor, crashed)
        self.assertEqual(spawn.call_count, 1)
        self.assertEqual(os.environ["OMDROID_GPU"], "kgsl")


if __name__ == "__main__":
    unittest.main(verbosity=2)
