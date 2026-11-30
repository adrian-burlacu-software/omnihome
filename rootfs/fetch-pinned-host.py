#!/usr/bin/env python3
"""Reuse the tested v25 Termux runtime while upgrading only the guest desktop."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import zipfile

rootfs = Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--apk", type=Path, default=Path.home() / "omarchy-payload/omdroid-0.0.25-alpha.apk")
args = parser.parse_args()
lock = json.loads((rootfs / "desktop.lock.json").read_text())
if not args.apk.exists():
    args.apk.parent.mkdir(parents=True, exist_ok=True)
    partial = args.apk.with_suffix(".partial")
    subprocess.run(["curl", "--fail", "--location", "--retry", "3", lock["host_apk_url"], "-o", str(partial)], check=True)
    partial.replace(args.apk)
with args.apk.open("rb") as stream:
    if hashlib.file_digest(stream, "sha256").hexdigest() != lock["host_apk_sha256"]:
        raise ValueError("Host runtime APK checksum mismatch")
main = rootfs.parent / "app/src/main"
members = {"assets/bootstrap.bin": main / "assets/bootstrap.bin"}
with zipfile.ZipFile(args.apk) as archive:
    for member, destination in members.items():
        destination.parent.mkdir(parents=True, exist_ok=True)
        with archive.open(member) as source, destination.open("wb") as target:
            shutil.copyfileobj(source, target)
        destination.chmod(0o644)
print("Pinned v0.0.25 bootstrap extracted; native helper libraries remain pinned in git.")
