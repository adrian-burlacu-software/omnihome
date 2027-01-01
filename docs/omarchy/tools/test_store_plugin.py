#!/usr/bin/env python3
"""Integration & invariant tests for the omdroid.store Quickshell plugin."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[3]
OVERLAY = REPO / "rootfs/overlay/etc/phoshdroid"
STORE_DIR = OVERLAY / "omamobile/plugins/omdroid.store"
UI_SCRIPT = OVERLAY / "omdroid-ui.sh"
INDEX_SCRIPT = OVERLAY / "omarchy-plugin-index.sh"
MENU_EXT = OVERLAY / "complete/omdroid-menu-ext.py"
PACKAGE_DESKTOP = REPO / "rootfs/package-desktop.py"


class StorePluginTest(unittest.TestCase):
    def test_manifest_catalog_and_desktop_files(self):
        manifest = json.loads((STORE_DIR / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["id"], "omdroid.store")
        self.assertIn("panel", manifest["kinds"])
        self.assertEqual(manifest["entryPoints"]["panel"], "Store.qml")
        self.assertTrue((STORE_DIR / "Store.qml").is_file())
        self.assertTrue((STORE_DIR / "StoreView.qml").is_file())
        self.assertTrue((STORE_DIR / "StoreWindow.qml").is_file())
        self.assertTrue((STORE_DIR / "StoreModel.js").is_file())
        self.assertTrue((STORE_DIR / "store-backend.py").is_file())
        self.assertTrue(os.access(STORE_DIR / "store-backend.py", os.X_OK))
        self.assertTrue((STORE_DIR / "omdroid-store.svg").is_file())

        desktop = (STORE_DIR / "omdroid-store.desktop").read_text(encoding="utf-8")
        self.assertIn("Exec=omarchy-shell shell summon omdroid.store '{}'", desktop)
        self.assertIn("Icon=omdroid-store", desktop)

        catalog = json.loads((STORE_DIR / "catalog.json").read_text(encoding="utf-8"))
        cat_ids = {c["id"] for c in catalog["categories"]}
        self.assertIn("all", cat_ids)
        featured = catalog["featured"]
        self.assertGreaterEqual(len(featured), 20)
        seen_ids = set()
        for item in featured:
            self.assertNotIn(item["id"], seen_ids)
            seen_ids.add(item["id"])
            self.assertIn(item["category"], cat_ids)
            self.assertTrue(re.fullmatch(r"[a-z0-9@._+][a-z0-9@._+-]*", item["id"]), item["id"])
        webapps = catalog["webapps"]
        self.assertGreaterEqual(len(webapps), 10)
        for wa in webapps:
            self.assertTrue(wa["url"].startswith("https://"), wa)

    def test_qml_invariants_and_overlay_rewrite(self):
        qml = (STORE_DIR / "Store.qml").read_text(encoding="utf-8")
        # Must not trigger proot ScreencopyView crash or invalid Quickshell/Style APIs
        self.assertNotIn("ScreencopyView", qml)
        self.assertNotIn("WlrLayershell.exclusionMode", qml)
        self.assertNotIn("Style.font.small", qml)
        self.assertNotIn("Quickshell.execDetached", qml)
        self.assertNotIn("/usr/bin/omamobile-", qml)
        # Unmapped when closed for 0 MiB wl_shm idle
        self.assertIn("visible: root.opened", qml)
        self.assertIn("exclusionMode: ExclusionMode.Normal", qml)
        # Typed IpcHandler functions for Quickshell reflector
        self.assertIn("function summon(payload: string): string", qml)
        self.assertIn("function status(): string", qml)
        # All Text items use PlainText to prevent markup injection from package descriptions
        self.assertNotIn("Text.RichText", qml)
        self.assertNotIn("Text.StyledText", qml)

        for name in ("StoreView.qml", "StoreWindow.qml"):
            body = (STORE_DIR / name).read_text(encoding="utf-8")
            self.assertNotIn("ScreencopyView", body)
            self.assertNotIn("WlrLayershell", body)
            self.assertNotIn("PanelWindow", body)
            self.assertNotIn("Quickshell.execDetached", body)
            self.assertNotIn("/usr/bin/omamobile-", body)
            self.assertNotIn("Text.RichText", body)
            self.assertNotIn("Text.StyledText", body)
        window_qml = (STORE_DIR / "StoreWindow.qml").read_text(encoding="utf-8")
        self.assertIn("FloatingWindow", window_qml)
        self.assertIn("Qt.quit()", window_qml)

        # package-desktop.py --prepare-overlay must rewrite `import QtQuick` -> `import QtQuick 6.11`
        with tempfile.TemporaryDirectory() as tmp:
            stage = Path(tmp)
            target = stage / "etc/phoshdroid/omamobile/plugins/omdroid.store"
            shutil.copytree(STORE_DIR, target)
            res = subprocess.run(
                [sys.executable, str(PACKAGE_DESKTOP), "--prepare-overlay", str(stage)],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(res.returncode, 0, res.stderr)
            for name in ("Store.qml", "StoreView.qml", "StoreWindow.qml"):
                rewritten = (target / name).read_text(encoding="utf-8")
                self.assertIn("import QtQuick 6.11", rewritten, name)

    def test_omdroid_ui_links_store_in_both_mobile_and_desktop_modes(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-ui-store-") as tmp:
            root = Path(tmp)
            home = root / "home/omarchy"
            xdg_cfg = home / ".config"
            (xdg_cfg / "omarchy/themed").mkdir(parents=True)
            (xdg_cfg / "omarchy/themed/shell.toml").write_text("[font]\nbase-size = 12\n", encoding="utf-8")
            (xdg_cfg / "omarchy/shell.json").write_text('{"version":1,"plugins":[]}\n', encoding="utf-8")
            (xdg_cfg / "hypr").mkdir(parents=True)
            (xdg_cfg / "hypr/looknfeel.lua").write_text("-- user config\n", encoding="utf-8")
            (xdg_cfg / "omdroid").mkdir(parents=True)
            (root / "usr/local/bin").mkdir(parents=True)
            omarchy_root = root / "usr/share/omarchy"
            (omarchy_root / "shell/plugins").mkdir(parents=True)
            etc = root / "etc/phoshdroid"
            etc.mkdir(parents=True)
            shutil.copy(UI_SCRIPT, etc / "omdroid-ui.sh")
            vendor = etc / "omamobile"
            for pid in ("omamobile.bar", "omamobile.home", "omamobile.quicksettings",
                        "omamobile.launcher", "omamobile.back", "omamobile.switcher"):
                pdir_src = vendor / "plugins" / pid
                pdir_src.mkdir(parents=True)
                shutil.copy(OVERLAY / "omamobile/plugins" / pid / "manifest.json", pdir_src / "manifest.json")
            shutil.copytree(STORE_DIR, vendor / "plugins/omdroid.store")
            (vendor / "plugins/omdroid.android").mkdir(parents=True)
            (vendor / "bin").mkdir(parents=True)
            for helper in ("omamobile-launch", "omamobile-home", "omamobile-widget"):
                (vendor / "bin" / helper).write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            runtime_dir = root / "runtime"
            runtime_dir.mkdir()

            env = os.environ.copy()
            env.update(
                {
                    "OMDROID_ROOT": str(root),
                    "HOME": str(home),
                    "XDG_CONFIG_HOME": str(xdg_cfg),
                    "XDG_RUNTIME_DIR": str(runtime_dir),
                    "OMARCHY_PATH": str(omarchy_root),
                }
            )

            # Mobile mode: links omamobile.* AND omdroid.store
            (xdg_cfg / "omdroid/ui").write_text("mobile\n", encoding="utf-8")
            r_mob = subprocess.run(["bash", str(etc / "omdroid-ui.sh")], env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(r_mob.returncode, 0, r_mob.stdout + r_mob.stderr)
            pdir = xdg_cfg / "omarchy/plugins"
            self.assertTrue((pdir / "omdroid.store").is_symlink())
            self.assertTrue((pdir / "omamobile.home").is_symlink())
            self.assertTrue((home / ".local/share/applications/omdroid-store.desktop").is_symlink())
            self.assertTrue((home / ".local/share/icons/hicolor/scalable/apps/omdroid-store.svg").is_symlink())
            mob_ids = {p["id"] for p in json.loads((xdg_cfg / "omarchy/shell.json").read_text())["plugins"]}
            self.assertIn("omdroid.store", mob_ids)
            self.assertIn("omamobile.home", mob_ids)

            # Desktop mode: unlinks omamobile.* but keeps omdroid.store active & indexed
            (xdg_cfg / "omdroid/ui").write_text("desktop\n", encoding="utf-8")
            r_desk = subprocess.run(["bash", str(etc / "omdroid-ui.sh")], env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(r_desk.returncode, 0, r_desk.stdout + r_desk.stderr)
            self.assertFalse((pdir / "omamobile.home").exists())
            self.assertTrue((pdir / "omdroid.store").is_symlink())
            self.assertTrue((home / ".local/share/applications/omdroid-store.desktop").is_symlink())
            desk_ids = {p["id"] for p in json.loads((xdg_cfg / "omarchy/shell.json").read_text())["plugins"]}
            self.assertIn("omdroid.store", desk_ids)
            self.assertNotIn("omamobile.home", desk_ids)

            # Plugin index discovers omdroid.store in desktop mode
            r_idx = subprocess.run(["bash", str(INDEX_SCRIPT)], env=env, capture_output=True, text=True, timeout=15)
            self.assertEqual(r_idx.returncode, 0, r_idx.stdout + r_idx.stderr)
            scan = (runtime_dir / "omarchy-plugin-scan.txt").read_text(encoding="utf-8")
            self.assertIn("plugins/omdroid.store===", scan)
            self.assertIn('"id": "omdroid.store"', scan)

    def test_launcher_and_home_skip_launch_toast_for_store(self):
        if not shutil.which("node"):
            self.skipTest("node not available")
        script = r"""
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
for (const p of process.argv.slice(1)) {
  const ctx = {};
  vm.createContext(ctx);
  vm.runInContext(fs.readFileSync(p, 'utf8').replace(/^\.pragma library\s*$/m, ''), ctx);
  assert.equal(ctx.opensShellSurface({ command: ['omarchy-shell', 'shell', 'summon', 'omdroid.store', '{}'] }), true);
  assert.equal(ctx.opensShellSurface({ command: ['firefox'] }), false);
}
"""
        res = subprocess.run(
            [
                "node",
                "-e",
                script,
                str(OVERLAY / "omamobile/plugins/omamobile.launcher/LauncherModel.js"),
                str(OVERLAY / "omamobile/plugins/omamobile.home/HomeModel.js"),
            ],
            capture_output=True,
            text=True,
            timeout=15,
        )
        self.assertEqual(res.returncode, 0, res.stdout + res.stderr)

    def test_omarchy_menu_extension_registers_app_store(self):
        src = MENU_EXT.read_text(encoding="utf-8")
        self.assertIn("install.store", src)
        self.assertIn("omarchy-shell shell summon omdroid.store", src)


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(StorePluginTest)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    print("VERDICT: PASS" if result.wasSuccessful() else "VERDICT: FAIL")
    sys.exit(0 if result.wasSuccessful() else 1)
