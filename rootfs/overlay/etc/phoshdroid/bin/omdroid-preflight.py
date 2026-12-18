#!/usr/bin/env python3
"""Run Omdroid pre-cage guest setup checks in a single Python process.

Running omdroid-net-prep, omdroid-migrate-xwayland, and omdroid-session-portals
as three separate python3 invocations costs three PRoot interpreter startups on
the critical path before cage/Hyprland launches. This entrypoint executes the
exact same helpers in one process while preserving each standalone script and
non-fatal logging semantics.
"""
import importlib.util
import json
import os
from pathlib import Path
import sys

sys.dont_write_bytecode = True
BIN_DIR = Path(__file__).resolve().parent


def _load(name, filename):
    path = BIN_DIR / filename
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise FileNotFoundError(str(path))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def main(argv=None):
    home = Path(os.environ.get("HOME") or str(Path.home()))
    looknfeel = home / ".config/hypr/looknfeel.lua"
    if argv and len(argv) >= 1:
        looknfeel = Path(argv[0])

    # 1. Guest DNS / mirrorlist prep
    try:
        net_prep = _load("omdroid_net_prep", "omdroid-net-prep.py")
        if net_prep.main([]) != 0:
            print("net-prep: name resolution config incomplete; continuing")
    except Exception as error:  # noqa: BLE001
        print(f"net-prep: name resolution config incomplete ({error}); continuing")

    # 2. Remove legacy stock DISPLAY=:0 override from looknfeel.lua
    try:
        migrate = _load("omdroid_migrate_xwayland", "omdroid-migrate-xwayland.py")
        migrate.migrate(looknfeel)
    except Exception as error:  # noqa: BLE001
        print(f"xwayland: display migration incomplete ({error}); will retry next session")

    # 3. Register official portal D-Bus services in curated session bus directory
    try:
        portals = _load("omdroid_session_portals", "omdroid-session-portals.py")
        print("portal services: " + json.dumps(portals.prepare(home), sort_keys=True))
    except Exception as error:  # noqa: BLE001
        print(f"portal services: preparation failed ({error})")

    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
