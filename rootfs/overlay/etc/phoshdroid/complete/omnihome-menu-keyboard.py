#!/usr/bin/env python3
"""Omnihome: takes back the old "a tap on a menu's search field brings up the keyboard" edit.

Earlier versions edited Omarchy's FilterInput (the search field of the menu and the other
filterable panels) so that a tap asked Android for its keyboard through Omdroid's Android
controls (issue #12). Those controls are gone, and the keyboard comes up from the desktop's
keyboard button instead, so the edit would only call a helper that no longer exists.

The edit was made in place in the image's copy, with the original kept beside it as
FilterInput.qml.omnihome-orig: when the file still carries the edit, this puts the original
back, once. It changes nothing otherwise. omnihome-agents.sh runs it each session, before the
shell starts.
"""
import os
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/Ui/FilterInput.qml"
MARK_PREFIX = "// Omnihome (omnihome-menu-keyboard.py"


def main():
    try:
        text = open(PATH).read()
    except OSError:
        return 0
    if MARK_PREFIX not in text:
        return 0
    backup = PATH + ".omnihome-orig"
    try:
        original = open(backup).read()
    except OSError:
        print("menu-keyboard: an old edit and no original beside it; left as it is")
        return 0
    tmp = PATH + ".omnihome-tmp"
    with open(tmp, "w") as f:
        f.write(original)
    os.chmod(tmp, os.stat(PATH).st_mode & 0o777)
    os.replace(tmp, PATH)
    os.remove(backup)
    print("menu-keyboard: Omarchy's search field is as Omarchy ships it again")
    return 0


if __name__ == "__main__":
    sys.exit(main())
