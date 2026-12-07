# r20 · sidebar icon, edge swipe, and speak only the final answer

Three changes to the page, from Phil:

> "I still want the sidebar icon instead of the word chats. Swipe out should pull out the side menu.
> ... the voice should only speak the final message output and none of the tool call responses or
> thinking responses."

## 1. The drawer control is an icon, not the word `CHATS`

Replace the `CHATS` text control in the header row with a sidebar icon: **three horizontal hairlines
drawn in CSS** (spans, 1 px–1.5 px, ~14 px wide, 3 px apart) inside the same 44 px control — not a font
glyph. JetBrains Mono has no `U+2630`, so a glyph risks tofu; three rules are in-system and certain to
render. Keep the title and `MORE` where they are. Preserve `aria-label="Toggle conversations sidebar"`
and add `aria-expanded` reflecting the drawer state. The open state must be visible without colour:
the bars shift (e.g. the middle bar shortens), and the control keeps its hairline border.

## 2. Swipe from the left edge opens the drawer

A horizontal drag that starts within ~24 px of the left edge and travels ≥ ~40 px with a
horizontal:vertical ratio ≥ 1.2 opens the drawer; the mirror gesture on an open drawer closes it.
Requirements:

- Pointer events, not touch-only, so it works in the harness; 8 px of movement before it commits.
- Must not steal horizontal scrolling in a code block or a wide table, and must never block vertical
  scroll: only the edge-origin drag is armed.
- While dragging, the drawer may follow the finger with a CSS transform, but a completed gesture must
  end in the open or closed state with no half-open resting position.
- Under `prefers-reduced-motion: reduce`, the drawer opens/closes with no transform animation.
- `Escape` and the backdrop still close it; the back gesture on Android must keep working.

## 3. Speak only the final assistant message

Today `App.tsx` speaks every `token` event through the sentence chunker
(`for (const chunk of chunker.add(ev.text)) speakText(chunk)`), which reads out reasoning and whatever
else the model streams. Phil hears things he should not.

- Remove all per-token speech. Nothing is read out while a turn is streaming.
- When the turn settles **successfully and the chat is still on screen** (the existing `turnOk &&
  sameChat` rule), speak the final assistant message **once**, from the settled message text, through
  the same chunker, so prosody and barge-in behave as before.
- The spoken text is the answer only: strip markdown syntax, fenced code blocks (say nothing for a code
  block rather than reading the code), inline code backticks, link URLs, and any tool/thinking content.
  If the final message has no prose (only a tool card or only code), speak nothing.
- Barge-in, `stopSpeaking()` on leaving the chat, and the mic's stop-before-listening behaviour stay
  exactly as they are.
- Add a pure function for "text that may be spoken" with unit tests, and a harness check that a stream
  whose tokens include reasoning and a tool result speaks only the final answer. If the harness cannot
  observe the bridge, drive `speakText` through a fake bridge object and assert the call log.

## Also

While a turn is streaming, call `window.OmdroidVoice.setWorking(true)` and on settle
`setWorking(false)` — guarded with `typeof bridge.setWorking === 'function'`, because the native side
lands separately and older builds have no such method. This is the signal for a subtle working tone on
the phone; if the method is absent, do nothing and do not throw.

## Gates

`npm run typecheck`, `npm run build`, `npm run verify` (43 PASS — add, never weaken), `npm run
verify:screens` into a fresh dir with new frames for: drawer closed (icon only), drawer open, and the
open state's icon. View them at 411 and 384. Report the gesture thresholds you settled on and what the
harness can and cannot prove about a real finger.
