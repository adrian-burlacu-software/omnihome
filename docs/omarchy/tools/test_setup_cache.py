#!/usr/bin/env python3
"""Exercise cached setup against a disposable guest, never the host desktop."""
import os
from pathlib import Path
import shutil
import runpy
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid"


class SetupCacheTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.home = self.root / "home/omarchy"
        self.directory = self.root / "etc/phoshdroid/complete"
        shutil.copytree(SOURCE / "complete", self.directory)
        shutil.copy(SOURCE / "omdroid-ui.sh", self.directory.parent)
        self.binary = self.root / "bin"
        self.usrbin = self.root / "usrbin"
        self.omarchy = self.root / "usr/share/omarchy"
        for path in (self.binary, self.usrbin, self.omarchy / "bin", self.home / ".config/hypr",
                     self.home / ".config/omarchy", self.home / ".config/omdroid"):
            path.mkdir(parents=True, exist_ok=True)
        (self.omarchy / "omdroid-platform").write_text("pinned-1")
        # Also let this suite run independently of the pinned-desktop PR: older
        # helpers still adapt these source files before recognizing that marker.
        replacements = runpy.run_path(str(self.directory / "agents-override.py"))["REPLACEMENTS"]
        for name, pairs in replacements.items():
            target = self.omarchy / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text("\n".join(original for original, _ in pairs) + "\n")
        (self.home / ".config/hypr/looknfeel.lua").write_text("-- user content\n")
        (self.home / ".config/omarchy/shell.json").write_text('{"bar":{"id":"omarchy.bar"}}\n')
        (self.home / ".config/omdroid/ui").write_text("desktop\n")
        self.env = dict(os.environ, HOME=str(self.home), XDG_CONFIG_HOME=str(self.home / ".config"),
                        OMDROID_COMPLETE_DIR=str(self.directory), OMDROID_COMPLETE_BIN=str(self.binary),
                        OMDROID_COMPLETE_USRBIN=str(self.usrbin), OMDROID_COMPLETE_OMARCHY_BIN=str(self.omarchy / "bin"),
                        OMDROID_COMPLETE_REAL_XTE=str(self.root / "real-terminal"),
                        OMDROID_COMPLETE_NVIM="omdroid-test-missing-nvim", OMDROID_COMPLETE_NANO="bash",
                        OMDROID_COMPLETE_LOG=str(self.root / "setup.log"))

    def tearDown(self):
        self.temp.cleanup()

    def run_setup(self, kind="complete", **env):
        script = self.directory / "setup.sh" if kind == "complete" else self.directory.parent / "omdroid-ui.sh"
        if kind == "ui":
            env["OMDROID_ROOT"] = str(self.root)
        command = ["bash", str(script)] if kind == "ui" else ["python3", str(self.directory / "setup-cache.py"), kind, str(script)]
        return subprocess.run(command,
                              env=dict(self.env, **env), text=True, capture_output=True, timeout=15)

    def test_unchanged_setup_is_reused_and_same_size_user_edit_invalidates(self):
        self.assertEqual(0, self.run_setup().returncode)
        self.assertIn("setup: complete unchanged", self.run_setup().stdout)
        target = self.home / ".config/hypr/looknfeel.lua"
        previous = target.stat()
        target.write_text(target.read_text().replace("user content", "edit content"))
        os.utime(target, ns=(previous.st_atime_ns, previous.st_mtime_ns))
        result = self.run_setup()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("setup: complete unchanged", result.stdout)
        self.assertIn("edit content", target.read_text())
        self.assertIn("setup: complete unchanged", self.run_setup().stdout)

    def test_missing_managed_file_and_replaced_link_are_repaired(self):
        self.run_setup()
        menu = self.home / ".config/omarchy/extensions/omarchy-menu.jsonc"
        menu.unlink()
        link = self.binary / "omarchy-system-lock"
        link.unlink()
        link.symlink_to("/different-target")
        result = self.run_setup()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue(menu.is_file())
        self.assertEqual(str(self.directory / "bin/omarchy-system-lock"), os.readlink(link))

    def test_settings_payload_and_helper_changes_invalidate(self):
        self.run_setup()
        result = self.run_setup(OMDROID_COMPLETE_BANNERS="0")
        self.assertNotIn("setup: complete unchanged", result.stdout)
        self.assertNotIn("omdroid complete >>>", (self.home / ".config/hypr/looknfeel.lua").read_text())
        self.run_setup()
        (self.omarchy / "omdroid-platform").write_text("pinned-2")
        self.assertNotIn("setup: complete unchanged", self.run_setup().stdout)
        helper = self.directory / "omdroid-menu-ext.py"
        helper.write_text(helper.read_text() + "\n# new helper revision\n")
        self.assertNotIn("setup: complete unchanged", self.run_setup().stdout)

    def test_new_terminal_and_symlinked_config_edit_invalidate(self):
        self.run_setup()
        terminal = self.root / "real-terminal"
        terminal.write_text("#!/bin/sh\n")
        terminal.chmod(0o755)
        self.assertNotIn("setup: complete unchanged", self.run_setup().stdout)
        self.assertFalse((self.binary / "xdg-terminal-exec").is_symlink())
        look = self.home / ".config/hypr/looknfeel.lua"
        actual = self.root / "custom-look.lua"
        look.rename(actual)
        look.symlink_to(actual)
        self.run_setup()
        actual.write_text(actual.read_text().replace("user content", "edit content"))
        self.assertNotIn("setup: complete unchanged", self.run_setup().stdout)

    def test_failed_setup_is_retried_and_corrupt_cache_is_ignored(self):
        helper = self.directory / "omdroid-menu-ext.py"
        helper.write_text("raise RuntimeError('fixture failure')\n")
        for _ in range(2):
            result = self.run_setup()
            self.assertNotEqual(0, result.returncode)
            self.assertNotIn("setup: complete unchanged", result.stdout)
        shutil.copy(SOURCE / "complete/omdroid-menu-ext.py", helper)
        self.assertEqual(0, self.run_setup().returncode)
        (self.home / ".local/state/omdroid/setup-complete.sha256").write_text("broken\n")
        self.assertNotIn("setup: complete unchanged", self.run_setup().stdout)

    def test_desktop_ui_noop_preserves_user_edits_and_mode_changes(self):
        self.assertEqual(0, self.run_setup("ui").returncode)
        config = self.home / ".config/omarchy/shell.json"
        config.write_text('{"bar":{"id":"custom.bar"}}\n')
        look = self.home / ".config/hypr/looknfeel.lua"
        before = (config.stat().st_mtime_ns, look.stat().st_mtime_ns)
        self.assertEqual(0, self.run_setup("ui").returncode)
        self.assertEqual(before, (config.stat().st_mtime_ns, look.stat().st_mtime_ns))
        self.assertIn("custom.bar", config.read_text())
        (self.home / ".config/omdroid/ui-pin").write_text("mobile")
        self.assertEqual(0, self.run_setup("ui").returncode)
        self.assertIn("omamobile.bar", config.read_text())
        (self.home / ".config/omdroid/ui-pin").write_text("desktop")
        self.assertEqual(0, self.run_setup("ui").returncode)
        self.assertIn("custom.bar", config.read_text())

    def test_escaped_mobile_id_is_removed_in_desktop_mode(self):
        config = self.home / ".config/omarchy/shell.json"
        config.write_text(r'{"bar":{"id":"oma\u006dobile.bar"}}')
        self.assertEqual(0, self.run_setup("ui").returncode)
        self.assertNotIn("bar", config.read_text())

    def test_mobile_ui_and_complete_setup_converge_without_reordering_blocks(self):
        (self.home / ".config/omdroid/ui-pin").write_text("mobile")
        self.assertEqual(0, self.run_setup("ui").returncode)
        self.assertEqual(0, self.run_setup().returncode)
        look = self.home / ".config/hypr/looknfeel.lua"
        before = look.read_bytes()
        modified = look.stat().st_mtime_ns
        for _ in range(2):
            self.assertEqual(0, self.run_setup("ui").returncode)
            self.assertEqual(before, look.read_bytes())
            self.assertEqual(modified, look.stat().st_mtime_ns)
            self.assertIn("setup: complete unchanged", self.run_setup().stdout)

    def test_mobile_reapply_preserves_user_rules_after_the_managed_blocks(self):
        (self.home / ".config/omdroid/ui-pin").write_text("mobile")
        self.run_setup("ui")
        self.run_setup()
        look = self.home / ".config/hypr/looknfeel.lua"
        user_rule = "-- user override\nhl.config({ general = { gaps_out = 8 } })\n"
        look.write_text(look.read_text() + user_rule)
        before = look.read_bytes()
        self.run_setup("ui")
        self.assertEqual(before, look.read_bytes())
        result = self.run_setup()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("setup: complete unchanged", result.stdout)
        self.assertIn(user_rule, look.read_text())
        self.run_setup("ui")
        self.assertIn("setup: complete unchanged", self.run_setup().stdout)
        (self.home / ".config/omdroid/ui-pin").write_text("desktop")
        self.run_setup("ui")
        self.assertNotIn("omdroid mobile ui", look.read_text())
        self.assertIn("omdroid complete", look.read_text())
        self.assertIn(user_rule, look.read_text())

    def test_mobile_animation_change_updates_block_in_place_then_reuses_setup(self):
        (self.home / ".config/omdroid/ui-pin").write_text("mobile")
        self.run_setup("ui")
        self.run_setup()
        look = self.home / ".config/hypr/looknfeel.lua"
        suffix = look.read_text().split("-- <<< omdroid mobile ui <<<", 1)[1]
        self.run_setup("ui", OMDROID_ANIMATIONS="1")
        self.assertNotIn("animations = { enabled = false }", look.read_text())
        self.assertTrue(look.read_text().endswith(suffix))
        result = self.run_setup(OMDROID_ANIMATIONS="1")
        self.assertNotIn("setup: complete unchanged", result.stdout)
        self.run_setup("ui", OMDROID_ANIMATIONS="1")
        self.assertIn("setup: complete unchanged", self.run_setup(OMDROID_ANIMATIONS="1").stdout)


if __name__ == "__main__":
    unittest.main()
