#!/usr/bin/env python3
"""Omdroid brand generator: three icon concepts, one wordmark, all outputs.

Every shape is an ASCII bitmap below (rows of '#' and '.'), so the drawing can be
read as text. The script merges cells into rectangles, emits rectilinear SVG
paths (M/H/V/Z, integer coordinates only), renders PNGs with rsvg-convert, and
runs the checks from docs/brand/brief-brand-readme.md (round 1 checks 1-9 plus
the round 2 checks V1-V5), printing one line each. Running it twice produces
byte-identical output.

Palette: Tokyo Night, Omarchy's default theme
  $TMPDIR/omarchy/upstream/usr/share/omarchy/themes/tokyo-night/colors.toml
(re-verified against that file when it is present).

Usage: python3 docs/brand/build_brand.py
"""

import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
CONCEPTS = os.path.join(ROOT, "concepts")
APP_RES = os.path.normpath(os.path.join(ROOT, "..", "..", "app", "src", "main", "res"))
APP_RES_TF = os.path.normpath(os.path.join(ROOT, "..", "..", "app", "src", "tensorfold", "res"))
RSVG = "/usr/sbin/rsvg-convert"
FONT_BOLD = "/usr/share/fonts/liberation/LiberationSans-Bold.ttf"

# --------------------------------------------------------------------------
# palette (Tokyo Night)
# --------------------------------------------------------------------------
PALETTE_FILE = os.path.join(
    os.environ.get("TMPDIR", "/tmp"),
    "omarchy/upstream/usr/share/omarchy/themes/tokyo-night/colors.toml",
)
PALETTE = {
    "accent": "#7aa2f7",
    "background": "#1a1b26",
    "lighter_background": "#24283b",
    "muted": "#414868",
    "foreground": "#a9b1d6",
    "dark_foreground": "#565f89",
    "bright_foreground": "#c0caf5",
    "green": "#9ece6a",
    "magenta": "#ad8ee6",
    "orange": "#eb927b",
    "red": "#f7768e",
    "yellow": "#e0af68",
    "cyan": "#449dab",
    "bright_blue": "#7da6ff",
}
GROUND = PALETTE["background"]
WHITE = "#ffffff"

ACCENT = PALETTE["accent"]
ANDROID_GREEN = "#3ddc84"
CONCEPT_ACCENT = {"a": ANDROID_GREEN, "b": ACCENT, "c": ACCENT}
DARK_WORD = PALETTE["bright_foreground"]

# --------------------------------------------------------------------------
# palette (product): paper, ink, one vermilion — the r20 panel's own tokens
# --------------------------------------------------------------------------
# Same values the chat page and the native panel paint
# (rootfs/overlay/etc/phoshdroid/ai/web/src/styles.css, TensorFoldPalette.kt), with the ink
# mass a touch cooler than the page's text ink. `vermilion` is the signal; where it has to
# carry legible colour on paper the panel already uses its darker cut, and check D4 applies
# the same rule here instead of trusting the raw value.
PRODUCT = {
    "paper": "#F2EFE9",
    "ink": "#141413",
    "ink_2": "#5A554D",
    "vermilion": "#D2451E",
    "vermilion_ink": "#B83410",
}


def verify_palette():
    """Re-read the theme file when it exists and confirm the values we use."""
    if not os.path.exists(PALETTE_FILE):
        print("PALETTE source file absent (scratch pruned); using embedded copy")
        return
    text = open(PALETTE_FILE, encoding="utf-8").read()
    for key, value in PALETTE.items():
        m = re.search(r'^%s\s*=\s*"([^"]+)"' % re.escape(key), text, re.M)
        if m and m.group(1).lower() != value.lower():
            raise SystemExit("palette mismatch %s: %s != %s" % (key, m.group(1), value))
    print("PALETTE verified against %s (%d values)" % (PALETTE_FILE, len(PALETTE)))


# --------------------------------------------------------------------------
# wordmark: five glyphs, cap height 10 cells, stroke 3 (ratio 0.30)
# --------------------------------------------------------------------------
# Outer corners are cut by exactly one one-cell step; counters are small and
# rectangular; every vertical/horizontal run in a glyph is at least 2 cells so
# the smallest rendering keeps its strokes.
LETTERS = {
    "O": [
        ".#######.",
        "#########",
        "#########",
        "###...###",
        "###...###",
        "###...###",
        "###...###",
        "#########",
        "#########",
        ".#######.",
    ],
    # M: the V's two arms leave the top corners, step inward and merge into a
    # single centre column that reaches the baseline. The notch at the top is
    # what keeps it from reading as an H, the centre column what keeps it from
    # reading as an N or a W.
    "M": [
        "######...######",
        "######...######",
        "###.###.###.###",
        "###.###.###.###",
        "###..#####..###",
        "###..#####..###",
        "###...###...###",
        "###...###...###",
        "###...###...###",
        "###...###...###",
    ],
    # D: flat left stem, chamfered right side. Reads as D because the left edge
    # has no step at all while the right edge steps in twice.
    "D": [
        "#######..",
        "########.",
        "#########",
        "###...###",
        "###...###",
        "###...###",
        "###...###",
        "#########",
        "########.",
        "#######..",
    ],
    # R: closed bowl over rows 0-4, then a leg that steps right two cells down
    # to the baseline. Not a P (the leg leaves the stem) and not a K (no upper
    # arm, and the bowl is closed).
    "R": [
        "#######..",
        "########.",
        "###...###",
        "###...###",
        "########.",
        "###.###..",
        "###..###.",
        "###..###.",
        "###...###",
        "###...###",
    ],
    "I": ["###"] * 10,
}
WORD = "OMDROID"
CAP_CELLS = 10
STROKE_CELLS = 3
LETTER_GAP = 2

# --------------------------------------------------------------------------
# icons
# --------------------------------------------------------------------------
# Concept A is two bitmaps so the checks can tell the frame from the head.
# Frame: stroke 3, one break in the bottom edge (bottom-right of centre).
FRAME_A = [
    "..############################..",
    ".##############################.",
    "################################",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "###..........................###",
    "##################.......#######",
    ".#################.......######.",
    "..################.......#####..",
]

# Head: a 22x10 dome (2.2:1, flat bottom, two-step shoulders), two eye gaps in
# the lower half, and two 3-cell antenna stubs whose tips step one cell outward
# and whose base sits two cells in from the frame on every side.
HEAD_A = [
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "......###..............###......",
    "......###..............###......",
    ".......###............###.......",
    "........################........",
    "......####################......",
    ".....######################.....",
    ".....######################.....",
    ".....######################.....",
    ".....####...########...####.....",
    ".....####...########...####.....",
    ".....####...########...####.....",
    ".....######################.....",
    ".....######################.....",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
]

# Concept C: phone frame at stroke 3, break in the top edge, one master pane and
# two stacked panes inside, every gap 2 cells.
ICON_C = [
    "................................",
    "......########......######......",
    ".....#########......#######.....",
    "....##########......########....",
    "....###..................###....",
    "....###..................###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######.........###....",
    "....###..#######.........###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..#######..#####..###....",
    "....###..................###....",
    "....###..................###....",
    "....########################....",
    ".....######################.....",
    "......####################......",
    "................................",
]


# --------------------------------------------------------------------------
# concept D: two candidates — the lit orb and the wordmark's O
# --------------------------------------------------------------------------
# The chat plate (rootfs/overlay/etc/phoshdroid/ai/web/src/lib/ascii.ts) lights a sphere with a fixed
# lamp and limb darkening; the orb's crescent is read off that form, and the lamp is copied here so
# the accent cells can be checked against it rather than guessed.
HALFTONE_LIGHT = (-0.42, -0.5, 0.76)     # lib/ascii.ts HALFTONE_LIGHT
HALFTONE_AMBIENT = 0.14                  # lib/ascii.ts halftoneFigure's default ambient

# d-orb: a solid 13-cell ink disc with a carved paper crescent on the upper-left, two cells deep and
# stepped, two cells in from the rim (rings 3-4) — keeping two cells of ink outside it is what makes
# the crescent a lit limb inside a disc rather than a bite out of its edge, AND what keeps every lit
# run >= 2 cells. Three vermilion cells sit on the inner edge the crescent reveals. At 9 cells the
# same carve reads as a bitten coin (each step is a third of the disc), so the orb takes the finer grid.
D_ORB_ROWS = [
    ".....###.....",
    "...#######...",
    "..##R...###..",
    ".##....#####.",
    ".##..R######.",
    "##..R########",
    "##..#########",
    "#############",
    ".###########.",
    ".###########.",
    "..#########..",
    "...#######...",
    ".....###.....",
]
D_ORB_RADIUS = 6.3      # the disc the crescent is carved out of, in cells

# d-o: the wordmark's first letter as a cell form — a blocky O, two-cell strokes on a 7x8 grid, with
# a 2x2 vermilion block in the counter's upper-left corner. The counter is 3x4 cells, which is what
# keeps the letter from reading as a zero at 48 px; the block sits inside it, so the accent is a lit
# corner rather than a chip of paint on the outside edge.
D_O_ROWS = [
    ".#####.",
    "#######",
    "##RR.##",
    "##RR.##",
    "##...##",
    "##...##",
    "#######",
    ".#####.",
]

# Per candidate: the ASCII bitmap ('#' ink, 'R' accent, '.' paper), the disc radius it is carved from
# (None when it is a letterform), and the whole-unit geometry each output needs. The Android cell is
# the largest whole unit count that keeps the mark inside the 66-unit safe box (21..87) with integer
# offsets; the lockup cell fits it inside the same 512-unit square concepts A-C use.
# The DOT candidate: a real halftone ball. Every lit cell holds one centred, axis-aligned square dot
# whose side is modulated by the same lamp the plate uses, so the mark is a shaded sphere in dots at
# 512 px and a gradient at 48 px rather than a flat blob. Sides are whole units (the path machinery is
# integer-only), clamped at 2 units dark and 0.85 of the cell light.
DOT_MIN_UNITS = 2.0
DOT_MAX_FRACTION = 0.85
DOT_LOW, DOT_HIGH = 0.18, 0.67
DOT_ACCENT_DOTS = 3

DOT9_ROWS = [
    "..#####..",
    ".#######.",
    "#########",
    "#########",
    "#########",
    "#########",
    "#########",
    ".#######.",
    "..#####..",
]
DOT13_ROWS = [
    ".....###.....",
    "...#######...",
    "..#########..",
    ".###########.",
    ".###########.",
    "#############",
    "#############",
    "#############",
    ".###########.",
    ".###########.",
    "..#########..",
    "...#######...",
    ".....###.....",
]

