#!/usr/bin/env python3
"""Exercise refresh bursts and changes during the packaged icon scan."""
import json
import re
import subprocess
import tarfile
import unittest

from test_background_startup import PAYLOAD, function


def block(source, marker):
    start = source.index(marker) + len(marker)
    opening = source.index("{", start)
    end, depth = opening + 1, 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[opening + 1:end - 1]


class IconScanCoalescingTest(unittest.TestCase):
    def test_refresh_bursts_preserve_changes_without_duplicate_scans(self):
        with tarfile.open(PAYLOAD) as archive:
            source = archive.extractfile("shell/services/AppLibrary.qml").read().decode()
        process = source[source.index("id: iconIndexScan"):]
        timer = source[source.index("id: iconIndexDebounce"):]
        entries = source[source.index("target: DesktopEntries.applications"):]
        code = {
            "functions": "\n".join(function(source, name) for name in ["refreshIcons", "scanIcons"]),
            "complete": block(source, "Component.onCompleted:"),
            "exit": block(process, "onExited:"),
            "trigger": re.search(r"onTriggered:\s*([^\n]+)", timer)[1],
            "entries": function(entries, "onValuesChanged"),
        }
        script = r'''
const assert = require('node:assert/strict');
const vm = require('node:vm');
const code = INPUT;
let queued = false, starts = 0, running = false;
const scan = {
  get running() { return running; },
  set running(value) { if (value && !running) starts++; running = value; }
};
const s = {
  iconRescanQueued: false, iconIndex: {}, pendingIconIndex: {},
  iconIndexScan: scan, desktopEntryScan: {},
  iconIndexDebounce: { restart() { queued = true; } },
  refreshDesktopEntries() {}, appsChanged() {}
};
s.root = s;
vm.createContext(s);
vm.runInContext(code.functions + '\n' + code.entries, s);
function tick() { assert.equal(queued, true); queued = false; vm.runInContext(code.trigger, s); }
function finish(index) {
  running = false; s.pendingIconIndex = index;
  vm.runInContext(code.exit, s);
}
vm.runInContext(code.complete, s);
for (let i = 0; i < 20; i++) { s.onValuesChanged(); s.refreshIcons(); }
assert.equal(starts, 0, 'initial entry notifications and consumer requests share one timer');
tick(); assert.equal(starts, 1);
finish({terminal:'/icons/terminal.svg'});
assert.deepEqual(s.iconIndex, {terminal:'/icons/terminal.svg'});
assert.equal(queued, false, 'a quiet startup must not rescan');

s.refreshIcons(); tick();
for (let i = 0; i < 20; i++) { s.onValuesChanged(); s.refreshIcons(); }
assert.equal(starts, 2, 'requests during a scan cannot launch concurrent scans');
finish({terminal:'/icons/terminal.svg'});
assert.equal(queued, true, 'changes after a directory was visited need one fresh scan');
s.refreshIcons(); s.onValuesChanged(); tick();
assert.equal(starts, 3);
finish({terminal:'/icons/terminal.svg',editor:'/icons/editor.svg'});
assert.equal(s.iconIndex.editor, '/icons/editor.svg');
assert.equal(queued, false);

// Later installs, removals and theme-link changes still refresh the index.
s.refreshIcons(); tick(); finish({editor:'/new-theme/editor.svg'});
assert.deepEqual(s.iconIndex, {editor:'/new-theme/editor.svg'});
assert.equal(starts, 4);
console.log('PASS: one initial scan, bounded rerun, live additions/removals/theme changes');
'''.replace("INPUT", json.dumps(code))
        result = subprocess.run(["node", "-"], input=script, capture_output=True,
                                text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
