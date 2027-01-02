#!/usr/bin/env python3
"""Omdroid unified brand generator (Brand v2).

Generates the cohesive 4-app Omdroid icon suite (Omdroid, Desktop, Games, Agent),
the bold slab OMDROID wordmark, dark/light README lockups, suite banner SVGs,
PNG renders, contact sheets, and every staged Android adaptive-icon resource.

Every shape is defined as an explicit ASCII bitmap (rows of '#' and '.') on an
integer grid and merged into rectilinear SVG/VectorDrawable paths (M/H/V/Z only,
integer coordinates, zero gradients, zero curves). Running twice produces
byte-identical outputs.

Usage: python3 docs/brand/build_brand.py
"""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(ROOT, "..", ".."))
SUITE_DIR = os.path.join(ROOT, "suite")
APP_MAIN_RES = os.path.join(REPO, "app", "src", "main", "res")
APP_OMDROID_RES = os.path.join(REPO, "app", "src", "omdroid", "res")
APP_PREVIEW_RES = os.path.join(REPO, "app", "src", "homePreview", "res")
APP_TF_RES = os.path.join(REPO, "app", "src", "tensorfold", "res")
GAMES_RES = os.path.join(REPO, "games", "src", "main", "res")

RSVG = shutil.which("rsvg-convert") or "/usr/bin/rsvg-convert"
MAGICK = shutil.which("magick") or shutil.which("convert")

# ---------------------------------------------------------------------------
# Unified Tokyo Night Obsidian palette
# ---------------------------------------------------------------------------
GROUND = "#1a1b26"          # Primary flat obsidian ground across all 4 apps
GROUND_PREVIEW = "#24283b"  # Flat Tokyo Night Storm ground for -PhomePreview=true
WHITE = "#ffffff"
DARK_WORD = "#c0caf5"       # Wordmark ink on dark pages
LIGHT_WORD = "#1a1b26"      # Wordmark ink on light pages
DARK_SUB = "#a9b1d6"
LIGHT_SUB = "#414868"

PILLARS = {
    "omdroid": {
        "label": "OMDROID",
        "accent_dark": "#3ddc84",   # Android Emerald (10.6:1 on #1a1b26)
        "accent_light": "#117a43",  # Deep Emerald (5.3:1 on #ffffff)
        "ground": GROUND,
    },
    "desktop": {
        "label": "DESKTOP",
        "accent_dark": "#7aa2f7",   # Tokyo Sapphire (7.2:1 on #1a1b26)
        "accent_light": "#2d5cc7",  # Deep Sapphire (6.1:1 on #ffffff)
        "ground": GROUND,
    },
    "games": {
        "label": "GAMES",
        "accent_dark": "#ff9e64",   # Tokyo Amber (9.3:1 on #1a1b26)
        "accent_light": "#b84a0b",  # Deep Amber (5.2:1 on #ffffff)
        "ground": GROUND,
    },
    "agent": {
        "label": "AGENT",
        "accent_dark": "#bb9af7",   # Tokyo Violet (7.8:1 on #1a1b26)
        "accent_light": "#6d44b8",  # Deep Violet (6.8:1 on #ffffff)
        "ground": GROUND,
    },
}

ALLOWED_COLORS = {
    GROUND,
    GROUND_PREVIEW,
    WHITE,
    DARK_WORD,
    LIGHT_WORD,
    DARK_SUB,
    LIGHT_SUB,
    "#0d1117",
    "#f2f3f5",
    *(p["accent_dark"] for p in PILLARS.values()),
    *(p["accent_light"] for p in PILLARS.values()),
}

# ---------------------------------------------------------------------------
# Bold slab wordmark: cap height 10 cells, stroke 3 (ratio 0.30)
# ---------------------------------------------------------------------------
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

