# r20 · the splash wordmark reads `OMDROID` with `AGENT` small beneath it

Phil:

> "The ASCII brand should be OMDROID Agent with agent in monospace and small underneath"

The loading splash currently draws only the ASCII `OMDROID`. Under it, add a caption `AGENT` set in the
app's monospace — real text, small, tracked caps, secondary ink — so the block reads as the product name,
not just a word floating in the rain.

## What to build

- The caption is **live text**, not part of the ASCII bitmap: the panel's JetBrains Mono at the small
  size the panel already uses for tracked caps (the masthead's 10 sp voice), letter-spaced like the
  panel's other caps labels, in the secondary ink. It must not compete with the wordmark: roughly a
  quarter of the wordmark's height, with a gap of about one cell between them.
- The **whole block** (wordmark + caption) is what gets centred and fitted: extend the layout function so
  the vertical box it centres is the wordmark plus the caption plus the gap, and the fit still holds the
  caption inside the same 55 % height budget as today.
- Keep the caption legible down to the smallest cell: at the tight sizes the wordmark already drops to,
  the caption must stay at its minimum readable size — if the budget is short, reduce the rain further,
  not the caption below its floor.
- The caption is decoration-plus-name, so its content description belongs to the splash as a whole
  ("Loading"), and it must not break the existing a11y contract or the focus order.

## Tests

Extend the pure layout tests: at 360, 384, 411 and 890×613 (plus the 320×480 degenerate), assert the
centred block includes the caption, that the caption's box sits below the wordmark with the intended
gap, that the caption respects its minimum size floor, and that the block still fits the height budget.

## Gates

`./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug`, no weakened tests. Push the branch
and open the PR into `r20/integration`. Append the four-size table with the caption sizes and block
heights to `docs/omarchy/r20-loading-splash.md`.
