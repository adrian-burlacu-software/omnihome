#!/usr/bin/env python3
"""Exercise Steam transfer telemetry in disposable guest directories."""
import fcntl
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_activity as activity
import steam_library
import steam_sync as sync

GAME = "292030"
START = 1_798_000_000
CHECKPOINT = dict(id=GAME, name="Demo game", phase="downloading",
                  done=846_000_000, total=65_360_000_000)


class ActivityTests(unittest.TestCase):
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
        self.baseline = self.runtime / ".steam-growth"
        self.root = sync.steam_arm64.destination()
        self.apps = self.root / "steamapps"
        self.folder = self.apps / "downloading" / GAME / "content" / "packed"
        self.folder.mkdir(parents=True)
        self.texture = self.folder / "private-texture.bin"
        self.client = self.root / sync.steam_arm64.UPDATER
        self.client.parent.mkdir()
        self.client.touch(mode=0o700)
        (self.root / sync.steam_arm64.MARKER).touch()
        self.lock = (self.root.parent / ".omdroid-client.lock").open("w")
        self.addCleanup(self.lock.close)
        fcntl.flock(self.lock, fcntl.LOCK_EX)
        self.manifest()
        self.grow(0)

    def manifest(self, flags=steam_library.DOWNLOADING, appid=GAME):
        path = self.apps / f"appmanifest_{appid}.acf"
        path.write_text(f'"AppState" {{ "appid" "{appid}" "StateFlags" "{flags}" "name" "Demo game" '
                        '"BytesDownloaded" "846000000" "BytesToDownload" "65360000000" }')
        return path

    def grow(self, offset, path=None):
        path = path or self.texture
        with path.open("ab") as out:
            out.write(os.urandom(64 * 1024))
            out.flush()
            os.fsync(out.fileno())
        os.utime(path, (START + offset,) * 2)

    def refresh(self, offset):
        (self.runtime / "refresh-steam-shelf").touch()
        with patch.object(activity.time, "time_ns", return_value=(START + offset) * activity.SECOND):
            sync.run(self.runtime)
        raw = (self.runtime / "steam-shelf.json").read_text()
        self.assertNotIn("private-texture", raw)
        self.assertNotIn(str(self.home), raw)
        self.snapshot = json.loads(raw)
        return {r["id"]: r for r in self.snapshot["downloads"]}

    def log_rate(self, text, offset=0):
        path = self.root / "logs/content_log.txt"
        path.parent.mkdir(exist_ok=True)
        path.write_text(text)
        os.utime(path, (START + offset,) * 2)
        return path

    def test_steam_rate_is_recent_global_only_and_stops_with_transfer_or_client(self):
        self.log_rate("[2026-12-01 23:59:31] Current download rate: 214.673 Mbps\r\n"
                      "[2026-12-02 00:00:01] internal metadata\n")
        self.assertEqual(self.refresh(60)[GAME], CHECKPOINT)
        self.assertEqual(self.snapshot["rateKbps"], 214_673)
        self.assertEqual(self.snapshot["rateAt"], START - 30)
        self.assertNotIn("internal metadata", json.dumps(self.snapshot))
        self.refresh(61)
        self.assertNotIn("rateKbps", self.snapshot)
        self.log_rate("[2026-12-02 00:00:02] Current download rate: 9,6 Mbps\n", 61)
        self.refresh(68)
        self.assertEqual(self.snapshot["rateKbps"], 9600)
        self.manifest(steam_library.PAUSED)
        self.refresh(74)
        self.assertNotIn("rateAt", self.snapshot)
        self.manifest()
        fcntl.flock(self.lock, fcntl.LOCK_UN)
        self.refresh(80)
        self.assertNotIn("rateKbps", self.snapshot)

    def test_skip_previous_session_malformed_and_zero_speed(self):
        report = "[2026-12-02 00:04:00] Current download rate: 359.125 Mbps\n"
        for bad in ("Client version: 202312", "Current download rate: 0.000 Mbps",
                    "Current download rate: 100 Mbps more", "Current download rate: 1e10 Mbps",
                    "Current download rate: -42 Mbps", "Current download rate: 1.1 MB/s"):
            self.log_rate(report + "[2026-12-02 00:04:03] " + bad + "\n")
            self.refresh(5)
            self.assertNotIn("rateAt", self.snapshot)
        self.log_rate(report)
        self.refresh(91)
        self.assertNotIn("rateAt", self.snapshot)
        marker = self.runtime / ".omdroid-steam-start"
        marker.touch()
        os.utime(marker, (START + 1,) * 2)
        self.refresh(5)
        self.assertNotIn("rateAt", self.snapshot)

    def test_unrelated_incomplete_and_untrusted_logs_never_supply_speed(self):
        for text in ("[2026-12-01 23:59:59] Current download rate: 99 Mbps",
                     "[2026-12-01 23:59:59] local Current download rate: 99 Mbps\n",
                     "[2026-12-01 23:59:59] Download rate: 1.0 Mbps\n",
                     "[2026-12-01 23:59:59] Increasing target connections (now 123.4)\n"):
            self.log_rate(text)
            self.refresh(5)
            self.assertNotIn("rateKbps", self.snapshot)
        log = self.log_rate("[2026-12-01 23:59:59] Current download rate: 799.001 Mbps\n")
        outside = self.home / "other"
        log.rename(outside)
        log.symlink_to(outside)
        self.refresh(5)
        self.assertNotIn("rateKbps", self.snapshot)

    def client_start(self, offset=-720):
        marker = self.runtime / ".omdroid-steam-start"
        marker.touch()
        os.utime(marker, (START + offset,) * 2)

    def test_tablet_transitions_keep_checkpoint_and_reset_speed_between_downloads(self):
        self.client_start(-900)
        raw = "[2026-12-30 08:12:34] Client version: 1797911173\n"

        def transition(stamp, text, expected, app=True):
            nonlocal raw
            raw += f"[2026-12-30 {stamp}] " + (f"AppID {GAME} " if app else "") + text + " \r\n"
            self.log_rate(raw)
            row = dict(CHECKPOINT, phase=expected)
            if expected == "verifying":
                row.update(done=0, total=0)
            self.assertEqual(self.refresh(3)[GAME], row)

        self.manifest(2)
        preallocating = "App update changed : Running Update,Preallocating,"
        downloading = "App update changed : Running Update,Downloading,Staging,"
        suspended = "scheduler finished : staying in schedule (result Suspended, state "
        transition("08:22:25", "App update changed : Running Update,Verifying Installed,", "verifying")
        transition("08:22:25", preallocating, "installing")
        transition("08:22:38", "App update changed : Running Update,Preallocating,Stopping,", "update")
        transition("08:22:38", "state changed : Update Required,Update Queued, (Suspended)", "paused")
        transition("08:22:38", suspended + "0xa)", "paused")
        transition("08:22:55", preallocating, "installing")
        self.manifest(1026)
        transition("08:23:30", downloading, "downloading")
        transition("08:23:35", "Current download rate: 2.956 Mbps", "downloading", app=False)
        self.assertEqual(self.snapshot["rateKbps"], 2956)
        transition("08:23:43", "App update changed : Running Update,Downloading,Staging,Stopping,", "incomplete")
        transition("08:23:45", "App update changed : None", "incomplete")
        transition("08:23:45", "state changed : Update Required,Update Queued,Update Started, (Suspended)", "paused")
        transition("08:23:45", suspended + "0x40a)", "paused")
        self.assertNotIn("rateKbps", self.snapshot)
        self.assertFalse(self.baseline.exists())
        transition("08:24:03", "App update changed : Running Update,", "incomplete")
        transition("08:24:04", "App update changed : Running Update,Staging,", "installing")
        transition("08:24:04", downloading, "downloading")
        self.assertNotIn("rateKbps", self.snapshot)
        self.grow(7)
        self.assertEqual(self.refresh(11)[GAME], dict(CHECKPOINT, growthBps=8192, observedAt=START + 11))

        transition("08:26:12", "App update changed : Running Update,Verifying Staged,", "verifying")
        transition("08:26:13", "App update changed : Running Update,Committing,", "installing")
        transition("08:26:14", "state changed : Fully Installed,", "incomplete")

    def test_phase_requires_fresh_complete_log_from_live_session(self):
        self.manifest(1026)
        header = "[2026-12-30 08:12:34] Client version: 1797911173\n"
        event = f"[2026-12-30 08:23:30] AppID {GAME} App update changed : Running Update,Downloading,\n"
        fallback = dict(CHECKPOINT, phase="incomplete")
        self.log_rate(header + event)
        self.assertEqual(self.refresh(3)[GAME], fallback)
        self.client_start(1)
        self.assertEqual(self.refresh(3)[GAME], fallback)
        self.client_start(-30)  # Header belongs to the previous launch.
        self.assertEqual(self.refresh(3)[GAME], fallback)
        self.client_start()
        self.assertEqual(self.refresh(3)[GAME], CHECKPOINT)
        self.assertEqual(self.refresh(91)[GAME], fallback)
        for text in (event, header + event.rstrip(), header + event + header,
                     header + event + "[2026-12-30 08:25:30] Current download rate: 10 Mbps\n",
                     header + event + "[2026-12-30 08:23:32] Client version: bad\n",
                     header + event + "[2026-12-30 08:23:32] Download cancelled\n",
                     header + event + "x" * 262144 + "\n"):
            self.log_rate(text)
            self.assertEqual(self.refresh(5)[GAME], fallback)
        self.log_rate(header + event)
        fcntl.flock(self.lock, fcntl.LOCK_UN)
        self.assertEqual(self.refresh(5)[GAME], fallback)

    def test_phase_does_not_create_rows_or_override_explicit_states(self):
        self.client_start()
        self.manifest(2, "55")
        header = "[2026-12-30 08:12:34] Client version: 1797911173\n"
        event = f"[2026-12-30 08:23:30] AppID {GAME} App update changed : Running Update,Downloading,Staging,\n"
        self.log_rate(header + event + event.replace(GAME, "999"))
        self.manifest(4)
        self.assertEqual(self.refresh(1), {"55": dict(CHECKPOINT, id="55", phase="update")})
        for flags, phase in [(1538, "paused"), (steam_library.FILES_DAMAGED, "incomplete"), (6, "update")]:
            self.manifest(flags)
            self.assertEqual(self.refresh(2)[GAME], dict(CHECKPOINT, phase=phase))
        self.manifest(2)
        for text in ("state changed : Fully Installed,", "update canceled : Disabled (Suspended)",
                     "App update changed : None", "update finished : error", "unrecognized event"):
            self.log_rate(header + event + f"[2026-12-30 08:23:32] AppID {GAME} {text}\n")
            self.assertEqual(self.refresh(3)[GAME], dict(CHECKPOINT, phase="update"))

    def test_growth_does_not_move_a_stale_steam_checkpoint(self):
        path = self.manifest()
        original = path.read_bytes()
        self.assertEqual(self.refresh(0)[GAME], CHECKPOINT)
        self.assertEqual(self.baseline.stat().st_mode & 0o777, 0o600)
        self.assertNotIn("private-texture", self.baseline.read_text())
        self.grow(7)
        self.assertEqual(self.refresh(8)[GAME], dict(CHECKPOINT, growthBps=8192, observedAt=START + 8))
        self.assertEqual(path.read_bytes(), original)
        self.assertEqual(self.refresh(16)[GAME], CHECKPOINT)
        self.manifest(4)
        self.assertEqual(self.refresh(24), {})
        self.assertFalse(self.baseline.exists())

    def test_expired_restarted_closed_or_paused_client_cannot_show_growth(self):
        self.refresh(0)
        self.grow(25)
        self.assertEqual(self.refresh(26)[GAME], CHECKPOINT)
        self.grow(32)
        marker = self.runtime / ".omdroid-steam-start"
        marker.touch()
        os.utime(marker, (START + 30,) * 2)
        self.assertEqual(self.refresh(33)[GAME], CHECKPOINT)
        self.grow(40)
        self.manifest(steam_library.DOWNLOADING | steam_library.PAUSED)
        self.assertEqual(self.refresh(41)[GAME], dict(CHECKPOINT, phase="paused"))
        self.assertFalse(self.baseline.exists())
        self.manifest()
        self.refresh(48)
        fcntl.flock(self.lock, fcntl.LOCK_UN)
        self.grow(53)
        with patch.object(activity, "_walk", side_effect=AssertionError):
            self.assertEqual(self.refresh(54)[GAME], CHECKPOINT)
        self.assertFalse(self.baseline.exists())

    def test_sparse_length_and_new_or_reserved_files_are_not_growth(self):
        self.refresh(0)
        self.grow(5, self.folder / "new.bin")
        with self.texture.open("ab") as out:
            out.truncate(32 * 1024 * 1024)
        os.utime(self.texture, (START + 6,) * 2)
        self.assertEqual(self.refresh(7)[GAME], CHECKPOINT)
        self.manifest(steam_library.DOWNLOADING | steam_library.PREALLOCATING)
        self.grow(12)
        self.assertEqual(self.refresh(13)[GAME], CHECKPOINT)
        self.assertEqual(activity._growth("1:20:10", 20, 30, 2), 0)
        self.assertEqual(activity._growth("1:20:10", 30, 10, 2), 0)

    def test_ignore_symlinks_special_files_and_hard_links(self):
        outside = self.home / "other"
        self.texture.rename(outside)
        self.texture.symlink_to(outside)
        os.mkfifo(self.folder / "pipe")
        external = self.home / "unrelated"
        external.mkdir()
        (self.folder / "link").symlink_to(external)
        (self.apps / "downloading" / "17").symlink_to(external)
        os.link(outside, self.folder / "alias")
        self.manifest(appid="17")
        self.grow(0, external / "other")
        self.refresh(0)
        self.grow(5, external / "other")
        self.grow(5, outside)
        self.assertEqual(self.refresh(6), {GAME: CHECKPOINT, "17": dict(CHECKPOINT, id="17")})

    def test_extra_library_is_sampled_only_for_matching_game(self):
        self.manifest(appid="34")
        extra = self.home / "extra"
        (extra / "steamapps").mkdir(parents=True)
        (self.apps / "libraryfolders.vdf").write_text(f'"libraryfolders" {{ "1" "{extra}" }}')
        self.manifest().rename(extra / "steamapps" / f"appmanifest_{GAME}.acf")
        (self.apps / "downloading").rename(extra / "steamapps/downloading")
        self.texture = extra / "steamapps" / self.texture.relative_to(self.apps)
        self.refresh(0)
        self.grow(4)
        self.assertEqual(self.refresh(8), {GAME: dict(CHECKPOINT, growthBps=8192, observedAt=START + 8),
                                           "34": dict(CHECKPOINT, id="34")})

    def test_bounded_scan_and_unusable_private_baseline_keep_checkpoints(self):
        self.refresh(0)
        self.grow(4)
        with patch.object(activity, "MAX_ENTRIES", 1):
            self.assertEqual(self.refresh(6)[GAME], CHECKPOINT)
        self.grow(11)
        with patch.object(activity, "SCAN_SECONDS", 0):
            self.assertEqual(self.refresh(12)[GAME], CHECKPOINT)
        self.baseline.unlink()
        os.mkfifo(self.baseline)
        self.assertEqual(self.refresh(18)[GAME], CHECKPOINT)
        self.baseline.unlink()
        self.baseline.mkdir()
        before = set(self.runtime.iterdir())
        self.assertEqual(self.refresh(24)[GAME], CHECKPOINT)
        self.assertEqual(set(self.runtime.iterdir()), before)


if __name__ == "__main__":
    unittest.main(verbosity=2)