# ---------------------------------------------------------------------------
# Shared 32x32 chamfered square frame with bottom-right portal break
# ---------------------------------------------------------------------------
FRAME = [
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

# 1. Omdroid: Android droid dome with twin stepped antennas and crisp eyes
GLYPH_OMDROID = [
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

# 2. Desktop: Omarchy 3-pane tiling layout (master left + two stacked right, 2-cell gutters)
GLYPH_DESKTOP = [
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########................",
    ".......#########................",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    ".......#########..#######.......",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
]

# 3. Games: rectilinear wide gamepad with D-pad cross cutout & twin symmetrical 2x2 action pips
GLYPH_GAMES = [
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "........################........",
    ".......##################.......",
    "......####################......",
    "......####..########..####......",
    "......####..########..####......",
    "......##......############......",
    "......##......###..#######......",
    "......####..#####..#######......",
    "......####..##############......",
    "......####################......",
    "......#######......#######......",
    "......######........######......",
    ".......####..........####.......",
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
]

# 4. Agent: bold 4-point rectilinear neural spark with crisp inner core cutout
GLYPH_AGENT = [
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "..............####..............",
    "..............####..............",
    "..............####..............",
    ".............######.............",
    ".............######.............",
    "............########............",
    "...........##########...........",
    ".........##############.........",
    "......#########..#########......",
    "......########....########......",
    "......########....########......",
    "......#########..#########......",
    ".........##############.........",
    "...........##########...........",
    "............########............",
    ".............######.............",
    ".............######.............",
    "..............####..............",
    "..............####..............",
    "..............####..............",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
    "................................",
]

GLYPHS = {
    "omdroid": GLYPH_OMDROID,
    "desktop": GLYPH_DESKTOP,
    "games": GLYPH_GAMES,
    "agent": GLYPH_AGENT,
}

MARK = 32
PAD = 8
TILE = MARK + 2 * PAD  # 48 cells
ICON_CELL = 16         # 32 * 16 = 512 px mark
TILE_CELL = 12         # 48 * 12 = 576 px tile viewBox
WORD_CELL = 32         # 10 * 32 = 320 px wordmark cap height (62.5% of 512 px icon)


# ---------------------------------------------------------------------------
# Geometry & colour helpers
# ---------------------------------------------------------------------------
def to_cells(rows: list[str], width: int, height: int, name: str) -> set[tuple[int, int]]:
    assert len(rows) == height, f"{name}: {len(rows)} rows, want {height}"
    out: set[tuple[int, int]] = set()
    for y, row in enumerate(rows):
        assert len(row) == width, f"{name} row {y}: {len(row)} cols, want {width}"
        assert set(row) <= {"#", "."}, f"{name} row {y}: bad chars"
        for x, ch in enumerate(row):
            if ch == "#":
                out.add((x, y))
    return out


def merge_rects(cells: set[tuple[int, int]]) -> list[tuple[int, int, int, int]]:
    """Merge unit cells into maximal axis-aligned integer rectangles."""
    if not cells:
        return []
    rows_by_y: dict[int, list[int]] = {}
    for x, y in cells:
        rows_by_y.setdefault(y, []).append(x)
    active: dict[tuple[int, int], tuple[int, int, int, int]] = {}
    rects: list[tuple[int, int, int, int]] = []
    for y in range(min(rows_by_y), max(rows_by_y) + 2):
        xs = sorted(rows_by_y.get(y, []))
        runs: list[tuple[int, int]] = []
        for x in xs:
            if runs and x == runs[-1][1]:
                runs[-1] = (runs[-1][0], x + 1)
            else:
                runs.append((x, x + 1))
        run_set = set(runs)
        for key in list(active):
            if key not in run_set:
                rects.append(active.pop(key))
        for key in runs:
            if key in active:
                rx, ry, rw, rh = active[key]
                active[key] = (rx, ry, rw, rh + 1)
            else:
                active[key] = (key[0], y, key[1] - key[0], 1)
    rects.extend(active.values())
    rects.sort(key=lambda r: (r[1], r[0], r[2], r[3]))
    return rects


def path_data(cells: set[tuple[int, int]], scale: int = 1, ox: int = 0, oy: int = 0) -> str:
    parts = []
    for x, y, w, h in merge_rects(cells):
        x0 = ox + x * scale
        y0 = oy + y * scale
        x1 = x0 + w * scale
        y1 = y0 + h * scale
        parts.append(f"M {x0} {y0} H {x1} V {y1} H {x0} Z")
    return " ".join(parts)


def min_run(cells: set[tuple[int, int]], axis: int) -> int:
    groups: dict[int, list[int]] = {}
    for x, y in cells:
        k, v = (y, x) if axis == 0 else (x, y)
        groups.setdefault(k, []).append(v)
    shortest = 10**9
    for vals in groups.values():
        vals.sort()
        run = 1
        for a, b in zip(vals, vals[1:]):
            if b == a + 1:
                run += 1
            else:
                shortest = min(shortest, run)
                run = 1
        shortest = min(shortest, run)
    return shortest


def bbox(cells: set[tuple[int, int]]) -> tuple[int, int, int, int]:
    xs = [x for x, _ in cells]
    ys = [y for _, y in cells]
    return min(xs), min(ys), max(xs), max(ys)


def rel_lum(hex_color: str) -> float:
    rgb = [int(hex_color[i : i + 2], 16) / 255.0 for i in (1, 3, 5)]
    lin = [c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4 for c in rgb]
    return 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]


def contrast(c1: str, c2: str) -> float:
    l1, l2 = sorted((rel_lum(c1), rel_lum(c2)), reverse=True)
    return (l1 + 0.05) / (l2 + 0.05)


def check_paths(xml_text: str, label: str) -> tuple[bool, str]:
    cmds = re.findall(r"[A-Za-z]", " ".join(re.findall(r'(?:pathData| d)="([^"]+)"', xml_text)))
    bad = sorted(set(cmds) - {"M", "H", "V", "Z"})
    if bad:
        return False, f"{label}: unexpected path commands {bad}"
    nums = re.findall(r'(?:pathData| d)="([^"]+)"', xml_text)
    for d in nums:
        if "." in d:
            return False, f"{label}: non-integer coordinate in pathData"
    return True, "ok"


def half_blocks(cells: set[tuple[int, int]], width: int, height: int) -> list[str]:
    lines = []
    for y in range(0, height, 2):
        row = []
        for x in range(width):
            top = (x, y) in cells
            bot = (x, y + 1) in cells if y + 1 < height else False
            row.append("█" if top and bot else "▀" if top else "▄" if bot else " ")
        lines.append("".join(row))
    return lines


def wordmark_cells() -> tuple[set[tuple[int, int]], int, int]:
    cells: set[tuple[int, int]] = set()
    x = 0
    for idx, ch in enumerate(WORD):
        rows = LETTERS[ch]
        w = len(rows[0])
        glyph = to_cells(rows, w, CAP_CELLS, f"letter-{ch}")
        for gx, gy in glyph:
            cells.add((x + gx, gy))
        x += w + (LETTER_GAP if idx + 1 < len(WORD) else 0)
    return cells, x, CAP_CELLS


def write_file(path: str, text: str) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


def svg_doc(
    width: int,
    height: int,
    layers: list[tuple[str, set[tuple[int, int]], int, int, int]],
    *,
    bg: str | None = None,
    comment: str = "",
) -> str:
    lines = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}">'
    ]
    if comment:
        lines.append(f"  <!-- {comment} -->")
    if bg:
        lines.append(f'  <rect width="{width}" height="{height}" fill="{bg}"/>')
    for fill, cells, scale, ox, oy in layers:
        d = path_data(cells, scale=scale, ox=ox, oy=oy)
        lines.append(f'  <path fill="{fill}" d="{d}"/>')
    lines.append("</svg>\n")
    return "\n".join(lines)


