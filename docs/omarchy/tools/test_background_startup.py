#!/usr/bin/env python3
"""Exercise the packaged wallpaper startup handoff and its reload fallback."""
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
PAYLOAD = Path(os.environ.get("OMDROID_DESKTOP_PAYLOAD", ROOT / "app/src/main/assets/desktop.bin"))


def function(source, name):
    signature = "function " + name + "("
    if signature not in source:
        return ""
    start = source.index(signature)
    opening = source.index("{", start)
    end, depth = opening + 1, 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


class BackgroundStartupTest(unittest.TestCase):
    def test_seed_is_used_once_and_reload_resolves_current_background(self):
        with tarfile.open(PAYLOAD) as archive:
            startup = archive.extractfile("shell/Commons/Startup.qml").read().decode()
            background = archive.extractfile("shell/plugins/background/Background.qml").read().decode()
        source = dict(seed=function(startup, "takeBackgroundPath"),
                      initialize=function(background, "initializeBackground"),
                      completed=re.search(r"Component.onCompleted:\s*([^\n]+)", background)[1])
        script = r'''
const assert = require('node:assert/strict');
const vm = require('node:vm');
const code = INPUT;
function scenario(proot='1',path='/wallpaper one.jpg',ready=false) {
  const calls=[];
  const startup={ready,backgroundSeedUsed:false,Quickshell:{env:k=>({OMARCHY_PROOT:proot,OMARCHY_STARTUP_BACKGROUND:path})[k]}};
  vm.createContext(startup);vm.runInContext(code.seed,startup);
  const root={setBackground:(p,instant)=>calls.push(['set',p,instant]),refreshBackground:()=>calls.push(['resolve'])};
  const s={root,Commons:{Startup:startup},refreshBackground:root.refreshBackground};
  vm.createContext(s);vm.runInContext(code.initialize,s);
  return {calls,startup,complete:()=>vm.runInContext(code.completed,s)};
}
const initial=scenario();initial.complete();
assert.deepEqual(initial.calls,[['set','/wallpaper one.jpg',false]],'use the launcher path before waiting for a process callback');
initial.complete();
assert.deepEqual(initial.calls[1],['resolve'],'plugin reload must not reuse a consumed launch path');
for (const args of [['0'],['1',''],['1','relative.jpg'],['1','/wallpaper.jpg',true]]) {
  const t=scenario(...args);t.complete();assert.deepEqual(t.calls,[['resolve']]);
}
const ready=scenario();ready.startup.ready=true;ready.complete();
assert.deepEqual(ready.calls,[['resolve']],'late service creation uses the current background');
console.log('PASS: startup handoff, one-time consumption, native, missing/invalid path and completed startup');
'''.replace("INPUT", json.dumps(source))
        result = subprocess.run(["node", "-"], input=script, capture_output=True, text=True, timeout=15)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
