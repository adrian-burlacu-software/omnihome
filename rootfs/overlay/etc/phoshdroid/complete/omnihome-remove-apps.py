#!/usr/bin/env python3
"""Omnihome: take Omarchy's default apps that have no use on the phone out of the app list.

Basecamp, Discord, Docker and HEY come with Omarchy's install. An entry the install put in
~/.local/share/applications (Omarchy's web apps and TUI launchers live there) is deleted with
its icon; an entry elsewhere on XDG_DATA_DIRS is hidden by a copy of the same name in
~/.local/share/applications with NoDisplay=true, which the user's directory takes precedence for.

Each app is handled once: its name goes into ~/.local/state/omnihome/removed-apps, and an app
the user installs again afterwards is left alone. omnihome-agents.sh runs it each session.
OMNIHOME_KEEP_APPS=1 in ~/.config/omdroid/session.env turns it off.
"""
import configparser
import os
import sys

NAMES = ("Basecamp", "Discord", "Docker", "HEY")
HOME = os.path.expanduser("~")
USER_APPS = os.path.join(HOME, ".local/share/applications")
STATE = os.path.join(HOME, ".local/state/omnihome/removed-apps")


def data_dirs():
    dirs = os.environ.get("XDG_DATA_DIRS") or "/usr/local/share:/usr/share"
    return [os.path.join(d, "applications") for d in dirs.split(":") if d]


def entry_name(path):
    """The [Desktop Entry] Name of a .desktop file, or None."""
    parser = configparser.RawConfigParser(strict=False, interpolation=None)
    parser.optionxform = str
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            parser.read_file(f)
        return parser.get("Desktop Entry", "Name", fallback=None), parser
    except (OSError, configparser.Error):
        return None, None


def wanted(name):
    for n in NAMES:
        if name is not None and name.strip().lower() == n.lower():
            return n
    return None


def remove_user_entry(path, parser):
    icon = parser.get("Desktop Entry", "Icon", fallback="")
    os.remove(path)
    # Omarchy's web apps keep their icon beside the entries, under icons/.
    if icon and os.path.isabs(icon) and os.path.realpath(icon).startswith(os.path.realpath(USER_APPS) + os.sep):
        try:
            os.remove(icon)
        except OSError:
            pass


def hide_system_entry(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        lines = f.read().split("\n")
    out, in_main, added = [], False, False
    for line in lines:
        stripped = line.strip()
        if stripped.startswith("["):
            if in_main and not added:
                out.append("NoDisplay=true")
                added = True
            in_main = stripped == "[Desktop Entry]"
        elif in_main and stripped.split("=", 1)[0].strip() == "NoDisplay":
            continue
        out.append(line)
    if in_main and not added:
        out.append("NoDisplay=true")
    target = os.path.join(USER_APPS, os.path.basename(path))
    tmp = target + ".omnihome-tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write("\n".join(out).rstrip("\n") + "\n")
    os.replace(tmp, target)


def main():
    if os.environ.get("OMNIHOME_KEEP_APPS") == "1":
        return 0
    try:
        with open(STATE) as f:
            done = {line.strip() for line in f if line.strip()}
    except OSError:
        done = set()
    acted = []
    seen = set()
    for directory in [USER_APPS] + data_dirs():
        try:
            files = sorted(os.listdir(directory))
        except OSError:
            continue
        for fname in files:
            if not fname.endswith(".desktop") or fname.startswith("omnihome-"):
                continue
            path = os.path.join(directory, fname)
            # The first directory that has a desktop id wins, as for the launcher.
            if fname in seen or not os.path.isfile(path):
                continue
            seen.add(fname)
            name, parser = entry_name(path)
            app = wanted(name)
            if not app or app in done:
                continue
            try:
                if directory == USER_APPS:
                    remove_user_entry(path, parser)
                    acted.append((app, "removed"))
                else:
                    os.makedirs(USER_APPS, exist_ok=True)
                    hide_system_entry(path)
                    acted.append((app, "hidden"))
            except OSError as e:
                print(f"remove-apps: {app}: {e}")
    if acted:
        os.makedirs(os.path.dirname(STATE), exist_ok=True)
        with open(STATE, "a") as f:
            for app in sorted({a for a, _ in acted}):
                f.write(app + "\n")
        print("remove-apps: " + ", ".join(f"{a} {how}" for a, how in acted))
    return 0


if __name__ == "__main__":
    sys.exit(main())
