#!/usr/bin/env python3
"""Tests for the tripwire in complete/omnihome-pacman.py: a system upgrade holds back what would
break Omnihome's graphics and upgrades the rest.

The fake pacman models a repository: UPGRADES (name -> [installed, new]), BREAKS (name -> the
error pacman gives when that package's upgrade takes away a library version the graphics package
needs) and NEEDS (name -> a package its new version needs upgraded too).

Run: python3 docs/omarchy/tools/test_omnihome_tripwire.py
"""
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
GUARD = os.path.join(HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "complete", "omnihome-pacman.py")

FAKE = r'''#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
with open(os.environ["LOG"], "a") as log:
    log.write(" ".join(args) + "\n")
model = json.loads(os.environ["MODEL"])
ups = model.get("upgrades", {})
if args[:1] == ["-Qu"]:
    for name, (old, new) in sorted(ups.items()):
        print("%s %s -> %s" % (name, old, new))
    sys.exit(0)
if "--print" in args:
    ignored = set()
    if "--ignore" in args:
        ignored = set(args[args.index("--ignore") + 1].split(","))
    for name in sorted(ups):
        if name in ignored:
            continue
        if name in model.get("breaks", {}):
            # As pacman does: the error on stderr, its reasons (":: ...") on stdout.
            sys.stderr.write("error: failed to prepare transaction (could not satisfy dependencies)\n")
            print(":: " + model["breaks"][name])
            sys.exit(1)
        need = model.get("needs", {}).get(name)
        if need and need in ignored:
            sys.stderr.write("error: failed to prepare transaction (could not satisfy dependencies)\n")
            print(":: unable to satisfy dependency '%s' required by %s" % (model["needs_dep"][name], name))
            sys.exit(1)
    for name in sorted(ups):
        if name not in ignored:
            print(name, ups[name][1])
    sys.exit(0)
sys.exit(0)
'''


def desc(name, version, provides=()):
    text = "%%NAME%%\n%s\n\n%%VERSION%%\n%s\n\n" % (name, version)
    if provides:
        text += "%PROVIDES%\n" + "\n".join(provides) + "\n\n"
    return text


