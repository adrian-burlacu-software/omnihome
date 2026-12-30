#!/usr/bin/env python3
"""Offline tests for the account-scoped Steam cache reader with synthetic binary metadata."""
import os
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_merged as merged

KEYS = [b"type", b"appid", b"appinfo", b"common", b"details", b"name"]
TABLE = b"\0".join(KEYS) + b"\0"


def ints(*values):
    return struct.pack(f"<{len(values)}I", *values)


def entry(app, title, category="Game", indexed=True, wide=False):
    def field(tag, key):
        return bytes([tag]) + (ints(KEYS.index(key)) if indexed else key + b"\0")

    data = field(0, b"appinfo") + field(2, b"appid") + ints(app)
    data += field(0, b"common") + field(1, b"type") + category.encode() + b"\0"
    data += field(0, b"details") + field(1, b"name") + b"Not the game name\0\x08"
    if wide:
        data += field(5, b"name") + title.encode("utf-16-le") + b"\0\0"
    else:
        data += field(1, b"name") + title.encode() + b"\0"
    return data + b"\x08\x08\x08"


def legacy(*records, indexed=True):
    content = b"".join(ints(app, len(data) + 60) + bytes(60) + data for app, data in records) + ints(0)
    if not indexed:
        return ints(0x07564428, 1) + content
    return (ints(0x07564429, 1) + struct.pack("<Q", len(content) + 16)
            + content + ints(len(KEYS)) + TABLE)


def shard(*records, number=0):
    index = data = b""
    for app, fields in records:
        summary = bytes(64 + (app % 5))
        index += ints(app, len(data), 20 + len(fields), len(summary)) + summary
        data += bytes(20) + fields
    return (ints(0x0756442A, 1, number, 256, len(records), len(index),
                 len(KEYS), len(TABLE), len(data), 0, 0) + index + TABLE + data)


def profile(apps, roaming=False):
    store = "UserRoamingConfigStore" if roaming else "UserLocalConfigStore"
    return (f'\ufeff"{store}"\r\n{{\r\n\t"Software" {{ "Valve" {{ "Steam" {{ "Apps" {{ '
            + apps + ' } } } } }\r\n').encode()


