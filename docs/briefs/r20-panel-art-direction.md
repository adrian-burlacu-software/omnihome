# r20 · native panel into the gallery system

The chat WebView is now a Swiss-editorial page: paper `#f2efe9`, ink `#12100e`, hairlines instead of
boxes, JetBrains Mono, 10-11 px tracked caps labels, one vermilion accent `#e23d1b`, and (in the build
being made alongside this) paper as the default theme. The reference frames are
`docs/omarchy/mockups/r20-art/a-gallery/{empty,chat}.png`.

The native Android panel that hosts that WebView is still the old brand chrome, and it is the single
worst visual break in the app: an indigo→magenta gradient hero header, a segmented strip of gradient
"cards", and an icon-cluttered chat title row. Phil's words: "maybe it's mainly the pink / blue header
section that's throwing me off". Restyle the native shell into the same system.

## What to change

1. **Delete the brand gradient.** `res/drawable/bg_tensorfold_gradient.xml` is used by the hero header
   and at least one card. Replace every use with a flat surface plus a single hairline. No gradient
   survives anywhere in the panel or its dialogs.
2. **Header as an editorial masthead.** `OMDROID` wordmark left in 10-11 sp tracked caps
   (`letterSpacing` ≈ 0.12 em), a live clock right in the same size, one hairline beneath. The status
   becomes a small line under it: `● SESSION RUNNING · ENGINE WARM` in tracked caps, the dot in
   vermilion, the rest in ink-2. Drop the large bold gradient title; when the session is stopped the
   primary action is already a button — let it speak instead of a headline.
3. **The segmented strip of cards** (My / Agents / AutoRun-…): make it a hairline-separated row of
   small-caps labels, the active one marked by a vermilion dot or a 2 dp underline. No filled pills, no
   gradient tiles, no card shadows.
4. **Chat title row.** Title in mono 13-14 sp (medium), one small overflow control. The sliders and
   download icons currently sitting on that row move into the overflow sheet; nothing may become
   unreachable.
5. **Palette.** Replace `TensorFoldPalette` values with: paper `#f2efe9`, surface `#f7f4ee`, ink
   `#12100e`, ink-2 `#5a564e`, hairline = ink at 14 %, accent `#e23d1b` (light) and night `#0c0c0d`,
   `#141416`, bone `#ede7dc`, `#a8a29a`, accent `#ff5a36`. **Paper is the default**, independent of
   system dark mode, because the web chat defaults to paper; keep the night palette wired behind the
   same preference path if one already exists, otherwise leave it as a named constant with a TODO.
   Quote measured contrast pairs in the report (body ≥4.5:1).
6. **Type.** Add JetBrains Mono Regular + Bold as `res/font` resources (OFL, from the same release the
   web app vendors — fetch the TTF from the JetBrains Mono release zip, copy `OFL.txt` into the repo)
   and use it for labels, status and the chat title. Body/markdown stays as it is inside the WebView.
7. **Do not change behaviour.** Start/stop, model download/delete, dialogs, the voice strip, the
   WebView settings and every id the code queries stay. Touch targets ≥48 dp.

## Gates

```
./gradlew :app:assembleTensorfoldDebug :app:test :app:lintDebug
```

All must pass (the unit suite is ~1300 tests; do not weaken any). Do not install on the phone and do
not touch the WebView sources or `rootfs/` — another agent owns those in another worktree.

## Deliverable

- Commits on `feat/panel-art-direction`, PR into `r20/integration`.
- Report `docs/omarchy/r20-panel-art-direction.md`: the palette with measured contrast pairs, the layout
  and drawable changes, the font and its licence, the gate output, and what is NOT verified (you cannot
  run the app: the device render is the parent's job).
- Reply with: the files touched, the gate results, and anything you had to leave half-done.