class Tripwire(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.fake = os.path.join(self.dir, "pacman")
        with open(self.fake, "w") as f:
            f.write(FAKE)
        os.chmod(self.fake, 0o755)
        self.sync = os.path.join(self.dir, "sync")
        self.local = os.path.join(self.dir, "local")
        self.app = os.path.join(self.dir, "app")
        for d in (self.sync, self.local, self.app):
            os.mkdir(d)
        self.log = os.path.join(self.dir, "log")
        open(os.path.join(self.dir, "omnihome-refreshed"), "w").close()

    def install(self, name, version, provides=()):
        d = os.path.join(self.local, "%s-%s" % (name, version))
        os.mkdir(d)
        with open(os.path.join(d, "desc"), "w") as f:
            f.write(desc(name, version, provides))

    def repo(self, packages):
        """A sync database `core.db` with (name, version, provides) entries."""
        with tarfile.open(os.path.join(self.sync, "core.db"), "w:gz") as tar:
            for name, version, provides in packages:
                data = desc(name, version, provides).encode()
                info = tarfile.TarInfo("%s-%s/desc" % (name, version))
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))

    def run_guard(self, *args, model):
        env = dict(os.environ)
        env.pop("OMDROID_ALLOW_UPGRADE", None)
        env.update(
            OMNIHOME_REAL_PACMAN=self.fake,
            OMNIHOME_PACMAN_SYNC_DIR=self.sync,
            OMNIHOME_PACMAN_LOCAL_DIR=self.local,
            OMNIHOME_APP_ELF_DIRS=self.app,
            OMNIHOME_APP_LIB_DIRS=self.app,
            OMNIHOME_PACMAN_CONF=os.path.join(self.dir, "none.conf"),
            LOG=self.log,
            MODEL=json.dumps(model),
        )
        r = subprocess.run([sys.executable, GUARD] + list(args), capture_output=True, text=True, env=env)
        with open(self.log) as f:
            calls = f.read().splitlines()
        return r, calls

    def test_an_upgrade_the_graphics_package_rejects_is_held_and_the_rest_goes_through(self):
        self.install("hyprutils", "0.14.4-1", ["libhyprutils.so=13-64"])
        self.install("btop", "1.4.8-1")
        model = {
            "upgrades": {"hyprutils": ["0.14.4-1", "0.15.0-1"], "btop": ["1.4.8-1", "1.4.9-1"]},
            "breaks": {"hyprutils": "installing hyprutils (0.15.0-1) breaks dependency 'libhyprutils.so=13-64' required by omdroid-graphics-runtime"},
        }
        r, calls = self.run_guard("-Su", "--noconfirm", model=model)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("Held back", r.stderr)
        self.assertIn("hyprutils (omdroid-graphics-runtime needs libhyprutils.so=13-64)", r.stderr)
        self.assertEqual(calls[-1], "-Su --noconfirm --ignore hyprutils")

    def test_a_package_needing_a_held_one_is_held_too(self):
        self.install("hyprutils", "0.14.4-1", ["libhyprutils.so=13-64"])
        self.install("hyprlang", "0.6.8-5")
        model = {
            "upgrades": {"hyprutils": ["0.14.4-1", "0.15.0-1"], "hyprlang": ["0.6.8-5", "0.6.9-1"]},
            "breaks": {"hyprutils": "installing hyprutils (0.15.0-1) breaks dependency 'libhyprutils.so=13-64' required by omdroid-graphics-runtime"},
            "needs": {"hyprlang": "hyprutils"},
            "needs_dep": {"hyprlang": "libhyprutils.so=14-64"},
        }
        r, calls = self.run_guard("-Su", model=model)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(calls[-1], "-Su --ignore hyprlang,hyprutils")
        self.assertIn("hyprlang (its new version needs libhyprutils.so=14-64", r.stderr)

    def test_the_apps_own_binaries_hold_a_package_whose_soname_goes_away(self):
        # A real ELF that needs libc.so.6, as one of the app's binaries.
        shutil.copy("/bin/true", os.path.join(self.app, "tool"))
        self.install("glibc", "2.43-2", ["libc.so=6-64"])
        self.install("btop", "1.4.8-1")
        self.repo([("glibc", "3.0-1", ["libc.so=7-64"]), ("btop", "1.4.9-1", [])])
        model = {"upgrades": {"glibc": ["2.43-2", "3.0-1"], "btop": ["1.4.8-1", "1.4.9-1"]}}
        r, calls = self.run_guard("-Su", model=model)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("glibc (tool needs libc.so.6)", r.stderr)
        self.assertEqual(calls[-1], "-Su --ignore glibc")

    def test_a_soname_the_new_version_keeps_is_fine(self):
        shutil.copy("/bin/true", os.path.join(self.app, "tool"))
        self.install("glibc", "2.43-2", ["libc.so=6-64"])
        self.repo([("glibc", "2.44-1", ["libc.so=6-64"])])
        r, calls = self.run_guard("-Su", model={"upgrades": {"glibc": ["2.43-2", "2.44-1"]}})
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn("Held back", r.stderr)
        self.assertEqual(calls[-1], "-Su")

    def test_an_unexplained_failure_changes_nothing(self):
        self.install("foo", "1-1")
        model = {"upgrades": {"foo": ["1-1", "2-1"]}, "breaks": {"foo": "error: failed to prepare transaction (conflicting files)"}}
        r, calls = self.run_guard("-Su", model=model)
        self.assertEqual(r.returncode, 1)
        self.assertIn("Nothing was changed", r.stderr)
        self.assertNotIn("-Su", [c for c in calls if "--print" not in c and c != "-Qu"])

    def test_y_refreshes_first(self):
        r, calls = self.run_guard("-Syu", model={"upgrades": {}})
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(calls[0], "-Syy")
        self.assertEqual(calls[-1], "-Su")


if __name__ == "__main__":
    unittest.main()
