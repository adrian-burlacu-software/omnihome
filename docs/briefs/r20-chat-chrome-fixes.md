# r20 · user text is oversized, and the embedded header carries a phantom gap

Two things Phil saw on the tablet, in the embedded chat page (native masthead above it):

> "The text for user messages is too big and there is padding above the chat header"

## 1. The user's own message is set like a headline

`styles.css` has `.msg-bubble--user { font-size: 26px; line-height: 1.15; letter-spacing: -0.02em }`
against the agent's `.msg-bubble--assistant { font-size: 15px; line-height: 1.55 }`. A sentence the user
types fills the screen at 26 px. Set the user's body text to the same body size and leading as the
agent's (15 px / 1.55, no negative tracking) — the turn is already distinguished by its wash, its left
rule and its label, so the type no longer has to shout. Keep the label, the stamp and the action bar
exactly as they are, and make sure the edit composer's input (which shares the row) still reads at body
size rather than inheriting any headline rule.

Pin it with a check that the user body and the assistant body compute the same font size (within 0.5 px)
at 411 and 890, in both themes.

## 2. A gap above the page's own header while embedded

In the WebView the page's header row sits a band lower than the native bar above it, and that band is
empty paper. The host already owns the status-bar inset — the native masthead sits under it — so the
embedded page must not reserve it again. Find where the space comes from (the topbar's
`padding-top: max(0px, env(safe-area-inset-top))` is the first suspect, but measure before you change:
`.topbar`, `.stage`, `.thread` and the first child's margin are all candidates) and remove it **only in
the embedded case**, using the existing `src/lib/embed.ts` signal so the standalone page keeps its
masthead spacing untouched. The cleanest wiring is a marker on the root element set from
`isEmbeddedNow()` at boot, styled in CSS; do not branch the layout in React.

Measure the gap in the harness at 890×613 in both modes: embedded must be 0 px between the top of the
page and the header row (the row's own padding included in its box), standalone must keep its current
spacing. Add both numbers to a frame assertion.

## Gates

`npm run typecheck`, `npm run build`, `npm run verify` (50 PASS today — add, don't weaken),
`npm run verify:screens` into a fresh dir, and view: a chat at 890×613 embedded (gap gone, user text at
body size), the same at 411×892, and a standalone chat to prove nothing moved there. Push the branch and
open the PR into `r20/integration` yourself.
