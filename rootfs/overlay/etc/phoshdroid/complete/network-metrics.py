#!/usr/bin/env python3
"""Read Android's app traffic counters for Omarchy's existing speed-test helper."""
import importlib.util
import json
from pathlib import Path
import sys
import time

sys.dont_write_bytecode = True

helper = Path(__file__).resolve().parents[1] / 'omamobile/plugins/omdroid.android/wifi-request.py'
spec = importlib.util.spec_from_file_location('wifi_request', helper)
request = importlib.util.module_from_spec(spec)
spec.loader.exec_module(request)


def counters(direction):
    request.send('observe')
    key = {'down': 'rx_bytes', 'up': 'tx_bytes'}[direction]
    for _ in range(20):
        try:
            raw = Path('/tmp/omdroid-android/wifi.json').read_text()
            state = json.loads(raw) if len(raw) <= 32768 else {}
            stamp, value = state.get('timestamp'), state.get(key)
            if (type(stamp) in (int, float) and 0 <= time.time() * 1000 - stamp < 5000
                    and type(value) in (int, float) and 0 <= value < 2**53):
                return int(value), int(stamp)
        except (OSError, ValueError):
            pass
        time.sleep(0.1)
    raise ValueError('Android traffic measurements unavailable')


if __name__ == '__main__':
    try:
        print(*counters(sys.argv[1]))
    except (IndexError, KeyError, OSError, ValueError) as error:
        print('Android traffic measurements unavailable', file=sys.stderr)
        sys.exit(1)
