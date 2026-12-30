#!/usr/bin/env python3
"""Host checks for the mobile quick settings: no Android feed, tiles model rules, helpers via PATH."""
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import unittest

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[3]
QS_DIR = ROOT / "rootfs/overlay/etc/phoshdroid/omamobile/plugins/omamobile.quicksettings"
QS_QML = QS_DIR / "QuickSettings.qml"


class MobileQuickSettingsTest(unittest.TestCase):
    def test_no_android_feed(self):
        # Omnihome dropped Omdroid's Android controls (omdroid.android, omarchy-proot-audio):
        # the sheet keeps only the desktop's own tiles.
        for source in QS_DIR.iterdir():
            if not source.is_file():
                continue
            text = source.read_text()
            for gone in ("omdroid.android", "omarchy-proot-audio", "android.", "Android.AndroidState", "android-control"):
                self.assertNotIn(gone, text, f"{source.name} still uses {gone}")

    def test_every_tile_has_a_backend(self):
        qml = QS_QML.read_text()
        backends = re.search(r"readonly property var backends: \(\{(.*?)\}\)", qml, re.S).group(1)
        ids = set(re.findall(r'"([a-z-]+)":', backends))
        model = (QS_DIR / "TilesModel.js").read_text()
        catalog = set(re.findall(r'\{ id: "([a-z-]+)"', model))
        self.assertEqual(catalog, ids)

    @unittest.skipUnless(shutil.which("node"), "node not installed")
    def test_tiles_model_drops_removed_tiles(self):
        script = """
const m = require(process.argv[1]);
console.log(JSON.stringify({
  gone: m.parseConfig(JSON.stringify({version: 1, tiles: ["wifi", "bluetooth", "torch"]})),
  mixed: m.parseConfig(JSON.stringify({version: 1, tiles: ["wifi", "dnd"]})),
  empty: m.parseConfig(JSON.stringify({version: 1, tiles: []})),
  defaults: m.defaults(),
  unknownDefaults: m.defaults().filter(id => !m.known(id)),
}));
"""
        out = json.loads(subprocess.run(["node", "-e", script, str(QS_DIR / "TilesModel.js")],
                                        check=True, capture_output=True, text=True).stdout)
        self.assertEqual(out["defaults"], out["gone"])  # nothing left of a saved layout: the default
        self.assertEqual(["dnd"], out["mixed"])
        self.assertEqual([], out["empty"])  # the user removed every tile: stays empty
        self.assertEqual([], out["unknownDefaults"])

    def test_omamobile_plugins_resolve_helpers_via_path_not_usr_bin(self):
        omamobile_plugins = QS_QML.parents[1]
        launcher_model = (omamobile_plugins / "omamobile.launcher/LauncherModel.js").read_text()
        self.assertIn('var LAUNCH = "omamobile-launch"', launcher_model)
        for source in list(omamobile_plugins.rglob("*.qml")) + list(omamobile_plugins.rglob("*.js")):
            self.assertNotIn(
                "/usr/bin/omamobile-",
                source.read_text(),
                f"{source} must invoke omamobile helpers via PATH (/usr/local/bin), not /usr/bin",
            )


if __name__ == "__main__":
    result = unittest.main(exit=False)
    if result.result.wasSuccessful():
        print("VERDICT: PASS")
        sys.exit(0)
    print("VERDICT: FAIL")
    sys.exit(1)
