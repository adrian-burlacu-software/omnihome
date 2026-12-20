#!/usr/bin/env python3
"""Omnihome: a tap on the search field of Omarchy's menus brings up Android's keyboard.

Omarchy's FilterInput (the search field of the menu and the other filterable panels) takes
focus when its panel opens and keeps it, and it never talks to the input method: a tap on a
field that already has focus changes nothing, so no text-input event reaches the host and the
keyboard never comes up (measured on the phone, Omnihome issue #12). Each typed key also makes
the field let go of text input, so the host cannot follow it either.

This adds a TapHandler that asks the host for the keyboard directly (android-control.py
keyboard-show), and asks it to take the keyboard down again when the panel closes, only if the
tap was what raised it. A keyboard raised this way is the user's to the host, so typing in the
field does not take it down.

It edits the image's copy in place, keeps the original once beside it as
FilterInput.qml.omnihome-orig, and changes nothing when the expected lines are not there
(Omarchy changed the file) or the edit is already in. omnihome-agents.sh runs it each session,
before the shell starts.
"""
import os
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/Ui/FilterInput.qml"
CONTROL = "/etc/phoshdroid/omamobile/plugins/omdroid.android/android-control.py"
MARK_PREFIX = "// Omnihome (omnihome-menu-keyboard.py"
MARK = MARK_PREFIX + " v1)"
ANCHOR = "  onSelectedTextChanged: if (selectedText) deselect()\n"
ADDED = f"""
  {MARK}: a tap asks Android for its keyboard; closing the panel
  // takes it down again when the tap raised it. See Omnihome issue #12.
  property bool omnihomeKeyboard: false
  function omnihomeRequest(action) {{
    Quickshell.execDetached(["python3", "{CONTROL}", action])
  }}
  TapHandler {{
    onTapped: {{
      root.forceActiveFocus()
      root.omnihomeKeyboard = true
      root.omnihomeRequest("keyboard-show")
    }}
  }}
  Connections {{
    target: root.Window.window
    ignoreUnknownSignals: true
    function onVisibleChanged() {{
      if (root.omnihomeKeyboard && !(root.Window.window && root.Window.window.visible)) {{
        root.omnihomeKeyboard = false
        root.omnihomeRequest("keyboard-hide")
      }}
    }}
  }}
"""


def edit(text):
    """The edited file, or None when the file is not the one this edit was written for."""
    if text.count(ANCHOR) != 1 or "id: root" not in text or not text.rstrip().endswith("}"):
        return None
    text = text.replace(ANCHOR, ANCHOR + ADDED)
    if "import Quickshell\n" not in text:
        lines = text.split("\n")
        first = next((i for i, line in enumerate(lines) if line.startswith("import ")), None)
        if first is None:
            return None
        lines.insert(first + 1, "import Quickshell")
        text = "\n".join(lines)
    return text


def main():
    try:
        text = open(PATH).read()
    except OSError as e:
        print(f"menu-keyboard: {e}")
        return 0
    if MARK in text:
        return 0
    backup = PATH + ".omnihome-orig"
    if MARK_PREFIX in text:
        try:
            text = open(backup).read()
        except OSError:
            print("menu-keyboard: an older edit and no original beside it; left as it is")
            return 0
    new = edit(text)
    if new is None:
        print("menu-keyboard: Omarchy's FilterInput changed; left as it is")
        return 0
    if not os.path.exists(backup):
        with open(backup, "w") as f:
            f.write(text)
    tmp = PATH + ".omnihome-tmp"
    with open(tmp, "w") as f:
        f.write(new)
    os.chmod(tmp, os.stat(PATH).st_mode & 0o777)
    os.replace(tmp, PATH)
    print("menu-keyboard: a tap on a filter field brings up the keyboard")
    return 0


if __name__ == "__main__":
    sys.exit(main())
