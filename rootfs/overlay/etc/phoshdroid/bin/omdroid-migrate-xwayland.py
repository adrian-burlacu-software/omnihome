#!/usr/bin/env python3
"""Remove the inherited outer-X DISPLAY override before starting Hyprland.

Only the exact standalone stock hl.env call is migrated. Other environment
settings, custom DISPLAY expressions/values, comments and strings are preserved.
"""
import argparse
import hashlib
import os
from pathlib import Path
import re
import stat
import sys
import tempfile

STOCK = b'hl.env("DISPLAY", ":0")'
LONG_BRACKET = re.compile(rb"\[(=*)\[")


def remove_stock_display(raw):
    """Scan Lua strings/comments without interpreting or rewriting user code."""
    out = bytearray()
    copied = pos = 0
    while pos < len(raw):
        if pos == 0 or raw[pos - 1] == 10:
            end = raw.find(b"\n", pos)
            end = len(raw) if end < 0 else end + 1
            if raw[pos:end].rstrip(b"\r\n") == STOCK:
                out.extend(raw[copied:pos])
                copied = pos = end
                continue

        comment = raw.startswith(b"--", pos)
        opening = LONG_BRACKET.match(raw, pos + 2 if comment else pos)
        if opening:
            closing = b"]" + opening[1] + b"]"
            end = raw.find(closing, opening.end())
            pos = len(raw) if end < 0 else end + len(closing)
        elif comment:
            end = raw.find(b"\n", pos)
            pos = len(raw) if end < 0 else end + 1
        elif raw[pos:pos + 1] in (b'"', b"'"):
            quote = raw[pos]
            pos += 1
            while pos < len(raw):
                if raw[pos] == 92:  # Lua string escape, including an escaped newline.
                    pos += 2
                elif raw[pos] == quote:
                    pos += 1
                    break
                else:
                    pos += 1
        else:
            pos += 1
    out.extend(raw[copied:])
    return bytes(out)


def migrate(path):
    try:
        target = path.resolve(strict=True)
    except FileNotFoundError:
        return False
    info = target.stat()
    if not stat.S_ISREG(info.st_mode):
        raise ValueError(f"not a regular configuration file: {path}")
    before = target.read_bytes()
    after = remove_stock_display(before)
    if after == before:
        return False

    # Retain the exact original, including any user additions, before replacing
    # the target. Content-addressed backups also allow a restored stock config
    # to be migrated again without overwriting a previous backup.
    digest = hashlib.sha256(before).hexdigest()
    backup = target.with_name(target.name + ".before-xwayland-display-" + digest)
    created_backup = False
    try:
        with backup.open("xb") as stream:
            created_backup = True
            os.fchmod(stream.fileno(), stat.S_IMODE(info.st_mode))
            stream.write(before)
    except FileExistsError:
        if backup.is_symlink() or backup.read_bytes() != before:
            raise ValueError(f"backup does not match original: {backup}")
    except OSError:
        if created_backup:
            backup.unlink(missing_ok=True)
        raise

    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=target.parent, prefix=".omdroid-display-", delete=False) as stream:
            temporary = Path(stream.name)
            os.fchmod(stream.fileno(), stat.S_IMODE(info.st_mode))
            stream.write(after)
        if path.resolve(strict=True) != target or target.read_bytes() != before:
            raise ValueError(f"configuration changed during migration: {path}")
        os.replace(temporary, target)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    print(f"xwayland: removed stock DISPLAY=:0 override from {path}; backup: {backup}")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path)
    args = parser.parse_args()
    try:
        migrate(args.config)
    except (OSError, ValueError, RuntimeError) as error:
        print(f"xwayland: display migration failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
