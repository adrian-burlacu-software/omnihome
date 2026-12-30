#!/usr/bin/env python3
"""Read Steam's transfer checkpoints in an isolated guest without a client or network."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_arm64
import steam_library


class Downloads(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        env = patch.dict(os.environ, {"HOME": str(self.home), "PATH": str(self.home)}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        root = steam_arm64.destination()
        self.apps = root / "steamapps"
        self.apps.mkdir(parents=True)
        (root / steam_arm64.MARKER).touch()
        client = root / steam_arm64.UPDATER
        client.parent.mkdir()
        client.touch(mode=0o700)

    def manifest(self, flags, app="311560", title="Example  game", folder=None, **extra):
        path = (folder or self.apps) / f"appmanifest_{app}.acf"
        fields = dict(appid=app, name=title, StateFlags=flags, installdir="Demo", **extra)
        data = " ".join(f'"{key}" "{value}"' for key, value in fields.items())
        path.write_text('"AppState" {' + data + '}')
        return path

    def check(self, phase, done=0, total=0):
        self.assertEqual(list(steam_library.downloads()),
                         [dict(id="311560", name="Example game", phase=phase, done=done, total=total)])
        self.assertEqual(list(steam_library.games()), [])
        with self.assertRaises(ValueError):
            steam_library.command("311560")

    def test_download_pause_stage_validate_and_complete(self):
        counters = dict(BytesDownloaded=5_000_000_000, BytesToDownload=12_000_000_000,
                        BytesStaged=2_000_000_000, BytesToStage=23_000_000_000)
        path = self.manifest(1048576 | 1282, **counters)
        original = path.read_bytes()
        self.check("downloading", 5_000_000_000, 12_000_000_000)
        self.assertEqual(path.read_bytes(), original)
        (self.apps / "common/Demo").mkdir(parents=True)
        self.manifest(1542, **counters)
        self.check("paused", 5_000_000_000, 12_000_000_000)
        counters.update(BytesDownloaded=12_000_000_000)
        self.manifest(2097152 | 1286, **counters)
        self.check("installing", 2_000_000_000, 23_000_000_000)
        self.manifest(131072 | 1286, **counters)
        self.check("verifying")
        counters.update(BytesStaged=23_000_000_000)
        self.manifest(4194304 | 1286, **counters)
        self.check("installing", 23_000_000_000, 23_000_000_000)
        self.manifest(4, **counters)
        self.assertFalse(list(steam_library.downloads()))
        self.assertEqual(list(steam_library.games()), [("311560", "Example game")])

    def test_preserve_interrupted_state_until_steam_writes_active_flags(self):
        self.manifest(1026, BytesDownloaded=5, BytesToDownload=12)
        self.check("incomplete", 5, 12)
        self.manifest(6)
        self.check("update")
        self.manifest(6, ScheduledAutoUpdate=1800000000)
        self.check("queued")
        self.manifest(1286, BytesDownloaded=5, BytesToDownload=12)
        self.check("downloading", 5, 12)
        self.manifest(524288 | 1286, BytesToDownload=12, BytesDownloaded=0)
        self.check("installing")

    def test_only_managed_client_can_offer_downloads(self):
        self.manifest(1538)
        self.check("paused")
        (self.apps.parent / steam_arm64.MARKER).unlink()
        (self.home / "steam").touch(mode=0o700)
        self.assertFalse(list(steam_library.downloads()))

    def test_extra_libraries_and_aliases_do_not_duplicate_transfers(self):
        other = self.home / "Steam Games"
        extra = other / "steamapps"
        extra.mkdir(parents=True)
        (self.apps / "libraryfolders.vdf").write_text(
            f'"libraryfolders" {{ "1" {{ "path" "{other}" }} "2" "{other}" }}')
        self.manifest(1538, folder=extra)
        self.check("paused")
        self.manifest(1538)
        self.check("paused")

    def test_ignore_unsupported_records_and_tools(self):
        for i, state in enumerate([0, 1, 4, 8196, 2050, "1e6", "-1", 4294967298], 1):
            self.manifest(state, app=str(i))
        for i, title in enumerate(["Steam Linux Runtime 3.0", "Steamworks Common Redistributables",
                                   "Proton Experimental", "", "a" * 101], 10):
            self.manifest(1026, app=str(i), title=title)
        for app in ["0012", "0", "4294967296", "54321extra"]:
            self.manifest(1026, app=app)
        self.manifest(1026, app="234").rename(self.apps / "appmanifest_235.acf")
        self.assertFalse(list(steam_library.downloads()))

    def test_indeterminate_when_counters_are_not_safe_or_consistent(self):
        for done, total in [(100, 50), (1, -2), (1, 2 ** 63), (1, "1" * 10000), ("2.5", 10), (-2, 5)]:
            self.manifest(1048576, BytesDownloaded=done, BytesToDownload=total)
            self.check("downloading")

    def test_ignore_links_pipes_oversize_and_truncated_writes(self):
        path = self.manifest(1026)
        path.rename(self.home / "external")
        path.symlink_to(self.home / "external")
        os.mkfifo(self.apps / "appmanifest_123.acf")
        (self.apps / "appmanifest_222.acf").write_bytes(b"\xff")
        self.manifest(1026, app="333", other="x" * steam_library.MAX_BYTES)
        self.manifest(1026, app="444").write_text('"AppState" { "appid" "444"')
        self.assertFalse(list(steam_library.downloads()))

    def test_count_is_bounded(self):
        for i in range(1, 515):
            self.manifest(1538, app=str(i))
        self.assertEqual(len(list(steam_library.downloads())), 512)


if __name__ == "__main__":
    unittest.main(verbosity=2)
