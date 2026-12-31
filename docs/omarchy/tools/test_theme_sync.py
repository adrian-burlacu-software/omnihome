#!/usr/bin/env python3
"""Host harness for complete/omdroid-theme-sync.sh (Home <-> Desktop theme sync)."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "rootfs/overlay/etc/phoshdroid/complete/omdroid-theme-sync.sh"


class ThemeSyncTest(unittest.TestCase):
    def _setup_env(self, tmp: Path):
        home = tmp / "home"
        omarchy = tmp / "omarchy"
        for slug in ("tokyo-night", "matte-black", "starship"):
            (omarchy / "themes" / slug).mkdir(parents=True)
        (home / ".local/state/omarchy/current").mkdir(parents=True)
        (home / ".config/omdroid").mkdir(parents=True)

        calls = tmp / "calls.log"
        fake_set = tmp / "omarchy-theme-set"
        fake_set.write_text(
            "#!/bin/bash\n"
            f'printf "%s:%s\\n" "${{OMARCHY_THEME_HEADLESS:-0}}" "$1" >> "{calls}"\n'
            f'printf "%s\\n" "$1" > "{home}/.local/state/omarchy/current/theme.name"\n'
            'exit 0\n'
        )
        fake_set.chmod(0o755)

        bg_calls = tmp / "bg.log"
        fake_bg = tmp / "omdroid-backgrounds.sh"
        fake_bg.write_text(
            "#!/bin/bash\n"
            f'echo repair >> "{bg_calls}"\n'
            f'touch "{home}/.local/state/omarchy/current/background"\n'
        )
        fake_bg.chmod(0o755)

        env = dict(os.environ)
        env.update(
            HOME=str(home),
            OMARCHY_PATH=str(omarchy),
            OMDROID_THEME_SET_CMD=str(fake_set),
            OMDROID_BACKGROUNDS_SCRIPT=str(fake_bg),
        )
        return home, calls, bg_calls, env

    def test_headless_and_live_sync_idempotency_and_non_reversion(self):
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            home, calls, bg_calls, env = self._setup_env(tmp)
            req = home / ".config/omdroid/theme"
            current = home / ".local/state/omarchy/current/theme.name"
            current.write_text("tokyo-night\n")

            # 1. No request file -> no-op.
            r = subprocess.run(["bash", str(SCRIPT), "--headless"], env=env, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertFalse(calls.exists())

            # 2. Headless request for matte-black -> runs headless omarchy-theme-set + repairs missing bg.
            req.write_text("matte-black 101\n")
            r = subprocess.run(["bash", str(SCRIPT), "--headless"], env=env, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(["1:matte-black"], calls.read_text().splitlines())
            self.assertEqual(["repair"], bg_calls.read_text().splitlines())

            # 3. Same token again -> idempotent no-op even if user switched Desktop to starship!
            current.write_text("starship\n")
            r = subprocess.run(["bash", str(SCRIPT), "--live"], env=env, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(["1:matte-black"], calls.read_text().splitlines())
            self.assertEqual("starship", current.read_text().strip())

            # 4. New Home selection with fresh nonce -> runs live omarchy-theme-set (HEADLESS=0).
            req.write_text("matte-black 102\n")
            r = subprocess.run(["bash", str(SCRIPT), "--live"], env=env, capture_output=True, text=True)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertEqual(["1:matte-black", "0:matte-black"], calls.read_text().splitlines())

            # 5. Invalid slug is rejected safely without calling omarchy-theme-set.
            req.write_text("../etc/passwd 103\n")
            r = subprocess.run(["bash", str(SCRIPT), "--live"], env=env, capture_output=True, text=True)
            self.assertNotEqual(0, r.returncode)
            self.assertEqual(["1:matte-black", "0:matte-black"], calls.read_text().splitlines())


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(ThemeSyncTest)
    res = unittest.TextTestRunner(verbosity=2).run(suite)
    print("VERDICT: PASS" if res.wasSuccessful() else "VERDICT: FAIL")
    raise SystemExit(0 if res.wasSuccessful() else 1)