def vector_drawable(fill: str, cells: set[tuple[int, int]], comment: str, bg: str | None = None) -> str:
    # 32x32 mark scaled by 2 = 64x64 centred inside 108x108 (offset 22 -> [22..86], inside 21..87 safe box)
    d = path_data(cells, scale=2, ox=22, oy=22)
    lines = [
        f"<!-- {comment} -->",
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    android:width="108dp" android:height="108dp"',
        '    android:viewportWidth="108" android:viewportHeight="108">',
    ]
    if bg is not None:
        lines.append(f'    <path android:fillColor="{bg}" android:pathData="M 0 0 H 108 V 108 H 0 Z"/>')
    lines.append(f'    <path android:fillColor="{fill}" android:pathData="{d}"/>')
    lines.append("</vector>\n")
    return "\n".join(lines)


def solid_shape(color: str, comment: str) -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {comment} -->\n"
        '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:shape="rectangle">\n'
        f'    <solid android:color="{color}" />\n'
        "</shape>\n"
    )


def adaptive_icon(bg: str, fg: str, mono: str, comment: str) -> str:
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {comment} -->\n"
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        f'    <background android:drawable="{bg}" />\n'
        f'    <foreground android:drawable="{fg}" />\n'
        f'    <monochrome android:drawable="{mono}" />\n'
        "</adaptive-icon>\n"
    )


def render_svg_png(svg_path: str, png_path: str, *, width: int | None = None, height: int | None = None) -> None:
    cmd = [RSVG]
    if width is not None:
        cmd += ["-w", str(width)]
    if height is not None:
        cmd += ["-h", str(height)]
    cmd += ["-o", png_path, svg_path]
    subprocess.run(cmd, check=True)


