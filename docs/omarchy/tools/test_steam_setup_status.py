#!/usr/bin/env python3
"""Synthetic Steam content logs only. No client, account or network required."""
import fcntl
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_setup_status as status
import steam_sync as sync


START = "[2026-12-29 19:15:01] Client version: 1797911173\r\n"
RESTART = "[2026-12-29 19:20:30] Client version: 1797911173\r\n"
REQUEST = ("[2026-12-29 19:16:11] AppID {game} state changed : Update Required,Update Queued,\r\n"
           "[2026-12-29 19:16:12] AppID {game} state changed : Update Required,Update Queued,Update Running,\r\n"
           "[2026-12-29 19:16:12] WARNING: BStartUpdateDepotsJob: {game} missing required app {tool}"
           " - trying to install now but may be too late.\r\n")
GAME = "311560"
EVENT = REQUEST.format(game=GAME, tool="1493710")
SECOND = ("[2026-12-29 19:16:12] WARNING: BStartUpdateDepotsJob: 311560 missing required app 4183110"
          " - trying to install now but may be too late.\r\n")
STALL = dict(id=GAME, phase="stalled", tool="standard")


class SetupStatus(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        env = patch.dict(os.environ, HOME=temp.name)
        env.start()
        self.addCleanup(env.stop)
        self.addCleanup(os.umask, os.umask(0o077))
        self.runtime = self.home / "runtime"
        self.runtime.mkdir()
        self.root = sync.steam_arm64.destination()
        self.log = self.root / "logs/content_log.txt"
        self.log.parent.mkdir(parents=True)
        self.apps = self.root / "steamapps"
        self.apps.mkdir()
        self.cache = self.root / "userdata/23/config/librarycache"
        self.cache.mkdir(parents=True)
        (self.cache / f"{GAME}.json").write_text("private data")
        self.record(START + EVENT)

    def record(self, text, idle=300):
        self.log.write_bytes(text.encode())
        stamp = time.time() - idle
        os.utime(self.log, (stamp, stamp))

    def scan(self, running=True, account="23"):
        return status.scan(self.root, self.runtime, running, account)

    def test_fold_sequence_uses_log_mtime_and_only_fixed_labels(self):
        logs = (START + EVENT + SECOND
                + "[2026-12-29 19:16:13] Duplicate folder: /private/path\r\n"
                + "[2026-12-29 19:16:13] AppID 1493710 scheduler update\r\n")
        for idle, phase in [(0, "preparing"), (89, "preparing"), (90, "stalled"), (300, "stalled")]:
            self.record(logs, idle)
            self.assertEqual(self.scan(), ([dict(STALL, phase=phase)], []))
        self.assertEqual(self.scan(False), ([], [GAME]))
        self.record(logs.replace("1493710", "4427310"))
        self.assertEqual(self.scan(), ([dict(STALL, tool="arm64")], []))

    def test_no_guessing_from_queue_warning_or_other_apps_alone(self):
        lines = EVENT.splitlines(keepends=True)
        for text in [EVENT, START, START + lines[-1], START + lines[0],
                     START + lines[0] + lines[-1].replace(GAME, "6"),
                     START + EVENT.replace("WARNING:", "ERROR:"),
                     START + EVENT + "[2026-12-29 19:16:13] Client version: ???\n",
                     START + EVENT + "[broken] Client version: 1797911173\n",
                     START + EVENT + "[2026-13-42 19:16:13] Client version: 1797911173\n"]:
            self.record(text)
            self.assertEqual(self.scan(), ([], []))

    def test_components_and_noncanonical_ids_are_never_games(self):
        for game in ["", "0", "01", "-1", "１２", "42;id", "4294967296", "1493710", "4427310", "4183110", "228980"]:
            self.record(START + REQUEST.format(game=game, tool="1493710"))
            self.assertEqual(self.scan(), ([], []))
        self.record(START + EVENT + REQUEST.format(game="7", tool=GAME))
        self.assertEqual(self.scan(), ([dict(STALL, id="7", tool="other")], []))
        self.record(START + REQUEST.format(game="4294967295", tool="4427310"))
        self.assertEqual(self.scan(), ([dict(STALL, id="4294967295", tool="arm64")], []))

    def test_suppress_superseded_canceled_or_failed_setup(self):
        for event in ["state changed : Update Required,Update Paused,", "state changed : Fully Installed,",
                      "update canceled : Install", "update failed", "uninstalled", "update changed : Downloading"]:
            self.record(START + EVENT + f"[2026-12-29 19:17:00] AppID {GAME} {event}\n")
            self.assertEqual(self.scan(), ([], []))
        for event in ["Error: missing permissions", "Cancelled", "Aborted"]:
            self.record(START + EVENT + f"[2026-12-29 19:17:00] {event}\n")
            self.assertEqual(self.scan(), ([], []))

    def test_manifest_in_any_library_wins_even_if_incomplete(self):
        folder = self.home / "second library"
        (folder / "steamapps").mkdir(parents=True)
        (self.apps / "libraryfolders.vdf").write_text(f'"libraryfolders" {{ "1" {{ "path" "{folder}" }} }}')
        manifest = folder / f"steamapps/appmanifest_{GAME}.acf"
        for flags in ("4", "1538", "1049858", ""):
            manifest.write_text(f'"AppState" {{ "appid" "{GAME}" "StateFlags" "{flags}" "name" "Title" }}')
            self.assertEqual(self.scan(), ([], []))
            self.assertEqual(self.scan(False), ([], []))

    def test_older_launch_is_profile_scoped_history_only(self):
        self.assertEqual(self.scan(False), ([], [GAME]))
        self.assertEqual(self.scan(False, None), ([], []))
        self.assertEqual(self.scan(False, "24"), ([], []))
        (self.runtime / "omarchy-ready").touch()
        self.assertEqual(self.scan(), ([], [GAME]))
        (self.runtime / "omarchy-ready").unlink()
        self.record(START + EVENT + RESTART, idle=0)
        self.assertEqual(self.scan(), ([], [GAME]))
        self.record(START + EVENT + RESTART + RESTART)
        self.assertEqual(self.scan(), ([], []))
        self.record(START + EVENT + RESTART + EVENT)
        self.assertEqual(self.scan(), ([STALL], []))
        self.record(START + EVENT + RESTART + f"[2026-12-29 19:22:00] AppID {GAME} update failed\n")
        self.assertEqual(self.scan(), ([], []))
        self.record(START + EVENT.replace("1493710", "4427310"))
        self.assertEqual(self.scan(False), ([], []))

    def test_client_reopened_in_same_desktop_before_first_new_log_entry(self):
        marker = self.runtime / ".omdroid-steam-start"
        marker.touch()
        self.assertEqual(self.scan(), ([], [GAME]))
        stamp = self.log.stat().st_mtime - 1
        os.utime(marker, (stamp, stamp))
        self.assertEqual(self.scan(), ([STALL], []))
        marker.unlink()
        self.assertEqual(self.scan(), ([STALL], []))

    def test_expire_stale_events_even_if_a_later_write_updated_mtime(self):
        for idle in [-60, status.EXPIRE + 1]:
            self.record(START + EVENT, idle)
            self.assertEqual(self.scan(), ([], []))
        self.record(START + EVENT, status.HISTORY + 5)
        self.assertEqual(self.scan(False), ([], []))
        self.record(START + EVENT + "[2026-12-29 20:00:00] Scheduler update\n", idle=0)
        self.assertEqual(self.scan(), ([], []))
        self.record(START + EVENT + RESTART.replace("12-29", "12-31"), idle=0)
        self.assertEqual(self.scan(), ([], []))

    def test_skip_untrusted_or_unavailable_input(self):
        external = self.home / "external"
        self.log.rename(external)
        self.assertEqual(self.scan(), ([], []))
        self.log.symlink_to(external)
        self.assertEqual(self.scan(), ([], []))
        self.log.unlink()
        os.mkfifo(self.log)
        self.assertEqual(self.scan(), ([], []))
        self.log.unlink()
        external.rename(self.log)
        self.log.parent.rename(self.home / "logs")
        self.log.parent.symlink_to(self.home / "logs")
        self.assertEqual(self.scan(), ([], []))

    def test_bounded_tail_needs_complete_launch_boundary_and_limits_rows(self):
        self.record(START + "x" * status.MAX_LOG + "\n" + EVENT)
        self.assertEqual(self.scan(), ([], []))
        self.record("x" * status.MAX_LOG + "\n" + START +
                    "".join(REQUEST.format(game=i, tool=1493710) for i in range(1, 101)))
        rows, previous = self.scan()
        self.assertEqual(len(rows), status.MAX_ROWS)
        self.assertEqual(previous, [])

    def test_live_wrapper_lock_required_for_publication_and_acf_is_authoritative(self):
        updater = self.root / sync.steam_arm64.UPDATER
        updater.parent.mkdir()
        updater.touch(mode=0o700)
        (self.root / sync.steam_arm64.MARKER).touch()
        (self.root / "config").mkdir()
        (self.root / "config/loginusers.vdf").write_text(
            f'"users" {{ "{sync.STEAM_BASE + 23}" {{ "MostRecent" "1" }} }}')

        def refresh():
            (self.runtime / "refresh-steam-shelf").touch()
            sync.run(self.runtime)
            raw = (self.runtime / "steam-shelf.json").read_text()
            for value in ("private data", "1797911173", "1493710", "WARNING", str(sync.STEAM_BASE + 23)):
                self.assertNotIn(value, raw)
            return json.loads(raw)

        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            client = refresh()
            self.assertEqual(client["ge"], "missing")
            self.assertEqual(client["setup"], [STALL])
            self.assertEqual(client["downloads"], [])
            self.assertEqual(client["previous"], [])
            (self.apps / f"appmanifest_{GAME}.acf").write_text(
                f'"AppState" {{ "appid" "{GAME}" "name" "Game" "StateFlags" "1538" }}')
            paused = refresh()
            self.assertEqual(paused["setup"], [])
            self.assertEqual(paused["downloads"][0]["phase"], "paused")
            (self.apps / f"appmanifest_{GAME}.acf").unlink()
        closed = refresh()
        self.assertEqual(closed["setup"], [])
        self.assertEqual(closed["previous"], [GAME])
        (self.root / sync.steam_arm64.MARKER).unlink()
        self.assertEqual(refresh()["previous"], [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
