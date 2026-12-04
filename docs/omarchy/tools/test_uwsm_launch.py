"""Exercise the RC3 menu's actual UWSM arguments and managed image-shim adoption."""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[3] / 'rootfs/overlay/etc/phoshdroid'
LAUNCHER = SOURCE / 'complete/bin/uwsm-app'
INSTALLER = SOURCE / 'complete/omdroid-uwsm.sh'
LEGACY = '''#!/bin/sh

# Omarchy routes graphical applications through UWSM's systemd user daemon.
# PRoot has no systemd user manager, but applications already inherit the
# complete Wayland session environment from Hyprland/QuickShell. In that mode,
# launch the requested native ARM64 process directly.
if [ "${OMARCHY_PROOT:-0}" = 1 ]; then
  [ "${1:-}" = "--" ] && shift
  [ "$#" -gt 0 ] || exit 1
  exec "$@"
fi

exec /usr/bin/uwsm-app "$@"
'''

class UwsmLaunchTests(unittest.TestCase):
    def test_presentation_properties_do_not_reach_the_child(self):
        for options in [[], ['--'], ['-p', 'OOMPolicy=continue', '--'],
                        ['--property', 'Description=two words', '-p', 'OOMPolicy=continue', '--'],
                        ['--property=OOMPolicy=continue', '--']]:
            with self.subTest(options=options):
                command = ['python3', '-c', 'import json,sys; print(json.dumps(sys.argv[1:]))',
                           '--app-id=org.omarchy.terminal', 'two words', '-p', '--', '']
                result = subprocess.run([str(LAUNCHER), *options, *command],
                                        env=os.environ | {'OMARCHY_PROOT': '1'},
                                        capture_output=True, text=True, check=True)
                self.assertEqual(json.loads(result.stdout), command[3:])

    def test_invalid_options_do_not_launch_a_child(self):
        for options in [[], ['-p'], ['--property='], ['-p', '--', '/bin/true'], ['--unknown', '/bin/true']]:
            with self.subTest(options=options):
                result = subprocess.run([str(LAUNCHER), *options], env=os.environ | {'OMARCHY_PROOT': '1'},
                                        capture_output=True)
                self.assertEqual(result.returncode, 2)

    def test_exit_status_is_preserved(self):
        result = subprocess.run([str(LAUNCHER), '-p', 'OOMPolicy=continue', '--', 'sh', '-c', 'exit 37'],
                                env=os.environ | {'OMARCHY_PROOT': '1'})
        self.assertEqual(result.returncode, 37)

    def test_adopts_only_the_known_image_shim_and_retries_idempotently(self):
        self.assertEqual(hashlib.sha256(LEGACY.encode()).hexdigest(),
                         'd8c8205d9f9be84b2dccec5e58f19e7bfb2f3e25812701bd7ab606549562c037')
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            target = root / 'etc/phoshdroid/complete/bin/uwsm-app'
            target.parent.mkdir(parents=True)
            shutil.copyfile(LAUNCHER, target)
            binary = root / 'usr/local/bin/uwsm-app'
            binary.parent.mkdir(parents=True)
            binary.write_text(LEGACY)
            command = ['bash', str(INSTALLER), str(root)]
            subprocess.run(command, check=True)
            self.assertEqual(os.readlink(binary), '/etc/phoshdroid/complete/bin/uwsm-app')
            before = binary.lstat().st_mtime_ns
            subprocess.run(command, check=True)
            self.assertEqual(binary.lstat().st_mtime_ns, before)
            binary.unlink()
            binary.write_text('#!/bin/sh\necho custom\n')
            subprocess.run(command, check=True, capture_output=True)
            self.assertEqual(binary.read_text(), '#!/bin/sh\necho custom\n')
            binary.unlink()
            binary.symlink_to('/user/custom')
            subprocess.run(command, check=True, capture_output=True)
            self.assertEqual(os.readlink(binary), '/user/custom')
            binary.unlink()
            subprocess.run(command, check=True)
            self.assertTrue(binary.is_symlink())

if __name__ == '__main__':
    unittest.main()
