#!/usr/bin/env python3
"""Check migration safety and that login initialization never runs VapourSynth."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
MIGRATE = ROOT / "rootfs/overlay/etc/phoshdroid/bin/omdroid-vapoursynth-profile.sh"
STOCK = "export VSSCRIPT_PATH=$(vapoursynth get-vsscript)\n"


class VapourSynthProfileTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.profile = self.root / "etc/profile.d/vapoursynth.sh"
        self.profile.parent.mkdir(parents=True)
        self.profile.write_text(STOCK)
        self.profile.chmod(0o640)
        self.library = self.root / "usr/lib/libvapoursynth-script.so"
        self.library.parent.mkdir(parents=True)
        target = self.library.parent / "python-test/site-packages/vapoursynth/libvsscript.so"
        target.parent.mkdir(parents=True)
        target.touch()
        self.library.symlink_to(target.relative_to(self.library.parent))

    def migrate(self):
        return subprocess.run(["bash", str(MIGRATE), str(self.root)],
                              capture_output=True, text=True, check=True)

    def source_profile(self, override=None):
        # A stub catches even calls whose failures are masked by export.
        marker = self.root / "vapoursynth-was-called"
        script = '''vapoursynth() { printf called > "$MARKER"; return 91; }
. "$PROFILE"
printf '%s' "$VSSCRIPT_PATH"
'''
        env = dict(os.environ, PROFILE=str(self.profile), MARKER=str(marker))
        env.pop("VSSCRIPT_PATH", None)
        if override is not None:
            env["VSSCRIPT_PATH"] = override
        for shell in ["bash", "sh"]:
            result = subprocess.run([shell, "-c", script], env=env, check=True,
                                    capture_output=True, text=True)
            self.assertEqual(override or "/usr/lib/libvapoursynth-script.so", result.stdout)
            self.assertFalse(marker.exists(), f"{shell} invoked the CLI")

    def test_stock_profile_is_migrated_without_changing_its_mode(self):
        self.migrate()
        self.assertEqual(0o640, self.profile.stat().st_mode & 0o777)
        self.source_profile()
        self.source_profile("/custom environment/libvsscript.so")

    def test_repeated_startup_does_not_rewrite_the_profile(self):
        self.migrate()
        before = self.profile.stat()
        content = self.profile.read_bytes()
        self.migrate()
        self.assertEqual(content, self.profile.read_bytes())
        self.assertEqual(before.st_ino, self.profile.stat().st_ino)
        self.assertEqual(before.st_mtime_ns, self.profile.stat().st_mtime_ns)

    def test_custom_or_newer_package_profile_is_preserved(self):
        for content in ["# custom\n" + STOCK, "export VSSCRIPT_PATH=/custom/lib.so\n", ""]:
            self.profile.write_text(content)
            self.migrate()
            self.assertEqual(content, self.profile.read_text())

    def test_missing_library_or_profile_is_left_alone(self):
        self.library.unlink()
        self.migrate()
        self.assertEqual(STOCK, self.profile.read_text())
        self.profile.unlink()
        self.migrate()
        self.assertFalse(self.profile.exists())

    def test_user_managed_profile_symlink_is_preserved(self):
        target = self.profile.with_suffix(".custom")
        self.profile.rename(target)
        self.profile.symlink_to(target.name)
        self.migrate()
        self.assertTrue(self.profile.is_symlink())
        self.assertEqual(STOCK, target.read_text())


if __name__ == "__main__":
    unittest.main()