D_CANDIDATES = {
    "d-orb": {"rows": D_ORB_ROWS, "radius": D_ORB_RADIUS, "holes": ">=1",
              "android_cell": 5, "android_offset_x": 21, "android_offset_y": 21,
              "lock_cell": 38, "lock_offset_x": 9, "lock_offset_y": 9},
    "d-o": {"rows": D_O_ROWS, "radius": None, "holes": "==1",
            "android_cell": 6, "android_offset_x": 33, "android_offset_y": 30,
            "lock_cell": 56, "lock_offset_x": (512 - 7 * 56) // 2, "lock_offset_y": (512 - 8 * 56) // 2},
    "dot-9": {"rows": DOT9_ROWS, "radius": 4.6, "dots": True, "holes": "n/a",
              "android_cell": 6, "android_offset_x": 27, "android_offset_y": 27,
              "lock_cell": 56, "lock_offset_x": (512 - 9 * 56) // 2, "lock_offset_y": (512 - 9 * 56) // 2},
    "dot-13": {"rows": DOT13_ROWS, "radius": 6.3, "dots": True, "holes": "n/a",
               "android_cell": 5, "android_offset_x": 21, "android_offset_y": 21,
               "lock_cell": 38, "lock_offset_x": 9, "lock_offset_y": 9},
}

# Which candidate the report recommends, the top-level copies and the staged resources use.
D_CHOSEN = "glyph"


def disc_cells(n, radius):
    """Cells of the n x n disc: centre inside a circle of `radius` cells."""
    mid = n / 2.0
    return frozenset(
        (i, j)
        for j in range(n)
        for i in range(n)
        if (i + 0.5 - mid) ** 2 + (j + 0.5 - mid) ** 2 <= radius * radius
    )


def sphere_shade(n, radius, cell):
    """FIG. A's shading at a cell centre: lambert against the fixed lamp, plus limb darkening."""
    mid = n / 2.0
    i, j = cell
    x = (i + 0.5 - mid) / radius
    y = (j + 0.5 - mid) / radius
    z = max(0.0, 1.0 - x * x - y * y) ** 0.5
    length = (HALFTONE_LIGHT[0] ** 2 + HALFTONE_LIGHT[1] ** 2 + HALFTONE_LIGHT[2] ** 2) ** 0.5
    lx, ly, lz = (c / length for c in HALFTONE_LIGHT)
    lambert = max(0.0, x * lx + y * ly + z * lz)
    return (HALFTONE_AMBIENT + (1 - HALFTONE_AMBIENT) * lambert) * (0.72 + 0.28 * z)


# --------------------------------------------------------------------------
# bitmaps -> cells
# --------------------------------------------------------------------------
def to_cells(rows, width, height, name):
    assert len(rows) == height, "%s: %d rows, want %d" % (name, len(rows), height)
    for i, row in enumerate(rows):
        assert len(row) == width, "%s row %d: %d cols, want %d" % (name, i, len(row), width)
        assert set(row) <= {"#", "."}, "%s row %d: bad chars" % (name, i)
    return frozenset((x, y) for y, row in enumerate(rows) for x, ch in enumerate(row) if ch == "#")


def overlay(*bitmaps):
    """Merge row-bitmaps; '#' may not collide. Returns a merged row list."""
    rows = list(bitmaps[0])
    for extra in bitmaps[1:]:
        merged = []
        for y, (base, top) in enumerate(zip(rows, extra)):
            assert len(base) == len(top), "overlay width mismatch at row %d" % y
            merged.append("".join(
                "#" if (a == "#" or b == "#") else "."
                for a, b in zip(base, top)))
            for x, (a, b) in enumerate(zip(base, top)):
                assert not (a == "#" and b == "#"), "overlay collision at %d,%d" % (x, y)
        rows = merged
    return rows


ICON_A = overlay(FRAME_A, HEAD_A)

# Concept B: the same two glyphs as the wordmark, at the only scales that fit a
# 32-cell square. At cap 10 the pair is 26x10 and covers 7.7 % of the tile, far
# under the 18 % floor; at double scale the M alone is 30 cells wide and the two
# cannot share the square. So the M is doubled (30x20) with the O at wordmark
# scale beneath it, which is 21 % coverage with both glyphs unmistakable.
_B_O = to_cells(LETTERS["O"], 9, CAP_CELLS, "B O")
_B_M = to_cells(LETTERS["M"], 15, CAP_CELLS, "B M")
ICON_B = ["." * 32] * 32
ICON_B = [list(r) for r in ICON_B]
for _x, _y in [(x, y) for x, y in _B_M]:
    for _i in range(2):
        for _j in range(2):
            ICON_B[_y * 2 + _j][_x * 2 + _i + 1] = "#"
for _x, _y in _B_O:
    ICON_B[_y + 22][_x + 11] = "#"
ICON_B = ["".join(r) for r in ICON_B]

ICONS = {"a": ICON_A, "b": ICON_B, "c": ICON_C}

# Which concept is copied to docs/brand/omdroid-logo{,-dark,-light}.svg and
# docs/brand/omdroid-icon.svg, and which one the README header uses. Change this
# one value (and re-run) if the parent picks a different concept.
CHOSEN = "a"

ICON_CELL = 16          # SVG units per mark cell
MARK = 32               # mark grid, cells
TILE = 48               # tile grid: 1/6 padding on every side
PAD = (TILE - MARK) // 2
WORD_CELL = 32          # SVG units per wordmark cell in the lockups
LOCK_GAP = 2 * STROKE_CELLS * WORD_CELL   # two strokes between icon and wordmark


# --------------------------------------------------------------------------
# cells -> rectangles -> path data
# --------------------------------------------------------------------------
def to_rects(cells):
    """Greedy top-left rectangle cover, deterministic for a given cell set."""
    remaining = set(cells)
    rects = []
    while remaining:
        y0 = min(y for _, y in remaining)
        x0 = min(x for x, y in remaining if y == y0)
        x1 = x0
        while (x1 + 1, y0) in remaining:
            x1 += 1
        y1 = y0
        while all((x, y1 + 1) in remaining for x in range(x0, x1 + 1)):
            y1 += 1
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                remaining.discard((x, y))
        rects.append((x0, y0, x1, y1))
    return rects


def path_data(cells, cell, ox=0, oy=0):
    """One path, one subpath per rectangle, H/V segments only."""
    parts = []
    for x0, y0, x1, y1 in to_rects(cells):
        left, top = ox + x0 * cell, oy + y0 * cell
        right, bottom = ox + (x1 + 1) * cell, oy + (y1 + 1) * cell
        parts.append("M %d %d H %d V %d H %d Z" % (left, top, right, bottom, left))
    return " ".join(parts)


def offset(cells, dx, dy):
    return frozenset((x + dx, y + dy) for x, y in cells)


def scaled(cells, factor):
    return frozenset((x * factor + i, y * factor + j) for x, y in cells
                     for i in range(factor) for j in range(factor))


def bbox(cells):
    xs = [x for x, _ in cells]
    ys = [y for _, y in cells]
    return min(xs), min(ys), max(xs), max(ys)


# --------------------------------------------------------------------------
# SVG writers
# --------------------------------------------------------------------------
def svg_doc(width, height, groups, bg=None, comment=""):
    """groups: list of (colour, cells, cell, ox, oy) drawn in order."""
    body = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" '
            'viewBox="0 0 %d %d">' % (width, height, width, height)]
    if comment:
        body.insert(0, "<!-- %s -->" % comment)
    if bg:
        body.append('<rect x="0" y="0" width="%d" height="%d" fill="%s"/>' % (width, height, bg))
    for colour, cells, cell, ox, oy in groups:
        body.append('<path fill="%s" d="%s"/>' % (colour, path_data(cells, cell, ox, oy)))
    body.append("</svg>")
    return "\n".join(body) + "\n"


def dot_side(cell, shade):
    """A halftone dot's side in whole units: straight from the shade, clamped at both ends."""
    side = cell * (DOT_LOW + DOT_HIGH * shade)
    side = max(DOT_MIN_UNITS, min(DOT_MAX_FRACTION * cell, side))
    return int(round(side))


def rects_path_data(rects):
    """One path, one subpath per rectangle — the same string shape path_data emits."""
    return " ".join("M %d %d H %d V %d H %d Z" % (x, y, x + w, y + h, x) for x, y, w, h in rects)


def svg_doc_rects(width, height, groups, bg=None, comment=""):
    """groups: list of (colour, [(x, y, w, h), ...]) drawn in order."""
    body = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" '
            'viewBox="0 0 %d %d">' % (width, height, width, height)]
    if comment:
        body.insert(0, "<!-- %s -->" % comment)
    if bg:
        body.append('<rect x="0" y="0" width="%d" height="%d" fill="%s"/>' % (width, height, bg))
    for colour, rects in groups:
        if rects:
            body.append('<path fill="%s" d="%s"/>' % (colour, rects_path_data(rects)))
    body.append("</svg>")
    return "\n".join(body) + "\n"


def rects_from_cells(cells, cell, ox, oy):
    """Cells as maximal merged rectangles, the same grouping path_data uses."""
    return [(ox + x0 * cell, oy + y0 * cell, (x1 - x0 + 1) * cell, (y1 - y0 + 1) * cell)
            for x0, y0, x1, y1 in to_rects(cells)]


def dot_rects(spec, lit, acc, cell, ox, oy, n):
    """Each lit cell becomes one centred square dot; the accent cells become vermilion dots."""
    ink_rects, acc_rects = [], []
    for i, j in sorted(lit, key=lambda q: (q[1], q[0])):
        side = dot_side(cell, sphere_shade(n, spec["radius"], (i, j)))
        x = ox + i * cell + (cell - side) // 2
        y = oy + j * cell + (cell - side) // 2
        (acc_rects if (i, j) in acc else ink_rects).append((x, y, side, side))
    return ink_rects, acc_rects


def dot_accent(lit, n, radius, count=DOT_ACCENT_DOTS):
    """The dots on the lit limb: rim cells with the highest shade, i.e. the upper-left edge."""
    rim = [c for c in lit
           if any(nb not in lit for nb in ((c[0] + 1, c[1]), (c[0] - 1, c[1]),
                                           (c[0], c[1] + 1), (c[0], c[1] - 1)))]
    return frozenset(sorted(rim, key=lambda c: (-sphere_shade(n, radius, c), c[1], c[0]))[:count])


def mark_doc(width, height, spec, lit, acc, cell, ox, oy, colours, bg=None, comment="", extra=()):
    """The mark as one rect document: halftone dots for a dot candidate, cell blocks otherwise."""
    if spec.get("dots"):
        ink_rects, acc_rects = dot_rects(spec, lit, acc, cell, ox, oy, len(spec["rows"][0]))
    else:
        ink_rects = rects_from_cells(frozenset(lit - acc), cell, ox, oy)
        acc_rects = rects_from_cells(acc, cell, ox, oy)
    groups = []
    if ink_rects:
        groups.append((colours[0], ink_rects))
    if acc_rects:
        groups.append((colours[1], acc_rects))
    groups.extend(extra)
    return svg_doc_rects(width, height, groups, bg=bg, comment=comment)


# --------------------------------------------------------------------------
# concept d, the real glyph: the app's own typeface, pulled with fontTools
# --------------------------------------------------------------------------
from fontTools.pens.basePen import BasePen   # the glyph candidate's outline pull

GLYPH_TTF = os.path.join(APP_RES, "font", "jetbrains_mono_bold.ttf")
GLYPH_CHAR = "O"
GLYPH_CAP_UNITS = 64.0       # cap height in the 108-unit viewport
GLYPH_SAFE_LO, GLYPH_SAFE_HI = 21.0, 87.0
GLYPH_ACCENT_SIDE = 10.0     # the accent square, units
GLYPH_ACCENT_MARGIN = 4.0    # paper margin it keeps from the counter's walls
GLYPH_MIN_STROKE_PX = 3.0    # at 48 dp
GLYPH_SAMPLES = 24           # curve flattening, for the measurements only


class _FlattenPen(BasePen):
    """Records a glyph's contours as polylines and its commands, in font units."""

    def __init__(self, glyph_set, samples=GLYPH_SAMPLES):
        BasePen.__init__(self, glyph_set)
        self.samples = samples
        self.contours = []
        self.cmds = []
        self._cur = None

    def _moveTo(self, pt):
        self.contours.append([pt])
        self._cur = pt
        self.cmds.append(("M", pt))

    def _lineTo(self, pt):
        self.contours[-1].append(pt)
        self._cur = pt
        self.cmds.append(("L", pt))

    def _qCurveToOne(self, p1, p2):
        s = self._cur
        for i in range(1, self.samples + 1):
            t = i / float(self.samples)
            a = 1 - t
            self.contours[-1].append((a * a * s[0] + 2 * a * t * p1[0] + t * t * p2[0],
                                      a * a * s[1] + 2 * a * t * p1[1] + t * t * p2[1]))
        self._cur = p2
        self.cmds.append(("Q", p1, p2))

    def _curveToOne(self, p1, p2, p3):
        s = self._cur
        for i in range(1, self.samples + 1):
            t = i / float(self.samples)
            a = 1 - t
            self.contours[-1].append((a ** 3 * s[0] + 3 * a * a * t * p1[0] + 3 * a * t * t * p2[0]
                                      + t ** 3 * p3[0],
                                      a ** 3 * s[1] + 3 * a * a * t * p1[1] + 3 * a * t * t * p2[1]
                                      + t ** 3 * p3[1]))
        self._cur = p3
        self.cmds.append(("C", p1, p2, p3))

    def _closePath(self):
        self.cmds.append(("Z",))


