#!/usr/bin/env python3
"""Host tests for omamobile.home, omamobile-widget, and bundled OWL widget store."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[3]
OVERLAY = ROOT / "rootfs/overlay/etc/phoshdroid"
OMAMOBILE = OVERLAY / "omamobile"
HOME_PLUGIN = OMAMOBILE / "plugins/omamobile.home"
WIDGET_TOOL = OMAMOBILE / "bin/omamobile-widget"
OWL_STORE = OMAMOBILE / "owl-widgets"
SHELL_SHARE = OMAMOBILE / "shell"


class MobileWidgetsTest(unittest.TestCase):
    def test_bundled_owl_store_matches_index_sha256_and_has_no_dotfiles(self):
        index = json.loads((OWL_STORE / "index.json").read_text())
        shipped = [w for w in index["widgets"] if w.get("status") in ("ok", "partial")]
        self.assertGreaterEqual(len(shipped), 100)
        for entry in shipped:
            owl_file = OWL_STORE / "widgets" / entry["id"] / "widget.owl"
            self.assertTrue(owl_file.is_file(), f"Missing OWL widget file: {entry['id']}")
            actual = hashlib.sha256(owl_file.read_bytes()).hexdigest()
            self.assertEqual(entry["sha256"], actual, f"SHA-256 mismatch for {entry['id']}")
        self.assertEqual([], list(OMAMOBILE.rglob(".*")), "Android assets drop dot-prefixed files")

    def test_home_plugin_static_invariants_for_proot_and_landscape(self):
        manifest = json.loads((HOME_PLUGIN / "manifest.json").read_text())
        self.assertEqual("omamobile.home", manifest["id"])
        self.assertIn("panel", manifest["kinds"])

        home_qml = (HOME_PLUGIN / "Home.qml").read_text()
        self.assertIn("inotifyCheck", home_qml)
        self.assertIn("if (root.hasInotify) widgetWatcherRestart.restart()", home_qml)
        self.assertIn("property bool owlEnabled: android.hosted", home_qml)
        self.assertIn("function spawnCommand(argv)", home_qml)
        self.assertIn("Math.min(600,", home_qml)
        self.assertNotIn("Turn the phone upright to edit", home_qml)
        self.assertIn('Quickshell.env("OMDROID_LOW_MEM") !== "1"', home_qml)

        battery_qml = (HOME_PLUGIN / "BatteryWidget.qml").read_text()
        self.assertIn('android.value("batteryPercent")', battery_qml)
        toggles_qml = (HOME_PLUGIN / "TogglesWidget.qml").read_text()
        self.assertIn('android.value("wifiEnabled")', toggles_qml)
        self.assertIn('android.value("bluetoothEnabled")', toggles_qml)
        weather_qml = (HOME_PLUGIN / "WeatherWidget.qml").read_text()
        self.assertIn('proot ? config.useLocation === true', weather_qml)
        owl_host_qml = (HOME_PLUGIN / "OwlPhoneHost.qml").read_text()
        self.assertIn('android.open(on ? "torch-on" : "torch-off")', owl_host_qml)
        self.assertIn('omarchy-proot-audio', owl_host_qml)

        for qml in HOME_PLUGIN.rglob("*.qml"):
            text = qml.read_text()
            self.assertNotIn("ScreencopyView", text, f"ScreencopyView crashes Quickshell under PRoot: {qml}")
            self.assertNotIn("/usr/bin/omamobile-", text, f"Must use PATH helper lookup: {qml}")

    def test_omamobile_widget_cli_init_scan_new_example_and_store_copy(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-widgets-") as tmp:
            env = dict(
                os.environ,
                HOME=tmp,
                XDG_CACHE_HOME=os.path.join(tmp, ".cache"),
                XDG_DATA_HOME=os.path.join(tmp, ".local/share"),
                OMAMOBILE_SHELL_SHARE=str(SHELL_SHARE),
                OMAMOBILE_OWL_STORE=str(OWL_STORE),
                PYTHONDONTWRITEBYTECODE="1",
            )

            def run(*args):
                return subprocess.run(
                    [sys.executable, str(WIDGET_TOOL), *args],
                    env=env,
                    capture_output=True,
                    text=True,
                    timeout=20,
                )

            res = run("init")
            self.assertEqual(0, res.returncode, res.stderr)

            res = run("new", "my.demo", "Demo Widget")
            self.assertEqual(0, res.returncode, res.stderr)

            res = run("copy-example", "countdown")
            self.assertEqual(0, res.returncode, res.stderr)

            res = run("store-copy", "simonschubert/today")
            self.assertEqual(0, res.returncode, res.stderr)

            res = run("scan")
            self.assertEqual(0, res.returncode, res.stderr)
            scan = json.loads(res.stdout)
            ids = {w["id"] for w in scan["widgets"]}
            self.assertIn("my.demo", ids)
            self.assertIn("countdown", ids)
            self.assertIn("simonschubert.today", ids)
            owl_entry = next(w for w in scan["widgets"] if w["id"] == "simonschubert.today")
            self.assertEqual("owl", owl_entry["kind"])
            self.assertTrue(owl_entry["owl"]["text"])

            res = run("remove", "my.demo")
            self.assertEqual(0, res.returncode, res.stderr)

    def test_owl_compiler_and_home_model_run_in_node(self):
        if not shutil.which("node"):
            self.skipTest("node not installed")
        script = r"""
