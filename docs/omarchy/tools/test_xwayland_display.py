#!/usr/bin/env python3
"""Display migration: preserve user config and inherit the compositor's DISPLAY."""
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

REPO = Path(__file__).resolve().parents[3]
OVERLAY = REPO / "rootfs/overlay/etc/phoshdroid"
SCRIPT = OVERLAY / "bin/omdroid-migrate-xwayland.py"
SPEC = importlib.util.spec_from_file_location("xwayland_display", SCRIPT)
MIGRATION = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MIGRATION)
STOCK = b'hl.env("DISPLAY", ":0")\n'
CONFIG = (b'-- user settings\nhl.config({ general = { gaps_in = 3 } })\n'
          b'hl.env("LC_ALL", "C.UTF-8")\n' + STOCK +
          b'hl.env("XCURSOR_THEME", "Adwaita")\n')


class DisplayLocksTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location("locks", OVERLAY / "bin/omdroid-xwayland-locks.py")
        self.locks = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.locks)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.lock = self.folder / ".X1-lock"

    def test_only_busy_lower_numbers_are_reserved_and_x0_is_untouched(self):
        with patch.object(self.locks, "occupied", side_effect=lambda n: n == 1) as probe:
            for value in (":1", ":0", "host:3", ":999", "", ":2 bad"):
                self.locks.reserve(value, self.folder)
            probe.assert_not_called()
            self.locks.reserve(":3.0", self.folder)
        self.assertEqual([self.lock], list(self.folder.iterdir()))
        self.assertEqual(self.lock.read_bytes(), f"{os.getppid():10d}\n".encode())

    def test_dead_hyprland_lock_is_reclaimed_only_for_an_occupied_number(self):
        self.lock.write_bytes(b"0000004662\n")
        with patch.object(self.locks, "occupied", return_value=False):
            self.locks.reserve(":2", self.folder)
        self.assertEqual(self.lock.read_bytes(), b"0000004662\n")
        with patch.object(self.locks, "occupied", return_value=True), \
                patch.object(os, "kill", side_effect=ProcessLookupError) as check:
            self.locks.reserve(":2", self.folder)
            check.assert_called_once_with(4662, 0)
        self.assertEqual(self.lock.read_bytes(), f"{os.getppid():10d}\n".encode())

    def test_live_locks_symlinks_and_nonstandard_files_survive(self):
        with patch.object(self.locks, "occupied", return_value=True):
            for data in (f"{os.getpid():10d}\n".encode(), b"not a lock\n", b"0000000000\n"):
                self.lock.write_bytes(data)
                self.locks.reserve(":2", self.folder)
                self.assertEqual(data, self.lock.read_bytes())
            self.lock.unlink()
            other = self.folder / "other"
            other.write_bytes(b"0000004662\n")
            self.lock.symlink_to(other)
            self.locks.reserve(":2", self.folder)
            self.assertTrue(self.lock.is_symlink())
            self.assertEqual(b"0000004662\n", other.read_bytes())

    def test_abstract_bind_conflict_excludes_the_display_without_a_connection(self):
        import socket
        number = 1000000 + os.getpid()
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as held:
            held.bind(f"\0/tmp/.X11-unix/X{number}")
            self.assertTrue(self.locks.occupied(number))
        self.assertFalse(self.locks.occupied(number))

    def test_cage_display_is_checked_before_hyprland(self):
        script = (OVERLAY / "session-child.sh").read_text()
        self.assertLess(script.index("omdroid-xwayland-locks.py"), script.index('"$HYPRLAND" --config'))