def glyph_units(char=GLYPH_CHAR, path=GLYPH_TTF):
    """Pull one glyph out of the app's typeface: bounds, contours and commands, in font units."""
    from fontTools.ttLib import TTFont
    from fontTools.pens.boundsPen import BoundsPen
    font = TTFont(path)
    glyph_set = font.getGlyphSet()
    name = font.getBestCmap()[ord(char)]
    bp = BoundsPen(glyph_set)
    glyph_set[name].draw(bp)
    pen = _FlattenPen(glyph_set)
    glyph_set[name].draw(pen)
    return {"font": font, "path": path, "glyph": name, "upem": font["head"].unitsPerEm,
            "cap": font["OS/2"].sCapHeight or (bp.bounds[3] - bp.bounds[1]),
            "bounds": bp.bounds, "contours": pen.contours, "cmds": pen.cmds}


def _num(value):
    text = ("%.2f" % value).rstrip("0").rstrip(".")
    return text if text not in ("-0", "") else "0"


def _poly_area(poly):
    total = 0.0
    for i in range(len(poly)):
        x0, y0 = poly[i]
        x1, y1 = poly[(i + 1) % len(poly)]
        total += x0 * y1 - x1 * y0
    return abs(total) / 2.0


def _poly_bbox(poly):
    return (min(p[0] for p in poly), min(p[1] for p in poly),
            max(p[0] for p in poly), max(p[1] for p in poly))


def _crossings(poly, y):
    """x where a horizontal line crosses a polygon, sorted."""
    xs = []
    for i in range(len(poly)):
        a, b = poly[i], poly[(i + 1) % len(poly)]
        if (a[1] - y) * (b[1] - y) < 0:
            xs.append(a[0] + (y - a[1]) / (b[1] - a[1]) * (b[0] - a[0]))
    return sorted(xs)


def _seg_distance(point, a, b):
    ax, ay = a
    bx, by = b
    px, py = point
    dx, dy = bx - ax, by - ay
    if dx == 0 and dy == 0:
        return ((px - ax) ** 2 + (py - ay) ** 2) ** 0.5
    t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return ((px - (ax + t * dx)) ** 2 + (py - (ay + t * dy)) ** 2) ** 0.5


def _poly_distance(point, poly):
    return min(_seg_distance(point, poly[i], poly[(i + 1) % len(poly)]) for i in range(len(poly)))


def _inside(point, poly):
    x, y = point
    hits = 0
    for i in range(len(poly)):
        a, b = poly[i], poly[(i + 1) % len(poly)]
        if (a[1] > y) != (b[1] > y):
            if a[0] + (y - a[1]) * (b[0] - a[0]) / (b[1] - a[1]) > x:
                hits += 1
    return hits % 2 == 1


def glyph_layout(units):
    """Scale the glyph to a 64-unit cap height, centre it, and measure what the icon needs."""
    x0, y0, x1, y1 = units["bounds"]
    scale = GLYPH_CAP_UNITS / float(units["cap"])
    fitted = ""
    tall = (y1 - y0) * scale
    if tall > GLYPH_SAFE_HI - GLYPH_SAFE_LO:
        scale = (GLYPH_SAFE_HI - GLYPH_SAFE_LO) / float(y1 - y0)
        fitted = "shrank to %.4f so the bbox clears the safe box" % scale
    tx = 54.0 - (x0 + x1) / 2.0 * scale
    ty = 54.0 + (y0 + y1) / 2.0 * scale

    def place(pt):
        return (pt[0] * scale + tx, -pt[1] * scale + ty)

    d_parts = []
    for cmd in units["cmds"]:
        if cmd[0] == "Z":
            d_parts.append("Z")
        else:
            d_parts.append(cmd[0] + " " + " ".join(_num(v) for pt in cmd[1:] for v in place(pt)))
    contours = [[place(pt) for pt in contour] for contour in units["contours"]]
    outer = contours[0]
    counter = contours[1] if len(contours) > 1 else None
    bbox = _poly_bbox(outer)
    counter_bbox = _poly_bbox(counter) if counter else bbox
    mid = (bbox[1] + bbox[3]) / 2.0
    stroke = _crossings(counter, mid)[0] - _crossings(outer, mid)[0]

    # the accent square: 10 units, upper-left of the counter, at least 4 units off the walls.
    # A bold O's counter corner is rounded, so the square has to sit below the arc to keep the margin.
    accent = None
    for step in range(0, 80):
        cx = counter_bbox[0] + GLYPH_ACCENT_MARGIN
        cy = counter_bbox[1] + step * 0.25
        rect = (cx, cy, GLYPH_ACCENT_SIDE)
        pts = []
        for u in [i / 8.0 for i in range(9)]:
            pts += [(cx + u * GLYPH_ACCENT_SIDE, cy), (cx + u * GLYPH_ACCENT_SIDE, cy + GLYPH_ACCENT_SIDE),
                    (cx, cy + u * GLYPH_ACCENT_SIDE), (cx + GLYPH_ACCENT_SIDE, cy + u * GLYPH_ACCENT_SIDE)]
        if not all(_inside(pt, counter) for pt in pts):
            continue
        margin = min(_poly_distance(pt, counter) for pt in pts)
        if margin >= GLYPH_ACCENT_MARGIN - 1e-9:
            accent = {"x": cx, "y": cy, "side": GLYPH_ACCENT_SIDE, "margin": margin,
                      "drop": step * 0.25,
                      "d": "M %s %s H %s V %s H %s Z" % (_num(cx), _num(cy), _num(cx + GLYPH_ACCENT_SIDE),
                                                         _num(cy + GLYPH_ACCENT_SIDE), _num(cx))}
            break
    areas = [_poly_area(c) for c in contours]
    return {"scale": scale, "fitted": fitted, "d": " ".join(d_parts), "contours": contours,
            "bbox": bbox, "counter_bbox": counter_bbox, "stroke": stroke,
            "stroke_px": stroke * 48.0 / 108.0, "counter_ratio": 100.0 * min(areas) / max(areas),
            "accent": accent, "mid": mid,
            "stroke_centre": ((_crossings(outer, mid)[0] + _crossings(counter, mid)[0]) / 2.0, mid),
            "counter_centre": ((counter_bbox[0] + counter_bbox[2]) / 2.0,
                               (counter_bbox[1] + counter_bbox[3]) / 2.0)}


def svg_doc_paths(width, height, groups, bg=None, comment=""):
    """groups: list of (colour, d) raw path data, drawn in order (used for the real glyph)."""
    body = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" '
            'viewBox="0 0 108 108">' % (width, height)]
    if comment:
        body.insert(0, "<!-- %s -->" % comment)
    if bg:
        body.append('<rect x="0" y="0" width="108" height="108" fill="%s"/>' % bg)
    for colour, d in groups:
        body.append('<path fill="%s" d="%s"/>' % (colour, d))
    body.append("</svg>")
    return "\n".join(body) + "\n"


def word_cells():
    """Lay the wordmark out left to right and return (cells, width, height)."""
    cells = set()
    x = 0
    for ch in WORD:
        bmp = LETTERS[ch]
        width = len(bmp[0])
        cells |= offset(to_cells(bmp, width, CAP_CELLS, "letter " + ch), x, 0)
        x += width + LETTER_GAP
    return frozenset(cells), x - LETTER_GAP, CAP_CELLS


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def sh(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL)


# --------------------------------------------------------------------------
# checks
# --------------------------------------------------------------------------
def check_paths(doc, label):
    """Check 1: integer coordinates, only M/H/V/Z, axis-aligned segments."""
    bad = []
    for d in re.findall(r'\bd="([^"]+)"', doc):
        tokens = d.split()
        if not tokens:
            bad.append("empty path")
            continue
        pt = None
        i = 0
        while i < len(tokens):
            cmd = tokens[i]
            if cmd not in ("M", "H", "V", "Z"):
                bad.append("command %r" % cmd)
                i += 1
                continue
            if cmd == "Z":
                i += 1
                continue
            if i + 1 >= len(tokens):
                bad.append("truncated %r" % cmd)
                break
            try:
                value = int(tokens[i + 1])
            except ValueError:
                bad.append("non-integer %r" % tokens[i + 1])
                i += 2
                continue
            if cmd == "M":
                if i + 2 >= len(tokens):
                    bad.append("truncated M")
                    break
                try:
                    value2 = int(tokens[i + 2])
                except ValueError:
                    bad.append("non-integer M y")
                    i += 3
                    continue
                pt = (value, value2)
                i += 3
            elif cmd == "H":
                if pt is None:
                    bad.append("H before M")
                pt = (value, pt[1])   # dy == 0 by construction
                i += 2
            else:
                if pt is None:
                    bad.append("V before M")
                pt = (pt[0], value)   # dx == 0 by construction
                i += 2
    return (not bad), ("; ".join(bad[:3]) if bad else "all integer M/H/V/Z, axis-aligned")


def luminance(hexcolour):
    r, g, b = [int(hexcolour[i:i + 2], 16) / 255 for i in (1, 3, 5)]

    def lin(c):
        return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4

    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)


def contrast(fg, bg):
    l1, l2 = luminance(fg), luminance(bg)
    hi, lo = max(l1, l2), min(l1, l2)
    return (hi + 0.05) / (lo + 0.05)


def min_run(cells, axis, size=32):
    """Shortest run of consecutive mark cells along rows (axis=0) or columns."""
    best = None
    for fixed in range(size):
        run = 0
        for moving in range(size):
            x, y = (moving, fixed) if axis == 0 else (fixed, moving)
            if (x, y) in cells:
                run += 1
            else:
                if 0 < run and (best is None or run < best):
                    best = run
                run = 0
        if 0 < run and (best is None or run < best):
            best = run
    return best if best is not None else 0


def min_interior_gap(cells, size=32):
    """Shortest empty run between mark cells — the gap a pane or counter leaves."""
    best = None
    for y in range(size):
        xs = [x for x in range(size) if (x, y) in cells]
        if not xs:
            continue
        run = 0
        for x in range(min(xs), max(xs) + 1):
            if (x, y) in cells:
                if 0 < run and (best is None or run < best):
                    best = run
                run = 0
            else:
                run += 1
    for x in range(size):
        ys = [y for y in range(size) if (x, y) in cells]
        if not ys:
            continue
        run = 0
        for y in range(min(ys), max(ys) + 1):
            if (x, y) in cells:
                if 0 < run and (best is None or run < best):
                    best = run
                run = 0
            else:
                run += 1
    return best if best is not None else 0


def png_stats(path):
    img = Image.open(path).convert("RGB")
    colours = img.getcolors(maxcolors=1 << 20) or []
    return img.size, len(colours), colours


def render_png(svg_path, width=None, height=None):
    """Render an SVG to a temp PNG and return the PIL image."""
    tmp = tempfile.mkdtemp(prefix="omdroid-sheet-")
    out = os.path.join(tmp, "out.png")
    args = [RSVG]
    if width:
        args += ["-w", str(width)]
    if height:
        args += ["-h", str(height)]
    args += [svg_path, "-o", out]
    sh(*args)
    img = Image.open(out).convert("RGBA")
    img.load()
    shutil.rmtree(tmp, ignore_errors=True)
    return img


def ground_block(img, ground, pad=12):
    """Composite a transparent render onto a solid ground with padding."""
    rgb = tuple(int(ground[i:i + 2], 16) for i in (1, 3, 5))
    block = Image.new("RGB", (img.width + 2 * pad, img.height + 2 * pad), rgb)
    block.paste(img, (pad, pad), img)
    return block


# --------------------------------------------------------------------------
# sheet composer: every pasted element is tracked and bounds-checked
# --------------------------------------------------------------------------
class Sheet:
    def __init__(self, label_w=96, margin=24, gap=16, label_size=56):
        self.rows = []
        self.label_w = label_w
        self.margin = margin
        self.gap = gap
        self.font = ImageFont.truetype(FONT_BOLD, label_size)

    def add_row(self, label, cells):
        height = max(im.height for im in cells)
        self.rows.append({"label": label, "cells": cells, "h": height})

    def render(self, path, max_width=None):
        widths = []
        for row in self.rows:
            w = self.label_w + self.margin
            for im in row["cells"]:
                w += im.width + self.gap
            widths.append(w - self.gap + self.margin)
        width = max(widths)
        height = self.margin + sum(r["h"] + self.gap for r in self.rows) + self.margin
        img = Image.new("RGB", (width, height), (238, 238, 238))
        draw = ImageDraw.Draw(img)
        placed = []
        y = self.margin
        for row in self.rows:
            x = self.label_w + self.margin
            draw.text((self.margin, y + 8), row["label"], font=self.font, fill=(20, 20, 20))
            for im in row["cells"]:
                yy = y + (row["h"] - im.height) // 2
                img.paste(im, (x, yy), im if im.mode == "RGBA" else None)
                placed.append((x, yy, im.width, im.height))
                x += im.width + self.gap
            y += row["h"] + self.gap
        inside = all(px >= 0 and py >= 0 and px + pw <= width and py + ph <= height
                     for px, py, pw, ph in placed)
        if max_width is not None and width > max_width:
            inside = False
        img.save(path, optimize=True)
        print("SHEET %s %dx%d elements %d all-inside %s"
              % (path, width, height, len(placed), "PASS" if inside else "FAIL"))
        return inside