def build_suite_banner(
    icons: dict[str, set[tuple[int, int]]],
    *,
    dark: bool,
) -> str:
    """Horizontal 4-pillar brand showcase strip (OMDROID · DESKTOP · GAMES · AGENT)."""
    tile_size = 144
    tile_cell = 3   # 48 * 3 = 144
    gap = 40
    pad_x = 32
    pad_y = 24
    label_h = 34
    order = ("omdroid", "desktop", "games", "agent")
    width = pad_x * 2 + len(order) * tile_size + (len(order) - 1) * gap
    height = pad_y * 2 + tile_size + label_h
    text_color = DARK_WORD if dark else LIGHT_WORD

    lines = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}">',
        f'  <!-- Omdroid unified 4-app suite strip ({"dark" if dark else "light"}) -->',
    ]
    for idx, key in enumerate(order):
        meta = PILLARS[key]
        x0 = pad_x + idx * (tile_size + gap)
        y0 = pad_y
        # Rounded tile frame on dark obsidian ground for consistent silhouette on both themes
        lines.append(
            f'  <rect x="{x0}" y="{y0}" width="{tile_size}" height="{tile_size}" rx="28" fill="{GROUND}"/>'
        )
        d = path_data(icons[key], scale=tile_cell, ox=x0 + PAD * tile_cell, oy=y0 + PAD * tile_cell)
        lines.append(f'  <path fill="{meta["accent_dark"]}" d="{d}"/>')
        cx = x0 + tile_size // 2
        ty = y0 + tile_size + 26
        lines.append(
            f'  <text x="{cx}" y="{ty}" text-anchor="middle" fill="{text_color}" '
            f'font-family="JetBrains Mono, ui-monospace, SFMono-Regular, Menlo, monospace" '
            f'font-size="16" font-weight="700" letter-spacing="2">{meta["label"]}</text>'
        )
    lines.append("</svg>\n")
    return "\n".join(lines)


