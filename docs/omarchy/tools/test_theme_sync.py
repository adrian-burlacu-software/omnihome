#!/usr/bin/env python3
"""Host harness for complete/omdroid-theme-sync.sh (Home <-> Desktop theme sync)."""
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "rootfs/overlay/etc/phoshdroid/complete/omdroid-theme-sync.sh"
WATCH = ROOT / "rootfs/overlay/etc/phoshdroid/omarchy-watch.py"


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

    def test_watch_live_sync_sets_hyprland_signature_and_inner_wayland_display(self):
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            runtime = tmp / "runtime"
            runtime.mkdir()
            (runtime / "wayland-omarchy").touch()
            (runtime / "wayland-1").touch()
            (runtime / "wayland-1.lock").touch()

            req = tmp / "theme"
            applied = tmp / "theme-synced"
            env_dump = tmp / "env.dump"
            fake_sync = tmp / "fake-sync.sh"
            fake_sync.write_text(
                "#!/bin/bash\n"
                f'printf "%s|%s|%s\\n" "$1" "${{HYPRLAND_INSTANCE_SIGNATURE:-}}" "${{WAYLAND_DISPLAY:-}}" > "{env_dump}"\n'
                f'cat "{req}" > "{applied}"\n'
            )
            fake_sync.chmod(0o755)
            req.write_text("starship 201\n")

            old_env = dict(os.environ)
            try:
                os.environ["XDG_RUNTIME_DIR"] = str(runtime)
                os.environ["WAYLAND_DISPLAY"] = "wayland-omarchy"
                os.environ.pop("HYPRLAND_INSTANCE_SIGNATURE", None)
                os.environ["OMARCHY_WATCH_LOG"] = str(tmp / "watch.log")
                os.environ["OMDROID_WATCH_THEME_FILE"] = str(req)
                os.environ["OMDROID_WATCH_THEME_APPLIED"] = str(applied)
                os.environ["OMDROID_WATCH_THEME_SCRIPT"] = str(fake_sync)

                spec = importlib.util.spec_from_file_location("omarchy_watch_test", WATCH)
                mod = importlib.util.module_from_spec(spec)
                spec.loader.exec_module(mod)

                self.assertTrue(mod.sync_theme_if_needed("sig-abc-123"))
                self.assertEqual("--live|sig-abc-123|wayland-1", env_dump.read_text().strip())
                # Second tick with identical stat is a no-op.
                self.assertFalse(mod.sync_theme_if_needed("sig-abc-123"))
            finally:
                os.environ.clear()
                os.environ.update(old_env)


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(ThemeSyncTest)
    res = unittest.TextTestRunner(verbosity=2).run(suite)
    print("VERDICT: PASS" if res.wasSuccessful() else "VERDICT: FAIL")
    raise SystemExit(0 if res.wasSuccessful() else 1)