# --------------------------------------------------------------------------
# concept D: emission, checks, staging
# --------------------------------------------------------------------------
def svg_to_vector(text):
    """Turn a 108-unit svg_doc into an Android vector drawable, one path per colour."""
    text = text.replace(
        '<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="108dp" android:height="108dp"\n'
        '    android:viewportWidth="108" android:viewportHeight="108">')
    text = text.replace("</svg>", "</vector>")
    return re.sub(r'<path fill="([^"]+)" d="([^"]+)"/>',
                  r'    <path\n        android:fillColor="\1"\n        android:pathData="\2"/>', text)


def check_path_data(text):
    """Integer geometry: every path is M/H/V/Z with integer coordinates, in SVG or a vector."""
    docs = re.findall(r'\bd="([^"]+)"', text) + re.findall(r'android:pathData="([^"]+)"', text)
    bad = []
    for d in docs:
        tokens = d.split()
        if not tokens:
            bad.append("empty path")
            continue
        pt = None
        i = 0
        while i < len(tokens):
            cmd = tokens[i]
            if cmd not in ("M", "H", "V", "Z"):
                bad.append("command %r" % cmd)
                i += 1
                continue
            if cmd == "Z":
                i += 1
                continue
            try:
                value = int(tokens[i + 1])
            except (IndexError, ValueError):
                bad.append("non-integer or truncated %r" % cmd)
                i += 2
                continue
            if cmd == "M":
                try:
                    int(tokens[i + 2])
                except (IndexError, ValueError):
                    bad.append("non-integer M y")
                    i += 3
                    continue
                pt = (value, int(tokens[i + 2]))
                i += 3
            elif cmd == "H":
                if pt is None:
                    bad.append("H before M")
                    pt = (value, 0)
                else:
                    pt = (value, pt[1])
                i += 2
            else:
                if pt is None:
                    bad.append("V before M")
                    pt = (0, value)
                else:
                    pt = (pt[0], value)
                i += 2
    return (not bad), ("%d paths, all integer M/H/V/Z, axis-aligned" % len(docs) if not bad
                       else "; ".join(bad[:3]))


def min_run_rect(cells, axis, w, h):
    """Shortest run of consecutive lit cells along rows (axis=0) or columns (axis=1)."""
    best = None
    outer, inner = (h, w) if axis == 0 else (w, h)
    for fixed in range(outer):
        run = 0
        for moving in range(inner):
            cell = (moving, fixed) if axis == 0 else (fixed, moving)
            if cell in cells:
                run += 1
            else:
                if 0 < run and (best is None or run < best):
                    best = run
                run = 0
        if 0 < run and (best is None or run < best):
            best = run
    return best if best is not None else 0


def paper_regions(lit, w, h):
    """Connected paper regions, split into enclosed (no path to the grid edge) and open."""
    seen = set()
    enclosed = []
    opened = []
    for start in ((i, j) for j in range(h) for i in range(w) if (i, j) not in lit):
        if start in seen:
            continue
        comp = []
        queue = [start]
        seen.add(start)
        touches_edge = False
        while queue:
            c = queue.pop()
            comp.append(c)
            if c[0] in (0, w - 1) or c[1] in (0, h - 1):
                touches_edge = True
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                nb = (c[0] + dx, c[1] + dy)
                if 0 <= nb[0] < w and 0 <= nb[1] < h and nb not in lit and nb not in seen:
                    seen.add(nb)
                    queue.append(nb)
        (opened if touches_edge else enclosed).append(comp)
    return enclosed, opened


def pixel_marks(img, paper, tol=12):
    """Classify a render's pixels and return (coverage, enclosed paper components, open ones)."""
    w, h = img.size
    px = img.load()

    def is_paper(p):
        return max(abs(p[i] - paper[i]) for i in range(3)) <= tol

    paper_mask = [[is_paper(px[x, y]) for x in range(w)] for y in range(h)]
    seen = [[False] * w for _ in range(h)]
    enclosed = 0
    opened = 0
    for sj in range(h):
        for si in range(w):
            if not paper_mask[sj][si] or seen[sj][si]:
                continue
            stack = [(si, sj)]
            seen[sj][si] = True
            touches = False
            while stack:
                x, y = stack.pop()
                if x in (0, w - 1) or y in (0, h - 1):
                    touches = True
                for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    nx, ny = x + dx, y + dy
                    if 0 <= nx < w and 0 <= ny < h and paper_mask[ny][nx] and not seen[ny][nx]:
                        seen[ny][nx] = True
                        stack.append((nx, ny))
            if touches:
                opened += 1
            else:
                enclosed += 1
    lit_px = sum(1 for y in range(h) for x in range(w) if not paper_mask[y][x])
    return 100.0 * lit_px / (w * h), enclosed, opened


def candidate_bitmap(name, spec):
    """Parse a candidate's ASCII rows ('#' ink, 'R' accent, '.' paper) and assert its invariants."""
    rows = spec["rows"]
    w, h = len(rows[0]), len(rows)
    for j, row in enumerate(rows):
        assert len(row) == w, "%s row %d: %d cols, want %d" % (name, j, len(row), w)
        assert set(row) <= {"#", "R", "."}, "%s row %d: bad chars %r" % (name, j, set(row) - {"#", "R", "."})
    lit = frozenset((i, j) for j, row in enumerate(rows) for i, ch in enumerate(row) if ch in "#R")
    accent = frozenset((i, j) for j, row in enumerate(rows) for i, ch in enumerate(row) if ch == "R")
    assert accent <= lit, "%s accent is not lit" % name
    radius = spec["radius"]
    if radius is not None:
        disc = disc_cells(w, radius) if w == h else None
        assert disc is not None and lit <= disc, "%s has lit cells outside the %.1f-cell disc" % (name, radius)
    return lit, accent, w, h


def masked_png(path, size, kind):
    """Render a tile, then apply the launcher's mask at the given size (circle or squircle)."""
    img = Image.open(path).convert("RGB")
    mask = Image.new("L", (size, size), 0)
    draw = ImageDraw.Draw(mask)
    if kind == "circle":
        draw.ellipse((0, 0, size - 1, size - 1), fill=255)
    else:
        draw.rounded_rectangle((0, 0, size - 1, size - 1), radius=int(round(size * 0.30)), fill=255)
    out = Image.new("RGB", (size, size), tuple(int(PRODUCT["paper"][k:k + 2], 16) for k in (1, 3, 5)))
    out.paste(img, (0, 0), mask)
    return out


def _near(got, want, tol=8):
    return max(abs(got[i] - want[i]) for i in range(3)) <= tol


def glyph_candidate(out, paper, ink, raw_accent, accent, results):
    """Pull the product's own O out of the app's typeface, measure it, and render its tiles."""
    units = glyph_units()
    g = glyph_layout(units)
    cand = os.path.join(out, "candidates", "glyph")
    os.makedirs(cand, exist_ok=True)
    rel_font = os.path.relpath(units["path"], os.path.dirname(os.path.dirname(os.path.dirname(APP_RES))))
    rel_font = rel_font.replace(os.sep, "/")

    tile_svg = svg_doc_paths(768, 768, [(ink, g["d"]), (accent, g["accent"]["d"])], bg=paper,
                             comment="Omdroid glyph: the icon tile")
    write(os.path.join(cand, "icon-tile.svg"), tile_svg)
    ET.fromstring(tile_svg)
    for size in (512, 48):
        sh(RSVG, "-w", str(size), "-h", str(size), os.path.join(cand, "icon-tile.svg"),
           "-o", os.path.join(cand, "icon-%d.png" % size))
    masked_png(os.path.join(cand, "icon-48.png"), 48, "circle").save(
        os.path.join(cand, "masked-circle-48.png"))
    masked_png(os.path.join(cand, "icon-48.png"), 48, "squircle").save(
        os.path.join(cand, "masked-squircle-48.png"))

    cmds = sorted({t for t in re.findall(r"[A-Za-z]", g["d"])})
    ok1 = cmds == ["H", "L", "M", "Q", "V", "Z"] or set(cmds) <= {"M", "L", "Q", "C", "Z"}
    print("DG1 glyph source %s %r from %s: %d contours (outer + counter), path parses, commands %s"
          % ("PASS" if ok1 and len(g["contours"]) == 2 else "FAIL", units["glyph"], rel_font,
             len(g["contours"]), "".join(cmds)))
    results[("glyph", "source")] = ok1 and len(g["contours"]) == 2

    x0, y0, x1, y1 = g["bbox"]
    ok2 = GLYPH_SAFE_LO <= x0 and x1 <= GLYPH_SAFE_HI and GLYPH_SAFE_LO <= y0 and y1 <= GLYPH_SAFE_HI
    print("DG2 glyph bbox %s x %.2f..%.2f y %.2f..%.2f inside %.0f..%.0f on both axes (108-unit "
          "viewport, scale %.5f, cap %.0f units)"
          % ("PASS" if ok2 else "FAIL", x0, x1, y0, y1, GLYPH_SAFE_LO, GLYPH_SAFE_HI,
             g["scale"], GLYPH_CAP_UNITS))
    results[("glyph", "bbox")] = ok2

    ok3 = g["stroke_px"] >= GLYPH_MIN_STROKE_PX
    print("DG3 glyph stroke %s horizontal thickness %.2f units = %.2f px at 48 dp (floor %.1f); "
          "counter wall to outer wall at mid-height, scale %.5f kept%s"
          % ("PASS" if ok3 else "FAIL", g["stroke"], g["stroke_px"], GLYPH_MIN_STROKE_PX, g["scale"],
             (" (%s)" % g["fitted"]) if g["fitted"] else ""))
    results[("glyph", "stroke")] = ok3

    ok4 = g["counter_ratio"] >= 25.0
    cb = g["counter_bbox"]
    print("DG4 glyph counter %s %.1f%% of the glyph's outer area, %.2f x %.2f units (under 25%% reads "
          "as a dot)" % ("PASS" if ok4 else "FAIL", g["counter_ratio"], cb[2] - cb[0], cb[3] - cb[1]))
    results[("glyph", "counter")] = ok4

    acc = g["accent"]
    ok5 = acc is not None and acc["margin"] >= GLYPH_ACCENT_MARGIN - 1e-9
    if acc:
        share_w = 100.0 * acc["side"] / (cb[2] - cb[0])
        share_h = 100.0 * acc["side"] / (cb[3] - cb[1])
        print("DG5 glyph accent %s %.0fx%.0f-unit #B83410 square at (%.2f, %.2f) = %.2f px at 48 dp, "
              "min margin %.2f units from the counter's walls (floor %.0f; %.2f units below the "
              "counter's top, its corner arc); it is %.0f%% of the counter's width, %.0f%% of its "
              "height"
              % ("PASS" if ok5 else "FAIL", acc["side"], acc["side"], acc["x"], acc["y"],
                 acc["side"] * 48.0 / 108.0, acc["margin"], GLYPH_ACCENT_MARGIN, acc["drop"],
                 share_w, share_h))
    else:
        print("DG5 glyph accent FAIL no placement keeps the %.0f-unit margin inside the counter"
              % GLYPH_ACCENT_MARGIN)
    results[("glyph", "accent")] = ok5

    img = Image.open(os.path.join(cand, "icon-512.png")).convert("RGB")
    unit = 512.0 / 108.0
    want = {ink: tuple(int(ink[k:k + 2], 16) for k in (1, 3, 5)),
            paper: tuple(int(paper[k:k + 2], 16) for k in (1, 3, 5)),
            accent: tuple(int(accent[k:k + 2], 16) for k in (1, 3, 5))}
    sx, sy = int(g["stroke_centre"][0] * unit), int(g["stroke_centre"][1] * unit)
    cx, cy = int(g["counter_centre"][0] * unit), int(g["counter_centre"][1] * unit)
    ax_, ay_ = int((acc["x"] + acc["side"] / 2) * unit), int((acc["y"] + acc["side"] / 2) * unit)
    stroke_px, counter_px, accent_px = img.getpixel((sx, sy)), img.getpixel((cx, cy)), img.getpixel((ax_, ay_))
    ok6 = _near(stroke_px, want[ink]) and _near(counter_px, want[paper]) and _near(accent_px, want[accent])
    print("DG6 glyph raster %s in icon-512.png the stroke centre (%d, %d) is ink, the counter centre "
          "(%d, %d) is paper, the accent centre (%d, %d) is vermilion"
          % ("PASS" if ok6 else "FAIL", sx, sy, cx, cy, ax_, ay_))
    results[("glyph", "raster")] = ok6

    r_ink = contrast(ink, paper)
    r_acc = contrast(accent, paper)
    ok7 = r_ink >= 4.5 and r_acc >= 4.5
    print("D4  glyph palette %s %s %s %s; contrast ink/paper %.2f, accent/paper %.2f%s, accent/ink %.2f "
          "(floor 4.5)"
          % ("PASS" if ok7 else "FAIL", ink, accent, paper,
             r_ink, contrast(raw_accent, paper),
             " below AA -> darker cut" if raw_accent != accent else "", r_acc))
    results[("glyph", "palette")] = ok7
    return g


