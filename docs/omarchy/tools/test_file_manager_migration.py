#!/usr/bin/env python3
"""Check packaged file launchers when a user's dependents retain Nautilus."""
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest

PAYLOAD = Path(sys.argv.pop(1)) if len(sys.argv) > 1 else Path(__file__).resolve().parents[3] / 'app/src/main/assets/desktop.bin'


class FileManagerTest(unittest.TestCase):
    def run_launcher(self, name, folio, proot):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with tarfile.open(PAYLOAD) as tar:
                script = tar.extractfile('bin/' + name).read()
            (root / 'launcher').write_bytes(script)
            programs = {
                'setsid': '#!/bin/bash\nexec "$@"\n',
                'nautilus': '#!/bin/bash\nprintf "NAUTILUS:%s\\n" "$*"\n',
                'uwsm-app': '#!/bin/bash\nprintf "UWSM:%s\\n" "$*"\n',
                'omarchy-cmd-terminal-cwd': '#!/bin/bash\nprintf "/home/omarchy/Folder with spaces\\n"\n',
            }
            if folio:
                programs['folio'] = '#!/bin/bash\nprintf "FOLIO:%s\\n" "$*"\n'
            for file, content in programs.items():
                (root / file).write_text(content)
                (root / file).chmod(0o755)
            return subprocess.check_output(['/bin/bash', str(root / 'launcher')],
                env=os.environ | {'PATH': str(root), 'OMARCHY_PROOT': str(int(proot))}, text=True).strip()

    def test_current_image_uses_folio(self):
        self.assertEqual(self.run_launcher('omarchy-launch-files', True, True), 'FOLIO:')

    def test_retained_nautilus_stays_launchable(self):
        self.assertEqual(self.run_launcher('omarchy-launch-files', False, True), 'NAUTILUS:')

    def test_terminal_directory_survives_both_managers(self):
        for folio, label in [(True, 'FOLIO'), (False, 'NAUTILUS')]:
            self.assertEqual(self.run_launcher('omarchy-launch-files-cwd', folio, True),
                             label + ':/home/omarchy/Folder with spaces')

    def test_native_omarchy_still_uses_its_session_launcher(self):
        self.assertEqual(self.run_launcher('omarchy-launch-files', True, False), 'UWSM:-- folio')


if __name__ == '__main__':
    unittest.main()
