#!/usr/bin/env python3
"""Native Bluetooth layout, fail-closed adaptation, and bounded action transport."""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
OVERLAY = Path(__file__).resolve().parents[3] / 'rootfs/overlay/etc/phoshdroid'
FIXTURE = Path(__file__).parent / 'fixtures/bluetooth'


def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


adapter = module('adapter', OVERLAY / 'complete/bluetooth-panel-override.py')
request = module('request', OVERLAY / 'omamobile/plugins/omdroid.android/bluetooth-request.py')


class BluetoothPanelTest(unittest.TestCase):
    def test_native_device_list_and_cursor_layout_remain_intact(self):
        original = (FIXTURE / 'Panel.qml').read_text()
        adapted = adapter.adapt(original)
        start = original.index('        // Scrollable device list')
        end = original.index('        Text {\n          textFormat: Text.PlainText\n          visible: root.connectedDevices.length')
        self.assertIn(original[start:end], adapted)
        self.assertIn('textFormat: Text.PlainText\n          text: root.deviceLabel(row.dev)', adapted)
        self.assertIn('readonly property var devices: bt.devices', adapted)
        self.assertNotIn('root.adapter.discovering =', adapted)
        self.assertNotIn('Bluetooth.defaultAdapter', adapted)
        self.assertIn('tooltipText: "Manage in Android"', adapted)

    def test_unknown_widget_is_left_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / 'source'; source.mkdir()
            (source / 'Panel.qml').write_text('Panel { changed: true }')
            (source / 'manifest.json').write_text('{}')
            target = Path(tmp) / 'runtime'
            self.assertEqual(source / 'manifest.json', adapter.prepare(source, target))
            self.assertFalse(target.exists())

    def test_prepared_panel_is_complete_and_keeps_source_permissions(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'runtime'
            self.assertEqual(target / 'manifest.json', adapter.prepare(FIXTURE, target))
            self.assertEqual(adapter.adapt((FIXTURE / 'Panel.qml').read_text()),
                             (target / 'Panel.qml').read_text())
            self.assertEqual((FIXTURE / 'Panel.qml').stat().st_mode & 0o777,
                             (target / 'Panel.qml').stat().st_mode & 0o777)
            self.assertFalse(list(target.glob('.omdroid-bluetooth-*')))

    def test_failed_publish_leaves_the_previous_panel_intact(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'runtime'
            target.mkdir()
            live = target / 'Panel.qml'
            live.write_text('previous complete panel\n')
            def fail_publish(temporary, destination):
                self.assertEqual(live, destination)
                self.assertEqual('previous complete panel\n', live.read_text())
                self.assertEqual(adapter.adapt((FIXTURE / 'Panel.qml').read_text()),
                                 Path(temporary).read_text())
                raise OSError('simulated publish failure')
            with patch.object(adapter.os, 'replace', side_effect=fail_publish):
                with self.assertRaises(OSError):
                    adapter.prepare(FIXTURE, target)
            self.assertEqual('previous complete panel\n', live.read_text())
            self.assertFalse(list(target.glob('.omdroid-bluetooth-*')))

    def test_mailbox_uses_private_atomic_files_without_hardware_identifiers(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            request.send('pair', 'a' * 32, directory)
            files = list(directory.iterdir())
            self.assertEqual(len(files), 1)
            self.assertEqual(files[0].suffix, '.request')
            self.assertEqual(files[0].stat().st_mode & 0o777, 0o600)
            self.assertEqual(json.loads(files[0].read_text()), {'action':'pair', 'device':'a' * 32, 'client':'0' * 32})
            for action, device in [('pair','01:23:45:67:89:AB'), ('connect','a'*32), ('power','extra')]:
                with self.assertRaises(ValueError): request.send(action, device, directory)

    def test_symlink_mailbox_is_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp); real = directory / 'real'; real.mkdir()
            link = directory / 'link'; link.symlink_to(real)
            with self.assertRaises(ValueError): request.send('scan', directory=link)
            self.assertEqual(list(real.iterdir()), [])


if __name__ == '__main__':
    unittest.main()