def glyph_ship(out, g, paper, ink, raw_accent, accent, drawable_dir, mipmap_dir):
    """Write the glyph's concept outputs, its Android triple, and stage it into the app."""
    mark_box = MARK * ICON_CELL
    glyph_doc = svg_doc_paths(mark_box, mark_box, [(ink, g["d"]), (accent, g["accent"]["d"])],
                              comment="Omdroid glyph: the mark, 108 units scaled to %d" % mark_box)
    write(os.path.join(out, "icon.svg"), glyph_doc)
    tile = svg_doc_paths(mark_box, mark_box, [(ink, g["d"]), (accent, g["accent"]["d"])], bg=paper,
                         comment="Omdroid glyph: the icon tile")
    write(os.path.join(out, "icon-tile.svg"), tile)
    for size in (512, 48):
        sh(RSVG, "-w", str(size), "-h", str(size), os.path.join(out, "icon-tile.svg"),
           "-o", os.path.join(out, "icon-%d.png" % size))
    masked_png(os.path.join(out, "icon-48.png"), 48, "circle").save(os.path.join(out, "masked-circle-48.png"))
    masked_png(os.path.join(out, "icon-48.png"), 48, "squircle").save(os.path.join(out, "masked-squircle-48.png"))
    shutil.copyfile(os.path.join(out, "icon-512.png"), os.path.join(ROOT, "omdroid-icon-512.png"))

    word, word_w, _ = word_cells()
    scale = mark_box / 108.0
    lock_w = mark_box + LOCK_GAP + word_w * WORD_CELL
    wy = (mark_box - CAP_CELLS * WORD_CELL) // 2
    for name, ground, mark_ink, accent_col, word_ink in (("lockup-dark", GROUND, paper, raw_accent, DARK_WORD),
                                                        ("lockup-light", WHITE, ink, accent, ink)):
        body = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d">'
                % (lock_w, mark_box, lock_w, mark_box),
                '<g transform="scale(%s)">' % _num(scale),
                '<path fill="%s" d="%s"/>' % (mark_ink, g["d"]),
                '<path fill="%s" d="%s"/>' % (accent_col, g["accent"]["d"]),
                '</g>',
                '<path fill="%s" d="%s"/>' % (word_ink, path_data(word, WORD_CELL, mark_box + LOCK_GAP, wy)),
                "</svg>"]
        lock = "\n".join(body) + "\n"
        write(os.path.join(out, name + ".svg"), lock)
        sh(RSVG, "-h", "512", os.path.join(out, name + ".svg"), "-o", os.path.join(out, name + ".png"))

    fg = svg_to_vector(svg_doc_paths(108, 108, [(ink, g["d"]), (accent, g["accent"]["d"])],
                                     comment="Omdroid glyph foreground: the typeface's O, cap 64 units"))
    mono = svg_to_vector(svg_doc_paths(108, 108, [(WHITE, g["d"])],
                                       comment="Omdroid glyph monochrome: the glyph alone, no accent, no ground"))
    background = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Omdroid glyph: flat paper ground. -->\n'
        '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:shape="rectangle">\n'
        '    <solid android:color="%s" />\n'
        '</shape>\n' % paper)
    adaptive = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Omdroid glyph adaptive icon (background + foreground + monochrome). -->\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
        '</adaptive-icon>\n')
    tf_adaptive = adaptive.replace("ic_launcher_", "ic_tensorfold_")
    tile_vector = svg_to_vector(svg_doc_paths(
        108, 108, [(paper, "M 0 0 H 108 V 108 H 0 Z"), (ink, g["d"]), (accent, g["accent"]["d"])],
        comment="Omdroid glyph tile: the icon as a square (launcher screen, docs)"))
    for name, text in (("ic_launcher_foreground", fg), ("ic_launcher_monochrome", mono),
                       ("ic_launcher_background", background), ("ic_launcher", adaptive),
                       ("ic_tensorfold_foreground", fg), ("ic_tensorfold_monochrome", mono),
                       ("ic_tensorfold_background", background), ("ic_launcher_tensorfold", tf_adaptive),
                       ("ic_launcher_tile", tile_vector)):
        write(os.path.join(out, "android", name + ".xml"), text)
    return stage_android(out, drawable_dir, mipmap_dir, tf_adaptive)


def stage_android(out, drawable_dir, mipmap_dir, tf_adaptive):
    """Copy the generator's android/*.xml into the app's resource dirs and report each one."""
    staged = []
    desktop_out = os.path.join(CONCEPTS, CHOSEN)
    pairs = [
        (desktop_out, "ic_launcher_background.xml", os.path.join(drawable_dir, "ic_launcher_background.xml")),
        (desktop_out, "ic_launcher_foreground.xml", os.path.join(drawable_dir, "ic_launcher_foreground.xml")),
        (desktop_out, "ic_launcher_monochrome.xml", os.path.join(drawable_dir, "ic_launcher_monochrome.xml")),
        (desktop_out, "ic_launcher_tile.xml", os.path.join(drawable_dir, "ic_launcher_tile.xml")),
        (desktop_out, "ic_launcher.xml", os.path.join(mipmap_dir, "ic_launcher.xml")),
        (out, "ic_tensorfold_background.xml", os.path.join(drawable_dir, "ic_tensorfold_background.xml")),
        (out, "ic_tensorfold_foreground.xml", os.path.join(drawable_dir, "ic_tensorfold_foreground.xml")),
        (out, "ic_tensorfold_monochrome.xml", os.path.join(drawable_dir, "ic_tensorfold_monochrome.xml")),
    ]
    for source_dir, name, dest in pairs:
        src = os.path.join(source_dir, "android", name)
        before = open(dest, "rb").read() if os.path.exists(dest) else None
        shutil.copyfile(src, dest)
        after = open(dest, "rb").read()
        staged.append((dest, "unchanged" if before == after else "staged"))
    tf_dest = os.path.join(mipmap_dir, "ic_launcher_tensorfold.xml")
    before = open(tf_dest, "rb").read() if os.path.exists(tf_dest) else None
    write(tf_dest, tf_adaptive)
    staged.append((tf_dest, "unchanged" if before == tf_adaptive.encode() else "staged"))
    tf_mipmap_dir = os.path.join(APP_RES_TF, "mipmap-anydpi-v26")
    for name in ("ic_launcher.xml", "ic_launcher_round.xml", "ic_launcher_tensorfold.xml"):
        dest = os.path.join(tf_mipmap_dir, name)
        before = open(dest, "rb").read() if os.path.exists(dest) else None
        write(dest, tf_adaptive)
        staged.append((dest, "unchanged" if before == tf_adaptive.encode() else "staged"))
    return staged


def stage_line(staged):
    base = os.path.dirname(os.path.dirname(APP_RES))
    return "STAGE d %s" % ", ".join("%s %s" % (os.path.relpath(d, base).replace(os.sep, "/"), st)
                                    for d, st in staged)


