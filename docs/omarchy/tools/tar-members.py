#!/usr/bin/env python3
"""List a guest image's members in archive order with their stream offsets.

    zstd -dc rootfs.bin | tar_members.py > members.tsv

One line per member: index, kind (f/d/l/h), size, offset of its header in the
uncompressed stream, name. Reads the tar from stdin without extracting anything.
"""
import sys
import tarfile

KIND = {tarfile.REGTYPE: "f", tarfile.AREGTYPE: "f", tarfile.DIRTYPE: "d",
        tarfile.SYMTYPE: "l", tarfile.LNKTYPE: "h"}

with tarfile.open(fileobj=sys.stdin.buffer, mode="r|") as tar:
    for index, member in enumerate(tar):
        kind = KIND.get(member.type, "?")
        name = member.name[2:] if member.name.startswith("./") else member.name
        print(f"{index}\t{kind}\t{member.size if kind == 'f' else 0}\t{member.offset}\t{name}")
