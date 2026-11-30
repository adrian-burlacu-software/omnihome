#!/usr/bin/env python3
"""Exercise the real update script with an isolated root and fake pacman broker."""
import hashlib
import os
from pathlib import Path
import socket
import subprocess
import sys
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
OVERLAY = ROOT / 'rootfs/overlay/etc/phoshdroid'
HELPER = OVERLAY / 'bin/omdroid-upgrade-vapoursynth.sh'
PACKAGE = 'vapoursynth-81-1-aarch64.pkg.tar.xz'
SHA256 = 'ed98272865ca1f0e23f4c175e19d74fc98bad9bf936fcdf3d3fd2a31e6b5fee6'


class PackageUpdateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.log = self.root / 'commands.log'
        self.installed_record = self.root / 'var/lib/pacman/local/vapoursynth-81-1/desc'
        payload = self.root / 'etc/phoshdroid/packages'
        payload.mkdir(parents=True)
        (payload / PACKAGE).symlink_to(OVERLAY / 'packages' / PACKAGE)
        binaries = self.root / 'bin'
        binaries.mkdir()
        self.write_executable(binaries / 'pacman', f'''#!{sys.executable}
import os,sys
from pathlib import Path
args=sys.argv[1:]
with open(os.environ['COMMAND_LOG'],'a') as f:f.write('pacman '+repr(args)+'\\n')
if '-Q' in args:
    version=os.environ['INSTALLED_VERSION']
    if version=='missing':sys.exit(1)
    print('vapoursynth '+version)
elif '-U' in args:
    status=int(os.environ.get('INSTALL_STATUS','0'))
    if status:sys.exit(status)
    record=Path(args[args.index('--root')+1])/'var/lib/pacman/local/vapoursynth-81-1/desc'
    record.parent.mkdir(parents=True,exist_ok=True)
    record.write_text('%NAME%\\nvapoursynth\\n')
else:sys.exit(99)
''')
        self.write_executable(binaries / 'vercmp', '#!/bin/sh\nprintf "%s\\n" "$VERSION_COMPARISON"\n')
        self.write_executable(self.root / 'etc/phoshdroid/sudo', '#!/bin/sh\nexec "$@"\n')
        self.env = dict(os.environ, PATH=str(binaries)+':'+os.environ['PATH'],
                        COMMAND_LOG=str(self.log), INSTALLED_VERSION='77-2', VERSION_COMPARISON='-1')
        address = self.root / 'tmp/omdroid-root/sock'
        address.parent.mkdir(parents=True)
        self.sock = socket.socket(socket.AF_UNIX)
        self.sock.bind(str(address))
        self.addCleanup(self.sock.close)

    @staticmethod
    def write_executable(path, text):
        path.write_text(text)
        path.chmod(0o755)

    def run_update(self):
        return subprocess.run(['bash', str(HELPER), str(self.root)], env=self.env,
                              capture_output=True, text=True)

    def commands(self):
        return self.log.read_text() if self.log.exists() else ''

    def test_official_payload_and_profile(self):
        package = OVERLAY / 'packages' / PACKAGE
        self.assertEqual(SHA256, hashlib.sha256(package.read_bytes()).hexdigest())
        with tarfile.open(package) as archive:
            metadata = archive.extractfile('.PKGINFO').read().decode()
            self.assertIn('pkgver = 81-1\n', metadata)
            self.assertIn('arch = aarch64\n', metadata)
            self.assertEqual("export VSSCRIPT_PATH='/usr/lib/python3.14/site-packages/vapoursynth/libvsscript.so'\n",
                             archive.extractfile('etc/profile.d/vapoursynth.sh').read().decode())

    def test_upgrade_uses_pacman_and_following_start_has_no_commands(self):
        result = self.run_update()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue(self.installed_record.exists())
        commands = self.commands()
        self.assertIn("'-U', '--needed', '--noconfirm'", commands)
        self.assertIn("'--arch', 'aarch64'", commands)
        self.assertEqual(0, self.run_update().returncode)
        self.assertEqual(commands, self.commands())

    def test_removed_or_newer_package_is_not_installed(self):
        for version, comparison in [('missing', '-1'), ('82-1', '1'), ('81-1', '0')]:
            self.env.update(INSTALLED_VERSION=version, VERSION_COMPARISON=comparison)
            result = self.run_update()
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertNotIn("'-U'", self.commands())

    def test_corrupt_payload_never_reaches_pacman_install(self):
        package = self.root / 'etc/phoshdroid/packages' / PACKAGE
        package.unlink()
        package.write_bytes(b'corrupt')
        self.assertNotEqual(0, self.run_update().returncode)
        self.assertNotIn("'-U'", self.commands())

    def test_failed_install_is_not_marked_successful_and_can_retry(self):
        self.env['INSTALL_STATUS'] = '42'
        self.assertEqual(42, self.run_update().returncode)
        self.assertFalse(self.installed_record.exists())
        self.env['INSTALL_STATUS'] = '0'
        self.assertEqual(0, self.run_update().returncode)
        self.assertTrue(self.installed_record.exists())

    def test_missing_broker_is_bounded_and_does_not_install(self):
        self.sock.close()
        (self.root / 'tmp/omdroid-root/sock').unlink()
        self.write_executable(self.root / 'bin/sleep', '#!/bin/sh\nexit 0\n')
        result = self.run_update()
        self.assertNotEqual(0, result.returncode)
        self.assertIn('root broker unavailable', result.stderr)
        self.assertNotIn("'-U'", self.commands())


if __name__ == '__main__':
    unittest.main()
