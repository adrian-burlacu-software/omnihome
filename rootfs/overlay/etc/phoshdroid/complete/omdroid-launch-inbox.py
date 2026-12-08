#!/usr/bin/env python3
"""Omnihome launch inbox: start (or remove) guest applications the Android home screen asked for.

The host writes `<action> <desktop-id> <unix-seconds>` files to /tmp/omdroid-host/launch/
(GuestLaunchInbox.kt). This watcher takes each one, deletes it, and once Hyprland is up:

  launch  -> `hyprctl dispatch exec` of the entry's Exec line, field codes removed
             (Terminal=true entries run through xdg-terminal-exec)
  remove  -> opens a terminal that runs `sudo pacman -Rns <owning package>`, so the user
             confirms the removal in the session; nothing is removed silently

A request only names a desktop-file id. The id is checked against a strict pattern and resolved
to an installed .desktop file in the XDG data dirs; anything else is dropped. Requests older than
MAX_AGE seconds are dropped too, so a file left by a dead session never fires later.
"""
import fcntl
import glob
import os
import re
import shlex
import subprocess
import sys
import time

INBOX = os.environ.get('OMDROID_LAUNCH_INBOX', '/tmp/omdroid-host/launch')
MAX_AGE = 180
ID = re.compile(r'^[A-Za-z0-9][A-Za-z0-9._+-]{0,200}\.desktop$')
HOME = os.environ.get('HOME', '/home/omarchy')
DATA_DIRS = [os.path.join(HOME, '.local/share'), '/opt/omarchy-android/hyprland/share',
             '/usr/local/share', '/usr/share']
FIELD_CODE = re.compile(r'%[fFuUdDnNickvm]')


def log(message):
    print('launch-inbox: ' + message, flush=True)


def desktop_file(desktop_id):
    """The installed .desktop file for an id; '-' in an id may stand for a subdirectory."""
    for base in DATA_DIRS:
        apps = os.path.join(base, 'applications')
        candidates = [os.path.join(apps, desktop_id)]
        parts = desktop_id.split('-')
        for i in range(1, len(parts)):
            candidates.append(os.path.join(apps, '-'.join(parts[:i]), '-'.join(parts[i:])))
        for path in candidates:
            if os.path.isfile(path):
                return path
    return None


def read_entry(path):
    keys, main = {}, False
    with open(path, encoding='utf-8', errors='replace') as stream:
        for raw in stream:
            line = raw.strip()
            if not line or line.startswith('#'):
                continue
            if line.startswith('['):
                main = line == '[Desktop Entry]'
                continue
            if main and '=' in line:
                key, value = line.split('=', 1)
                keys.setdefault(key.strip(), value.strip())
    return keys


def command_for(keys):
    exec_line = keys.get('Exec', '')
    try:
        argv = [a for a in shlex.split(exec_line) if not FIELD_CODE.fullmatch(a)]
    except ValueError:
        return None
    argv = [FIELD_CODE.sub('', a) for a in argv]
    if not argv:
        return None
    if keys.get('Terminal') == 'true':
        argv = ['xdg-terminal-exec'] + argv
    return shlex.join(argv)


def hyprland_ready():
    runtime = os.environ.get('XDG_RUNTIME_DIR', '/run/user/1000')
    return bool(glob.glob(os.path.join(runtime, 'hypr', '*', '.socket.sock')))


def dispatch(command):
    result = subprocess.run(['hyprctl', '--instance', '0', 'dispatch', 'exec', command],
                            capture_output=True, text=True, timeout=10)
    return result.returncode == 0 and 'ok' in result.stdout


def handle(text, now):
    parts = text.split()
    if len(parts) != 3 or parts[0] not in ('launch', 'remove') or not ID.fullmatch(parts[1]) or '..' in parts[1]:
        log('dropped malformed request')
        return True
    action, desktop_id, stamp = parts
    try:
        age = now - int(stamp)
    except ValueError:
        return True
    if age > MAX_AGE or age < -MAX_AGE:
        log(f'dropped stale request for {desktop_id}')
        return True
    path = desktop_file(desktop_id)
    if path is None:
        log(f'no installed entry {desktop_id}')
        return True
    if not hyprland_ready():
        return False  # keep the request until the desktop is up
    if action == 'launch':
        command = command_for(read_entry(path))
        if command is None:
            log(f'{desktop_id} has no usable Exec line')
            return True
        ok = dispatch(command)
        log(f'launch {desktop_id}: {"ok" if ok else "failed"}')
        return True
    owner = subprocess.run(['pacman', '-Qqo', path], capture_output=True, text=True)
    package = owner.stdout.strip().splitlines()[0] if owner.returncode == 0 and owner.stdout.strip() else None
    if package is None:
        log(f'{desktop_id} is not owned by a package (user entry): not removed')
        return True
    script = f'echo "Remove {package} (provides {desktop_id})?"; sudo pacman -Rns {shlex.quote(package)}; echo; read -rp "Press Enter to close"'
    dispatch(shlex.join(['xdg-terminal-exec', 'bash', '-c', script]))
    log(f'remove {desktop_id}: asked to remove package {package}')
    return True


def main():
    os.makedirs(INBOX, exist_ok=True)
    # One watcher per session: a second start (session retry) exits at once.
    lock = open(os.path.join(os.environ.get('XDG_RUNTIME_DIR', '/tmp'), 'omdroid-launch-inbox.lock'), 'w')
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        return 0
    while True:
        now = int(time.time())
        for name in sorted(os.listdir(INBOX)):
            if not name.endswith('.req'):
                continue
            path = os.path.join(INBOX, name)
            try:
                with open(path, encoding='ascii', errors='replace') as stream:
                    text = stream.read(512)
            except OSError:
                continue
            try:
                done = handle(text, now)
            except Exception as error:  # one bad request never stops the watcher
                log(f'error: {error}')
                done = True
            if done:
                try:
                    os.unlink(path)
                except OSError:
                    pass
        # Every syscall costs more under proot: a one-second poll is plenty for a tap.
        time.sleep(1.0)


if __name__ == '__main__':
    sys.exit(main())
