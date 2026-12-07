# r20 · the agent loading screen: matrix rain around an ASCII OMDROID

Phil:

> "can you have the loading screen for the agent matrix rain with ASCII OMDROID logo in the middle of the
> screen. It should be flexible enough that it stays readable as OMDROID across screen sizes."

This is the native panel's loading state — what the panel shows from `START` until the chat is ready
(the same window in which the status word reads `STARTING`).

## The screen

- **Centre: the word `OMDROID` drawn as ASCII**, not as a font. Define it once as a bitmap (a 5×7 or 6×8
  cell grid per letter, or one 42×7 strip) and render it as glyph cells so it is the same letterform at
  every size.
- **Behind it: matrix rain** — columns of falling characters at low contrast, in the app's own palette:
  ink on paper with vermilion for the leading glyphs and the brightest fading trails. This app is paper,
  not a green-on-black terminal; a neon-green rain would look pasted in. Keep the paper ground, let the
  rain be a texture the logo sits on.
- **Beneath: the status**, in the panel's existing mono: the single status word and the progress the
  panel already reports while starting. The splash is a loading screen, not a replacement for feedback.

## Flexibility — the hard requirement

`OMDROID` must read as `OMDROID` at every size the panel runs at: 360, 384 and 411 dp portrait, and the
unfolded 890×613 window. Rule: the logo is sized from the available width (target ~72–80 % of it),
then clamped so that the **cell height stays ≥ ~7 dp** and the whole word fits in ≤ ~55 % of the height.
When those two constraints collide, the **rain loses columns and glyph variety first** — never the
logo's legibility, never its aspect. Letter spacing must scale with the cell so the word does not fuse
into a blob on a narrow window or drift apart on a wide one.

Add a pure function that maps (available width, available height, font metrics) to the cell size and
the logo origin, and unit-test it at all four panel sizes plus a degenerate one (e.g. 320×480). The test
asserts the aspect is unchanged, the logo is centred, the cell height floor holds where it can, and the
word's bounding box fits inside the area.

## Motion

- Choreographer-driven, capped at 20 fps; no allocations inside the draw loop beyond reused buffers.
- Stops dead when the view leaves the window or the activity pauses, and the frame rate must not keep
  the screen awake.
- Honour `Settings.Global.ANIMATOR_DURATION_SCALE == 0` (animations off) by drawing **one static frame**
  — same logo, rain frozen.
- No new dependencies, no WebView, no GIF/Lottie asset.

## Integration

- Shown from the moment the session start is accepted until the chat is ready; gone the instant the chat
  paints, without a flash of the model list under it.
- It must not block the panel's own controls beyond what `STARTING` already does, must be
  `importantForAccessibility` with a content description of "Loading", and must not appear in the
  layout's focus order.
- If starting fails, the splash goes away and the existing error card is the last thing on screen.

## Gates

`./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug` green, new unit tests for the layout
function, no weakened tests. Push the branch, open the PR into `r20/integration`. Report
`docs/omarchy/r20-loading-splash.md` with the four-size table of measured cell sizes and logo boxes, the
fps cap, and what you could not verify without a device render.
