#!/usr/bin/env python3
"""Linux desktop registry and Omdroid Home protocol. No active display required."""
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch


ROOT = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid"

sys.path.insert(0, str(ROOT / "complete"))


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class HomeApps(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sandbox = tempfile.TemporaryDirectory()
        cls.addClassCleanup(sandbox.cleanup)
        cls.work = path = Path(sandbox.name)
        cls.apps = path / "applications"
        cls.apps.mkdir()
        env = patch.dict(os.environ, {
            "HOME": str(path), "XDG_RUNTIME_DIR": str(path), "XDG_DATA_HOME": str(path),
            "XDG_DATA_DIRS": str(path), "XDG_CURRENT_DESKTOP": "Hyprland", "GIO_USE_VFS": "local",
            "OMARCHY_WATCH_LOG": str(path / "watch.log"), "PATH": str(path) + ":/usr/bin:/bin",
        }, clear=True)
        env.start()
        cls.addClassCleanup(env.stop)
        for exe in ("omacalc", "omarchy-launch-webapp", "omarchy-shell"):
            script = path / exe
            script.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > "$HOME/args"\nexit 16\n')
            script.chmod(0o700)
        for stem, fields in {
            "omacalc": 'Exec=omacalc "two words" %U',
            "omawrite": "Exec=/usr/bin/true",
            "spare": "Exec=/usr/bin/true\nCategories=GameTools;",
            "game": "Exec=/usr/bin/true\nCategories=Game;ArcadeGame;",
            "Example Steam Game": "Exec=/usr/bin/true steam://rungameid/123",
            "Google Maps": "Exec=omarchy-launch-webapp https://maps.google.com/",
            "hidden": "Exec=/usr/bin/true\nHidden=true",
            "omdroid-games": "Exec=/usr/bin/true\nCategories=Game;",
            "background": "Exec=/usr/bin/true\nNoDisplay=true",
            "other": "Exec=/usr/bin/true\nOnlyShowIn=KDE;",
            "missing": "Exec=/usr/bin/true\nTryExec=omdroid-test-no-such-bin",
        }.items():
            (cls.apps / (stem + ".desktop")).write_text(
                f"[Desktop Entry]\nType=Application\nName={stem}\n{fields}\n"
            )
        cls.home = load(ROOT / "complete/home-app.py")

    def setUp(self):
        self.watch = load(ROOT / "omarchy-watch.py")
        self.catalog = self.work / "home-apps.json"
        self.catalog.unlink(missing_ok=True)

    def test_visible_registry_with_steam_aliases_and_window_routing(self):
        self.home.publish(self.work)
        rows = json.loads(self.catalog.read_bytes())
        self.assertEqual(len(rows), 6)
        self.assertTrue(all(self.home.ID.fullmatch(row["id"]) for row in rows))
        self.assertEqual([r["name"] for r in rows if r["window"]], ["omacalc"])
        self.assertEqual([r["name"] for r in rows if r["game"]], ["Example Steam Game", "game"])
        self.assertIn("Google Maps (Web)", [r["name"] for r in rows])
        steam = self.home.public_id("Example Steam Game.desktop")
        self.assertEqual(next(r["id"] for r in rows if r["name"] == "Example Steam Game"), steam)
        self.assertNotEqual(steam, self.home.public_id(steam))
        self.assertEqual(self.home.launch(steam, False), 0)
        self.assertNotIn("steam://", self.catalog.read_text())

    def test_native_window_waits_for_the_client_and_preserves_exec_arguments(self):
        self.assertNotEqual(self.home.launch("omacalc.desktop", True), 0)
        self.assertEqual((self.work / "args").read_text().splitlines(), ["two words"])
        for key in ("game.desktop", "omawrite.desktop", "spare.desktop"):
            self.assertEqual(self.home.launch(key, True), 0)
        with self.assertRaises(ValueError):
            self.home.launch("vector-run", True)

    def entry(self, name, fields):
        file = self.work / name
        file.write_text(f"[Desktop Entry]\nType=Application\nName=With spaces\n{fields}\n")
        app = self.home.GioUnix.DesktopAppInfo.new_from_filename(str(file))
        self.assertIsNotNone(app)
        return app

    def test_terminal_uses_foot_without_interpreting_shell_syntax(self):
        stub = self.work / "fake-foot"
        stub.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > "$HOME/terminal-args"\n')
        stub.chmod(0o700)
        app = self.entry("cli.desktop", 'Terminal=true\nExec=/usr/bin/true "two words" %c %% %F "x;touch BAD"')
        with patch.object(self.home, "FOOT", str(stub)), patch.object(
                self.home, "installed", return_value=[("cli.desktop", app)]):
            self.assertEqual(self.home.launch("cli.desktop", True), 0)
        self.assertEqual((self.work / "terminal-args").read_text().splitlines(),
                         ["--", "/usr/bin/true", "two words", "With spaces", "%", "x;touch BAD"])

    def test_terminal_rejects_field_codes_it_cannot_expand(self):
        for code in ("%k", "%Z", "%"):
            entry = self.entry("cli.desktop", f"Terminal=true\nExec=/usr/bin/true {code}")
            with self.assertRaises(self.home.WindowError) as failure:
                self.home.direct_entry(entry)
            self.assertEqual(failure.exception.status, 74)

    def test_dbus_app_starts_its_registered_command_in_the_private_session(self):
        app = self.entry("com.example.Editor.desktop", 'DBusActivatable=true\nExec=omacalc "dbus fallback" %F')
        with patch.object(self.home, "installed", return_value=[("com.example.Editor.desktop", app)]):
            self.assertEqual(self.home.launch("com.example.Editor.desktop", True), 1)
        self.assertEqual((self.work / "args").read_text().splitlines(), ["dbus fallback"])
        self.assertTrue(app.get_boolean("DBusActivatable"))

    def test_web_routes_do_not_start_a_guest_browser(self):
        web = self.home.public_id("Google Maps.desktop")
        with self.assertRaises(self.home.WindowError) as failure:
            self.home.launch(web, True)
        self.assertEqual(failure.exception.status, 74)
        for command in ("/usr/bin/true --no-sandbox", "/usr/bin/true --disable-gpu-sandbox",
                        "/usr/bin/env chromium %U"):
            with self.assertRaises(self.home.WindowError) as failure:
                self.home.window_entry(self.entry("browser.desktop", f"Exec={command}"))
            self.assertEqual(failure.exception.status, 74)

    def test_media_requires_a_regular_nonempty_private_copy(self):
        source = self.work / "input"
        self.addCleanup(source.unlink, missing_ok=True)
        for style in ("missing", "symlink", "fifo", "empty"):
            source.unlink(missing_ok=True)
            if style == "symlink":
                source.symlink_to(self.apps / "game.desktop")
            if style == "fifo":
                os.mkfifo(source)
            if style == "empty":
                source.touch()
            with self.assertRaises(self.home.WindowError) as failure:
                self.home.media_input()
            self.assertEqual(failure.exception.status, 75)

    def test_builtin_vector_run_does_not_shadow_user_desktop_entries(self):
        key = "vector-run.desktop"
        self.assertNotEqual(self.home.public_id(key), key)
        with patch.object(os, "execv", side_effect=SystemExit) as launch:
            with self.assertRaises(SystemExit):
                self.home.launch(key, True)
            launch.assert_called_once_with("/usr/bin/qml6", ["qml6", str(ROOT / "complete/VectorRun.qml")])

    def test_missing_or_hidden_entry_has_a_distinct_window_error(self):
        for key in ("hidden.desktop", "missing.desktop", "other.desktop"):
            with self.assertRaises(self.home.WindowError) as error:
                self.home.launch(key, True)
            self.assertEqual(error.exception.status, 76)

    def test_no_hidden_unknown_or_unvalidated_commands(self):
        for key in ("other.desktop", "hidden.desktop", "missing.desktop", "../game.desktop",
                    "x" * 181 + ".desktop", "game.desktop\n", "$(id).desktop", ".desktop"):
            with self.assertRaises(ValueError):
                self.home.launch(key, False)

    def test_exact_window_ids_agree_across_guest_and_starter_catalogue(self):
        starter = ROOT.parents[3] / "app/src/omdroid/assets/home-apps.json"
        bundled = {r["id"] for r in json.loads(starter.read_bytes()) if r["window"]}
        script = (ROOT / "complete/home-window.sh").read_text()
        cases = set(re.findall(r"^    ([\w.]+\.desktop)\)$", script, flags=re.M))
        self.assertEqual(bundled, cases)
        self.assertEqual(bundled, set(self.home.WINDOW_APPS))
        self.assertTrue({"nvim.desktop", "org.gnome.Papers.desktop", "org.gnome.Evince.desktop"} <= cases)

    def test_shell_rejects_invalid_ids_and_extra_arguments(self):
        for args in ([], ["../omacalc.desktop"], ["omacalc.desktop", "arg"], ["vector-run"],
                     ["$(id).desktop"], ["x" * 181 + ".desktop"], ["omacalc.desktop\n"], ["--help"]):
            run = subprocess.run(["/usr/bin/bash", ROOT / "complete/home-window.sh", *args], timeout=5)
            self.assertEqual(run.returncode, 2, args)

    def test_neovim_terminal_requires_known_command_and_foot(self):
        app = Mock()
        app.get_id.return_value = "nvim.desktop"
        app.get_executable.return_value = "nvim"
        app.get_boolean.side_effect = lambda field: field == "Terminal"
        app.get_string.return_value = None
        app.get_categories.return_value = "Utility;"
        app.get_commandline.return_value = "nvim %F"
        with patch.object(Path, "is_file", return_value=False):
            self.assertFalse(self.home.can_window(app))
        with patch.object(Path, "is_file", return_value=True):
            self.assertTrue(self.home.can_window(app))
            app.get_commandline.return_value = "nvim --custom %F"
            self.assertFalse(self.home.can_window(app))
            app.get_commandline.return_value = "nvim %F"
            app.get_boolean.side_effect = lambda field: field in ("Terminal", "DBusActivatable")
            self.assertFalse(self.home.can_window(app))

    def test_selection_claims_are_independent_and_never_put_the_id_in_lua(self):
        with patch.object(self.watch, "socket_eval", return_value="ok") as dispatch:
            selection = self.work / "open-home-app"
            for key in ("vector-run", "x; touch /tmp/evil"):
                selection.write_text(key)
                self.watch.home_tick("test", 100)
                self.assertFalse(selection.exists())
            self.watch.home_tick("test", 101)
        commands = [call.args[0] for call in dispatch.call_args_list]
        claimed = [cmd for cmd in commands if "--consume" in cmd]
        self.assertEqual(len(claimed), 2)
        self.assertEqual(len(commands), 3)
        for cmd, key in zip(claimed, ("vector-run", "x; touch /tmp/evil")):
            token = re.fullmatch(
                r'hl\.exec_cmd\("python3 /etc/phoshdroid/complete/home-app\.py --consume ([a-f0-9]{24})"\)', cmd
            )[1]
            self.assertEqual(self.home.consume(self.work, token), key)
            with self.assertRaises(FileNotFoundError):
                self.home.consume(self.work, token)

    def test_fallback_opens_a_pending_app_without_eager_catalog_work(self):
        with patch.object(self.watch, "socket_eval", return_value="ok") as dispatch:
            self.watch.home_tick("test", 100, ready=False)
            dispatch.assert_not_called()
            (self.work / "open-home-app").write_text("vector-run")
            self.watch.home_tick("test", 101, ready=False)
            self.assertEqual(dispatch.call_count, 1)
            self.assertIn("--consume", dispatch.call_args.args[0])
            self.watch.home_tick("test", 102, ready=True)
            self.assertEqual(dispatch.call_count, 2)
            self.assertIn("--publish", dispatch.call_args.args[0])

    def test_requests_reject_links_fifos_and_large_files(self):
        token = "f" * 24
        path = self.work / (".home-app-" + token)
        path.symlink_to(self.apps / "game.desktop")
        with self.assertRaises(OSError):
            self.home.consume(self.work, token)
        os.mkfifo(path)
        with self.assertRaises(ValueError):
            self.home.consume(self.work, token)
        path.write_text("z" * 10000 + ".desktop")
        with self.assertRaises(ValueError):
            self.home.launch(self.home.consume(self.work, token), False)
        with self.assertRaises(ValueError):
            self.home.consume(self.work, "../bad")

    def test_publish_at_start_and_after_install_not_every_tick(self):
        with patch.object(self.watch, "socket_eval", return_value="ok") as dispatch:
            self.watch.home_tick("test", 100)
            self.home.publish(self.work)
            self.watch.home_tick("test", 116)
            self.assertEqual(dispatch.call_count, 1)
            stamp = self.apps.stat().st_mtime + 2
            os.utime(self.apps, (stamp, stamp))
            self.watch.home_tick("test", 117)
            self.watch.home_tick("test", 132)
            self.assertEqual(dispatch.call_count, 2)
            self.watch.home_tick("test", 750)
            self.assertEqual(dispatch.call_count, 3)

    def test_app_store_launches_standalone_quickshell_window(self):
        app = self.entry("omdroid-store.desktop", "Exec=omarchy-shell shell summon omdroid.store '{}'")
        store_window = ROOT / "omamobile/plugins/omdroid.store/StoreWindow.qml"
        fake_qs = self.work / "fake-quickshell"
        fake_qs.write_text("#!/bin/sh\nexit 0\n")
        fake_qs.chmod(0o700)
        with patch.object(self.home, "QUICKSHELL", str(fake_qs)), \
                patch.object(self.home, "STORE_WINDOW", store_window), \
                patch.object(self.home, "installed", return_value=[("omdroid-store.desktop", app)]), \
                patch.object(os, "execv", side_effect=SystemExit) as launch:
            with self.assertRaises(SystemExit):
                self.home.launch("omdroid-store.desktop", True)
            launch.assert_called_once_with(str(fake_qs), ["quickshell", "-p", str(store_window)])
            self.assertEqual(os.environ.get("OMDROID_STORE_STANDALONE"), "1")
        os.environ.pop("OMDROID_STORE_STANDALONE", None)

    def test_app_store_standalone_fails_closed_when_quickshell_missing(self):
        app = self.entry("omdroid-store.desktop", "Exec=omarchy-shell shell summon omdroid.store '{}'")
        with patch.object(self.home, "QUICKSHELL", str(self.work / "no-such-qs")), \
                patch.object(self.home, "installed", return_value=[("omdroid-store.desktop", app)]):
            with self.assertRaises(self.home.WindowError) as failure:
                self.home.launch("omdroid-store.desktop", True)
            self.assertEqual(failure.exception.status, 74)

    def test_other_omarchy_shell_entries_reject_standalone_with_status_74(self):
        app = self.entry("panel.desktop", "Exec=omarchy-shell shell summon omarchy.menu '{}'")
        with patch.object(self.home, "installed", return_value=[("panel.desktop", app)]):
            with self.assertRaises(self.home.WindowError) as failure:
                self.home.launch("panel.desktop", True)
            self.assertEqual(failure.exception.status, 74)


if __name__ == "__main__":
    unittest.main(verbosity=2)