def concept_d(drawable_dir, mipmap_dir):
    """Concept D's two candidates, every check, and the staged Android resources for the chosen one."""
    out = os.path.join(CONCEPTS, "d")
    os.makedirs(os.path.join(out, "android"), exist_ok=True)
    paper = PRODUCT["paper"]
    ink = PRODUCT["ink"]
    raw_accent = PRODUCT["vermilion"]
    accent = raw_accent if contrast(raw_accent, paper) >= 4.5 else PRODUCT["vermilion_ink"]
    word, word_w, _ = word_cells()
    results = {}

    # ---- per candidate: bitmap, safe zone, stroke, accent, integer geometry, palette, raster, 48 px
    for name in D_CANDIDATES:
        spec = D_CANDIDATES[name]
        lit, acc, w, h = candidate_bitmap(name, spec)
        if spec.get("dots"):
            acc = dot_accent(lit, w, spec["radius"])
        cell = spec["android_cell"]
        ox, oy = spec["android_offset_x"], spec["android_offset_y"]
        left, right, top, bottom = ox, ox + w * cell, oy, oy + h * cell
        inside = 21 <= left and right <= 87 and 21 <= top and bottom <= 87
        print("D1  %s safe-zone %s x %d..%d y %d..%d inside the 21..87 box of 108 (%dx%d grid, cell %d, "
              "frame untouched)" % (name, "PASS" if inside else "FAIL", left, right, top, bottom, w, h, cell))
        results[(name, "safe")] = inside

        hrun = min_run_rect(lit, 0, w, h)
        vrun = min_run_rect(lit, 1, w, h)
        ok3 = min(hrun, vrun) >= 2
        print("D3  %s stroke %s shortest run of lit cells %d horizontal / %d vertical (floor 2); "
              "%d lit cells of %d" % (name, "PASS" if ok3 else "FAIL", hrun, vrun, len(lit), w * h))
        results[(name, "stroke")] = ok3

        if spec.get("dots"):
            shades = "; ".join("%d,%d shade %.3f side %d" %
                               (c[0], c[1], sphere_shade(w, spec["radius"], c),
                                dot_side(cell, sphere_shade(w, spec["radius"], c)))
                               for c in sorted(acc, key=lambda c: (c[1], c[0])))
            print("D3b %s accent %s %d dots on the lit limb are vermilion: %s (disc radius %.1f cells)"
                  % (name, "PASS" if len(acc) == DOT_ACCENT_DOTS else "FAIL", len(acc), shades,
                     spec["radius"]))
            results[(name, "accent")] = len(acc) == DOT_ACCENT_DOTS
        elif spec["radius"] is not None:
            shades = "; ".join("%d,%d %.3f" % (c[0], c[1], sphere_shade(w, spec["radius"], c))
                               for c in sorted(acc, key=lambda c: (c[1], c[0])))
            print("D3b %s accent %s %d cells on the lit edge: %s (disc radius %.1f cells)"
                  % (name, "PASS" if len(acc) == 3 else "FAIL", len(acc), shades, spec["radius"]))
            results[(name, "accent")] = len(acc) == 3
        else:
            aw = max(c[0] for c in acc) - min(c[0] for c in acc) + 1
            ah = max(c[1] for c in acc) - min(c[1] for c in acc) + 1
            print("D3b %s accent %s %d cells in a %dx%d block at (%d,%d): the counter's upper-left "
                  "corner" % (name, "PASS" if len(acc) == 4 else "FAIL", len(acc), aw, ah,
                              min(c[0] for c in acc), min(c[1] for c in acc)))
            results[(name, "accent")] = len(acc) == 4

        # candidate tiles at 512, 48 and 48 through both launcher masks
        cand = os.path.join(out, "candidates", name)
        os.makedirs(cand, exist_ok=True)
        tile_size = max(w, h) * spec["lock_cell"]
        tx = (TILE * ICON_CELL - w * spec["lock_cell"]) // 2
        ty = (TILE * ICON_CELL - h * spec["lock_cell"]) // 2
        tile = mark_doc(TILE * ICON_CELL, TILE * ICON_CELL, spec, lit, acc, spec["lock_cell"], tx, ty,
                        (ink, accent), bg=paper, comment="Omdroid %s: the icon tile" % name)
        write(os.path.join(cand, "icon-tile.svg"), tile)
        for size in (512, 48):
            sh(RSVG, "-w", str(size), "-h", str(size), os.path.join(cand, "icon-tile.svg"),
               "-o", os.path.join(cand, "icon-%d.png" % size))
        masked_png(os.path.join(cand, "icon-48.png"), 48, "circle").save(
            os.path.join(cand, "masked-circle-48.png"))
        masked_png(os.path.join(cand, "icon-48.png"), 48, "squircle").save(
            os.path.join(cand, "masked-squircle-48.png"))

        # D2: every path integer, every file parses
        ok2, detail2 = check_path_data(tile)
        print("D2  %s integer geometry %s cell %d units, offsets %d/%d, %s"
              % (name, "PASS" if ok2 else "FAIL", spec["lock_cell"], spec["android_offset_x"],
                 spec["android_offset_y"], detail2))
        results[(name, "integer")] = ok2

        # D4: palette discipline and the three contrasts
        used = {c.lower() for c in re.findall(r"#[0-9a-fA-F]{6}", tile)}
        allowed = {v.lower() for v in PRODUCT.values()} | {WHITE.lower(), DARK_WORD.lower(), GROUND.lower()}
        extra = used - allowed
        r_ink, r_raw = contrast(ink, paper), contrast(raw_accent, paper)
        r_cut, r_ink2 = contrast(accent, paper), contrast(PRODUCT["ink_2"], paper)
        ok4 = not extra and r_ink >= 4.5 and r_cut >= 4.5 and r_ink2 >= 4.5
        print("D4  %s palette %s %s; contrast ink/paper %.2f, vermilion/paper %.2f%s, cut %s %.2f "
              "on paper %.2f on ink, ink-2/paper %.2f (floor 4.5)"
              % (name, "PASS" if ok4 else "FAIL", " ".join(sorted(used)), r_ink, r_raw,
                 " below AA -> darker cut" if raw_accent != accent else "", accent, r_cut,
                 contrast(accent, ink), r_ink2))
        results[(name, "palette")] = ok4

        # D5: every cell centre in the 512 render against the bitmap
        img = Image.open(os.path.join(cand, "icon-512.png")).convert("RGB")
        scale = 512.0 / (TILE * ICON_CELL)
        want = {ink: tuple(int(ink[k:k + 2], 16) for k in (1, 3, 5)),
                accent: tuple(int(accent[k:k + 2], 16) for k in (1, 3, 5)),
                paper: tuple(int(paper[k:k + 2], 16) for k in (1, 3, 5))}
        mismatch = 0
        corner_bad = 0
        for j in range(h):
            for i in range(w):
                sx = int((tx + (i + 0.5) * spec["lock_cell"]) * scale)
                sy = int((ty + (j + 0.5) * spec["lock_cell"]) * scale)
                got = img.getpixel((sx, sy))
                expect = want[accent] if (i, j) in acc else want[ink] if (i, j) in lit else want[paper]
                if max(abs(got[c] - expect[c]) for c in range(3)) > 8:
                    mismatch += 1
                if spec.get("dots") and (i, j) in lit:
                    # a dot never fills its cell: the cell's outer corner must still be paper
                    cx = int((tx + i * spec["lock_cell"] + 1) * scale)
                    cy = int((ty + j * spec["lock_cell"] + 1) * scale)
                    if max(abs(img.getpixel((cx, cy))[c] - want[paper][c]) for c in range(3)) > 8:
                        corner_bad += 1
        if spec.get("dots"):
            print("D5  %s raster %s %d dot centres sampled in icon-512.png, %d mismatches; %d of %d "
                  "cell outer corners are paper" % (name, "PASS" if mismatch == 0 and corner_bad == 0
                                                    else "FAIL", w * h, mismatch, w * h - corner_bad, w * h))
            results[(name, "raster")] = mismatch == 0 and corner_bad == 0
        else:
            print("D5  %s raster %s %d cell centres sampled in icon-512.png, %d mismatches against the "
                  "bitmap (ink, accent, paper)" % (name, "PASS" if mismatch == 0 else "FAIL", w * h,
                                                   mismatch))
            results[(name, "raster")] = mismatch == 0

        # D6: what it does at 48 px — coverage and distinct interior paper regions
        small = Image.open(os.path.join(cand, "icon-48.png")).convert("RGB")
        coverage, holes_px, open_px = pixel_marks(small, want[paper])
        enclosed_cells, open_cells = paper_regions(lit, w, h)
        largest = max((len(c) for c in enclosed_cells), default=0)
        need = spec["holes"]
        ok6 = True if need == "n/a" else ((len(enclosed_cells) >= 1) if need == ">=1"
                                          else (len(enclosed_cells) == 1))
        px_per_cell = 48.0 / 108.0 * spec["android_cell"]
        aw = max(c[0] for c in acc) - min(c[0] for c in acc) + 1
        ah = max(c[1] for c in acc) - min(c[1] for c in acc) + 1
        block_px = max(aw, ah) * px_per_cell
        region_bbox = (0, 0, 0, 0)
        if enclosed_cells:
            big = max(enclosed_cells, key=len)
            region_bbox = (max(c[0] for c in big) - min(c[0] for c in big) + 1,
                           max(c[1] for c in big) - min(c[1] for c in big) + 1)
        ok6 = ok6 and block_px >= 2.0
        if name == "d-o":
            ok6 = ok6 and region_bbox[0] >= 3 and region_bbox[1] >= 4
        if spec.get("dots"):
            sides = [dot_side(spec["android_cell"], sphere_shade(w, spec["radius"], c)) for c in lit]
            shades = [sphere_shade(w, spec["radius"], c) for c in lit]
            unit_px = 48.0 / 108.0
            ok6 = ok6 and min(sides) >= DOT_MIN_UNITS and max(sides) <= DOT_MAX_FRACTION * spec["android_cell"]
            print("D6d %s dots %s %d dots, side %d..%d units (%.2f..%.2f px at 48 dp), coverage "
                  "%.1f%%, shade %.3f..%.3f -> lightest:darkest dot %.2f:1"
                  % (name, "PASS" if ok6 else "FAIL", len(sides), min(sides), max(sides),
                     min(sides) * unit_px, max(sides) * unit_px, coverage, min(shades), max(shades),
                     max(sides) / float(min(sides))))
        print("D6  %s 48 px %s coverage %.1f%% of the tile, %d distinct interior holes at 48 px, "
              "%d interior paper region(s) in the bitmap (largest %d cells, %dx%d cells); accent "
              "%dx%d cells = %.2f px at 48; requirement %s"
              % (name, "PASS" if ok6 else "FAIL", coverage, holes_px, len(enclosed_cells), largest,
                 region_bbox[0], region_bbox[1], aw, ah, block_px, need))
        results[(name, "48px")] = ok6

    # ---- the real glyph candidate: the product's own typeface
    glyph = glyph_candidate(out, paper, ink, raw_accent, accent, results)

    # ---- the chosen candidate's concept outputs (top-level copies, lockups, ascii, Android triple)
    chosen = D_CHOSEN
    if chosen == "glyph":
        print(stage_line(glyph_ship(out, glyph, paper, ink, raw_accent, accent, drawable_dir, mipmap_dir)))
        results[("d", "staged")] = True
        return results, chosen
    spec = D_CANDIDATES[chosen]
    lit, acc, w, h = candidate_bitmap(chosen, spec)
    ink_cells = frozenset(lit - acc)
    lock_cell = spec["lock_cell"]
    lox, loy = spec["lock_offset_x"], spec["lock_offset_y"]
    mark_box = MARK * ICON_CELL
    if spec.get("dots"):
        acc = dot_accent(lit, w, spec["radius"])
    ink_cells = frozenset(lit - acc)
    mark = mark_doc(mark_box, mark_box, spec, lit, acc, lock_cell, lox, loy, (ink, accent),
                    comment="Omdroid concept d (%s) mark" % chosen)
    write(os.path.join(out, "icon.svg"), mark)
    tile = mark_doc(TILE * ICON_CELL, TILE * ICON_CELL, spec, lit, acc, lock_cell,
                    (TILE * ICON_CELL - w * lock_cell) // 2, (TILE * ICON_CELL - h * lock_cell) // 2,
                    (ink, accent), bg=paper, comment="Omdroid concept d (%s) icon tile" % chosen)
    write(os.path.join(out, "icon-tile.svg"), tile)
    for size in (512, 48):
        sh(RSVG, "-w", str(size), "-h", str(size), os.path.join(out, "icon-tile.svg"),
           "-o", os.path.join(out, "icon-%d.png" % size))
    masked_png(os.path.join(out, "icon-48.png"), 48, "circle").save(os.path.join(out, "masked-circle-48.png"))
    masked_png(os.path.join(out, "icon-48.png"), 48, "squircle").save(os.path.join(out, "masked-squircle-48.png"))

    lock_w = mark_box + LOCK_GAP + word_w * WORD_CELL
    lock_h = mark_box
    wy = (lock_h - CAP_CELLS * WORD_CELL) // 2
    for name, ground, disc_ink, word_ink in (("lockup-dark", GROUND, paper, DARK_WORD),
                                             ("lockup-light", WHITE, ink, ink)):
        lock = mark_doc(lock_w, lock_h, spec, lit, acc, lock_cell, lox, loy,
                        (disc_ink, accent if ground == WHITE else raw_accent),
                        comment="Omdroid concept d (%s) lockup, %s pages"
                                % (chosen, "dark" if ground == GROUND else "light"),
                        extra=[(word_ink, rects_from_cells(word, WORD_CELL, mark_box + LOCK_GAP, wy))])
        write(os.path.join(out, name + ".svg"), lock)
        sh(RSVG, "-h", "512", os.path.join(out, name + ".svg"), "-o", os.path.join(out, name + ".png"))
    write(os.path.join(out, "ascii.txt"),
          "\n".join("".join("██" if (x, y) in lit else "  " for x in range(w)) for y in range(h)) + "\n")
    shutil.copyfile(os.path.join(out, "icon-512.png"), os.path.join(ROOT, "omdroid-icon-512.png"))

    # ---- Android vector drawables: paper ground, ink mark, accent cells, mono silhouette
    ax, ay = spec["android_offset_x"], spec["android_offset_y"]
    fg = svg_to_vector(
        mark_doc(108, 108, spec, lit, acc, spec["android_cell"], ax, ay, (ink, accent),
                 comment="Omdroid concept d (%s) foreground: %dx%d cells of %d units at %d,%d"
                         % (chosen, w, h, spec["android_cell"], ax, ay)))
    mono = svg_to_vector(
        mark_doc(108, 108, spec, lit, frozenset(), spec["android_cell"], ax, ay, (WHITE, WHITE),
                 comment="Omdroid concept d (%s) monochrome: one silhouette, no accent, no ground"
                         % chosen))
    background = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Omdroid concept d: flat paper ground. -->\n'
        '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:shape="rectangle">\n'
        '    <solid android:color="%s" />\n'
        '</shape>\n' % paper)
    adaptive = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<!-- Omdroid concept d adaptive icon (background + foreground + monochrome). -->\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@drawable/ic_launcher_background" />\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
        '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
        '</adaptive-icon>\n')
    tf_adaptive = adaptive.replace("ic_launcher_", "ic_tensorfold_")
    tile_vector = svg_to_vector(
        svg_doc(108, 108, [(paper, frozenset({(0, 0)}), 108, 0, 0),
                           (ink, ink_cells, spec["android_cell"], ax, ay),
                           (accent, acc, spec["android_cell"], ax, ay)],
                comment="Omdroid concept d tile: the icon as a square (launcher screen, docs)"))
    for name, text in (("ic_launcher_foreground", fg), ("ic_launcher_monochrome", mono),
                       ("ic_launcher_background", background), ("ic_launcher", adaptive),
                       ("ic_tensorfold_foreground", fg), ("ic_tensorfold_monochrome", mono),
                       ("ic_tensorfold_background", background), ("ic_launcher_tensorfold", tf_adaptive),
                       ("ic_launcher_tile", tile_vector)):
        write(os.path.join(out, "android", name + ".xml"), text)

    # ---- staging: the resources the app actually loads
    staged = stage_android(out, drawable_dir, mipmap_dir, tf_adaptive)
    print(stage_line(staged))
    results[("d", "staged")] = True

    return results, chosen


