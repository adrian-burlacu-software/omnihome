#!/usr/bin/env python3
"""Bounded Bluetooth actions. Device identity is an opaque session token, never a MAC."""
import json
import os
from pathlib import Path
import re
import sys
import uuid


def send(action, device='', directory=Path('/tmp/omdroid-android/bluetooth-requests'), client='0' * 32):
    if not re.fullmatch('[a-f0-9]{32}', client):
        raise ValueError('Invalid observer identity')
    if not (action == 'pair' and re.fullmatch('[a-f0-9]{32}', device) or
            action in ('observe', 'stop', 'scan', 'access', 'power', 'manage') and device == ''):
        raise ValueError('Invalid Bluetooth action')
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError('Bluetooth bridge unavailable')
    path = directory / (uuid.uuid4().hex + '.new')
    try:
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'w') as stream:
            json.dump({'action': action, 'device': device, 'client': client}, stream)
        os.replace(path, path.with_suffix('.request'))
    finally:
        path.unlink(missing_ok=True)


if __name__ == '__main__':
    try:
        if len(sys.argv) not in (3, 4):
            raise ValueError('Invalid arguments')
        send(sys.argv[1], sys.argv[3] if len(sys.argv) == 4 else '', client=sys.argv[2])
    except (OSError, ValueError):
        print('Bluetooth action unavailable', file=sys.stderr)
        sys.exit(1)
