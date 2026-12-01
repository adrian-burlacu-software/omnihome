#!/usr/bin/env python3
"""Checks share/session-start.sh — the bookmark that puts the phone's storage in the file manager.

This is the one part of shared storage that lives in the guest and could break silently: the host
can bind /sdcard at ~/Phone and the file manager still show nothing, or worse, the hook could eat a
bookmark the owner wrote by hand. The hook has a dry-run contract (OMDROID_ROOT, OMARCHY_SHARE), so
it runs here against a scratch guest tree with no device and no Android.

Checks:
  1. sharing on adds exactly one line for our URI, labelled Omdroid Phone
  2. the owner's own bookmark is untouched
  3. a second run changes nothing (idempotent)
  4. sharing off removes only our line, and the owner's line survives
  5. a line the owner edited keeps the owner's label and is not removed

usage: share-hook-test.py [-v]
"""

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
HOOK = os.path.join(REPO, "rootfs", "overlay", "etc", "phoshdroid", "share", "session-start.sh")
# Mutable so the harness can be pointed at a broken copy to prove it fails (see --hook).
HOOK_PATH = [HOOK]
URI = "file:///home/omarchy/Phone"
OWNER_LINE = "file:///home/omarchy/Documents Documents"


class Scratch:
    """A throwaway guest tree: <root>/home/omarchy with a bookmarks file the owner already uses."""

    def __init__(self):
        self.root = tempfile.mkdtemp(prefix="share-hook-")
        self.home = os.path.join(self.root, "home", "omarchy")
        self.bookmarks = os.path.join(self.home, ".config", "gtk-3.0", "bookmarks")
        os.makedirs(os.path.dirname(self.bookmarks))
        os.makedirs(os.path.join(self.root, "etc", "phoshdroid"), exist_ok=True)
        with open(self.bookmarks, "w") as f:
            f.write(OWNER_LINE + "\n")

    def run(self, share):
        env = dict(os.environ)
        env.update({"OMDROID_ROOT": self.root, "OMARCHY_SHARE": share})
        proc = subprocess.run(["bash", HOOK_PATH[0]], env=env, capture_output=True, text=True,
                              timeout=60)
        return proc

    def lines(self):
        try:
            with open(self.bookmarks) as f:
                return [ln.rstrip("\n") for ln in f if ln.strip()]
        except FileNotFoundError:
            return []

    def ours(self):
        return [ln for ln in self.lines() if ln.split(" ")[0] == URI]

    def close(self):
        shutil.rmtree(self.root, ignore_errors=True)


class ShareHook(unittest.TestCase):
    def setUp(self):
        self.s = Scratch()

    def tearDown(self):
        self.s.close()

    def test_sharing_on_adds_one_labelled_line(self):
        proc = self.s.run("storage")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(self.s.ours(), [f"{URI} Omdroid Phone"])

    def test_owner_bookmark_is_untouched(self):
        self.s.run("storage")
        self.assertIn(OWNER_LINE, self.s.lines())

    def test_second_run_is_idempotent(self):
        self.s.run("storage")
        self.s.run("storage")
        self.assertEqual(len(self.s.ours()), 1)

    def test_sharing_off_removes_only_our_line(self):
        self.s.run("storage")
        proc = self.s.run("off")
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertEqual(self.s.ours(), [])
        self.assertIn(OWNER_LINE, self.s.lines())

    def test_an_edited_line_keeps_the_owner_label(self):
        self.s.run("storage")
        with open(self.s.bookmarks, "w") as f:
            f.write(OWNER_LINE + "\n" + f"{URI} My phone\n")
        self.s.run("off")
        self.assertIn(f"{URI} My phone", self.s.lines())

    def test_off_with_no_bookmarks_file_is_not_an_error(self):
        os.unlink(self.s.bookmarks)
        proc = self.s.run("off")
        self.assertEqual(proc.returncode, 0, proc.stderr)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("-v", "--verbose", action="store_true")
    ap.add_argument("--hook", help="test this hook instead of the shipped one (used to prove the "
                                   "harness can fail)")
    args, rest = ap.parse_known_args()
    if args.hook:
        HOOK_PATH[0] = args.hook
    if not os.path.isfile(HOOK_PATH[0]):
        print(f"VERDICT: FAIL hook not found at {HOOK_PATH[0]}")
        return 2
    prog = unittest.main(argv=[sys.argv[0]] + rest, exit=False,
                          verbosity=2 if args.verbose else 1)
    ok = prog.result.wasSuccessful()
    print("VERDICT: PASS" if ok else "VERDICT: FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
