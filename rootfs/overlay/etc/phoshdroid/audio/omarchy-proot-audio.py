#!/usr/bin/env python3
"""Use Android's media volume for the bundled Omarchy desktop audio panel."""
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid

BRIDGE = Path("/tmp/omdroid-android")


def reading(snapshot, now):
    if snapshot.get("schema") != 2:
        raise ValueError("unsupported audio snapshot")
    for field in ("mediaVolume", "mediaMuted", "mediaVolumeFixed"):
        age = now - snapshot["observed"][field]
        if not 0 <= age < 10_000:
            raise ValueError("audio state expired")
    percent, muted, fixed = (snapshot[k] for k in ("mediaVolume", "mediaMuted", "mediaVolumeFixed"))
    if type(percent) is not int or not 0 <= percent <= 100 or type(muted) is not bool or type(fixed) is not bool:
        raise ValueError("invalid audio state")
    return percent, muted, fixed


def request(action):
    directory = BRIDGE / "requests"
    temporary = directory / (uuid.uuid4().hex + ".new")
    try:
        with temporary.open("x") as stream:
            stream.write(action + "\n")
        # A drag can update faster than the host serves it. Keep the latest desired
        # media setting instead of queuing stale intermediate positions.
        os.replace(temporary, directory / "media-volume.request")
    finally:
        temporary.unlink(missing_ok=True)


def main(args):
    status = args == ["status"]
    if not (status or args == ["mute-toggle"] or
            len(args) == 2 and args[0] == "volume" and 1 <= len(args[1]) <= 3 and
            args[1].isascii() and args[1].isdigit() and 0 <= int(args[1]) <= 100):
        return 2
    try:
        percent, muted, fixed = reading(json.loads((BRIDGE / "state.json").read_text()), time.time() * 1000)
        # An Android volume reading alone does not mean the guest has an audio sink.
        subprocess.run(["pactl", "--server=tcp:127.0.0.1:4715", "get-default-sink"],
                       check=True, capture_output=True, timeout=2)
        if status:
            print(f"{percent} {int(muted)} {int(not fixed)}")
        elif fixed:
            return 1
        elif args == ["mute-toggle"]:
            request("media-unmute" if muted else "media-mute")
        else:
            request("media-volume:" + str(int(args[1])))
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError):
        if status:
            print("0 1 0")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
