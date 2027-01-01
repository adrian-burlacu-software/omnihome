#!/usr/bin/env python3
"""End-to-end offline guest snapshot tests with two synthetic Steam profiles."""
import fcntl
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_steam_merged import GUEST, entry, legacy
import steam_sync as sync


class ShelfTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        env = patch.dict(os.environ, HOME=str(self.work))
        env.start()
        self.addCleanup(env.stop)
        oldmask = os.umask(0o077)
        self.addCleanup(os.umask, oldmask)
        self.root = sync.steam_arm64.destination()
        self.runtime = self.work / "runtime"
        self.runtime.mkdir()
        executable = self.root / sync.steam_arm64.UPDATER
        executable.parent.mkdir(parents=True)
        executable.touch(mode=0o700)
        (self.root / sync.steam_arm64.MARKER).touch()
        (self.root / "config").mkdir()
        self.users = self.root / "config/loginusers.vdf"
        self.account(23)
        for user in [23, 24]:
            cache = self.root / f"userdata/{user}/config/librarycache"
            cache.mkdir(parents=True)
            (cache / f"{user + 10}.json").write_text("never export this")
        (self.root / "appcache").mkdir()
        (self.root / "appcache/appinfo.vdf").write_bytes(
            legacy((33, entry(33, "First game")), (34, entry(34, "Second game"))))
        self.apps = self.root / "steamapps"
        self.apps.mkdir()
        self.manifest = self.apps / "appmanifest_60.acf"
        self.marker = self.runtime / "refresh-steam-shelf"
        self.names = self.runtime / "steam-titles.json"

    def account(self, active):
        self.users.write_text('"users" { ' + ' '.join(
            f'"{sync.STEAM_BASE + user}" {{ "MostRecent" "{int(user == active)}" '
            f'"AccountName" "not-published" "PersonaName" "Player {user}" }}'
            for user in (23, 24)) + ' }')

    def refresh(self, full=False):
        if full:
            (self.runtime / "refresh-steam-titles").touch()
        self.marker.touch()
        sync.run(self.runtime)
        self.assertFalse(self.marker.exists())
        path = self.runtime / "steam-shelf.json"
        self.assertEqual(path.stat().st_mode & 0o777, 0o600)
        return json.loads(path.read_text())

    def test_account_scope_and_minimal_exports(self):
        first = self.refresh()
        self.assertEqual(first["profile"], "Player 23")
        names = json.loads(self.names.read_text())
        self.assertEqual(names, dict(revision=first["revision"], games={"33": "First game"}))
        for forbidden in ("not-published", "never export", str(sync.STEAM_BASE + 23), "Player 24"):
            self.assertNotIn(forbidden, json.dumps([names, first]))
        self.assertEqual(self.refresh()["revision"], first["revision"])
        self.assertNotEqual(self.refresh(True)["revision"], first["revision"])
        self.account(24)
        second = self.refresh()
        self.assertNotEqual(first["revision"], second["revision"])
        self.assertEqual(json.loads(self.names.read_text())["games"], {"34": "Second game"})
        self.account(None)
        self.assertIsNone(self.refresh()["profile"])
        self.assertFalse(self.names.exists())

    def test_concurrent_switch_discards_previously_valid_titles(self):
        self.refresh()
        with patch.object(sync.steam_merged, "library", side_effect=lambda *a: self.account(24) or {}):
            self.assertIsNone(self.refresh(True)["revision"])
        self.assertFalse(self.names.exists())
        self.assertEqual(self.refresh()["profile"], "Player 24")

    def test_no_login_name_fallback_or_ambiguous_account(self):
        key = sync.STEAM_BASE + 44
        self.users.write_text(f'"users" {{ "{key}" {{ "AccountName" "private" "PersonaName" "PRIVATE" }} }}')
        self.assertEqual(self.refresh()["profile"], "Steam profile")
        self.users.write_text(self.users.read_text().replace('"private"', '"private" "MostRecent" "0"'))
        self.assertIsNone(self.refresh()["profile"])
        self.users.unlink()
        self.users.symlink_to(self.work / "other")
        self.assertIsNone(self.refresh()["profile"])

    def test_download_checkpoint_and_wrapper_lock_are_independent(self):
        self.manifest.write_text('"AppState" { "appid" "60" "StateFlags" "1048576" '
                                 '"name" "Surf" "BytesDownloaded" "35" "BytesToDownload" "50" }')
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            active = self.refresh()
            self.assertTrue(active["running"])
            self.assertEqual(active["downloads"], [dict(id="60", name="Surf", phase="downloading",
                                                        done=35, total=50)])
        self.manifest.write_text('"AppState" { "appid" "60" "StateFlags" "4" "name" "Surf" }')
        after = self.refresh()
        self.assertFalse(after["running"])
        self.assertEqual(after["downloads"], [])

    def test_control_readiness_needs_the_current_client_and_its_own_live_helper(self):
        self.users.unlink()
        self.enterContext(patch.dict(os.environ, DISPLAY=":0"))
        proc = self.work / "proc"
        self.enterContext(patch.object(sync, "PROC", proc))
        lock = self.enterContext((self.root.parent / ".omdroid-client.lock").open("w"))
        fcntl.flock(lock, fcntl.LOCK_EX)
        (self.runtime / ".omdroid-steam-start").touch()
        config = self.work / ".steam"
        config.mkdir()
        os.mkfifo(config / "steam.pipe")
        (config / "steam.pid").write_text("321\n")

        def process(pid, name, parent, state):
            path = proc / str(pid) / "status"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(f"Name:\t{name}\nState:\t{state} (test)\nPid:\t{pid}\nPPid:\t{parent}\n")

        process(400, "steamwebhelper", 321, "S")
        self.assertFalse(self.refresh()["controlReady"])
        for name, state in [("other", "S"), ("steam", "Z"), ("steam", "T")]:
            process(321, name, 50, state)
            self.assertFalse(self.refresh()["controlReady"])
        process(321, "steam", 50, "t")
        for name, parent, state in [("steam", 321, "S"), ("steamwebhelper", 3210, "R"),
                                    ("steamwebhelper", 321, "Z"), ("steamwebhelper", 321, "X")]:
            process(400, name, parent, state)
            self.assertFalse(self.refresh()["controlReady"])
        process(400, "steamwebhelper", 321, "R")
        current = self.refresh()
        self.assertTrue(current["controlReady"])
        self.assertIsNone(current["profile"])
        self.assertNotIn("321", json.dumps(current))

    def test_no_poll_or_profile_lookup_without_request_or_steam(self):
        sync.run(self.runtime)
        self.assertFalse(self.names.exists())
        (self.root / sync.steam_arm64.MARKER).unlink()
        with patch.object(sync, "profile", side_effect=AssertionError):
            self.assertFalse(self.refresh()["managed"])

    def test_watcher_uses_only_the_fixed_helper_and_throttles(self):
        spec = importlib.util.spec_from_file_location('watch', GUEST.parent / 'omarchy-watch.py')
        watcher = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(watcher)
        watcher.RUNTIME = str(self.runtime)
        with patch.object(watcher, "socket_eval", return_value="ok") as dispatch:
            watcher.home_tick("test", 100, ready=False)
            dispatch.assert_not_called()
            self.marker.write_text("this must never become a command")
            for tick in [101, 102, 103, 104, 105]:
                watcher.home_tick("test", tick, ready=False)
            dispatch.assert_called_once_with('hl.exec_cmd("python3 /etc/phoshdroid/complete/steam_sync.py")', "test")
            self.marker.unlink()
            watcher.home_tick("test", 110, ready=False)
            self.assertEqual(dispatch.call_count, 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)
