# r20 · a launcher icon in the product's own language

Phil: "Let's redesign the app icon to match the Android branding better."

The launcher icon is still concept A from `docs/brand/build_brand.py` — a robot head in a broken frame
on a Tokyo Night ground (`#1a1b26` / `#7aa2f7`). The product no longer looks like that: since r20 the
whole surface is Swiss editorial — paper, ink, one vermilion accent, halftone, mono. The icon should be
recognisably the same product as the chat page, and it must be a **conformant Android adaptive icon**:
correct safe zone, a real monochrome layer for themed icons, and legible at 48 dp.

## The concept — build it as concept `d`

- **Ground**: flat paper `#F2EFE9` (the panel's `paper`).
- **Mark**: the halftone sphere from the chat's `FIG. A` plate, as a coarse cell bitmap — a disc of
  square cells in ink `#141413` on the paper ground, with three or four cells on the leading edge in
  vermilion `#D2451E` as the single accent. The cells are the product's own atom: it is the same mark
  at 13×13 as the sphere is at 34×50.
- **Monochrome layer**: the same disc as a single-colour silhouette (no accent, no ground) — themed
  icons tint it themselves.
- **Optional, only if it survives the checks**: two or three isolated cells falling below the disc in
  `ink-2 #5A554D`, a nod to the splash rain. Drop them without ceremony if they read as noise at 48 dp.

Draw **two discs in the contact sheet** — a 13×13 and a coarser 9×9 — each rendered at 48 px and 512 px,
so the reviewer can choose on sight; set `CHOSEN = "d"` to whichever the checks and the sheet support,
and say which and why.

## Hard constraints (print each as a PASS line)

1. Every `#` cell of the mark lies inside the adaptive safe zone: the 66-unit centred circle (21..87 of
   108) — assert the four extremes, and that nothing touches the frame.
2. Integer geometry only: cell size in whole units, offset in whole units, one rectilinear path per
   colour.
3. Minimum stroke: the shortest horizontal and vertical run of lit cells is ≥ 2 cells (state the value).
4. Palette discipline: only the four colours above, taken from the generator's palette block (extend
   it; do not hard-code hexes at call sites). Print the computed contrast of ink-on-paper,
   vermilion-on-paper and ink-2-on-paper; vermilion must clear 4.5:1 on paper or move to the darker
   accent cut.
5. Raster check: render the tile and sample the centre pixel of every cell against the bitmap —
   0 mismatches.
6. The 48 px render must stay legible: state the on-screen cell size at 48 dp (in px) and confirm it is
   ≥ 3 px, or drop to the coarser disc.
7. Determinism: run the generator twice, hash the whole output set; identical digests, no timestamps.

## Deliverables

- `docs/brand/build_brand.py` extended (concepts a–c untouched and still generated), the new concept
  under `docs/brand/concepts/d/`, refreshed `omdroid-icon.svg`, lockups and contact sheet, and
  `docs/brand/REPORT.md` appended with the new section and the check lines.
- The Android resources the app actually loads, staged by the generator into `app/src/main/res/`:
  `drawable/ic_launcher_background.xml`, `drawable/ic_launcher_foreground.xml`,
  `drawable/ic_launcher_monochrome.xml`, the same triple for the `tensorfold` flavour
  (`ic_tensorfold_*`), and the two `mipmap-anydpi-v26/ic_launcher*.xml` files if their contents change.
  `minSdk` is 31, so `anydpi-v26` is the only density set needed — do not add PNG mipmaps.
- A 512×512 `docs/brand/omdroid-icon-512.png` for the store listing.

## Gates

`./gradlew :app:lintDebug :app:assembleTensorfoldDebug :app:assembleOmdroidDebug` green (the icon is
resource-only, but a bad vector fails the build), plus the generator's checks above. Push the branch and
open the PR into `r20/integration`.

Unverifiable without a device: how the mask crops it on a real launcher, and the themed (monochrome)
tint. Say so in the report rather than claiming them.
