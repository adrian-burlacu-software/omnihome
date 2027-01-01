#!/usr/bin/env python3
"""Steam library and Home integration with a disposable registry and no network."""
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_library


class SteamLibrary(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = root = Path(temp.name)
        self.apps = root / ".local/share/Steam/steamapps"
        self.apps.mkdir(parents=True)
        self.client = root / "steam"
        self.client.write_text("#!/bin/sh\nexit 1\n")
        self.client.chmod(0o700)
        env = patch.dict(os.environ, {"HOME": str(root), "PATH": str(root), "XDG_DATA_HOME": str(root),
                                      "XDG_DATA_DIRS": str(root), "GIO_USE_VFS": "local"}, clear=True)
        env.start()
        self.addCleanup(env.stop)

    def add(self, folder, app="234", title="Game with spaces", state="4"):
        (folder / "common/Game").mkdir(parents=True, exist_ok=True)
        path = folder / f"appmanifest_{app}.acf"
        path.write_text(f'''"AppState" {{ "appid" "{app}" "name" "{title}" "StateFlags" "{state}"
        "installdir" "Game" "UserConfig" {{ "name" "ignored" }} }}''')
        return path

    def test_active_installs_and_additional_library_with_spaces(self):
        library = self.work / "Steam Games"
        self.add(library / "steamapps", "888", "A second game")
        (self.apps / "libraryfolders.vdf").write_text(
            f'"libraryfolders" {{ "1" {{ "path" "{library}" "apps" {{ "888" "45" }} }} }}')
        self.add(self.apps)
        (self.work / ".steam").mkdir()
        (self.work / ".steam/steam").symlink_to(self.apps.parent)
        self.assertEqual(list(steam_library.games()), [("234", "Game with spaces"), ("888", "A second game")])

    def test_stale_deleted_partial_and_non_game_entries_are_excluded(self):
        self.add(self.apps, state="1026")
        self.add(self.apps, "235", "Steam Linux Runtime 3.0")
        self.add(self.apps, "236").rename(self.apps / "appmanifest_237.acf")
        self.assertFalse(list(steam_library.games()))
        self.add(self.apps)
        (self.apps / "common/Game").rmdir()
        self.assertFalse(list(steam_library.games()))
        with self.assertRaises(ValueError):
            steam_library.command("234")

    def test_fex_is_a_runtime_not_a_playable_game_or_download(self):
        self.add(self.apps, "3127680", "FEX")
        self.add(self.apps, "237930", "Transistor")
        self.assertEqual(list(steam_library.games()), [("237930", "Transistor")])
        with self.assertRaises(ValueError):
            steam_library.command("3127680")
        self.add(self.apps, "3127680", "FEX", "1026")
        with patch.object(steam_library.steam_arm64, "managed", return_value=True):
            self.assertFalse(list(steam_library.downloads()))

    def test_links_special_files_and_invalid_data_are_rejected(self):
        path = self.add(self.apps)
        path.rename(self.work / "link")
        path.symlink_to(self.work / "link")
        os.mkfifo(self.apps / "appmanifest_536.acf")
        (self.apps / "appmanifest_222.acf").write_bytes(b"\xff")
        (self.apps / "appmanifest_111.acf").write_text("x" * 600000)
        (self.apps / "appmanifest_135.acf").write_text('"AppState" { "key" {' * 100)
        self.assertFalse(list(steam_library.games()))

    def test_only_confirmed_numeric_id_reaches_the_client(self):
        self.add(self.apps, title="Game ; sh -c do-nothing")
        self.assertEqual(steam_library.command("234"), [str(self.client), "steam://rungameid/234"])
        for key in ("123", "234\n", "234 /path", "-help", "$(id)"):
            with self.assertRaises(ValueError):
                steam_library.command(key)
        self.client.unlink()
        self.assertFalse(list(steam_library.games()))

    def test_real_home_catalog_and_dispatch(self):
        self.add(self.apps)
        spec = importlib.util.spec_from_file_location("home", GUEST / "home-app.py")
        home = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(home)
        key = "omdroid-steam-234.desktop"
        with patch.object(home, "installed", return_value=[]):
            self.assertEqual(json.loads(home.catalog()), [
                dict(id=key, name="Game with spaces", game=True, steam=True, window=False)])
        self.assertNotEqual(key, home.public_id(key))
        with patch.object(os, "execv", side_effect=SystemExit) as execute:
            with self.assertRaises(SystemExit):
                home.launch(key, False)
            execute.assert_called_once_with(str(self.client), [str(self.client), "steam://rungameid/234"])
        with self.assertRaises(ValueError):
            home.launch(key, True)

    def test_fixed_auto_and_manual_commands(self):
        spec = importlib.util.spec_from_file_location("home", GUEST / "home-app.py")
        home = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(home)
        for suffix, profile in [("auto", "auto"), ("gles2", "opengles2"), ("software", "software")]:
            key = "steam-1148350-" + suffix
            with patch.object(os, "execv", side_effect=SystemExit) as execute:
                with self.assertRaises(SystemExit):
                    home.launch(key, False)
                execute.assert_called_once_with("/usr/bin/python3", ["python3", str(GUEST / "steam_play.py"), profile])
            with self.assertRaises(ValueError):
                home.launch(key, True)
        for key in ("steam-1-auto", "steam-1148350-auto\n", "steam-1148350-$(id)", "steam://run/234"):
            with self.assertRaises(ValueError):
                home.launch(key, False)


if __name__ == "__main__":
    unittest.main(verbosity=2)
