#!/usr/bin/env python3
"""Omnihome: the Apps page of Omarchy's menu scrolls by touch.

The Apps entry of Omarchy's menu opens the dock's app grid (shell plugin dock, AppGrid.qml,
layer omarchy-dock-apps), not a menu page (found on the phone, Omnihome issue #13). Every cell's
MouseArea sets preventStealing and turns any movement into dragging the app to Omarchy's dock,
so a finger could never scroll the grid.

This adds, as for the menu (omnihome-menu-scroll.py), a DragHandler for touch screens over the
grid: a tap still reaches the cell, a drag past the threshold scrolls the grid with the finger
and flicks on release. While a finger is down the cells neither hold on to the press nor start
dragging the app; a mouse still drags apps to the dock as before.

Version 1 also made a tap on the search bar ask Android for its keyboard; that went with
Omdroid's Android controls (the keyboard comes up from the desktop's keyboard button). A file
with an older edit is edited again from the original kept beside it.

It edits the image's copy in place, keeps the original once beside it as
AppGrid.qml.omnihome-orig, and changes nothing when the expected lines are not there (Omarchy
changed the file) or the edit is already in. omnihome-agents.sh runs it each session, before
the shell starts.
"""
import os
import re
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/plugins/dock/AppGrid.qml"
MARK_PREFIX = "// Omnihome (omnihome-appgrid.py"
MARK = MARK_PREFIX + " v2)"

GRID_ID = re.compile(r"^([ \t]*)id: grid[ \t]*\n", re.M)
STEALING = re.compile(r"^([ \t]*)preventStealing: true[ \t]*\n", re.M)
DRAG_TO = "if (cell.moved) root.dragTo("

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
    for regex in (GRID_ID, STEALING):
        if len(regex.findall(text)) != 1:
            return None
    if text.count(DRAG_TO) != 1:
        return None
    text = GRID_ID.sub(lambda m: m.group(0) + SCROLLER.format(i=m.group(1), mark=MARK), text, count=1)
    text = STEALING.sub(lambda m: "%s%s: a finger lets the grid scroll.\n%spreventStealing: !omnihomeGridScroller.touching\n"
                        % (m.group(1), MARK, m.group(1)), text, count=1)
    text = text.replace(DRAG_TO, "if (cell.moved && !omnihomeGridScroller.touching) root.dragTo(", 1)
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
    print("appgrid: the app grid scrolls by touch")
    return 0


if __name__ == "__main__":
    sys.exit(main())
