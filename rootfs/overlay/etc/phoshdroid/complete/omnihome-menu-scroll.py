#!/usr/bin/env python3
"""Omnihome: a finger scrolls the lists of Omarchy's menu (its app list among them).

Omarchy's menu (shell plugin menu, Menu.qml) scrolls its ListView with a WheelHandler for mice
and touchpads only, and every row is covered by a hover MouseArea that selects under the
pointer; on the phone a drag over the list did not scroll it (Omnihome issue #13). Every
rebuild of the rows (icon refreshes, provider results) also puts the view back on the selected
row, which undid a scroll that did happen.

On the phone a drag over a row still opened that row instead of scrolling (touch arrives as
real wl_touch, and the list never took it over from the row's MouseArea). So a DragHandler for
touch screens is laid over the rows, as omnihome-picker-fit.py does for the image picker: it
only watches until the finger moves past the drag threshold, so a tap still reaches the row,
then it takes the touch (the row's click is cancelled), scrolls the list with the finger and
flicks it on release. Mice and touchpads keep the menu's own handling. The menu also leaves
the view alone while the list moves and for 1.5 s after (revealCursor: every rebuild put the
selected row back into view, undoing a scroll), and does not move the selection under a
finger that is scrolling (selectFromPointer). A Qt Quick test on a copy of the list's
structure covers touch and mouse taps, a touch drag that scrolls without a click, and the
rebuild after a scroll.

It edits the image's copy in place, keeps the original once beside it as
Menu.qml.omnihome-orig, and changes nothing when the expected lines are not there (Omarchy
changed the file) or the edit is already in. omnihome-agents.sh runs it each session, before
the shell starts.
"""
import os
import re
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/plugins/menu/Menu.qml"
MARK_PREFIX = "// Omnihome (omnihome-menu-scroll.py"
MARK = MARK_PREFIX + " v2)"
LIST_ID = re.compile(r"^([ \t]*)id: resultList[ \t]*\n", re.M)
REVEAL = re.compile(r"^([ \t]*)function revealCursor\(\)[ \t]*\{[ \t]*\n", re.M)
POINTER = re.compile(r"^([ \t]*)function selectFromPointer\(index, item, mouse\)[ \t]*\{[ \t]*\n", re.M)

MOVED = """{i}{mark}: when the list last moved, for revealCursor, and a
{i}// touch drag that scrolls it (issue #13): over the rows, the DragHandler lets a tap through
{i}// and takes a drag past its threshold, scrolling with the finger and flicking on release.
{i}property real omnihomeMovedAt: 0
{i}onMovingChanged: omnihomeMovedAt = Date.now()
{i}Item {{
{i}  id: omnihomeScroller
{i}  parent: resultList
{i}  anchors.fill: parent
{i}  z: 100
{i}  readonly property bool active: omnihomeDrag.active
{i}  property real startY: 0
{i}  property real lastVelocity: 0
{i}  DragHandler {{
{i}    id: omnihomeDrag
{i}    target: null
{i}    xAxis.enabled: false
{i}    acceptedDevices: PointerDevice.TouchScreen
{i}    onActiveChanged: {{
{i}      resultList.omnihomeMovedAt = Date.now()
{i}      if (active) {{
{i}        resultList.cancelFlick()
{i}        omnihomeScroller.startY = resultList.contentY
{i}        omnihomeScroller.lastVelocity = 0
{i}      }} else {{
{i}        resultList.flick(0, omnihomeScroller.lastVelocity)
{i}      }}
{i}    }}
{i}    onCentroidChanged: if (active) omnihomeScroller.lastVelocity = centroid.velocity.y
{i}    onActiveTranslationChanged: {{
{i}      if (!active) return
{i}      var bottom = resultList.originY + Math.max(0, resultList.contentHeight - resultList.height)
{i}      resultList.contentY = Math.max(resultList.originY, Math.min(bottom, omnihomeScroller.startY - activeTranslation.y))
{i}    }}
{i}  }}
{i}}}
"""
HOLD = ("{i}  {mark}: not while the user scrolls, nor just after.\n"
        "{i}  if (resultList.moving || omnihomeScroller.active || Date.now() - resultList.omnihomeMovedAt < 1500) return\n")
STILL = ("{i}  {mark}: a finger that scrolls does not select.\n"
         "{i}  if (resultList.moving || omnihomeScroller.active) return\n")


def edit(text):
    """The edited file, or None when the file is not the one this edit was written for."""
    found = [r.findall(text) for r in (LIST_ID, REVEAL, POINTER)]
    if any(len(f) != 1 for f in found):
        return None
    for regex, block in ((LIST_ID, MOVED), (REVEAL, HOLD), (POINTER, STILL)):
        text = regex.sub(lambda m: m.group(0) + block.format(i=m.group(1), mark=MARK), text, count=1)
    return text


def main():
    try:
        text = open(PATH).read()
    except OSError as e:
        print(f"menu-scroll: {e}")
        return 0
    if MARK in text:
        return 0
    backup = PATH + ".omnihome-orig"
    if MARK_PREFIX in text:
        try:
            text = open(backup).read()
        except OSError:
            print("menu-scroll: an older edit and no original beside it; left as it is")
            return 0
    new = edit(text)
    if new is None:
        print("menu-scroll: Omarchy's menu changed; left as it is")
        return 0
    if not os.path.exists(backup):
        with open(backup, "w") as f:
            f.write(text)
    tmp = PATH + ".omnihome-tmp"
    with open(tmp, "w") as f:
        f.write(new)
    os.chmod(tmp, os.stat(PATH).st_mode & 0o777)
    os.replace(tmp, PATH)
    print("menu-scroll: the menu's lists scroll by touch")
    return 0


if __name__ == "__main__":
    sys.exit(main())
