"""Native Home commands exercised against an offline recording Steam executable."""
import fcntl
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_control as control


class SteamControlTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(os.umask, os.umask(0o077))
        self.run = Path(tmp.name)
        self.enterContext(patch.dict(os.environ, HOME=tmp.name, DISPLAY=":0", XDG_RUNTIME_DIR=tmp.name))
        self.root = control.client.destination()
        updater = self.root / control.client.UPDATER
        updater.parent.mkdir(parents=True)
        updater.write_text("""#!/usr/bin/python3
import json, sys
with open("commands", "a") as out:
    print(json.dumps(sys.argv[1:]), file=out)
""")
        updater.chmod(0o700)
        (self.root / control.client.MARKER).touch()
        self.stamp = self.run / ".omdroid-steam-start"
        self.stamp.touch()
        self.log = self.root / "commands"
        self.lock = self.enterContext((self.root.parent / ".omdroid-client.lock").open("w"))
        fcntl.flock(self.lock, fcntl.LOCK_EX)
        self.pipe = self.run / ".steam/steam.pipe"
        self.pipe.parent.mkdir()
        os.mkfifo(self.pipe)
        self.proc = self.run / "proc"
        self.enterContext(patch.object(control.sync, "PROC", self.proc))
        self.process(12345, "steam", 22)
        self.process(23456, "steamwebhelper", 12345)
        self.pid = self.pipe.with_name("steam.pid")
        self.pid.write_text("12345\n")
        self.request = self.run / "steam-control"
        self.receipt = self.run / "steam-control-result"
        self.tag = "fa" * 16
        self.revision = "6b" * 16
        self.install = "install:292030:" + self.revision
        self.users = self.root / "config/loginusers.vdf"
        self.users.parent.mkdir()
        self.users.write_text('"users" {"76561197960265751" {"MostRecent" "1"}}')
        (self.run / ".steam-scan").write_text('"scan" {"user" "23" "revision" "' + self.revision + '"}')
        control.sync.write(self.run / "steam-titles.json", dict(revision=self.revision, games={"292030": "Demo"}))

    def process(self, pid, name, parent, state="S"):
        path = self.proc / str(pid) / "status"
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_text(f"Name:\t{name}\nState:\t{state} (test)\nPid:\t{pid}\nPPid:\t{parent}\n")

    def send(self, action, sent=False, when=None):
        self.receipt.unlink(missing_ok=True)
        self.request.write_text(self.tag + " " + action)
        if when:
            os.utime(self.request, (when, when))
        control.run(self.run)
        self.assertFalse(self.request.exists())
        self.assertEqual(json.loads(self.receipt.read_text()), dict(tag=self.tag, sent=sent))

    def test_cold_start_requires_fifo_and_live_client_before_showing_or_forwarding_controls(self):
        def ready():
            control.sync.update(self.run, False)
            return json.loads((self.run / "steam-shelf.json").read_text())["controlReady"]

        self.pipe.unlink()
        self.assertFalse(ready())
        os.mkfifo(self.pipe)
        helper = self.proc / "23456/status"
        helper.unlink()
        # The updater alone has both a fresh FIFO and a PID file.
        self.assertFalse(ready())
        self.send(self.install)
        self.process(23456, "steamwebhelper", 12345, "t")
        self.assertTrue(ready())
        # A helper exit between Android's scan and confirmation blocks delivery.
        helper.unlink()
        self.send(self.install)
        self.process(23456, "steamwebhelper", 12345)
        with patch.dict(os.environ, DISPLAY=""):
            self.assertFalse(ready())
        self.stamp.unlink()
        self.assertFalse(ready())
        self.stamp.symlink_to(self.users)
        self.assertFalse(ready())
        self.send(self.install)
        self.stamp.unlink()
        self.stamp.touch()
        self.pid.touch()
        self.pipe.unlink()
        os.mkfifo(self.pipe)
        self.assertTrue(ready())
        fcntl.flock(self.lock, fcntl.LOCK_UN)
        self.assertFalse(ready())
        self.send(self.install)
        self.assertFalse(self.log.exists())

    def test_reused_fifo_needs_current_process_record_for_both_scan_and_forward(self):
        pid = self.pid
        pid.unlink()
        start = self.stamp.stat().st_mtime_ns
        stale = start - 1_000_000_000
        os.utime(self.pipe, ns=(stale, stale))

        def rejected():
            self.assertFalse(control.sync.control_ready(self.run, self.root))
            self.send("pause")
            self.assertFalse(self.log.exists())

        rejected()
        pid.symlink_to(self.users)
        rejected()
        pid.unlink()
        pid.touch()
        rejected()
        for invalid in [b"1" * 12, b"12345\n\n", b"12345\x00", b"../12345", b"012345"]:
            pid.write_bytes(invalid)
            rejected()
        pid.unlink()
        os.mkfifo(pid)
        rejected()
        pid.unlink()
        pid.write_text("12345\n")
        os.utime(pid, ns=(stale, stale))
        rejected()
        future = time.time_ns() + 60_000_000_000
        os.utime(pid, ns=(future, future))
        rejected()
        os.utime(pid, ns=(start, start))
        control.sync.update(self.run, False)
        self.assertTrue(json.loads((self.run / "steam-shelf.json").read_text())["controlReady"])
        self.send("resume", True)
        self.assertEqual(json.loads(self.log.read_text()), ["+app_download_enable", "1"])
        self.assertEqual(self.pipe.lstat().st_mtime_ns, stale)

    def test_restart_needs_a_live_helper_of_the_new_process(self):
        self.pid.write_text("54321")
        self.process(54321, "steam", 22)
        self.send("pause")  # Only the old helper is still present.
        self.process(34567, "steamwebhelper", 54321)
        self.send("pause", True)
        self.assertEqual(json.loads(self.log.read_text()), ["+app_download_enable", "0"])

    def test_setup_started_during_review_does_not_install_again(self):
        (self.root / "logs").mkdir()
        (self.root / "logs/content_log.txt").write_text(
            "[2026-12-30 05:01:01] Client version: 123\n"
            "[2026-12-30 05:01:02] AppID 292030 state changed : Update Required,Update Queued,\n"
            "[2026-12-30 05:01:03] WARNING: BStartUpdateDepotsJob: 292030 missing required app "
            "1493710 - trying to install now but may be too late.\n")
        self.send(self.install)
        self.assertFalse(self.log.exists())

    def test_only_fixed_arguments_forwarded_once(self):
        for action in ["pause", "resume", self.install]:
            self.send(action, True)
            control.run(self.run)
        self.assertEqual([json.loads(s) for s in self.log.read_text().splitlines()],
                         [["+app_download_enable", "0"], ["+app_download_enable", "1"], ["+app_install", "292030"]])
        self.assertFalse((self.root / "steamapps").exists())

    def test_exit_requires_the_same_desktop_instance_and_an_observed_shutdown(self):
        instance = self.run / ".omdroid-steam-instance"
        action = "exit:" + self.revision
        instance.write_text(self.revision)
        with patch.object(control.steam_windows, "_clients", return_value={}), patch.object(control.time, "sleep"):
            self.send("exit")
            self.send("exit:" + self.tag)
            self.send(action + ";id")
            self.send(action, when=time.time() - 14)
            with control.client.display_lock(self.root, exclusive=True):
                self.send(action)
            self.assertFalse(self.log.exists())
            self.send(action)  # Updater accepted the command, Steam still owns its lock.
            with patch.object(control.time, "sleep", side_effect=lambda _: fcntl.flock(self.lock, fcntl.LOCK_UN)):
                self.send(action, True)
            self.send(action)  # Cannot restart a closed client.
            self.assertEqual([json.loads(line) for line in self.log.read_text().splitlines()],
                             [["-shutdown"], ["-shutdown"]])

    def test_check_untagged_native_windows_for_game_ids_and_ignore_unrelated_browser_titles(self):
        (self.run / ".omdroid-steam-instance").write_text(self.revision)
        action = "exit:" + self.revision
        row = {"class": "Transistor", "pid": 51, "title": "Transistor"}
        with patch.object(control.steam_windows, "_clients", return_value={1: row}):
            for data in (b"SteamAppId=237930\0", b"Z=1\0SteamGameId=123\0", b"X" * 131073):
                with patch("builtins.open", return_value=io.BytesIO(data)):
                    self.assertFalse(control.idle_desktop(action, self.run, self.root))
            with patch("builtins.open", side_effect=PermissionError):
                self.assertFalse(control.idle_desktop(action, self.run, self.root))
            row.update({"class": "chromium", "title": "My Login Page"})
            with patch("builtins.open", return_value=io.BytesIO(b"SteamAppId=0\0")):
                self.assertTrue(control.idle_desktop(action, self.run, self.root))

    def test_no_exit_over_a_game_prompt_or_new_transfer(self):
        instance = self.run / ".omdroid-steam-instance"
        instance.write_text(self.revision)
        action = "exit:" + self.revision
        with patch.object(control.steam_windows, "_clients") as windows:
            for snapshot in (None, {1: {"class": "steam_app_21", "title": "Playing"}},
                             {1: {"class": "steam", "title": "Steam Cloud"}},
                             {1: {"class": "wine", "title": "Quest", "tags": ["game"]}}):
                windows.return_value = snapshot
                self.send(action)
            windows.return_value = {}
            with patch.object(control.steam_library, "downloads", side_effect=[[], [{"phase": "downloading"}]]):
                self.send(action)
            with patch.object(control.steam_setup_status, "scan", return_value=([{"id": "55"}], [])):
                self.send(action)
            with patch.object(control.steam_library, "_manifests",
                              return_value=[(self.root, "44", "Playing", {"stateflags": "260"})]):
                self.send(action)
            self.assertFalse(self.log.exists())

    def test_malformed_and_stale_requests_and_links(self):
        for action in ["", "pause:292030", "resume\n", "+app_install 1", self.install + ";id",
                       "install:0:" + self.revision, "install:０:" + self.revision, "install:01:" + self.revision]:
            self.send(action)
        when = time.time()
        os.utime(self.stamp, (when - 100, when - 100))
        self.send("pause", when=when - 14)
        self.send("resume", when=when + 90)
        self.send(self.install, when=when - 200)
        self.request.symlink_to(self.users)
        control.run(self.run)
        self.assertFalse(self.request.is_symlink())
        self.assertTrue(self.users.is_file())
        self.assertFalse(self.log.exists())

    def test_profile_change_unknown_title_and_install_in_progress(self):
        self.send(self.install.replace("292030", "292031"))
        self.send(self.install.replace(self.revision, "7" * 32))
        (self.root / "steamapps").mkdir()
        manifest = self.root / "steamapps/appmanifest_292030.acf"
        manifest.touch()
        self.send(self.install)
        manifest.unlink()
        self.users.write_text('"users" {"76561197960265752" {"MostRecent" "1"}}')
        self.send(self.install)
        self.assertFalse(self.log.exists())

    def test_missing_pipe_unmanaged_and_closed_clients_never_bootstrap(self):
        self.pipe.unlink()
        self.pipe.touch()
        self.send("pause")
        self.pipe.unlink()
        os.mkfifo(self.pipe)
        marker = self.root / control.client.MARKER
        marker.unlink()
        self.send("resume")
        marker.touch()
        fcntl.flock(self.lock, fcntl.LOCK_UN)
        self.send(self.install)
        self.assertFalse(self.log.exists())

    def test_no_retry_on_updater_restart_timeout_or_concurrent_worker(self):
        with patch.object(subprocess, "run") as child:
            child.return_value.returncode = 42
            self.send("resume")
            child.side_effect = subprocess.TimeoutExpired("steam", 8)
            self.send(self.install)
            self.assertEqual(child.call_count, 2)
            self.assertEqual(child.call_args.kwargs["timeout"], 8)
        with (self.run / ".steam-control.lock").open("w") as fd:
            fcntl.flock(fd, fcntl.LOCK_EX)
            self.request.write_text(self.tag + " pause")
            control.run(self.run)
            self.assertTrue(self.request.is_file())
            self.assertFalse(self.log.exists())

    def test_watcher_executes_only_the_fixed_helper(self):
        spec = importlib.util.spec_from_file_location("watch", GUEST.parent / "omarchy-watch.py")
        watch = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(watch)
        watch.RUNTIME = str(self.run)
        self.request.write_text("untrusted data")
        with patch.object(watch, "socket_eval") as call:
            watch.home_tick("test", 100, ready=False)
            watch.home_tick("test", 101, ready=False)
            call.assert_called_once_with('hl.exec_cmd("python3 /etc/phoshdroid/complete/steam_control.py")', "test")


if __name__ == "__main__":
    unittest.main(verbosity=2)