# --------------------------------------------------------------------------
# determinism: one digest over every generated file
# --------------------------------------------------------------------------
def outputs_digest(extra_paths=()):
    """sha256 over the generated tree in sorted path order, sources (.py/.md) excluded."""
    h = hashlib.sha256()
    paths = []
    for base, dirs, files in os.walk(ROOT):
        dirs.sort()
        for name in sorted(files):
            if name.endswith((".py", ".md")):
                continue
            paths.append(os.path.join(base, name))
    paths.extend(extra_paths)
    for path in sorted(paths):
        h.update(os.path.relpath(path, ROOT).encode("utf-8"))
        with open(path, "rb") as fh:
            h.update(fh.read())
    return h.hexdigest(), len(paths)


# --------------------------------------------------------------------------
# main
# --------------------------------------------------------------------------
def main():
    verify_palette()
    results = {}

    icons = {name: to_cells(rows, 32, 32, "icon " + name) for name, rows in ICONS.items()}
    head = to_cells(HEAD_A, 32, 32, "head A")
    frame = to_cells(FRAME_A, 32, 32, "frame A")
    word, word_w, word_h = word_cells()
    print("WORDMARK %d cells wide, %d tall, %d cells lit" % (word_w, word_h, len(word)))
    assert word_w <= 79

    # ---- V1: wordmark metrics + lockup geometry
    cap = len(LETTERS["O"])
    stroke = min_run(to_cells(LETTERS["O"], len(LETTERS["O"][0]), cap, "O"), 0, size=cap)
    widths = {ch: len(LETTERS[ch][0]) for ch in LETTERS}
    ink = len(word)
    box = word_w * word_h
    lock_w = MARK * ICON_CELL + LOCK_GAP + word_w * WORD_CELL
    lock_h = MARK * ICON_CELL
    cap_units = CAP_CELLS * WORD_CELL
    stroke_units = STROKE_CELLS * WORD_CELL
    wy = (lock_h - cap_units) // 2
    thin_440 = stroke_units * 440.0 / lock_w
    ok_v1 = (0.30 <= stroke / cap <= 0.40
             and widths["O"] >= 0.9 * cap and widths["D"] >= 0.9 * cap and widths["R"] >= 0.9 * cap
             and widths["M"] > widths["O"] and widths["I"] == stroke
             and 100.0 * ink / box >= 45.0
             and thin_440 >= 4.0)
    print("V1a wordmark %s stroke %d / cap %d = %.3f (0.30-0.40); widths O%d M%d D%d R%d I%d "
          "(O,D,R >= %.1f, M > O, I = stroke)"
          % ("PASS" if ok_v1 else "FAIL", stroke, cap, stroke / cap,
             widths["O"], widths["M"], widths["D"], widths["R"], widths["I"], 0.9 * cap))
    print("V1b wordmark ink %d / %d cells = %.1f%% of its box (>= 45%%); "
          "thinnest stroke at 440 px = %.1f px (>= 4)"
          % (ink, box, 100.0 * ink / box, thin_440))
    ok_lock = (0.55 <= cap_units / lock_h <= 0.70
               and wy * 2 + cap_units == lock_h
               and LOCK_GAP == 2 * stroke_units)
    print("V1c lockup %s cap %d / icon %d = %.1f%% (55-70%%), centred (%d above, %d below), "
          "gap %d = 2 strokes, total %dx%d"
          % ("PASS" if ok_lock else "FAIL", cap_units, lock_h, 100.0 * cap_units / lock_h,
             wy, lock_h - wy - cap_units, LOCK_GAP, lock_w, lock_h))

    # ---- per-concept outputs
    for name in ("a", "b", "c"):
        cells = icons[name]
        accent_color = CONCEPT_ACCENT[name]
        out = os.path.join(CONCEPTS, name)
        os.makedirs(os.path.join(out, "android"), exist_ok=True)

        mark = svg_doc(MARK * ICON_CELL, MARK * ICON_CELL,
                       [(accent_color, cells, ICON_CELL, 0, 0)], comment="Omdroid concept %s mark" % name)
        tile = svg_doc(TILE * ICON_CELL, TILE * ICON_CELL,
                       [(accent_color, cells, ICON_CELL, PAD * ICON_CELL, PAD * ICON_CELL)],
                       bg=GROUND, comment="Omdroid concept %s icon tile" % name)

        dark = svg_doc(lock_w, lock_h,
                       [(accent_color, cells, ICON_CELL, 0, 0),
                        (DARK_WORD, word, WORD_CELL, MARK * ICON_CELL + LOCK_GAP, wy)],
                       comment="Omdroid concept %s lockup, dark pages" % name)
        light = svg_doc(lock_w, lock_h,
                        [(LIGHT_INK, cells, ICON_CELL, 0, 0),
                         (LIGHT_INK, word, WORD_CELL, MARK * ICON_CELL + LOCK_GAP, wy)],
                        comment="Omdroid concept %s lockup, light pages" % name)

        write(os.path.join(out, "icon.svg"), mark)
        write(os.path.join(out, "icon-tile.svg"), tile)
        write(os.path.join(out, "lockup-dark.svg"), dark)
        write(os.path.join(out, "lockup-light.svg"), light)

        sh(RSVG, "-w", "512", "-h", "512", os.path.join(out, "icon-tile.svg"),
           "-o", os.path.join(out, "icon-512.png"))
        sh(RSVG, "-w", "48", "-h", "48", os.path.join(out, "icon-tile.svg"),
           "-o", os.path.join(out, "icon-48.png"))
        sh(RSVG, "-h", "512", os.path.join(out, "lockup-dark.svg"),
           "-o", os.path.join(out, "lockup-dark.png"))
        sh(RSVG, "-h", "512", os.path.join(out, "lockup-light.svg"),
           "-o", os.path.join(out, "lockup-light.png"))

        # ascii.txt: two characters per cell
        write(os.path.join(out, "ascii.txt"),
              "\n".join("".join("██" if (x, y) in cells else "  " for x in range(MARK))
                        for y in range(MARK)) + "\n")

        # ---- Android vector drawables, 108x108 viewport, mark 2 units per cell
        fg = svg_doc(108, 108, [(accent_color, cells, 2, 22, 22)], comment="foreground")
        fg = fg.replace('<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">',
                        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
                        '    android:width="108dp" android:height="108dp"\n'
                        '    android:viewportWidth="108" android:viewportHeight="108">')
        fg = fg.replace("</svg>", "</vector>")
        fg = re.sub(r'<path fill="([^"]+)" d="([^"]+)"/>',
                    r'    <path\n        android:fillColor="\1"\n        android:pathData="\2"/>', fg)
        write(os.path.join(out, "android", "ic_launcher_foreground.xml"), fg)

        mono = fg.replace(accent_color, WHITE)
        write(os.path.join(out, "android", "ic_launcher_monochrome.xml"), mono)

        tile_vector = svg_to_vector(
            svg_doc(108, 108, [(GROUND, frozenset({(0, 0)}), 108, 0, 0),
                               (accent_color, cells, 2, 22, 22)],
                    comment="Omdroid concept %s tile: the icon as a square (launcher screen, docs)" % name))
        write(os.path.join(out, "android", "ic_launcher_tile.xml"), tile_vector)

        write(os.path.join(out, "android", "ic_launcher_background.xml"),
              '<?xml version="1.0" encoding="utf-8"?>\n'
              '<!-- Omdroid concept %s: flat Tokyo Night ground. -->\n'
              '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
              '    android:shape="rectangle">\n'
              '    <solid android:color="%s" />\n'
              '</shape>\n' % (name, GROUND))

        write(os.path.join(out, "android", "ic_launcher.xml"),
              '<?xml version="1.0" encoding="utf-8"?>\n'
              '<!-- Omdroid concept %s adaptive icon (background + foreground + monochrome). -->\n'
              '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
              '    <background android:drawable="@drawable/ic_launcher_background" />\n'
              '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
              '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
              '</adaptive-icon>\n' % name)

        # ---- check 1
        ok1 = True
        detail1 = ""
        for filename in ("icon.svg", "icon-tile.svg", "lockup-dark.svg", "lockup-light.svg"):
            ok, detail = check_paths(open(os.path.join(out, filename), encoding="utf-8").read(), filename)
            if not ok:
                ok1 = False
                detail1 = filename + ": " + detail
        for filename in ("ic_launcher_foreground.xml", "ic_launcher_monochrome.xml", "ic_launcher_tile.xml"):
            text = open(os.path.join(out, "android", filename), encoding="utf-8").read()
            ok, detail = check_paths(text, filename)
            if not ok:
                ok1 = False
                detail1 = filename + ": " + detail
        print("CHECK1 %s grid/segments %s %s" % (name.upper(), "PASS" if ok1 else "FAIL", detail1))
        results[(name, 1)] = ok1

        # ---- check 2: palette
        used = set()
        for filename in ("icon.svg", "icon-tile.svg", "lockup-dark.svg", "lockup-light.svg",
                         "android/ic_launcher_foreground.xml", "android/ic_launcher_monochrome.xml",
                         "android/ic_launcher_background.xml", "android/ic_launcher_tile.xml"):
            text = open(os.path.join(out, filename), encoding="utf-8").read()
            used |= {c.lower() for c in re.findall(r"#[0-9a-fA-F]{6}", text)}
        allowed = {v.lower() for v in PALETTE.values()} | {WHITE, ANDROID_GREEN.lower()}
        extra = used - allowed
        print("CHECK2 %s palette %s %s" % (name.upper(), "PASS" if not extra else "FAIL",
                                           "colours " + " ".join(sorted(used))))
        results[(name, 2)] = not extra

        # ---- check 3: contrast
        r_tile = contrast(accent_color, GROUND)
        r_light = contrast(LIGHT_INK, WHITE)
        ok3 = r_tile >= 4.5 and r_light >= 4.5
        print("CHECK3 %s contrast %s accent/ground %.2f  dark-lockup %.2f  light-lockup %s/white %.2f"
              % (name.upper(), "PASS" if ok3 else "FAIL", r_tile, r_tile, LIGHT_INK, r_light))
        results[(name, 3)] = ok3

        # ---- check 4: small size
        hrun = min_run(cells, 0)
        vrun = min_run(cells, 1)
        thin_px = min(hrun, vrun) * (48.0 / TILE)
        ground_rgb = tuple(int(GROUND[i:i + 2], 16) for i in (1, 3, 5))
        img48 = Image.open(os.path.join(out, "icon-48.png")).convert("RGB")
        lit = sum(count for count, px in (img48.getcolors(maxcolors=1 << 20) or [])
                  if max(abs(px[i] - ground_rgb[i]) for i in range(3)) > 8)
        occupancy = 100.0 * lit / (48 * 48)
        ok4 = thin_px >= 2.0 and 18.0 <= occupancy <= 70.0
        print("CHECK4 %s small-size %s thinnest stroke %d cells = %.1f px, mark %.1f%% of tile"
              % (name.upper(), "PASS" if ok4 else "FAIL", min(hrun, vrun), thin_px, occupancy))
        results[(name, 4)] = ok4

        # ---- check 5: launcher safe zone
        fg_cells = scaled(cells, 2)
        inside = all(21 <= 22 + x < 87 and 21 <= 22 + y < 87 for x, y in fg_cells)
        print("CHECK5 %s safe-zone %s all cells inside 21..87 of 108" % (name.upper(), "PASS" if inside else "FAIL"))
        results[(name, 5)] = inside

        # ---- check 6: android xml parses, pathData commands
        ok6 = True
        detail6 = "xml parses; pathData M/H/V/Z only"
        for filename in ("ic_launcher_foreground.xml", "ic_launcher_monochrome.xml",
                         "ic_launcher_background.xml", "ic_launcher.xml"):
            path = os.path.join(out, "android", filename)
            try:
                ET.parse(path)
            except ET.ParseError as exc:
                ok6 = False
                detail6 = "%s: %s" % (filename, exc)
            if "foreground" in filename or "monochrome" in filename:
                text = open(path, encoding="utf-8").read()
                ok, detail = check_paths(text, filename)
                if not ok:
                    ok6 = False
                    detail6 = "%s: %s" % (filename, detail)
        print("CHECK6 %s android-xml %s %s" % (name.upper(), "PASS" if ok6 else "FAIL", detail6))
        results[(name, 6)] = ok6

        # ---- check 7: pngs exist, right size, not single colour, raster matches bitmap
        ok7 = True
        detail7 = []
        for filename, expect in (("icon-512.png", (512, 512)), ("icon-48.png", (48, 48))):
            path = os.path.join(out, filename)
            size, ncolours, _ = png_stats(path)
            good = os.path.exists(path) and size == expect and ncolours > 1
            ok7 = ok7 and good
            detail7.append("%s %dx%d colours %d" % (filename, size[0], size[1], ncolours))
        img = Image.open(os.path.join(out, "icon-512.png")).convert("RGB")
        px_per_cell = 512.0 / TILE
        mismatch = 0
        for cy in range(MARK):
            for cx in range(MARK):
                sx = int((PAD + cx + 0.5) * px_per_cell)
                sy = int((PAD + cy + 0.5) * px_per_cell)
                got = max(abs(img.getpixel((sx, sy))[i] - ground_rgb[i]) for i in range(3)) > 40
                if got != ((cx, cy) in cells):
                    mismatch += 1
        ok7 = ok7 and mismatch == 0
        detail7.append("raster matches bitmap (%d cell mismatches)" % mismatch)
        print("CHECK7 %s pngs %s %s" % (name.upper(), "PASS" if ok7 else "FAIL", ", ".join(detail7)))
        results[(name, 7)] = ok7

    # ---- concept D: the halftone disc, its own checks, and the staged Android resources
    d_results, d_chosen = concept_d(os.path.join(APP_RES, "drawable"), os.path.join(APP_RES, "mipmap-anydpi-v26"))
    results.update(d_results)

    # ---- check 8: the three marks differ
    names = ("a", "b", "c")
    ok8 = True
    for i in range(3):
        for j in range(i + 1, 3):
            ca, cb = icons[names[i]], icons[names[j]]
            pct = 100.0 * len(ca ^ cb) / 1024
            good = pct >= 25.0
            ok8 = ok8 and good
            print("CHECK8 %s/%s differ %.1f%% of 1024 cells %s"
                  % (names[i].upper(), names[j].upper(), pct, "PASS" if good else "FAIL"))
    results["differ"] = ok8

    # ---- V2: concept A's head geometry
    hx0, hy0, hx1, hy1 = bbox(head)
    head_aspect = (hx1 - hx0 + 1) / float(hy1 - hy0 + 1)
    inner = (3, 3, 28, 28)
    gaps = {
        "left": hx0 - inner[0],
        "right": inner[2] - hx1,
        "top": hy0 - inner[1],
        "bottom": inner[3] - hy1,
    }
    # adjacent = another cell lit within the 8-neighbourhood of any head cell
    touching = 0
    for x, y in head:
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                if (x + dx, y + dy) in frame:
                    touching += 1
    ok_v2 = head_aspect >= 1.6 and touching == 0 and min(gaps.values()) >= 2
    print("V2a head %s bbox %dx%d = %.2f:1 (>= 1.6), no head cell touches the frame (%d), "
          "gaps L%d R%d T%d B%d (>= 2)"
          % ("PASS" if ok_v2 else "FAIL", hx1 - hx0 + 1, hy1 - hy0 + 1, head_aspect,
             touching, gaps["left"], gaps["right"], gaps["top"], gaps["bottom"]))

    # ---- V3: concept B coverage with the new glyphs
    b_occ = 100.0 * len(icons["b"]) / 1024
    print("V3  concept B %s %d cells = %.1f%% of the 32x32 mark, composed from the new M at 2x "
          "(%d cells) and the new O at 1x (%d cells); tile coverage is on CHECK4 B"
          % ("PASS" if b_occ >= 18.0 else "FAIL", len(icons["b"]), b_occ,
             4 * len(_B_M), len(_B_O)))

    # ---- V4: concept C pane gaps
    c_gap = min_interior_gap(icons["c"])
    c_stroke = min_run(icons["c"], 0)
    ok_v4 = c_gap >= 2 and c_stroke >= 3
    print("V4  concept C %s frame stroke %d cells, smallest interior gap %d cells = %d px at 48"
          % ("PASS" if ok_v4 else "FAIL", c_stroke, c_gap, c_gap))

    # ---- check 9 / V1f: logo text, half blocks, one char per cell
    lines = half_blocks(word, word_w, word_h)
    widths = {len(r) for r in lines}
    ok9 = widths == {word_w} and word_w <= 80 and len(lines) <= 12
    write(os.path.join(ROOT, "omdroid-logo.txt"), "\n".join(lines) + "\n")
    print("CHECK9 logo-txt %s %d columns, %d lines, uniform width %s (limits 80 / 12)"
          % ("PASS" if ok9 else "FAIL", word_w, len(lines), widths == {word_w}))
    results["logo"] = ok9

    # ---- standalone wordmark files
    wordmark_dark = svg_doc(word_w * WORD_CELL, word_h * WORD_CELL,
                            [(DARK_WORD, word, WORD_CELL, 0, 0)], comment="Omdroid wordmark, dark pages")
    wordmark_light = svg_doc(word_w * WORD_CELL, word_h * WORD_CELL,
                             [(LIGHT_INK, word, WORD_CELL, 0, 0)], comment="Omdroid wordmark, light pages")
    write(os.path.join(ROOT, "omdroid-wordmark-dark.svg"), wordmark_dark)
    write(os.path.join(ROOT, "omdroid-wordmark-light.svg"), wordmark_light)

    # ---- top-level copies of the chosen concept (README header, app icon source)
    a = os.path.join(CONCEPTS, CHOSEN)
    shutil.copyfile(os.path.join(a, "lockup-dark.svg"), os.path.join(ROOT, "omdroid-logo-dark.svg"))
    shutil.copyfile(os.path.join(a, "lockup-light.svg"), os.path.join(ROOT, "omdroid-logo-light.svg"))
    shutil.copyfile(os.path.join(a, "icon.svg"), os.path.join(ROOT, "omdroid-icon.svg"))
    shutil.copyfile(os.path.join(a, "icon-512.png"), os.path.join(ROOT, "omdroid-icon-512.png"))

    # ---- V5: both contact sheets, bounds-checked
    ok_sheet = contact_sheet(icons, d_chosen)
    ok_word = wordmark_sheet()
    results["sheets"] = ok_sheet and ok_word
    results["v1"] = ok_v1 and ok_lock
    results["v2"] = ok_v2
    results["v4"] = ok_v4

    # ---- D7: one digest over every generated file, so two runs can be compared
    staged_paths = [
        os.path.join(APP_RES, "drawable", name)
        for name in ("ic_launcher_background.xml", "ic_launcher_foreground.xml", "ic_launcher_monochrome.xml",
                     "ic_launcher_tile.xml", "ic_tensorfold_background.xml", "ic_tensorfold_foreground.xml",
                     "ic_tensorfold_monochrome.xml")
    ] + [
        os.path.join(APP_RES, "mipmap-anydpi-v26", name)
        for name in ("ic_launcher.xml", "ic_launcher_tensorfold.xml")
    ] + [
        os.path.join(APP_RES_TF, "mipmap-anydpi-v26", name)
        for name in ("ic_launcher.xml", "ic_launcher_round.xml", "ic_launcher_tensorfold.xml")
    ]
    digest, n_files = outputs_digest(staged_paths)
    print("D7  determinism digest %d files (generated tree + %d staged resources, sources excluded), "
          "aggregate sha256 %s" % (n_files, len(staged_paths), digest))
    results["d7_digest"] = digest

    failed = [k for k, v in results.items() if v is False]
    print("SUMMARY checks failed: %s" % (failed if failed else "none"))
    return 0 if not failed else 1


