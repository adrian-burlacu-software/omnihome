#!/usr/bin/env python3
"""Regressions for the bundled network panel's Android adaptation."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
OVERLAY = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid"
spec = importlib.util.spec_from_file_location("network_panel", OVERLAY / "complete/network-panel-override.py")
network = importlib.util.module_from_spec(spec)
spec.loader.exec_module(network)

# Exercise the actual shipped built-in widget, not a replacement UI fixture.
PANEL = (Path(__file__).parent / "fixtures/network/Panel.qml").read_text()


class NetworkPanelTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.source = self.root / "shell/plugins/panels/network"
        self.target = self.root / "runtime/omdroid-network-panel"
        self.source.mkdir(parents=True)
        (self.source / "Panel.qml").write_text(PANEL)
        (self.source / "Model.js").write_text("// existing sibling import\n")
        (self.source / "manifest.json").write_text(json.dumps({"id": "omarchy.network"}))

    def test_runtime_copy_reads_android_and_keeps_the_original_and_ipc(self):
        self.target.mkdir(parents=True)
        (self.target / "AndroidNetworkDetails.qml").write_text("// obsolete standalone component\n")
        self.assertEqual(self.target / "manifest.json", network.prepare(self.source, self.target))
        self.assertEqual(PANEL, (self.source / "Panel.qml").read_text())
        adapted = (self.target / "Panel.qml").read_text()
        self.assertIn('if (root.prootMode) return android.wifiKind', adapted)
        self.assertIn('function toggleNetwork() { root.toggleNetwork() }', adapted)
        self.assertIn('if (wiredDevice && wiredDevice.connected) return "ethernet"', adapted)
        self.assertIn('root.close(); android.open("wifi")', adapted)
        self.assertIn('onClicked: android.open("wifi-name")', adapted)
        self.assertIn('if (canRequestWifiName && headerIndex === nameHeaderIndex)', adapted)
        self.assertIn('id: heroSsid\n            textFormat: Text.PlainText', adapted)
        self.assertIn('if (root.prootMode) return root.info.networkName || qsTr("Wi-Fi")', adapted)
        self.assertIn('component InfoValue: Text {\n    textFormat: Text.PlainText', adapted)
        self.assertIn('InfoLabel { Layout.row: 3; Layout.column: 0; visible: !root.prootMode; text: "IP Address" }', adapted)
        self.assertIn('DetailValue { Layout.row: 3; Layout.column: 3; visible: !root.prootMode;', adapted)
        self.assertIn('Layout.columnSpan: 3', adapted)
        self.assertNotIn('AndroidNetworkDetails', adapted)
        self.assertFalse((self.target / 'AndroidNetworkDetails.qml').exists())
        self.assertIn('onPressed: function(b) {\n      if (root.opened) root.close()', adapted)
        self.assertIn('onOpenedChanged: {\n    if (opened) {\n      refresh(true)', adapted)
        self.assertEqual((self.source / "Model.js").read_bytes(), (self.target / "Model.js").read_bytes())
        for name in ("AndroidState.qml", "AndroidModel.js", "android-control.py", "AndroidNetworks.qml", "wifi-request.py"):
            self.assertEqual((OVERLAY / "omamobile/plugins/omdroid.android" / name).read_bytes(),
                             (self.target / "Android" / name).read_bytes())


    def test_native_list_form_metrics_and_components_are_retained(self):
        network.prepare(self.source, self.target)
        adapted = (self.target / "Panel.qml").read_text()
        # The complete built-in list/delegate tree and password form are byte-for-byte native.
        for start, end in (("      ListView {", "  // One Wi-Fi band pill."),
                           ("    // Inline passphrase prompt", "  component InfoLabel:")):
            self.assertEqual(PANEL[PANEL.index(start):PANEL.index(end)],
                             adapted[adapted.index(start):adapted.index(end)])
        self.assertIn('InfoLabel { Layout.row: 0; Layout.column: 0; text: "Ping" }', adapted)
        self.assertIn('InfoLabel { Layout.row: 1; Layout.column: 0; text: "Receiving" }', adapted)
        self.assertIn('AndroidModel.networkObjects(', adapted)
        self.assertIn('JSON.stringify(wifiNetworks) !== JSON.stringify(sorted)', adapted)
        self.assertIn('stamp !== lastAndroidMetricsStamp', adapted)
        self.assertIn('if (root.prootMode) return false', adapted)
        self.assertIn('target: !root.prootMode && row.net ?', adapted)
        self.assertIn('textFormat: Text.PlainText\n          text: row.net ?', adapted)
        self.assertIn('.replace(/</g, "‹").replace(/>/g, "›")', adapted)
        self.assertIn('bar.shell.summon("omarchy.speedtest"', adapted)

    def test_changed_or_ambiguous_upstream_panel_is_not_partly_patched(self):
        for text in (PANEL.replace('return "ethernet"', 'return "wifi"', 1),
                     PANEL.replace('InfoLabel { text: "Gateway" }', 'InfoLabelNew { text: "Gateway" }'),
                     PANEL + '\nimport "Model.js" as Model\n'):
            (self.source / "Panel.qml").write_text(text)
            self.assertEqual(self.source / "manifest.json", network.prepare(self.source, self.target))
            self.assertFalse(self.target.exists())

    def test_speedtest_only_changes_its_backend_command(self):
        source = self.source.parent / "speedtest"
        source.mkdir()
        original = 'Item {\n  speedTestProc.command = ["omarchy-network-speedtest", nextPhase]\n  // native overlay\n}\n'
        (source / 'Panel.qml').write_text(original)
        (source / 'manifest.json').write_text('{"id":"omarchy.speedtest"}')
        network.prepare(source, self.target)
        adapted = (self.target / 'Panel.qml').read_text()
        self.assertEqual(original.replace('["omarchy-network-speedtest", nextPhase]',
            '["python3", "/etc/phoshdroid/complete/bin/omarchy-network-speedtest", nextPhase]'), adapted)
        (source / 'Panel.qml').write_text(original + original)
        self.assertEqual(source / 'manifest.json', network.prepare(source, self.target))

    def test_index_only_selects_the_override_for_android_sessions(self):
        runtime = self.root / "runtime"
        env = dict(os.environ, HOME=str(self.root), OMARCHY_PATH=str(self.root),
                   XDG_RUNTIME_DIR=str(runtime))
        for hosted in ("0", "1"):
            subprocess.run(["bash", str(OVERLAY / "omarchy-plugin-index.sh")],
                           env=dict(env, OMARCHY_PROOT=hosted), check=True)
            index = (runtime / "omarchy-plugin-scan.txt").read_text()
            selected = self.source if hosted == "0" else self.target
            self.assertIn(f"===firstparty::{selected}===", index)


if __name__ == "__main__":
    unittest.main()
