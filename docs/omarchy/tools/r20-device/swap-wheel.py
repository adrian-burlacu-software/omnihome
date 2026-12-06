#!/usr/bin/env python3
"""Swap the bundled pip wheel in a tar stream, preserving every other member
byte-for-byte (ownership, modes, ordering).

    zstd -dc rootfs-agent.bin | python3 swap-wheel.py <wheel> <old-basename> <new-basename> | zstd -19 -T0 -o new.bin
"""
import io
import sys
import tarfile

wheel_path, old_name, new_name = sys.argv[1:4]
payload = open(wheel_path, 'rb').read()

src = tarfile.open(fileobj=sys.stdin.buffer, mode='r|')
out = tarfile.open(fileobj=sys.stdout.buffer, mode='w|', format=tarfile.PAX_FORMAT)
swapped = 0
for member in src:
    if member.isreg() and member.name.endswith(old_name):
        member.size = len(payload)
        member.name = member.name[: -len(old_name)] + new_name
        out.addfile(member, io.BytesIO(payload))
        swapped += 1
        continue
    handle = src.extractfile(member) if member.isreg() else None
    out.addfile(member, handle)
out.close()
src.close()
sys.stderr.write(f'swapped={swapped}\n')
if swapped != 1:
    sys.exit('expected exactly one wheel to swap')
