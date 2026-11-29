#!/usr/bin/env python3
"""Check the overlay manifest against the final APK, after Android asset filtering."""
import hashlib
from pathlib import PurePosixPath
import sys
import zipfile


def verify(path):
    with zipfile.ZipFile(path) as apk:
        lines = apk.read("assets/guest-overlay.manifest").decode().splitlines()
        if not lines or lines[0] != "omdroid-overlay-v1":
            raise ValueError("unsupported overlay manifest")
        listed = set()
        for line in lines[1:]:
            digest, size, relative = line.split("\t")
            if relative.startswith("/") or ".." in PurePosixPath(relative).parts or relative in listed:
                raise ValueError("invalid/duplicate overlay path: " + relative)
            data = apk.read("assets/guest-overlay/" + relative)
            if len(data) != int(size) or hashlib.sha256(data).hexdigest() != digest:
                raise ValueError("overlay checksum mismatch: " + relative)
            listed.add(relative)
        packaged = {name.removeprefix("assets/guest-overlay/") for name in apk.namelist()
                    if name.startswith("assets/guest-overlay/") and not name.endswith("/")}
        if listed != packaged:
            raise ValueError("overlay manifest does not cover the packaged files")
        print(f"Overlay manifest: {len(listed)} packaged files verified")


if __name__ == "__main__":
    verify(sys.argv[1])