const assert = require('node:assert/strict');
const fs = require('node:fs');
const Module = require('node:module');
const path = require('node:path');

const homeDir = process.env.HOME_PLUGIN;
const owlStore = process.env.OWL_STORE;
const cache = {};

global.__loadQmlJs = function(file) {
  const abs = path.resolve(file);
  if (cache[abs]) return cache[abs];
  const dir = path.dirname(abs);
  const src = fs.readFileSync(abs, 'utf8')
    .replace(/^\.pragma library[ \t]*$/m, '')
    .replace(/^\.import\s+"([^"]+)"\s+as\s+(\w+)[ \t]*$/gm,
      (_, rel, name) => `var ${name} = global.__loadQmlJs(${JSON.stringify(path.resolve(dir, rel))});`);
  const m = new Module(abs, module);
  m.filename = abs;
  m.paths = Module._nodeModulePaths(dir);
  cache[abs] = {};
  m._compile(src, abs);
  cache[abs] = m.exports;
  return m.exports;
};

const homeModel = global.__loadQmlJs(path.join(homeDir, 'HomeModel.js'));
const layout = homeModel.defaultLayout();
assert.ok(layout.pages.length >= 1);
const added = homeModel.addWidget(layout, 0, 'battery', null);
assert.ok(added && added.placed);
const transposed = homeModel.transposeLayout(added, null, { portrait: [480, 900], landscape: [900, 480] });
assert.equal(transposed.grid.columns, added.grid.rows);
assert.equal(transposed.grid.rows, added.grid.columns);

