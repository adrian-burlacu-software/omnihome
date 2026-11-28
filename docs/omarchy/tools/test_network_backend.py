#!/usr/bin/env python3
"""The native widget's Android action transport and speed-test adapter."""
import importlib.machinery
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
OVERLAY = Path(__file__).resolve().parents[3] / 'rootfs/overlay/etc/phoshdroid'


def module(name, path):
    loader = importlib.machinery.SourceFileLoader(name, str(path))
    spec = importlib.util.spec_from_loader(name, loader)
    result = importlib.util.module_from_spec(spec)
    loader.exec_module(result)
    return result


speed = module('speed', OVERLAY / 'complete/bin/omarchy-network-speedtest')
request = module('request', OVERLAY / 'omamobile/plugins/omdroid.android/wifi-request.py')


class BackendTest(unittest.TestCase):
    def test_native_traffic_workers_are_retained_with_bounded_curl_calls(self):
        original = (Path(__file__).parent / 'fixtures/network/omarchy-network-speedtest').read_text()
        adapted = speed.adapt(original)
        workers = original[original.index('traffic_worker()'):original.index('rx_before=')]
        self.assertIn(workers, adapted.replace('curl --connect-timeout 5 --max-time 12 -fsS', 'curl -fsS'))
        self.assertNotIn('/sys/class/net', adapted)
        self.assertNotIn('ip route get', adapted)
        self.assertIn('stamp_after - stamp_before', adapted)
        subprocess.run(['bash', '-n'], input=adapted, text=True, check=True)

    def test_unknown_speed_test_is_not_partially_adapted(self):
        with self.assertRaises(ValueError):
            speed.adapt('echo changed upstream helper')

    def test_private_mailbox_preserves_literal_identity_and_secrets_leave_no_temporary_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            identity = '<b>Cafe</b> $(literal)'
            token = request.send('connect', {'ssid': identity, 'security': 'wpa2', 'password': 'example123'}, directory)
            file = directory / (token + '.request')
            self.assertEqual(0o600, file.stat().st_mode & 0o777)
            self.assertEqual(identity, json.loads(file.read_text())['ssid'])
            self.assertEqual([], list(directory.glob('*.new')))

    def test_oversized_requests_and_symlink_mailboxes_are_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            with self.assertRaises(ValueError):
                request.send('connect', {'password': 'x' * 3000}, directory)
            real = directory / 'real'
            real.mkdir()
            link = directory / 'link'
            link.symlink_to(real)
            with self.assertRaises(ValueError):
                request.send('scan', directory=link)
            self.assertEqual([], list(real.iterdir()))


if __name__ == '__main__':
    unittest.main()