def build_contact_sheets(order: tuple[str, ...]) -> None:
    """Assemble contact-sheet.png and contact-sheet-wordmark.png using ImageMagick + rsvg-convert."""
    if not MAGICK:
        print("WARN: magick not installed; skipping contact sheets")
        return

    with tempfile.TemporaryDirectory() as tmp:
        rows = []
        for key in order:
            meta = PILLARS[key]
            pdir = os.path.join(SUITE_DIR, key)
            tile512 = os.path.join(pdir, "icon-512.png")
            tile48 = os.path.join(pdir, "icon-48.png")
            small192 = os.path.join(tmp, f"{key}-small.png")
            circle192 = os.path.join(tmp, f"{key}-circle.png")
            lock_dark = os.path.join(tmp, f"{key}-lock-dark.png")
            lock_light = os.path.join(tmp, f"{key}-lock-light.png")

            # 48px enlarged 4x nearest-neighbour
            subprocess.run([MAGICK, tile48, "-filter", "point", "-resize", "192x192", small192], check=True)
            # 192px circular launcher mask crop
            subprocess.run([
                MAGICK, tile512, "-resize", "192x192",
                "(", "+clone", "-threshold", "100%", "-fill", "white", "-draw", "circle 96,96 96,1", ")",
                "-alpha", "off", "-compose", "CopyOpacity", "-composite",
                "-background", "#f2f3f5", "-alpha", "remove", "-alpha", "off",
                circle192,
            ], check=True)

            render_svg_png(os.path.join(pdir, "lockup-dark.svg"), lock_dark, height=96)
            render_svg_png(os.path.join(pdir, "lockup-light.svg"), lock_light, height=96)

            lock_dark_pad = os.path.join(tmp, f"{key}-lock-dark-pad.png")
            lock_light_pad = os.path.join(tmp, f"{key}-lock-light-pad.png")
            subprocess.run([MAGICK, lock_dark, "-background", GROUND, "-alpha", "remove", "-bordercolor", GROUND, "-border", "16x16", lock_dark_pad], check=True)
            subprocess.run([MAGICK, lock_light, "-background", WHITE, "-alpha", "remove", "-bordercolor", WHITE, "-border", "16x16", lock_light_pad], check=True)

            # Label column (220px wide, zero overlap)
            label_img = os.path.join(tmp, f"{key}-label.png")
            subprocess.run([
                MAGICK, "-size", "220x256", "xc:#f2f3f5",
                "-fill", "#1a1b26", "-gravity", "West", "-pointsize", "28",
                "-annotate", "+18+0", meta["label"],
                label_img,
            ], check=True)

            big256 = os.path.join(tmp, f"{key}-256.png")
            subprocess.run([MAGICK, tile512, "-resize", "256x256", big256], check=True)

            row_img = os.path.join(tmp, f"{key}-row.png")
            subprocess.run([
                MAGICK,
                label_img, big256, small192, circle192, lock_dark_pad, lock_light_pad,
                "-background", "#f2f3f5", "-gravity", "East", "-splice", "16x0",
                "-gravity", "Center", "+append",
                "-bordercolor", "#f2f3f5", "-border", "12x12",
                row_img,
            ], check=True)
            rows.append(row_img)

        sheet_path = os.path.join(ROOT, "contact-sheet.png")
        subprocess.run([
            MAGICK, *rows, "-background", "#f2f3f5", "-gravity", "West", "-append",
            "-strip", "+set", "date:create", "+set", "date:modify",
            "PNG:" + sheet_path,
        ], check=True)

        # Wordmark + README/badge size sheet (with wide non-overlapping label column!)
        w_rows = []
        wd_png = os.path.join(tmp, "word-dark.png")
        wl_png = os.path.join(tmp, "word-light.png")
        render_svg_png(os.path.join(ROOT, "omdroid-wordmark-dark.svg"), wd_png, width=720)
        render_svg_png(os.path.join(ROOT, "omdroid-wordmark-light.svg"), wl_png, width=720)
        wd_pad = os.path.join(tmp, "word-dark-pad.png")
        wl_pad = os.path.join(tmp, "word-light-pad.png")
        subprocess.run([MAGICK, wd_png, "-background", GROUND, "-alpha", "remove", "-bordercolor", GROUND, "-border", "20x20", wd_pad], check=True)
        subprocess.run([MAGICK, wl_png, "-background", WHITE, "-alpha", "remove", "-bordercolor", WHITE, "-border", "20x20", wl_pad], check=True)
        wlabel = os.path.join(tmp, "word-label.png")
        subprocess.run([
            MAGICK, "-size", "220x140", "xc:#f2f3f5",
            "-fill", "#1a1b26", "-gravity", "West", "-pointsize", "28",
            "-annotate", "+18+0", "WORDMARK",
            wlabel,
        ], check=True)
        wrow = os.path.join(tmp, "word-row.png")
        subprocess.run([
            MAGICK, wlabel, wd_pad, wl_pad,
            "-background", "#f2f3f5", "-gravity", "East", "-splice", "16x0",
            "-gravity", "Center", "+append",
            "-bordercolor", "#f2f3f5", "-border", "12x12", wrow,
        ], check=True)
        w_rows.append(wrow)

        for key in order:
            pdir = os.path.join(SUITE_DIR, key)
            parts = []
            lbl = os.path.join(tmp, f"wm-{key}-lbl.png")
            subprocess.run([
                MAGICK, "-size", "220x130", "xc:#f2f3f5",
                "-fill", "#1a1b26", "-gravity", "West", "-pointsize", "26",
                "-annotate", "+18+0", PILLARS[key]["label"],
                lbl,
            ], check=True)
            parts.append(lbl)
            for width in (440, 220):
                for fname, bg in (("lockup-dark.svg", GROUND), ("lockup-light.svg", WHITE)):
                    raw = os.path.join(tmp, f"wm-{key}-{width}-{fname}.png")
                    pad = os.path.join(tmp, f"wm-{key}-{width}-{fname}-pad.png")
                    render_svg_png(os.path.join(pdir, fname), raw, width=width)
                    subprocess.run([MAGICK, raw, "-background", bg, "-alpha", "remove", "-bordercolor", bg, "-border", "12x12", pad], check=True)
                    parts.append(pad)
            r = os.path.join(tmp, f"wm-{key}-row.png")
            subprocess.run([
                MAGICK, *parts,
                "-background", "#f2f3f5", "-gravity", "East", "-splice", "14x0",
                "-gravity", "Center", "+append",
                "-bordercolor", "#f2f3f5", "-border", "10x10", r,
            ], check=True)
            w_rows.append(r)

        wsheet_path = os.path.join(ROOT, "contact-sheet-wordmark.png")
        subprocess.run([
            MAGICK, *w_rows, "-background", "#f2f3f5", "-gravity", "West", "-append",
            "-strip", "+set", "date:create", "+set", "date:modify",
            "PNG:" + wsheet_path,
        ], check=True)


def strip_png_timestamps(path: str) -> None:
    if not MAGICK:
        return
    subprocess.run(
        [MAGICK, path, "-strip", "+set", "date:create", "+set", "date:modify", "PNG:" + path],
        check=True,
    )


