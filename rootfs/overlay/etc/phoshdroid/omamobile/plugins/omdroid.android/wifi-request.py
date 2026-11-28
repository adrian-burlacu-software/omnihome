#!/usr/bin/env python3
"""Send a bounded native-widget action. Credentials travel over stdin, never argv."""
import json
import os
from pathlib import Path
import sys
import uuid


def send(action, body=None, directory=Path('/tmp/omdroid-android/wifi-requests')):
    if action not in ('scan', 'observe', 'connect'):
        raise ValueError('Unknown action')
    payload = dict(body or {}, action=action, id=uuid.uuid4().hex)
    data = json.dumps(payload, ensure_ascii=True).encode()
    if len(data) > 2048:
        raise ValueError('Request too large')
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError('Bridge unavailable')
    temporary = directory / (payload['id'] + '.new')
    try:
        fd = os.open(temporary, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(fd, 'wb') as stream:
            stream.write(data)
        os.replace(temporary, temporary.with_suffix('.request'))
    finally:
        temporary.unlink(missing_ok=True)
    return payload['id']


if __name__ == '__main__':
    try:
        action = sys.argv[1] if len(sys.argv) == 2 else ''
        body = json.loads(sys.stdin.buffer.readline(2049)) if action == 'connect' else None
        if body is not None and (not isinstance(body, dict) or set(body) - {'ssid', 'security', 'password'}):
            raise ValueError('Invalid request')
        print(send(action, body))
    except (OSError, ValueError, TypeError):
        print('Wi-Fi request unavailable', file=sys.stderr)
        sys.exit(1)
