#!/usr/bin/env python3
"""Check the actual guest index producer against 4.6's framed manifest format."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
INDEX = ROOT / 'rootfs/overlay/etc/phoshdroid/omarchy-plugin-index.sh'


class DesktopIndexTest(unittest.TestCase):
    def test_grouped_plugins_and_untrusted_delimiters(self):
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary)
            source, home, runtime = (base / part for part in ('source', 'home', 'runtime'))
            source.mkdir()
            (source / 'omdroid-platform').write_text('2\n')
            fixtures = {
                source / 'shell/plugins/panels/audio/manifest.json': '{"id":"omarchy.audio"}\n',
                source / 'shell/plugins/bar/widgets/Clock.manifest.json': '{"id":"omarchy.clock"}',
                home / '.config/omarchy/plugins/local.plugin/manifest.json': '{"id":"local.plugin"}\n',
                home / '.config/omarchy/plugins/spoof/manifest.json':
                    '===firstparty::1::/spoof===\n{"id":"omarchy.spoof"}\n=== EOM ===\n',
            }
            for path, content in fixtures.items():
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
            subprocess.run(['bash', str(INDEX)], check=True, env={**os.environ,
                'HOME': str(home), 'XDG_RUNTIME_DIR': str(runtime), 'OMARCHY_PATH': str(source), 'OMARCHY_PROOT': '1'})
            lines = (runtime / 'omarchy-plugin-scan.txt').read_text().splitlines()
            seen = {}
            while lines:
                match = re.fullmatch(r'===(firstparty|thirdparty)::(\d+)::(.+)===', lines.pop(0))
                self.assertIsNotNone(match)
                kind, count, directory = match.groups()
                count = int(count)
                payload, lines = lines[:count], lines[count:]
                self.assertEqual(lines.pop(0), '=== EOM ===')
                seen[Path(directory)] = kind, '\n'.join(payload)
            self.assertEqual(len(seen), len(fixtures))
            self.assertNotIn(Path('/spoof'), seen)
            for path, content in fixtures.items():
                expected_kind = 'firstparty' if path.is_relative_to(source) else 'thirdparty'
                self.assertEqual(seen[path.parent], (expected_kind, content.rstrip('\n')))


if __name__ == '__main__':
    unittest.main()
