#!/usr/bin/env python3
"""Tests for complete/omnihome-pacman.py (the guest's pacman guard), against a fake pacman.

Run: python3 docs/omarchy/tools/test_omnihome_pacman.py
"""
import os
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
GUARD = os.path.join(HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "complete", "omnihome-pacman.py")

# The fake logs every call; -Q prints the installed set; --print prints PLAN.
FAKE = """#!/bin/sh
echo "$*" >> "$LOG"
case " $* " in
  *" -Q "*) printf '%s' "$INSTALLED"; exit 0 ;;
  *" --print "*) [ -n "$PREVIEW_FAIL" ] && { echo "error: target not found: nope" >&2; exit 1; }
                 printf '%s' "$PLAN"; exit 0 ;;
esac
exit 0
"""


class Guard(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.fake = os.path.join(self.dir, "pacman")
        with open(self.fake, "w") as f:
            f.write(FAKE)
        os.chmod(self.fake, 0o755)
        self.sync = os.path.join(self.dir, "sync")
        os.mkdir(self.sync)
        self.log = os.path.join(self.dir, "log")

    def fresh_dbs(self, age_hours=0):
        """The guard's own refresh stamp, age_hours old."""
        t = time.time() - age_hours * 3600
        path = os.path.join(self.dir, "omnihome-refreshed")
        open(path, "w").close()
        os.utime(path, (t, t))

    def run_guard(self, *args, plan="", installed="", env=None, preview_fail=False):
        e = dict(os.environ)
        e.update(
            OMNIHOME_REAL_PACMAN=self.fake,
            OMNIHOME_PACMAN_SYNC_DIR=self.sync,
            LOG=self.log,
            PLAN=plan,
            INSTALLED=installed,
            PREVIEW_FAIL="1" if preview_fail else "",
        )
        e.pop("OMDROID_ALLOW_UPGRADE", None)
        e.update(env or {})
        r = subprocess.run([sys.executable, GUARD] + list(args), capture_output=True, text=True, env=e)
        calls = []
        if os.path.exists(self.log):
            with open(self.log) as f:
                calls = f.read().splitlines()
        return r, calls

    def test_other_operations_pass_through(self):
        for args in (["-Q"], ["-Rns", "foo"], ["-U", "x.pkg.tar.zst"], ["-Ss", "gh"], ["-Si", "gh"], ["-Sy"]):
            os.path.exists(self.log) and os.remove(self.log)
            r, calls = self.run_guard(*args)
            self.assertEqual(r.returncode, 0, args)
            self.assertEqual(calls, [" ".join(args)], args)

    def test_sysupgrade_goes_through_the_tripwire(self):
        # Nothing to hold (the fake knows no upgrades): the upgrade runs, without -y (done first).
        for args, final in ((["-Syu"], "-Su"), (["-Su"], "-Su"), (["-S", "--sysupgrade"], "-S --sysupgrade")):
            self.fresh_dbs()
            os.path.exists(self.log) and os.remove(self.log)
            r, calls = self.run_guard(*args, env={"OMNIHOME_APP_ELF_DIRS": self.dir, "OMNIHOME_APP_LIB_DIRS": self.dir})
            self.assertEqual(r.returncode, 0, (args, r.stderr))
            self.assertEqual(calls[-1], final, args)
            self.assertNotIn("Held back", r.stderr)

    def test_sysupgrade_on_purpose(self):
        r, calls = self.run_guard("-Syu", env={"OMDROID_ALLOW_UPGRADE": "1"})
        self.assertEqual(r.returncode, 0)
        self.assertEqual(calls, ["-Syu"])

    def test_new_packages_install(self):
        self.fresh_dbs()
        r, calls = self.run_guard(
            "-S", "--noconfirm", "github-cli",
            plan="mailcap 2.1.54-2\ngithub-cli 2.106.0-1\n",
            installed="glibc 2.42-1\n",
        )
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(calls[0], "-S --noconfirm github-cli --print --print-format %n %v --noconfirm")
        self.assertEqual(calls[1], "-Q -- github-cli mailcap")
        self.assertEqual(calls[-1], "-S --noconfirm github-cli")

    def test_upgrading_an_installed_package_is_refused(self):
        self.fresh_dbs()
        r, calls = self.run_guard(
            "-S", "foo",
            plan="glibc 2.43-2\nfoo 1.0-1\n",
            installed="glibc 2.42-1\n",
        )
        self.assertEqual(r.returncode, 1)
        self.assertIn("could not satisfy dependencies", r.stderr)
        self.assertIn("glibc 2.42-1 -> 2.43-2", r.stderr)
        self.assertNotIn("-S foo", calls)

    def test_same_version_reinstall_is_fine(self):
        self.fresh_dbs()
        r, calls = self.run_guard("-S", "foo", plan="foo 1.0-1\n", installed="foo 1.0-1\n")
        self.assertEqual(r.returncode, 0)
        self.assertEqual(calls[-1], "-S foo")

    def test_upgrade_on_purpose(self):
        self.fresh_dbs()
        r, calls = self.run_guard(
            "-S", "foo", plan="glibc 2.43-2\n", installed="glibc 2.42-1\n",
            env={"OMDROID_ALLOW_UPGRADE": "1"},
        )
        self.assertEqual(r.returncode, 0)
        self.assertEqual(calls[-1], "-S foo")

    def test_stale_databases_are_refreshed_first(self):
        self.fresh_dbs(age_hours=30)
        r, calls = self.run_guard("-S", "foo", plan="foo 1.0-1\n")
        self.assertEqual(r.returncode, 0)
        self.assertEqual(calls[0], "-Syy")
        self.assertEqual(calls[-1], "-S foo")
        # The refresh restamps, so the next install does not download again.
        os.remove(self.log)
        r, calls = self.run_guard("-S", "foo", plan="foo 1.0-1\n")
        self.assertNotIn("-Syy", calls)

    def test_never_refreshed_means_refresh(self):
        r, calls = self.run_guard("-S", "foo", plan="foo 1.0-1\n")
        self.assertEqual(calls[0], "-Syy")
        self.assertTrue(os.path.exists(os.path.join(self.dir, "omnihome-refreshed")))

    def test_y_is_done_first_and_stripped(self):
        self.fresh_dbs()
        r, calls = self.run_guard("-Sy", "--needed", "foo", plan="foo 1.0-1\n")
        self.assertEqual(calls[0], "-Syy")
        self.assertEqual(calls[-1], "-S --needed foo")
        os.remove(self.log)
        r, calls = self.run_guard("-Syy", "foo", plan="foo 1.0-1\n")
        self.assertEqual(calls[0], "-Syy")
        self.assertEqual(calls[-1], "-S foo")
        os.remove(self.log)
        r, calls = self.run_guard("--sync", "--refresh", "foo", plan="foo 1.0-1\n")
        self.assertEqual(calls[0], "-Syy")
        self.assertEqual(calls[-1], "--sync foo")

    def test_a_failed_preview_reports_pacmans_error(self):
        self.fresh_dbs()
        r, calls = self.run_guard("-S", "nope", preview_fail=True)
        self.assertEqual(r.returncode, 1)
        self.assertIn("target not found", r.stderr)
        self.assertEqual(len(calls), 1)

    def test_option_values_are_not_targets(self):
        self.fresh_dbs()
        r, calls = self.run_guard("-S", "--overwrite", "/usr/*", "--config", "/etc/pacman.conf")
        # No targets: straight through.
        self.assertEqual(calls, ["-S --overwrite /usr/* --config /etc/pacman.conf"])


if __name__ == "__main__":
    unittest.main()
