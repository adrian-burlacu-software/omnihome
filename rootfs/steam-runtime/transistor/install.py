#!/usr/bin/python3 -I
"""Stage a new game-specific profile from local verified inputs. Never edit Steam preferences."""
import argparse
from pathlib import Path
import os
import runpy
import shutil
import sys
import tempfile

HERE = Path(__file__).resolve().parent
bridge = runpy.run_path(str(HERE / "play"))


def install(home, inputs):
    steam = home / ".local/share/Steam"
    game = bridge["game_files"](steam)
    bridge["pulse_plugins"](steam)
    if not (steam / "linux64/steamclient.so").is_file():
        raise ValueError("Complete Steam setup before installing this profile")
    parent = home / ".local/share/omdroid/games"
    target = parent / bridge["APP"]
    if os.path.lexists(target):
        raise ValueError("Existing game directory left unchanged")
    parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    if parent.is_symlink() or parent.resolve() != parent:
        raise ValueError("Unexpected games path")
    soldier = game.parent / "SteamLinuxRuntime_soldier"
    folders = list(soldier.glob("soldier_platform_*/files/lib/x86_64-linux-gnu"))
    if len(folders) != 1:
        raise ValueError("Expected a single installed Soldier platform")
    with tempfile.TemporaryDirectory(dir=parent, prefix=".transistor-") as tmp:
        stage = Path(tmp) / "profile"
        stage.mkdir(mode=0o700)
        for folder, name, key in ((inputs, "box64", "BOX64"), (inputs, "libmvec.so.1", "MVEC"),
                                  (HERE, "pulse.conf", "PULSE"),
                                  (HERE / "pthread", "box64-pthread.so", "PTHREAD")):
            bridge["check"](folder / name, bridge[key])
            shutil.copyfile(folder / name, stage / name)
            bridge["check"](stage / name, bridge[key])
            (stage / name).chmod(0o700 if key == "BOX64" else 0o600)
        for name in ("libstdc++.so.6", "libgcc_s.so.1"):
            files = [lib for lib in folders[0].glob(name + "*")
                     if lib.is_file() and not lib.is_symlink() and lib.resolve().is_relative_to(soldier)]
            if len(files) != 1:
                raise ValueError("Expected one Soldier copy of " + name)
            (stage / name).symlink_to(files[0])
        shutil.copyfile(HERE / "play", stage / "play")
        (stage / "play").chmod(0o700)
        if os.path.lexists(target):
            raise ValueError("Existing game directory left unchanged")
        stage.rename(target)
    return str(target / "play") + " %command%"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", type=Path, help="Directory containing pinned box64 and libmvec.so.1")
    os.umask(0o077)
    try:
        print(install(Path.home(), parser.parse_args().inputs))
    except (OSError, ValueError) as exc:
        sys.exit("Omdroid Transistor: " + str(exc))
