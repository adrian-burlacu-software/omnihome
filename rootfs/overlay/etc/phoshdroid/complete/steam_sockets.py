#!/usr/bin/python3 -I
"""Report only live Steam loopback sockets in this app's private launch."""
import os
from pathlib import Path
import re
import socket
import stat
import struct
import sys


def credentials(sock):
    return struct.unpack("=iII", sock.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))


def query(base, port):
    info = base.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.geteuid() or info.st_mode & 0o077:
        return
    # The Android uid reported by the kernel differs from PRoot's guest uid.
    # Compare kernel identities first, then report only the shared guest uid.
    local, peer = socket.socketpair()
    with local, peer:
        _, own_uid, _ = credentials(local)
    row = struct.Struct("=II")
    for owner in base.glob("owner-*"):
        key = re.fullmatch(r"owner-([1-9][0-9]*)-[0-9]{1,2}", owner.name)
        if not key:
            continue
        try:
            if not stat.S_ISSOCK(owner.lstat().st_mode):
                continue
            with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as sock:
                sock.settimeout(0.5)
                sock.connect(str(owner))
                # The kernel identifies the process answering this query.
                pid, uid, _ = credentials(sock)
                if key[1] != str(pid) or pid <= 0 or uid != own_uid:
                    continue
                # Resolve the real parent at query time. Ignore stale registrations.
                status = (Path("/proc") / str(pid) / "status").read_bytes()
                match = re.search(rb"(?m)^PPid:\s+([0-9]+)$", status)
                if not match or not re.search(rb"(?m)^Name:\s+(steam|steamwebhelper)$", status):
                    continue
                ppid = int(match[1])
                for _ in range(256):
                    buf = sock.recv(row.size + 1)
                    if len(buf) != row.size:
                        break
                    source, dest = row.unpack(buf)
                    if source == port and 0 < dest <= 65535:
                        yield pid, ppid, os.geteuid(), source, dest
        except OSError:
            continue


def main(args):
    if len(args) != 5 or args[:4] != ["-P", "-F", "upnR", "-i"]:
        return 1
    match = re.fullmatch(r"TCP@127\.0\.0\.1:([1-9][0-9]{0,4})", args[4])
    base = os.getenv("OMDROID_STEAM_OWNERS")
    if not match or not base or not os.path.isabs(base) or int(match[1]) > 65535:
        return 1
    try:
        rows = set(query(Path(base), int(match[1])))
    except OSError:
        return 1
    if len(rows) != 1:
        return 1
    pid, ppid, uid, source, dest = rows.pop()
    print(f"p{pid}\nR{ppid}\nu{uid}\nn127.0.0.1:{source}->127.0.0.1:{dest}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
