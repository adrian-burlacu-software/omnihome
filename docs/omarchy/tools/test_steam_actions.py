#!/usr/bin/env python3
"""Offline Home tickets through the managed Steam launcher with a recording test updater."""
from contextlib import ExitStack
import fcntl
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_arm64 as client
import steam_proton as ge

spec = importlib.util.spec_from_file_location("home", GUEST / "home-app.py")
home = importlib.util.module_from_spec(spec)
spec.loader.exec_module(home)

ACTIONS = {
    "steam-library": "steam://open/library/view/home",
    "steam-downloads": "steam://open/downloads",
    "steam-install:311560": "steam://install/311560",
    "steam-properties:311560": "steam://gameproperties/311560",
}


class SteamActions(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.work = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.addCleanup(os.umask, os.umask(0o077))
        stack.enter_context(patch.dict(os.environ, dict(
            HOME=str(self.work), DISPLAY=":7", PYTHONDONTWRITEBYTECODE="1",
            XDG_RUNTIME_DIR=str(self.work), PATH="/usr/bin"), clear=True))
        self.root = client.destination()
        self.updater = self.root / client.UPDATER
        self.updater.parent.mkdir(parents=True)
        self.updater.write_text("""#!/usr/bin/python3
import json, os, sys
with open('requests', 'a') as file:
    print(json.dumps(sys.argv[1:]), file=file)
if os.path.exists('update'):
    os.unlink('update')
    sys.exit(42)
""")
        self.updater.chmod(0o700)
        (self.root / client.MARKER).touch()

    def dispatch(self, action):
        token = "5a" * 12
        ticket = self.work / (".home-app-" + token)
        ticket.write_text(action)
        subprocess.run(["/usr/bin/python3", str(GUEST / "home-app.py"), "--consume", token],
                       check=True, timeout=8, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE)
        self.assertFalse(ticket.exists())
        requests = self.root / "requests"
        calls = [json.loads(row) for row in requests.read_text().splitlines()]
        requests.unlink()
        return calls

    def test_cold_library_install_and_downloads_retain_uri_after_update(self):
        for action, uri in ACTIONS.items():
            with self.subTest(action):
                (self.root / "update").touch()
                self.assertEqual(self.dispatch(action), [["-cef-disable-gpu", uri]] * 2)
                self.assertFalse((self.root / "steamapps").exists())

    def test_running_client_receives_action_without_big_picture(self):
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            pipe = self.work / ".steam/steam.pipe"
            pipe.parent.mkdir()
            os.mkfifo(pipe)
            for action, uri in ACTIONS.items():
                with self.subTest(action):
                    self.assertEqual(self.dispatch(action), [["-cef-disable-gpu", uri]])

    def test_duplicate_tap_while_starting_never_opens_a_second_updater(self):
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock, patch.object(client, "launch") as launch:
            fcntl.flock(lock, fcntl.LOCK_EX)
            pipe = self.work / ".steam/steam.pipe"
            for action in ACTIONS:
                with self.assertRaisesRegex(RuntimeError, "starting"):
                    client.run(self.root, action=action)
                pipe.touch()
            launch.assert_not_called()

    def test_unmanaged_client_keeps_visible_setup_and_never_replaces_another_install(self):
        (self.root / client.MARKER).unlink()
        with patch.object(os, "execv", side_effect=SystemExit) as execute, patch.object(client, "download") as download:
            for action in ACTIONS:
                with self.assertRaises(SystemExit):
                    home.launch(action, False)
                execute.assert_called_with("/usr/bin/foot", [
                    "/usr/bin/foot", "--title=Steam Client", "/usr/bin/python3", client.__file__, "--library", action])
                with self.assertRaisesRegex(ValueError, "left untouched"):
                    client.run(self.root, action=action)
            download.assert_not_called()

    def test_rejects_invalid_and_window_requests_before_setup(self):
        valid = ("1", "4294967295")
        for appid in valid:
            self.assertEqual(client.library_uri("steam-install:" + appid), "steam://install/" + appid)
            self.assertEqual(client.library_uri("steam-properties:" + appid), "steam://gameproperties/" + appid)
        bad_ids = ("", "0", "01", "4294967296", "10000000000", "１２", "-1", "1\n", "1;id", "1/2", "../1")
        invalid = [prefix + value for prefix in client.GAME_ACTIONS for value in bad_ids]
        invalid.extend(("steam-downloads:1", "steam-library\n", "steam://install/1", "steam://open/downloads",
                        "steam-setup-ge:1", "steam-setup-ge --force", "steam://gameproperties/1"))
        with patch.object(os, "execv") as execute, patch.object(client, "bootstrap") as bootstrap:
            for key in invalid:
                with self.assertRaises(ValueError):
                    home.launch(key, False)
                with self.assertRaises(ValueError):
                    client.run(self.root, action=key)
            for key in ACTIONS:
                with self.assertRaises(ValueError):
                    home.launch(key, True)
                with self.assertRaises(ValueError):
                    client.run(self.root, "311560", direct=True, action=key)
            execute.assert_not_called()
            bootstrap.assert_not_called()

    def test_setup_uses_only_the_fixed_managed_installer_and_never_starts_steam(self):
        with patch.object(ge, "install") as install, patch.object(ge, "_notify") as notify, \
                patch.object(client, "bootstrap") as bootstrap, patch.object(os, "execv") as execute:
            with self.assertRaises(ValueError):
                home.launch("steam-setup-ge", True)
            with self.assertRaises(ValueError):
                client.library_uri("steam-setup-ge")
            install.assert_not_called()
            self.assertEqual(home.launch("steam-setup-ge", False), 0)
            (self.root / client.MARKER).unlink()
            self.assertEqual(home.launch("steam-setup-ge", False), 1)
            self.assertIn("failed", notify.call_args.args[0])
            install.assert_called_once_with(self.root, self.work)
            execute.assert_not_called()
            bootstrap.assert_not_called()

    def test_desktop_switch_address_belongs_only_to_the_client_holding_the_lock(self):
        marker = self.work / ".omdroid-steam-instance"
        (self.work / ".steam").mkdir()
        os.mkfifo(self.work / ".steam/steam.pipe")
        instances = []
        def launch(root, appid, **options):
            self.assertEqual(root, self.root)
            current = marker.read_text()
            self.assertRegex(current, r"^[0-9a-f]{32}$")
            if options.get("reopen"):
                self.assertEqual(current, instances[-1])
                return
            instances.append(current)
            client.run(self.root)
            self.assertEqual(current, marker.read_text())
            raise RuntimeError("Simulated Steam exit")
        with patch.object(client, "launch", side_effect=launch):
            for _ in range(2):
                with self.assertRaisesRegex(RuntimeError, "Simulated Steam exit"):
                    client.run(self.root)
                self.assertFalse(marker.exists())
        self.assertNotEqual(*instances)

    def test_only_a_new_client_clears_the_tool_restart_notice(self):
        notice = self.work / client.GE_RESTART
        notice.touch()
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            pipe = self.work / ".steam/steam.pipe"
            pipe.parent.mkdir()
            os.mkfifo(pipe)
            self.dispatch("steam-properties:311560")
            self.assertTrue(notice.exists())
            self.assertFalse((self.work / ".omdroid-steam-start").exists())
        self.dispatch("steam-library")
        self.assertEqual((self.work / ".omdroid-steam-start").read_bytes(), b"")
        self.assertFalse((self.work / ".omdroid-steam-instance").exists())
        self.assertFalse(notice.exists())

    def test_failure_without_terminal_gives_fixed_recovery_message(self):
        with patch.object(sys.stdin, "isatty", return_value=False), patch.object(client, "run") as run, \
                patch.object(subprocess, "run") as notify:
            run.side_effect = RuntimeError("private path")
            self.assertEqual(client.main(["--library", "steam-downloads"]), 1)
            args = notify.call_args.args[0]
            self.assertEqual(args[0], "/usr/bin/notify-send")
            self.assertIn("Open Steam Client", args[-1])
            self.assertNotIn("private path", args[-1])


if __name__ == "__main__":
    unittest.main(verbosity=2)
