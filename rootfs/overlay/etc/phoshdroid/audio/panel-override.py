#!/usr/bin/env python3
"""Copy the bundled panel when its output slider still requires PipeWire."""
from pathlib import Path
import shutil
import sys


def prepare(source, target):
    panel = (source / "Panel.qml").read_text()
    old = "enabled: !!root.sink"
    new = "enabled: root.prootAudio ? root.prootAudioAvailable : !!root.sink"
    # Leave newer panels and unknown layouts alone. Only this known proot panel
    # needs an override; its packaged files and user configuration stay intact.
    if "property bool prootAudioAvailable:" not in panel or panel.count(old) != 1:
        return source / "manifest.json"
    shutil.copytree(source, target, dirs_exist_ok=True)
    (target / "Panel.qml").write_text(panel.replace(old, new, 1))
    return target / "manifest.json"


if __name__ == "__main__":
    try:
        print(prepare(Path(sys.argv[1]), Path(sys.argv[2])))
    except (OSError, ValueError, IndexError) as error:
        print(f"audio panel override unavailable: {error}", file=sys.stderr)
        sys.exit(1)
