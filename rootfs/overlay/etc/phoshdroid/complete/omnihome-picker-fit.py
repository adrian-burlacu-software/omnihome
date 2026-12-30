#!/usr/bin/env python3
"""Omnihome: fit Omarchy's image picker (Style > Background, Style > Theme) to a phone.

Omarchy's picker (shell plugin image-picker) is laid out for a laptop: the selected
image is 768 points wide, wider than a phone held upright (about 540), so the card
ran off both sides. And it cuts each image to a slanted card with a MultiEffect mask,
which on this phone's GPU draws nothing: the picker opened, but showed only two lines.

This sizes the card to the screen (same proportions, at most Omarchy's own size),
turns the mask layer off (the images are drawn straight; the slanted frame is still
drawn on top), and adds a sideways swipe through the images (the picker only moved
with arrow keys, a wheel or a tap on the next slice). It edits the image's copy of the plugin in place, keeps the original
once beside it as ImagePicker.qml.omnihome-orig, and changes nothing when the
expected lines are not there (Omarchy changed the file) or the edit is already in.
omnihome-agents.sh runs it each session, before the shell starts.
"""
import os
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else "/usr/share/omarchy/shell/plugins/image-picker/ImagePicker.qml"
# The edit's version is in its mark: a file with an older edit is redone from the original kept
# beside it.
MARK_PREFIX = "// Omnihome (omnihome-picker-fit.py"
MARK = MARK_PREFIX + " v5)"
EDITS = [
    (
        """  property int expandedWidth: 768
  property int expandedHeight: 475
  property int sliceWidth: 108
  property int sliceHeight: 432
""",
        f"""  {MARK}: sized to the screen, at most Omarchy's 768 x 475.
  property int expandedWidth: Math.min(768, Math.max(240, panel.width - 60))
  property int expandedHeight: Math.round(expandedWidth * 475 / 768)
  property int sliceWidth: Math.round(expandedWidth * 108 / 768)
  property int sliceHeight: Math.round(expandedHeight * 432 / 475)
""",
    ),
    (
        # Omarchy 4.6 turns the mask's layer on with the mask shape's (root.opened); before it, always.
        (
            """                layer.enabled: true
                layer.smooth: true
                layer.effect: MultiEffect {""",
            """                layer.enabled: maskShape.layer.enabled
                layer.smooth: true
                layer.effect: MultiEffect {""",
        ),
        f"""                {MARK}: the mask draws nothing on the phone's GPU.
                layer.enabled: false
                layer.smooth: true
                layer.effect: MultiEffect {{""",
    ),
    (
        """          Keys.priority: Keys.BeforeItem
          Keys.onPressed: function(event) {""",
        f"""          {MARK}: a sideways swipe moves through the images, as the
          // arrow keys do (a phone has neither keys nor a wheel). A tap still picks or applies.
          // Above the cards, whose MouseAreas would take the press first; the
          // handler only watches until the finger moves sideways, so taps still
          // reach the cards.
          Item {{
            anchors.fill: parent
            z: 100
            DragHandler {{
              target: null
              enabled: root.layoutSettled
              yAxis.enabled: false
              dragThreshold: 6
              // One image per stepPx the finger travels, as it travels: the picker
              // follows the finger instead of waiting for it to lift (a lift that
              // never arrives, or a translation already back at 0, lost the swipe).
              readonly property real stepPx: 56
              property real used: 0
              onActiveChanged: used = 0
              onCentroidChanged: {{
                if (!active) return
                var dx = centroid.position.x - centroid.pressPosition.x
                if (carousel.mirrored) dx = -dx
                while (dx - used <= -stepPx) {{ used -= stepPx; root.selectAdjacent(1) }}
                while (dx - used >= stepPx) {{ used += stepPx; root.selectAdjacent(-1) }}
              }}
            }}
          }}

          Keys.priority: Keys.BeforeItem
          Keys.onPressed: function(event) {{""",
    ),
]


def main():
    try:
        text = open(PATH).read()
    except OSError as e:
        print(f"picker-fit: {e}")
        return 0
    if MARK in text:
        return 0
    backup = PATH + ".omnihome-orig"
    if MARK_PREFIX in text:
        try:
            text = open(backup).read()
        except OSError:
            print("picker-fit: an older edit and no original beside it; left as it is")
            return 0
    # An edit's old text may come in more than one form (Omarchy versions); exactly one form,
    # exactly once.
    chosen = []
    for olds, new in EDITS:
        found = [old for old in ((olds,) if isinstance(olds, str) else olds) if text.count(old) == 1]
        if len(found) != 1:
            print("picker-fit: Omarchy's image picker changed; left as it is")
            return 0
        chosen.append((found[0], new))
    if not os.path.exists(backup):
        with open(backup, "w") as f:
            f.write(text)
    for old, new in chosen:
        text = text.replace(old, new)
    tmp = PATH + ".omnihome-tmp"
    with open(tmp, "w") as f:
        f.write(text)
    os.chmod(tmp, os.stat(PATH).st_mode & 0o777)
    os.replace(tmp, PATH)
    print("picker-fit: image picker fitted to the screen")
    return 0


if __name__ == "__main__":
    sys.exit(main())