def main() -> int:
    frame = to_cells(FRAME, MARK, MARK, "frame")
    word, word_w, word_h = wordmark_cells()
    order = ("omdroid", "desktop", "games", "agent")
    icons: dict[str, set[tuple[int, int]]] = {}
    failed: list[str] = []

    # Wordmark metrics
    stroke_ratio = STROKE_CELLS / float(CAP_CELLS)
    ink_pct = 100.0 * len(word) / float(word_w * word_h)
    ok_w = 0.28 <= stroke_ratio <= 0.40 and ink_pct >= 45.0
    print(f"WORDMARK {'PASS' if ok_w else 'FAIL'} {word_w}x{word_h} cells, stroke ratio {stroke_ratio:.2f}, ink {ink_pct:.1f}%")
    if not ok_w:
        failed.append("wordmark")

    # Standalone wordmarks + ASCII logo
    lines = half_blocks(word, word_w, word_h)
    ok_txt = len({len(r) for r in lines}) == 1 and word_w <= 80 and len(lines) <= 12
    write_file(os.path.join(ROOT, "omdroid-logo.txt"), "\n".join(lines) + "\n")
    print(f"LOGO-TXT {'PASS' if ok_txt else 'FAIL'} {word_w} cols x {len(lines)} lines")
    if not ok_txt:
        failed.append("logo-txt")

    write_file(
        os.path.join(ROOT, "omdroid-wordmark-dark.svg"),
        svg_doc(word_w * WORD_CELL, word_h * WORD_CELL, [(DARK_WORD, word, WORD_CELL, 0, 0)], comment="Omdroid wordmark, dark pages"),
    )
    write_file(
        os.path.join(ROOT, "omdroid-wordmark-light.svg"),
        svg_doc(word_w * WORD_CELL, word_h * WORD_CELL, [(LIGHT_WORD, word, WORD_CELL, 0, 0)], comment="Omdroid wordmark, light pages"),
    )

    # Lockup dimensions (512 px square mark + 2-stroke gap + wordmark vertically centred)
    mark_px = MARK * ICON_CELL  # 512
    word_px_w = word_w * WORD_CELL
    word_px_h = word_h * WORD_CELL
    gap_px = 2 * STROKE_CELLS * WORD_CELL
    lock_w = mark_px + gap_px + word_px_w
    lock_h = mark_px
    word_oy = (lock_h - word_px_h) // 2

    # Generate all 4 unified suite icons & lockups
    for key in order:
        meta = PILLARS[key]
        glyph = to_cells(GLYPHS[key], MARK, MARK, f"glyph-{key}")
        # Verify inner glyph never touches the 3-cell frame (min 2-cell moat on all sides)
        gx0, gy0, gx1, gy1 = bbox(glyph)
        touching = sum(
            1
            for x, y in glyph
            for dx in (-1, 0, 1)
            for dy in (-1, 0, 1)
            if (x + dx, y + dy) in frame
        )
        ok_clear = touching == 0 and gx0 >= 5 and gy0 >= 5 and gx1 <= 26 and gy1 <= 26
        print(f"CLEAR {key.upper():7s} {'PASS' if ok_clear else 'FAIL'} bbox=({gx0},{gy0})..({gx1},{gy1}) touching={touching}")
        if not ok_clear:
            failed.append(f"clear-{key}")

        cells = frame | glyph
        icons[key] = cells

        c_dark = contrast(meta["accent_dark"], meta["ground"])
        c_light = contrast(meta["accent_light"], WHITE)
        c_word_dark = contrast(DARK_WORD, meta["ground"])
        c_word_light = contrast(LIGHT_WORD, WHITE)
        ok_c = min(c_dark, c_light, c_word_dark, c_word_light) >= 4.5
        print(
            f"WCAG  {key.upper():7s} {'PASS' if ok_c else 'FAIL'} "
            f"dark={c_dark:.2f} light={c_light:.2f} wordD={c_word_dark:.2f} wordL={c_word_light:.2f}"
        )
        if not ok_c:
            failed.append(f"wcag-{key}")

        out = os.path.join(SUITE_DIR, key)
        os.makedirs(os.path.join(out, "android"), exist_ok=True)

        icon_svg = svg_doc(mark_px, mark_px, [(meta["accent_dark"], cells, ICON_CELL, 0, 0)], comment=f"Omdroid {meta['label']} mark")
        tile_svg = svg_doc(
            TILE * TILE_CELL,
            TILE * TILE_CELL,
            [(meta["accent_dark"], cells, TILE_CELL, PAD * TILE_CELL, PAD * TILE_CELL)],
            bg=meta["ground"],
            comment=f"Omdroid {meta['label']} icon tile",
        )
        lock_dark_svg = svg_doc(
            lock_w,
            lock_h,
            [
                (meta["accent_dark"], cells, ICON_CELL, 0, 0),
                (DARK_WORD, word, WORD_CELL, mark_px + gap_px, word_oy),
            ],
            comment=f"Omdroid {meta['label']} lockup, dark pages",
        )
        lock_light_svg = svg_doc(
            lock_w,
            lock_h,
            [
                (meta["accent_light"], cells, ICON_CELL, 0, 0),
                (LIGHT_WORD, word, WORD_CELL, mark_px + gap_px, word_oy),
            ],
            comment=f"Omdroid {meta['label']} lockup, light pages",
        )

        write_file(os.path.join(out, "icon.svg"), icon_svg)
        write_file(os.path.join(out, "icon-tile.svg"), tile_svg)
        write_file(os.path.join(out, "lockup-dark.svg"), lock_dark_svg)
        write_file(os.path.join(out, "lockup-light.svg"), lock_light_svg)
        write_file(os.path.join(out, "ascii.txt"), "\n".join(half_blocks(cells, MARK, MARK)) + "\n")

        # Android 108x108 adaptive icon resources
        fg_xml = vector_drawable(meta["accent_dark"], cells, f"Omdroid {meta['label']} foreground")
        mono_xml = vector_drawable("#ffffff", cells, f"Omdroid {meta['label']} monochrome")
        bg_xml = solid_shape(meta["ground"], f"Omdroid {meta['label']} background (Tokyo Night obsidian)")
        tile_xml = vector_drawable(meta["accent_dark"], cells, f"Omdroid {meta['label']} splash tile", bg=meta["ground"])

        for fname, xml_str in (
            ("foreground.xml", fg_xml),
            ("monochrome.xml", mono_xml),
            ("background.xml", bg_xml),
            ("tile.xml", tile_xml),
        ):
            p = os.path.join(out, "android", fname)
            write_file(p, xml_str)
            ET.parse(p)
            if fname != "background.xml":
                ok_p, detail = check_paths(xml_str, f"{key}/{fname}")
                if not ok_p:
                    print(f"PATH  {key.upper():7s} FAIL {detail}")
                    failed.append(f"path-{key}-{fname}")

        # Safe zone check: 22 + 2*x in [22..86] inside [21..87]
        safe = all(21 <= 22 + 2 * x < 87 and 21 <= 22 + 2 * y < 87 for x, y in cells)
        thin = min(min_run(cells, 0), min_run(cells, 1))
        ok_geom = safe and thin >= 2
        print(f"GEOM  {key.upper():7s} {'PASS' if ok_geom else 'FAIL'} min-run={thin} cells, safe-zone={safe}")
        if not ok_geom:
            failed.append(f"geom-{key}")

        # Render 512px and 48px PNGs
        p512 = os.path.join(out, "icon-512.png")
        p48 = os.path.join(out, "icon-48.png")
        render_svg_png(os.path.join(out, "icon-tile.svg"), p512, width=512, height=512)
        render_svg_png(os.path.join(out, "icon-tile.svg"), p48, width=48, height=48)
        strip_png_timestamps(p512)
        strip_png_timestamps(p48)

    # Top-level brand assets (README header, suite showcase, icon)
    omdroid_dir = os.path.join(SUITE_DIR, "omdroid")
    shutil.copyfile(os.path.join(omdroid_dir, "lockup-dark.svg"), os.path.join(ROOT, "omdroid-logo-dark.svg"))
    shutil.copyfile(os.path.join(omdroid_dir, "lockup-light.svg"), os.path.join(ROOT, "omdroid-logo-light.svg"))
    shutil.copyfile(os.path.join(omdroid_dir, "icon.svg"), os.path.join(ROOT, "omdroid-icon.svg"))
    shutil.copyfile(os.path.join(omdroid_dir, "icon-512.png"), os.path.join(ROOT, "omdroid-icon-512.png"))
    write_file(os.path.join(ROOT, "omdroid-suite-dark.svg"), build_suite_banner(icons, dark=True))
    write_file(os.path.join(ROOT, "omdroid-suite-light.svg"), build_suite_banner(icons, dark=False))

    # Stage Android app resources verbatim across all 4 apps + flavours
    # 1. Main Omdroid launcher icon
    shutil.copyfile(os.path.join(SUITE_DIR, "omdroid", "android", "background.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_launcher_background.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "omdroid", "android", "foreground.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_launcher_foreground.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "omdroid", "android", "monochrome.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_launcher_monochrome.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "omdroid", "android", "tile.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_launcher_tile.xml"))
    write_file(
        os.path.join(APP_MAIN_RES, "mipmap-anydpi-v26", "ic_launcher.xml"),
        adaptive_icon("@drawable/ic_launcher_background", "@drawable/ic_launcher_foreground", "@drawable/ic_launcher_monochrome", "Omdroid adaptive icon"),
    )

    # 1b. Preview flavour ground: flat Tokyo Night Storm (#24283b), zero gradient
    write_file(
        os.path.join(APP_PREVIEW_RES, "drawable", "ic_launcher_background.xml"),
        solid_shape(GROUND_PREVIEW, "Omdroid Home preview background (Tokyo Night Storm, flat)"),
    )

    # 2. Omarchy Desktop icon & desktop splash tile
    shutil.copyfile(os.path.join(SUITE_DIR, "desktop", "android", "background.xml"), os.path.join(APP_OMDROID_RES, "drawable", "desktop_icon_background.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "desktop", "android", "foreground.xml"), os.path.join(APP_OMDROID_RES, "drawable", "desktop_icon_foreground.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "desktop", "android", "monochrome.xml"), os.path.join(APP_OMDROID_RES, "drawable", "desktop_icon_monochrome.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "desktop", "android", "tile.xml"), os.path.join(APP_OMDROID_RES, "drawable", "ic_launcher_tile.xml"))
    write_file(
        os.path.join(APP_OMDROID_RES, "mipmap-anydpi", "ic_launcher_desktop.xml"),
        adaptive_icon("@drawable/desktop_icon_background", "@drawable/desktop_icon_foreground", "@drawable/desktop_icon_monochrome", "Omdroid Desktop adaptive icon"),
    )
    write_file(
        os.path.join(APP_OMDROID_RES, "values", "colors.xml"),
        f'<resources>\n    <color name="desktop_icon_background">{GROUND}</color>\n</resources>\n',
    )

    # 3. Omdroid Agent (main + standalone tensorfold flavour)
    shutil.copyfile(os.path.join(SUITE_DIR, "agent", "android", "background.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_tensorfold_background.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "agent", "android", "foreground.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_tensorfold_foreground.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "agent", "android", "monochrome.xml"), os.path.join(APP_MAIN_RES, "drawable", "ic_tensorfold_monochrome.xml"))
    tf_adaptive = adaptive_icon(
        "@drawable/ic_tensorfold_background",
        "@drawable/ic_tensorfold_foreground",
        "@drawable/ic_tensorfold_monochrome",
        "Omdroid Agent adaptive icon",
    )
    write_file(os.path.join(SUITE_DIR, "agent", "android", "ic_launcher_tensorfold.xml"), tf_adaptive)
    write_file(os.path.join(APP_MAIN_RES, "mipmap-anydpi-v26", "ic_launcher_tensorfold.xml"), tf_adaptive)
    for name in ("ic_launcher.xml", "ic_launcher_round.xml", "ic_launcher_tensorfold.xml"):
        write_file(os.path.join(APP_TF_RES, "mipmap-anydpi-v26", name), tf_adaptive)

    # 4. Omdroid Games companion app
    shutil.copyfile(os.path.join(SUITE_DIR, "games", "android", "background.xml"), os.path.join(GAMES_RES, "drawable", "games_background.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "games", "android", "foreground.xml"), os.path.join(GAMES_RES, "drawable", "gamepad.xml"))
    shutil.copyfile(os.path.join(SUITE_DIR, "games", "android", "monochrome.xml"), os.path.join(GAMES_RES, "drawable", "gamepad_monochrome.xml"))
    write_file(
        os.path.join(GAMES_RES, "mipmap-anydpi-v26", "games.xml"),
        adaptive_icon("@drawable/games_background", "@drawable/gamepad", "@drawable/gamepad_monochrome", "Omdroid Games adaptive icon"),
    )

    # Contact sheets
    build_contact_sheets(order)

    # Aggregate determinism digest over generated suite + staged XMLs
    h = hashlib.sha256()
    digest_files = []
    for base in (SUITE_DIR,):
        for dp, _, fns in os.walk(base):
            for fn in sorted(fns):
                digest_files.append(os.path.join(dp, fn))
    digest_files.extend([
        os.path.join(ROOT, f)
        for f in (
            "omdroid-logo-dark.svg", "omdroid-logo-light.svg",
            "omdroid-suite-dark.svg", "omdroid-suite-light.svg",
            "omdroid-wordmark-dark.svg", "omdroid-wordmark-light.svg",
            "omdroid-icon.svg", "omdroid-icon-512.png", "omdroid-logo.txt",
        )
    ])
    digest_files.sort()
    for p in digest_files:
        rel = os.path.relpath(p, REPO)
        h.update(rel.encode("utf-8"))
        h.update(b"\0")
        with open(p, "rb") as fh:
            h.update(fh.read())
        h.update(b"\0")
    print(f"DIGEST {len(digest_files)} generated files sha256={h.hexdigest()}")
    print(f"SUMMARY checks failed: {failed if failed else 'none'}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