const catalog = global.__loadQmlJs(path.join(homeDir, 'owl/catalog.js'));
const index = JSON.parse(fs.readFileSync(path.join(owlStore, 'index.json'), 'utf8'));
const shipped = index.widgets.filter(w => w.status === 'ok' || w.status === 'partial');
let compiled = 0;
for (const entry of shipped) {
  const owlPath = path.join(owlStore, 'widgets', entry.id, 'widget.owl');
  const text = fs.readFileSync(owlPath, 'utf8');
  const desc = catalog.describe('owl:' + entry.id.replace('/', '.'), text, layout.grid, 140, 1.1);
  assert.equal(desc.ok, true, entry.id + ' failed to compile: ' + desc.error);
  assert.ok(desc.program, entry.id + ' produced empty program');
  compiled++;
}
assert.ok(compiled >= 100, 'expected >=100 compiled OWL widgets, got ' + compiled);
console.log('PASS: HomeModel + all ' + compiled + ' bundled OWL widgets compiled cleanly');
"""
        res = subprocess.run(
            ["node", "-"],
            input=script,
            env=dict(os.environ, HOME_PLUGIN=str(HOME_PLUGIN), OWL_STORE=str(OWL_STORE)),
            capture_output=True,
            text=True,
            timeout=30,
        )
        self.assertEqual(0, res.returncode, res.stdout + res.stderr)

    def test_omdroid_ui_links_home_in_mobile_and_removes_in_desktop(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-ui-home-") as tmp:
            root = Path(tmp)
            (root / "home/omarchy/.config/omarchy").mkdir(parents=True)
            (root / "home/omarchy/.config/hypr").mkdir(parents=True)
            (root / "home/omarchy/.config/omdroid").mkdir(parents=True)
            (root / "usr/local/bin").mkdir(parents=True)
            (root / "usr/share/omarchy").mkdir(parents=True)
            etc = root / "etc/phoshdroid"
            etc.mkdir(parents=True)
            shutil.copy(OVERLAY / "omdroid-ui.sh", etc / "omdroid-ui.sh")
            vendor = etc / "omamobile"
            for pid in ("omamobile.bar", "omamobile.home", "omamobile.quicksettings",
                        "omamobile.launcher", "omamobile.back", "omamobile.switcher"):
                pdir = vendor / "plugins" / pid
                pdir.mkdir(parents=True)
                shutil.copy(OMAMOBILE / "plugins" / pid / "manifest.json", pdir / "manifest.json")
            (vendor / "plugins/omdroid.android").mkdir(parents=True)
            (vendor / "bin").mkdir(parents=True)
            for helper in ("omamobile-launch", "omamobile-home", "omamobile-widget"):
                (vendor / "bin" / helper).write_text("#!/bin/sh\nexit 0\n")

            shell_json = root / "home/omarchy/.config/omarchy/shell.json"
            shell_json.write_text('{"bar":{"id":"omarchy.bar"}}\n')
            (root / "home/omarchy/.config/hypr/looknfeel.lua").write_text("-- base\n")
            (root / "home/omarchy/.config/omdroid/ui").write_text("mobile\n")

            env = dict(os.environ, OMDROID_ROOT=str(root), HOME=str(root / "home/omarchy"))
            res = subprocess.run(["bash", str(etc / "omdroid-ui.sh")], env=env, capture_output=True, text=True)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertTrue((root / "home/omarchy/.config/omarchy/plugins/omamobile.home").is_symlink())
            self.assertTrue((root / "usr/local/bin/omamobile-widget").is_symlink())
            cfg = json.loads(shell_json.read_text())
            self.assertIn("omamobile.home", [p["id"] for p in cfg.get("plugins", [])])

            (root / "home/omarchy/.config/omdroid/ui").write_text("desktop\n")
            res = subprocess.run(["bash", str(etc / "omdroid-ui.sh")], env=env, capture_output=True, text=True)
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertFalse((root / "home/omarchy/.config/omarchy/plugins/omamobile.home").exists())
            cfg = json.loads(shell_json.read_text())
            self.assertNotIn("omamobile.home", [p["id"] for p in cfg.get("plugins", [])])

    def test_prepare_overlay_rewrites_omamobile_home_qtquick_imports(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-prep-") as tmp:
            stage = Path(tmp)
            target = stage / "etc/phoshdroid/omamobile/plugins/omamobile.home"
            shutil.copytree(HOME_PLUGIN, target)
            res = subprocess.run(
                [sys.executable, str(ROOT / "rootfs/package-desktop.py"), "--prepare-overlay", str(stage)],
                capture_output=True,
                text=True,
                timeout=30,
            )
            self.assertEqual(0, res.returncode, res.stderr)
            self.assertIn("import QtQuick 6.11", (target / "Home.qml").read_text())
            self.assertIn("import QtQuick 6.11", (target / "owl/OwlWidget.qml").read_text())


if __name__ == "__main__":
    result = unittest.main(exit=False)
    if result.result.wasSuccessful():
        print("VERDICT: PASS")
        sys.exit(0)
    print("VERDICT: FAIL")
    sys.exit(1)
