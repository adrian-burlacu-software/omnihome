#!/usr/bin/env python3
"""Tests for live Omarchy updates, complete/omnihome-omarchy-update.py: a newer `omarchy` in the
repository is prepared from its verified source with Omnihome's patches, or nothing changes.

Everything is local: the repository is a directory served as file:// (curl reads it), the
signature check is a stand-in that accepts or refuses, and the "release" is a small tree.

Run: python3 docs/omarchy/tools/test_omnihome_omarchy_update.py
"""
import io
import json
import os
import subprocess
import sys
import tarfile
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
UPDATER = os.path.join(HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "complete",
                       "omnihome-omarchy-update.py")

RELEASE = {
    "bin/omarchy": "#!/bin/bash\necho omarchy\n",
    "bin/omarchy-update": "#!/bin/bash\necho update\n",
    "shell/shell.qml": "import QtQuick\nItem {}\n",
    "default/hypr/hyprland.lua": "-- not in the omarchy package\n",
}

PATCH = """diff --git a/bin/omarchy-update b/bin/omarchy-update
--- a/bin/omarchy-update
+++ b/bin/omarchy-update
@@ -1,2 +1,2 @@
 #!/bin/bash
-echo update
+echo android update
"""


def add(tar, name, data, mode=0o644, link=None):
    info = tarfile.TarInfo(name)
    if link is not None:
        info.type, info.linkname = tarfile.SYMTYPE, link
        tar.addfile(info)
        return
    info.size, info.mode = len(data), mode
    tar.addfile(info, io.BytesIO(data))