class SteamMerged(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / "appcache"
        self.shards = self.cache / "appinfo"
        self.shards.mkdir(parents=True)
        self.file = self.cache / "appinfo.vdf"
        self.games = self.root / "userdata/23/config/librarycache"
        self.games.mkdir(parents=True)
        (self.games / "41.json").touch()
        self.local = self.games.parent / "localconfig.vdf"
        self.shared = self.root / "userdata/23/7/remote/sharedconfig.vdf"

    def test_single_user_even_when_other_accounts_and_shared_artwork_exist(self):
        self.file.write_bytes(legacy((41, entry(41, "First")), (42, entry(42, "Second")),
                                     (43, entry(43, "Store visit"))))
        (self.cache / "librarycache/43").mkdir(parents=True)
        other = self.root / "userdata/24/config/librarycache"
        other.mkdir(parents=True)
        (other / "42.json").touch()
        self.assertEqual(merged.library(self.root, "23"), {"41": "First"})
        self.assertEqual(merged.library(self.root, "24"), {"42": "Second"})
        self.assertEqual(merged.library(self.root, "25"), {})
        self.assertEqual(merged.library(self.root), {})
        for account in (23, "0", "023", "23\n", "../23", "4294967296", "٢٣", "a"):
            self.assertEqual(merged.library(self.root, account), {})

    def test_profile_adds_played_and_tagged_games_even_without_metadata_json(self):
        self.file.write_bytes(legacy((41, entry(41, "Cached")), (42, entry(42, "Played")),
                                     (43, entry(43, "Recent")), (44, entry(44, "Favourite")),
                                     (45, entry(45, "Add-on", "DLC"))))
        self.local.write_bytes(profile(
            r'"41" { "Playtime" "12" } "42" { "PlayTime" "47" "LaunchOptions" "private \"}\"" } '
            '"43" { "LastPlayed" "1763224620" } "45" { "Playtime" "5" }'))
        self.shared.parent.mkdir(parents=True)
        self.shared.write_bytes(profile('"44" { "tags" { "0" "favorite" } }', roaming=True))
        expected = {"41": "Cached", "42": "Played", "43": "Recent", "44": "Favourite"}
        self.assertEqual(merged.library(self.root, "23"), expected)
        (self.games / "41.json").unlink()
        self.games.rmdir()
        self.assertEqual(merged.library(self.root, "23"), expected)
        self.local.unlink()
        self.local.parent.rmdir()
        self.assertEqual(merged.library(self.root, "23"), {"44": "Favourite"})

    def test_no_browsing_setting_or_unrelated_record_implies_play_history(self):
        self.file.write_bytes(legacy((41, entry(41, "Cached")), (42, entry(42, "Unplayed"))))
        self.shared.parent.mkdir(parents=True)
        self.shared.write_bytes(profile('"42" { "tags" { "0" " " } "Playtime" "1" }', roaming=True))
        for apps in ['"42" { "LastPlayed" "0" "Playtime" "0" "ViewedStorePage" "1" }',
                     '"42" { "LaunchOptions" "run" "nested" { "Playtime" "12" } }',
                     '"42" { "LastPlayed" "-1" "Playtime" "later" }',
                     '"042" { "Playtime" "1" }', '"42" { "tags" { "0" "favorite" } }']:
            with self.subTest(apps=apps):
                self.local.write_bytes(profile(apps))
                self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})

    def test_changed_truncated_oversized_or_invalid_config_preserves_other_sources(self):
        self.file.write_bytes(legacy((41, entry(41, "Cached")), (42, entry(42, "Played"))))
        data = profile('"42" { "Playtime" "30" }')
        for value in [data[:-8], data + b"junk", data.replace(b"Software", b"Other"),
                      data.replace(b"UserLocal", b"UserRoaming"), data + data]:
            self.local.write_bytes(value)
            self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})
        self.local.write_bytes(data)
        with patch.object(merged, "MAX_CONFIG", len(data) - 1):
            self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})
        read = os.pread

        def touch_during_scan(fd, size, offset):
            value = read(fd, size, offset)
            if value == data:
                os.utime(self.local, (1, 1))
            return value

        with patch.object(os, "pread", side_effect=touch_during_scan):
            self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})

    def test_other_profile_and_linked_data_are_excluded(self):
        (self.shards / "appinfo_00.vdf").write_bytes(
            shard((41, entry(41, "Cached")), (42, entry(42, "Other user's game"))))
        other = self.root / "userdata/24"
        (other / "config").mkdir(parents=True)
        local = other / "config/localconfig.vdf"
        local.write_bytes(profile('"42" { "Playtime" "1" }'))
        (other / "7/remote").mkdir(parents=True)
        (other / "7/remote/sharedconfig.vdf").write_bytes(
            profile('"42" { "tags" { "2" "strategy" } }', roaming=True))
        self.assertEqual(merged.library(self.root, "24"), {"42": "Other user's game"})
        (self.root / "userdata/23/7").symlink_to(other / "7")
        self.local.symlink_to(local)
        self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})
        self.local.unlink()
        self.local.hardlink_to(local)
        self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})
        self.local.unlink()
        os.mkfifo(self.local)
        self.assertEqual(merged.library(self.root, "23"), {"41": "Cached"})

    def test_legacy_inline_keys_and_non_game_filter(self):
        for app in [42, 43]:
            (self.games / f"{app}.json").touch()
        self.file.write_bytes(legacy((41, entry(41, "  River  \t Road  ", indexed=False)),
                                     (42, entry(42, "Extra", "dlc", indexed=False)),
                                     (43, entry(43, "Editor", "tool", indexed=False)), indexed=False))
        self.assertEqual(merged.library(self.root, "23"), {"41": "River Road"})

    def test_shards_take_priority_and_handle_different_summary_sizes(self):
        self.file.write_bytes(legacy((41, entry(41, "Stale title"))))
        (self.games / "42.json").touch()
        (self.games / "43.json").touch()
        (self.shards / "appinfo_00.vdf").write_bytes(
            shard((11, entry(11, "Another account")), (41, entry(41, "遠い星", wide=True))))
        (self.shards / "appinfo_01.vdf").write_bytes(b"\0" * 8)
        (self.shards / "appinfo_ff.vdf").write_bytes(
            shard((42, entry(42, "Café")), (43, entry(43, "Demo", "demo")), number=255))
        self.assertEqual(merged.library(self.root, "23"), {"41": "遠い星", "42": "Café"})

    def test_only_regular_nonlinked_files_belonging_to_selected_account(self):
        self.file.write_bytes(legacy((41, entry(41, "A"))))
        (self.games / "41.json").unlink()
        for name in ("0.json", "041.json", "41.json.bak", "٤١.json", "4294967296.json"):
            (self.games / name).touch()
        (self.games / "41.json").symlink_to(self.games / "041.json")
        self.assertEqual(merged.library(self.root, "23"), {})
        (self.games / "41.json").unlink()
        os.mkfifo(self.games / "41.json")
        self.assertEqual(merged.library(self.root, "23"), {})
        (self.games / "41.json").unlink()
        (self.games / "41.json").touch()
        (self.root / "userdata/24").symlink_to(self.root / "userdata/23")
        self.assertEqual(merged.library(self.root, "24"), {})
        self.file.rename(self.cache / "real")
        self.file.symlink_to(self.cache / "real")
        self.assertEqual(merged.library(self.root, "23"), {})
        self.file.unlink()
        os.mkfifo(self.file)
        self.assertEqual(merged.library(self.root, "23"), {})

    def test_placeholder_before_valid_game(self):
        data = shard((5, b""), (41, entry(41, "Still here")))
        (self.shards / "appinfo_01.vdf").write_bytes(data[:52] + ints(0) + data[56:])
        self.assertEqual(merged.library(self.root, "23"), {"41": "Still here"})

    def test_bad_shard_bounds_offsets_and_indices(self):
        data = shard((41, entry(41, "A")))
        file = self.shards / "appinfo_00.vdf"
        for offset in [0, 4, 16, 20, 24, 28, 32, 48, 52, 56, data.index(TABLE) + len(TABLE) + 21]:
            with self.subTest(offset=offset):
                file.write_bytes(data[:offset] + ints(0xffffffff) + data[offset + 4:])
                self.assertEqual(merged.library(self.root, "23"), {})
        for cut in [0, 8, 13, len(data) - 1]:
            file.write_bytes(data[:cut])
            self.assertEqual(merged.library(self.root, "23"), {})

    def test_bad_vdf_and_invalid_display_text_omitted(self):
        (self.games / "42.json").touch()
        for data in [b"\xff", b"\0" * 180, b"\x00" + ints(2) + b"\1",
                     entry(41, "X").replace(b"X\0", b"\xff\0"),
                     entry(41, "A" * 101), entry(41, ""), entry(41, "A\u202eB")]:
            self.file.write_bytes(legacy((41, data), (42, entry(42, "Valid"))))
            self.assertEqual(merged.library(self.root, "23"), {"42": "Valid"})

    def test_limit_applies_across_shards(self):
        (self.games / "42.json").touch()
        (self.shards / "appinfo_00.vdf").write_bytes(shard((41, entry(41, "One"))))
        (self.shards / "appinfo_01.vdf").write_bytes(shard((42, entry(42, "Two")), number=1))
        with patch.object(merged, "MAX_GAMES", 1):
            self.assertEqual(merged.library(self.root, "23"), {"41": "One"})

    def test_large_unrelated_records_are_skipped(self):
        self.file.write_bytes(legacy((8, bytes(2_000_000)),
                                     (41, entry(41, "Here") + bytes(2_000_000))))
        with patch.object(os, "pread", wraps=os.pread) as reads:
            self.assertEqual(merged.library(self.root, "23"), {"41": "Here"})
            self.assertLess(sum(call.args[1] for call in reads.call_args_list), 5000)


if __name__ == "__main__":
    unittest.main(verbosity=2)