class DisplayMigrationTest(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.root = Path(self.scratch.name)
        self.config = self.root / "looknfeel.lua"

    def run_migration(self):
        return subprocess.run([sys.executable, str(SCRIPT), str(self.config)],
                              capture_output=True, text=True, check=True)

    def test_stock_override_removed_without_changing_other_bytes(self):
        self.config.write_bytes(CONFIG)
        self.config.chmod(0o640)
        result = self.run_migration()
        self.assertIn("removed stock DISPLAY=:0", result.stdout)
        self.assertEqual(CONFIG.replace(STOCK, b""), self.config.read_bytes())
        self.assertEqual(0o640, self.config.stat().st_mode & 0o777)
        backups = list(self.root.glob("looknfeel.lua.before-xwayland-display-*"))
        self.assertEqual(1, len(backups))
        self.assertEqual(CONFIG, backups[0].read_bytes())
        self.assertEqual(0o640, backups[0].stat().st_mode & 0o777)

    def test_repeat_is_noop_and_later_user_display_is_preserved(self):
        self.config.write_bytes(CONFIG)
        self.run_migration()
        before = self.config.stat()
        self.assertEqual("", self.run_migration().stdout)
        after = self.config.stat()
        self.assertEqual((before.st_ino, before.st_mtime_ns), (after.st_ino, after.st_mtime_ns))
        custom = self.config.read_bytes() + b'hl.env("DISPLAY", ":7")\n'
        self.config.write_bytes(custom)
        self.run_migration()
        self.assertEqual(custom, self.config.read_bytes())
        self.assertEqual(1, len(list(self.root.glob("*.before-xwayland-display-*"))))

    def test_custom_expressions_values_and_annotated_overrides_are_untouched(self):
        custom = (b'hl.env("DISPLAY", ":9")\n'
                  b'hl.env("DISPLAY", os.getenv("MY_DISPLAY"))\n'
                  b'hl.env("DISPLAY", ":0") -- intentional custom routing\n'
                  b"hl.env('DISPLAY', ':0')\n")
        self.assertEqual(custom, MIGRATION.remove_stock_display(STOCK + custom))

    def test_comments_and_lua_strings_are_not_migrated(self):
        for opening, closing in [(b"--[[\n", b"]]\n"), (b"--[==[\n", b"]==]\n"),
                                 (b"local help = [[\n", b"]]\n"),
                                 (b"local help = [=[\n", b"]=]\n"),
                                 (b"local help = '\\\n", b"'\n")]:
            with self.subTest(opening=opening):
                literal = opening + STOCK + closing
                self.assertEqual(literal, MIGRATION.remove_stock_display(literal + STOCK))
        unchanged = b'-- hl.env("DISPLAY", ":0")\n' + b'local text = "--[["\n'
        self.assertEqual(unchanged, MIGRATION.remove_stock_display(unchanged + STOCK))
        unfinished = b"--[=[\n" + STOCK
        self.assertEqual(unfinished, MIGRATION.remove_stock_display(unfinished))

    def test_line_endings_final_newline_and_non_utf8_bytes_are_preserved(self):
        for separator in [b"\n", b"\r\n"]:
            with self.subTest(separator=separator):
                prefix = b"-- custom \xff" + separator
                stock = STOCK.rstrip(b"\n")
                self.assertEqual(prefix, MIGRATION.remove_stock_display(prefix + stock))
                self.assertEqual(prefix + b"-- tail" + separator,
                                 MIGRATION.remove_stock_display(prefix + stock + separator + b"-- tail" + separator))

    def test_symlink_kept_and_target_migrated(self):
        target = self.root / "dotfiles" / "custom.lua"
        target.parent.mkdir()
        target.write_bytes(CONFIG)
        self.config.symlink_to("dotfiles/custom.lua")
        self.run_migration()
        self.assertTrue(self.config.is_symlink())
        self.assertEqual("dotfiles/custom.lua", os.readlink(self.config))
        self.assertEqual(CONFIG.replace(STOCK, b""), target.read_bytes())
        self.assertEqual(CONFIG, next(target.parent.glob("*.before-xwayland-display-*")).read_bytes())

    def test_missing_and_dangling_config_are_left_alone(self):
        self.assertEqual("", self.run_migration().stdout)
        self.assertFalse(self.config.exists())
        self.config.symlink_to("missing.lua")
        self.assertEqual("", self.run_migration().stdout)
        self.assertTrue(self.config.is_symlink())
        self.assertFalse((self.root / "missing.lua").exists())

    def test_failed_replace_keeps_original_and_retry_succeeds(self):
        self.config.write_bytes(CONFIG)
        with patch.object(MIGRATION.os, "replace", side_effect=OSError("fixture failure")):
            with self.assertRaises(OSError):
                MIGRATION.migrate(self.config)
        self.assertEqual(CONFIG, self.config.read_bytes())
        self.assertFalse(list(self.root.glob(".omdroid-display-*")))
        self.run_migration()
        self.assertEqual(CONFIG.replace(STOCK, b""), self.config.read_bytes())

    def test_restored_config_gets_a_new_backup_without_overwriting_the_first(self):
        self.config.write_bytes(CONFIG)
        self.run_migration()
        restored = CONFIG + b"-- another user setting\n"
        self.config.write_bytes(restored)
        self.run_migration()
        self.assertEqual({CONFIG, restored}, {p.read_bytes() for p in self.root.glob("*.before-xwayland-display-*")})

    def test_failed_backup_does_not_change_config_or_leave_partial_backup(self):
        self.config.write_bytes(CONFIG)
        with patch.object(MIGRATION.os, "fchmod", side_effect=OSError("fixture failure")):
            with self.assertRaises(OSError):
                MIGRATION.migrate(self.config)
        self.assertEqual(CONFIG, self.config.read_bytes())
        self.assertFalse(list(self.root.glob("*.before-xwayland-display-*")))
        self.run_migration()
        self.assertEqual(CONFIG.replace(STOCK, b""), self.config.read_bytes())

    def test_concurrent_user_edit_is_not_overwritten(self):
        self.config.write_bytes(CONFIG)
        edit = CONFIG + b"-- user edit during migration\n"
        transform = MIGRATION.remove_stock_display
        def concurrent_edit(raw):
            self.config.write_bytes(edit)
            return transform(raw)
        with patch.object(MIGRATION, "remove_stock_display", side_effect=concurrent_edit):
            with self.assertRaisesRegex(ValueError, "changed during migration"):
                MIGRATION.migrate(self.config)
        self.assertEqual(edit, self.config.read_bytes())
        self.assertFalse(list(self.root.glob(".omdroid-display-*")))

    @unittest.skipUnless(shutil.which("lua"), "Lua interpreter needed for config reload check")
    def test_config_reload_preserves_dynamic_xwayland_display(self):
        # Run real Lua with just Hyprland's config/env bindings stubbed. XWayland
        # selects DISPLAY before a reload; hl.env must not reset it to the host.
        runner = self.root / "reload.lua"
        runner.write_text('''
local env = { DISPLAY = arg[2], PHOSHDROID_XDISPLAY = ":0" }
hl = { config = function(_) end, env = function(k, v) env[k] = v end }
dofile(arg[1])
dofile(arg[1])
print(env.DISPLAY .. "|" .. env.PHOSHDROID_XDISPLAY)
''')
        self.config.write_bytes(CONFIG)
        def reload(display):
            return subprocess.check_output(["lua", str(runner), str(self.config), display], text=True).strip()
        self.assertEqual(":0|:0", reload(":2"))  # Reproduce the inherited override.
        self.run_migration()
        for display in [":1", ":2", ":8"]:
            self.assertEqual(display + "|:0", reload(display))
        self.config.write_bytes(self.config.read_bytes() + b'hl.env("DISPLAY", ":7")\n')
        self.run_migration()
        self.assertEqual(":7|:0", reload(":2"))

    def test_startup_runs_migration_before_ui_and_keeps_outer_display_for_helpers(self):
        start = (OVERLAY / "start.sh").read_text()
        preflight = OVERLAY / "bin/omdroid-preflight.py"
        migration = start.index('python3 /etc/phoshdroid/bin/omdroid-preflight.py')
        self.assertIn("omdroid-migrate-xwayland.py", preflight.read_text())
        self.assertLess(migration, start.index("bash /etc/phoshdroid/omdroid-ui.sh"))
        self.assertLess(migration, start.index("exec dbus-run-session"))
        # Execute the actual startup stanza with a synthetic home and helper
        # path. Its process must not change the outer X display in the caller.
        stanza = start[migration:start.index("\n", start.index("continuing", migration))]
        stanza = stanza.replace("/etc/phoshdroid/bin/omdroid-preflight.py", str(preflight))
        stanza = stanza.replace('$HOME/.config/hypr/looknfeel.lua', str(self.config))
        self.config.write_bytes(CONFIG)
        result = subprocess.check_output(["bash", "-c", stanza + '\nprintf "display=%s\\n" "$DISPLAY"'],
                                         env=os.environ | {"DISPLAY": ":0", "HOME": str(self.root)}, text=True)
        self.assertIn("display=:0", result)
        self.assertEqual(CONFIG.replace(STOCK, b""), self.config.read_bytes())
        self.assertIn('export DISPLAY=:0', start)
        self.assertIn('fit-x11.py "$DISPLAY"', start)
        self.assertIn('export PHOSHDROID_XDISPLAY="$DISPLAY"', start)


if __name__ == "__main__":
    unittest.main()
