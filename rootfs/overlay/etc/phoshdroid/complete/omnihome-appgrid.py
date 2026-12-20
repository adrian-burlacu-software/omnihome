#!/usr/bin/env python3
"""Omnihome: the Apps page of Omarchy's menu scrolls by touch and its search bar brings up the keyboard.

The Apps entry of Omarchy's menu opens the dock's app grid (shell plugin dock, AppGrid.qml,
layer omarchy-dock-apps), not a menu page (found on the phone, Omnihome issue #13). There:

- The search bar is a Rectangle with a Text: typing reaches the grid as keys, but there is no
  text field, so a tap on the bar told the host nothing and the keyboard never came up.
- Every cell's MouseArea sets preventStealing and turns any movement into dragging the app to
  Omarchy's dock, so a finger could never scroll the grid.

This adds, as for the menu (omnihome-menu-keyboard.py, omnihome-menu-scroll.py):

- a TapHandler on the search bar that asks the host for the keyboard (android-control.py
  keyboard-show) and, when the grid closes, takes it down again if the tap raised it;
- a DragHandler for touch screens over the grid: a tap still reaches the cell, a drag past the
  threshold scrolls the grid with the finger and flicks on release. While a finger is down the
  cells neither hold on to the press nor start dragging the app; a mouse still drags apps to
  the dock as before.

It edits the image's copy in place, keeps the original once beside it as
AppGrid.qml.omnihome-orig, and changes nothing when the expected lines are not there (Omarchy
changed the file) or the edit is already in. omnihome-agents.sh runs it each session, before
the shell starts.
"""
import os
import re
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/plugins/dock/AppGrid.qml"
CONTROL = "/etc/phoshdroid/omamobile/plugins/omdroid.android/android-control.py"
MARK_PREFIX = "// Omnihome (omnihome-appgrid.py"
MARK = MARK_PREFIX + " v1)"

GRID_ID = re.compile(r"^([ \t]*)id: grid[ \t]*\n", re.M)
BAR_HEIGHT = re.compile(r"^([ \t]*)height: root\.headerHeight[ \t]*\n", re.M)
STEALING = re.compile(r"^([ \t]*)preventStealing: true[ \t]*\n", re.M)
DRAG_TO = "if (cell.moved) root.dragTo("
SEARCH_TEXT = 'Commons.I18n.t("dock.searchApps")'

SEARCH = """{i}{mark}: a tap on the search bar asks Android for its keyboard
{i}// (typing reaches the grid as keys); the grid closing takes it down again when the tap
{i}// raised it. See Omnihome issue #13.
{i}Item {{
{i}  id: omnihomeSearch
{i}  anchors.fill: parent
{i}  property bool keyboard: false
{i}  function request(action) {{
{i}    Quickshell.execDetached(["python3", "{control}", action])
{i}  }}
{i}  TapHandler {{
{i}    gesturePolicy: TapHandler.ReleaseWithinBounds
{i}    onTapped: {{
{i}      keyCatcher.forceActiveFocus()
{i}      omnihomeSearch.keyboard = true
{i}      omnihomeSearch.request("keyboard-show")
{i}    }}
{i}  }}
{i}  Connections {{
{i}    target: omnihomeSearch.Window.window
{i}    ignoreUnknownSignals: true
{i}    function onVisibleChanged() {{
{i}      if (omnihomeSearch.keyboard && !(omnihomeSearch.Window.window && omnihomeSearch.Window.window.visible)) {{
{i}        omnihomeSearch.keyboard = false
{i}        omnihomeSearch.request("keyboard-hide")
{i}      }}
{i}    }}
{i}  }}
{i}}}
"""

SCROLLER = """{i}{mark}: a finger scrolls the grid (issue #13). Over the cells, the
{i}// DragHandler lets a tap through and takes a drag past its threshold, scrolling with the
{i}// finger and flicking on release; while a finger is down the cells do not drag the app.
{i}Item {{
{i}  id: omnihomeGridScroller
{i}  parent: grid
{i}  anchors.fill: parent
{i}  z: 100
{i}  readonly property bool touching: omnihomeTouch.active || omnihomeGridDrag.active
{i}  property real startY: 0
{i}  property real lastVelocity: 0
{i}  PointHandler {{
{i}    id: omnihomeTouch
{i}    acceptedDevices: PointerDevice.TouchScreen
{i}  }}
{i}  DragHandler {{
{i}    id: omnihomeGridDrag
{i}    target: null
{i}    xAxis.enabled: false
{i}    acceptedDevices: PointerDevice.TouchScreen
{i}    onActiveChanged: {{
{i}      if (active) {{
{i}        grid.cancelFlick()
{i}        omnihomeGridScroller.startY = grid.contentY
{i}        omnihomeGridScroller.lastVelocity = 0
{i}      }} else {{
{i}        grid.flick(0, omnihomeGridScroller.lastVelocity)
{i}      }}
{i}    }}
{i}    onCentroidChanged: if (active) omnihomeGridScroller.lastVelocity = centroid.velocity.y
{i}    onActiveTranslationChanged: {{
{i}      if (!active) return
{i}      var bottom = grid.originY + Math.max(0, grid.contentHeight - grid.height)
{i}      grid.contentY = Math.max(grid.originY, Math.min(bottom, omnihomeGridScroller.startY - activeTranslation.y))
{i}    }}
{i}  }}
{i}}}
"""


def edit(text):
    """The edited file, or None when the file is not the one this edit was written for."""
    for regex in (GRID_ID, BAR_HEIGHT, STEALING):
        if len(regex.findall(text)) != 1:
            return None
    if text.count(DRAG_TO) != 1 or SEARCH_TEXT not in text or "id: keyCatcher" not in text:
        return None
    text = GRID_ID.sub(lambda m: m.group(0) + SCROLLER.format(i=m.group(1), mark=MARK), text, count=1)
    text = BAR_HEIGHT.sub(lambda m: m.group(0) + SEARCH.format(i=m.group(1), mark=MARK, control=CONTROL), text, count=1)
    text = STEALING.sub(lambda m: "%s%s: a finger lets the grid scroll.\n%spreventStealing: !omnihomeGridScroller.touching\n"
                        % (m.group(1), MARK, m.group(1)), text, count=1)
    text = text.replace(DRAG_TO, "if (cell.moved && !omnihomeGridScroller.touching) root.dragTo(", 1)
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
        print(f"appgrid: {e}")
        return 0
    if MARK in text:
        return 0
    backup = PATH + ".omnihome-orig"
    if MARK_PREFIX in text:
        try:
            text = open(backup).read()
        except OSError:
            print("appgrid: an older edit and no original beside it; left as it is")
            return 0
    new = edit(text)
    if new is None:
        print("appgrid: Omarchy's app grid changed; left as it is")
        return 0
    if not os.path.exists(backup):
        with open(backup, "w") as f:
            f.write(text)
    tmp = PATH + ".omnihome-tmp"
    with open(tmp, "w") as f:
        f.write(new)
    os.chmod(tmp, os.stat(PATH).st_mode & 0o777)
    os.replace(tmp, PATH)
    print("appgrid: the app grid scrolls by touch and its search bar brings up the keyboard")
    return 0


if __name__ == "__main__":
    sys.exit(main())