class LiveUpdate(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        t = self.tmp.name
        self.share = os.path.join(t, "share")
        live = os.path.join(self.share, "omarchy")
        os.makedirs(os.path.join(live, "bin"))
        for name, text in {"omdroid-release.json": json.dumps({"version": "4.6.0"}),
                           ".omdroid-desktop-id": "apkdesktop\n", "omdroid-platform": "2\n",
                           "omdroid-qml-imports.json": json.dumps({"qtquick_version": "6.11"})}.items():
            with open(os.path.join(live, name), "w") as fh:
                fh.write(text)
        self.repo = os.path.join(t, "repo")
        self.sync = os.path.join(t, "sync")
        self.patches = os.path.join(t, "patches")
        self.plugin = os.path.join(t, "omdroid.android")
        for d in (self.repo, self.sync, self.patches, self.plugin):
            os.makedirs(d)
        with open(os.path.join(self.plugin, "AndroidState.qml"), "w") as fh:
            fh.write("import QtQuick\nItem {}\n")
        with open(os.path.join(self.patches, "0001-android.patch"), "w") as fh:
            fh.write(PATCH)
        self.conf = os.path.join(t, "pacman.conf")
        with open(self.conf, "w") as fh:
            fh.write("[options]\n[omarchy]\nServer = file://%s/$arch\n" % self.repo)
        self.key = os.path.join(t, "pacman-key")
        self.signature(True)
        self.publish("4.6.3-1")

    def tearDown(self):
        self.tmp.cleanup()

    def signature(self, good):
        with open(self.key, "w") as fh:
            fh.write("#!/bin/sh\nexit %d\n" % (0 if good else 1))
        os.chmod(self.key, 0o755)

    def publish(self, pkgver, package_text=None, source_text=None):
        """The repository database, the signed package and the tag's source archive."""
        upstream = pkgver.rsplit("-", 1)[0]
        source = dict(RELEASE, **(source_text or {}))
        archive = os.path.join(self.repo, "v%s.tar.gz" % upstream)
        with tarfile.open(archive, "w:gz") as tar:
            for name, text in source.items():
                add(tar, "omarchy-%s/%s" % (upstream, name), text.encode(), 0o755 if name.startswith("bin/") else 0o644)
        os.makedirs(os.path.join(self.repo, "aarch64"), exist_ok=True)
        filename = "omarchy-%s-aarch64.pkg.tar.gz" % pkgver
        pkg = os.path.join(self.repo, "aarch64", filename)
        with tarfile.open(pkg, "w:gz") as tar:
            # As Omarchy packages it: scripts in /usr/bin, linked from /usr/share/omarchy/bin.
            for name, text in RELEASE.items():
                if name.startswith("default/"):
                    continue
                text = (package_text or {}).get(name, text)
                if name.startswith("bin/"):
                    add(tar, "usr/bin/" + name[4:], text.encode(), 0o755)
                    add(tar, "usr/share/omarchy/" + name, b"", link="/usr/bin/" + name[4:])
                else:
                    add(tar, "usr/share/omarchy/" + name, text.encode())
        with open(pkg + ".sig", "wb") as fh:
            fh.write(b"sig")
        digest = subprocess.run(["sha256sum", pkg], capture_output=True, text=True).stdout.split()[0]
        desc = "%%NAME%%\nomarchy\n\n%%VERSION%%\n%s\n\n%%FILENAME%%\n%s\n\n%%ARCH%%\naarch64\n\n%%SHA256SUM%%\n%s\n" % (
            pkgver, filename, digest)
        with tarfile.open(os.path.join(self.sync, "omarchy.db"), "w:gz") as tar:
            add(tar, "omarchy-%s/desc" % pkgver, desc.encode())
        self.source_url = "file://%s/v{version}.tar.gz" % self.repo

    def run_update(self):
        env = dict(os.environ, OMNIHOME_LIVE_SHARE=self.share, OMNIHOME_LIVE_PATCHES=self.patches,
                   OMNIHOME_LIVE_ANDROID_PLUGIN=self.plugin, OMNIHOME_PACMAN_SYNC_DIR=self.sync,
                   OMNIHOME_PACMAN_CONF=self.conf, OMNIHOME_PACMAN_KEY=self.key,
                   OMNIHOME_LIVE_SOURCE_URL=self.source_url)
        p = subprocess.run([sys.executable, UPDATER], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        return p.stdout

    @property
    def stage(self):
        return os.path.join(self.share, ".omnihome-live-stage")

    def read(self, *parts):
        with open(os.path.join(*parts)) as fh:
            return fh.read()

    def test_a_newer_release_is_prepared_with_the_patches(self):
        out = self.run_update()
        self.assertIn("Omarchy 4.6.3 is ready", out)
        self.assertEqual(self.read(self.stage, "bin/omarchy-update"), "#!/bin/bash\necho android update\n")
        self.assertEqual(self.read(self.stage, "shell/shell.qml"), "import QtQuick 6.11\nItem {}\n")
        self.assertTrue(os.path.isfile(os.path.join(self.stage, "shell/Android/AndroidState.qml")))
        # Built on this APK's desktop, so the app swaps it in (DesktopUpdate.applyLive).
        self.assertEqual(self.read(self.stage, ".omdroid-desktop-id"), "apkdesktop\n")
        version, series = self.read(self.stage, ".omnihome-live").split()
        self.assertEqual(version, "4.6.3")
        self.assertEqual(json.loads(self.read(self.stage, "omdroid-release.json"))["version"], "4.6.3")
        self.assertFalse(os.path.exists(os.path.join(self.share, ".omnihome-live-work")))
        # The running desktop is untouched.
        self.assertEqual(json.loads(self.read(self.share, "omarchy", "omdroid-release.json"))["version"], "4.6.0")
        self.assertIn("is ready and starts", self.run_update())

    def test_a_patch_that_does_not_apply_changes_nothing(self):
        self.publish("4.6.3-1", source_text={"bin/omarchy-update": "#!/bin/bash\necho rewritten\n"},
                     package_text={"bin/omarchy-update": "#!/bin/bash\necho rewritten\n"})
        out = self.run_update()
        self.assertIn("patch 0001-android.patch does not apply", out)
        self.assertIn("stays on Omarchy 4.6.0", out)
        self.assertFalse(os.path.exists(self.stage))

    def test_a_source_unlike_the_signed_package_is_refused(self):
        self.publish("4.6.3-1", source_text={"bin/omarchy": "#!/bin/bash\necho tampered\n"})
        out = self.run_update()
        self.assertIn("does not match Omarchy's signed package (bin/omarchy)", out)
        self.assertFalse(os.path.exists(self.stage))

    def test_a_bad_signature_is_refused(self):
        self.signature(False)
        out = self.run_update()
        self.assertIn("no valid signature", out)
        self.assertFalse(os.path.exists(self.stage))

    def test_nothing_newer_means_nothing_to_do(self):
        self.publish("4.6.0-2")
        self.assertIn("Omarchy 4.6.0 is the newest", self.run_update())
        self.assertFalse(os.path.exists(self.stage))

    def test_a_release_that_failed_to_start_is_skipped(self):
        self.run_update()
        mark = self.read(self.stage, ".omnihome-live").strip()
        # What the app writes when the swapped-in tree never drew the desktop.
        with open(os.path.join(self.share, ".omnihome-live-rejected"), "w") as fh:
            fh.write(mark + "\n")
        out = self.run_update()
        self.assertIn("did not start the desktop last time", out)

    def test_previous_puts_back_the_kept_release_and_sets_the_new_one_aside(self):
        self.run_update()
        # What the app does on the next start and once the desktop has drawn: the staged tree
        # goes live, the one it replaced is kept (DesktopUpdate.applyLive and confirmBoot).
        live, kept = os.path.join(self.share, "omarchy"), os.path.join(self.share, ".omnihome-live-kept")
        os.rename(live, kept)
        os.rename(self.stage, live)
        with open(os.path.join(kept, "bin/omarchy"), "w") as fh:
            fh.write("#!/bin/bash\n")
        new_mark = self.read(live, ".omnihome-live").strip()
        out = self.run_update_args("--previous")
        self.assertIn("Omarchy 4.6.0 comes back", out)
        self.assertEqual(self.read(self.stage, ".omnihome-live"), "4.6.0 app\n")
        self.assertFalse(os.path.exists(kept))
        self.assertEqual(self.read(self.share, ".omnihome-live-rejected").strip(), new_mark)

    def test_previous_without_a_kept_release_changes_nothing(self):
        self.assertIn("no previous Omarchy kept", self.run_update_args("--previous"))
        self.assertFalse(os.path.exists(self.stage))

    def run_update_args(self, *args):
        env = dict(os.environ, OMNIHOME_LIVE_SHARE=self.share, OMNIHOME_LIVE_PATCHES=self.patches,
                   OMNIHOME_LIVE_ANDROID_PLUGIN=self.plugin, OMNIHOME_PACMAN_SYNC_DIR=self.sync,
                   OMNIHOME_PACMAN_CONF=self.conf, OMNIHOME_PACMAN_KEY=self.key,
                   OMNIHOME_LIVE_SOURCE_URL=self.source_url)
        p = subprocess.run([sys.executable, UPDATER, *args], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        return p.stdout


if __name__ == "__main__":
    unittest.main()