LIGHT_CANDIDATES = ["muted", "dark_foreground", "lighter_background", "background"]
LIGHT_INK = PALETTE["muted"]
for _key in LIGHT_CANDIDATES:
    if contrast(PALETTE[_key], WHITE) >= 4.5:
        LIGHT_INK = PALETTE[_key]
        break


def half_blocks(cells, width, height):
    """Two cell rows per text row, using half blocks, one character per cell."""
    lines = []
    for y in range(0, height, 2):
        out = []
        for x in range(width):
            top = (x, y) in cells
            bottom = (x, y + 1) in cells if y + 1 < height else False
            out.append("█" if top and bottom else "▀" if top else "▄" if bottom else " ")
        lines.append("".join(out))
    return lines


def contact_sheet(icons, chosen="d-orb"):
    """One row per concept: 512 tile, 48 px x4 nearest, circle crop, two lockups.

    Concept D appears twice over: the two candidates (d-orb, d-o) each at 512, at 48 px x4, and at
    48 px through the launcher's circle and squircle masks, plus the 7x8 O that exists to show why
    the 7x9 one reads as a zero. The chosen candidate is starred and carries the lockups.
    """
    sheet = Sheet(label_w=190, margin=24, gap=16, label_size=48)
    for name in ("a", "b", "c"):
        out = os.path.join(CONCEPTS, name)
        big = Image.open(os.path.join(out, "icon-512.png")).convert("RGB")
        small = Image.open(os.path.join(out, "icon-48.png")).convert("RGB")
        small = small.resize((192, 192), Image.NEAREST)
        circle = big.resize((192, 192), Image.LANCZOS)
        mask = Image.new("L", (192, 192), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, 191, 191), fill=255)
        cropped = Image.new("RGB", (192, 192), (26, 27, 38))
        cropped.paste(circle, (0, 0), mask)
        cells = [big, small, cropped]
        for filename, ground in (("lockup-dark.svg", GROUND), ("lockup-light.svg", WHITE)):
            lock = render_png(os.path.join(out, filename), height=90)
            cells.append(ground_block(lock, ground))
        sheet.add_row(name.upper(), cells)

    for name in ("d-orb", "d-o", "dot-9", "dot-13", "glyph"):
        cand = os.path.join(CONCEPTS, "d", "candidates", name)
        cells = [Image.open(os.path.join(cand, "icon-512.png")).convert("RGB")]
        for suffix in ("icon-48", "masked-circle-48", "masked-squircle-48"):
            im = Image.open(os.path.join(cand, suffix + ".png")).convert("RGB")
            cells.append(im.resize((192, 192), Image.NEAREST))
        label = name.upper()
        if name == chosen:
            label += " *"
            for filename, ground in (("lockup-dark.svg", GROUND), ("lockup-light.svg", WHITE)):
                lock = render_png(os.path.join(CONCEPTS, "d", filename), height=90)
                cells.append(ground_block(lock, ground))
        sheet.add_row(label, cells)

    path = os.path.join(ROOT, "contact-sheet.png")
    return sheet.render(path, max_width=2600)


def wordmark_sheet():
    """Wordmark alone, then each lockup at the README and badge sizes."""
    sheet = Sheet(label_w=96, margin=24, gap=16, label_size=56)
    word_row = []
    for filename, ground in (("omdroid-wordmark-dark.svg", GROUND),
                             ("omdroid-wordmark-light.svg", WHITE)):
        img = render_png(os.path.join(ROOT, filename), width=900)
        word_row.append(ground_block(img, ground))
    sheet.add_row("WORD", word_row)

    for name in ("a", "b", "c"):
        out = os.path.join(CONCEPTS, name)
        row = []
        for width in (440, 200):
            for filename, ground in (("lockup-dark.svg", GROUND), ("lockup-light.svg", WHITE)):
                img = render_png(os.path.join(out, filename), width=width)
                row.append(ground_block(img, ground, pad=10))
        sheet.add_row(name.upper(), row)
    path = os.path.join(ROOT, "contact-sheet-wordmark.png")
    return sheet.render(path)


if __name__ == "__main__":
    sys.exit(main())
