# r20 · make the composer's inputs and buttons obvious

Phil, on the shipped 0.1.16 build: "I'd like to make the inputs and buttons at the bottom more obvious."

The bottom of the page is currently the quietest thing in a design that is deliberately quiet everywhere
else, so the one place that must read as controls reads as text: a `Message` placeholder with no visible
field boundary, then `AGENT ○`, `MIC ◉`, `▴`, `SEND →` as bare glyphs, with `LOOPBACK ONLY` / `ENTER SENDS`
in tracked caps beneath. On paper at 411 px it looks like a caption, not a composer.

Reference frames: `~/.hermes/cache/scratch/r20-ascii/frames-fit5/` (current), and the plate the system is
built from: `docs/omarchy/mockups/r20-art/a-gallery/chat.png`.

## What to build

A composer that is unmistakably interactive while staying inside the system (paper, ink, one vermilion
accent, hairlines, tracked caps, JetBrains Mono, no gradients, no shadows, no rounded pills, no icon font).

1. **The field.** A real input: 1 px ink hairline boundary on paper, ≥12 px inner padding, ≥44 px tall,
   caret visible, placeholder distinct from typed text, and a 2 px vermilion focus ring plus raised
   boundary on focus. Typing must feel deliberate: no layout shift when the first character lands.
2. **The primary action.** `SEND` becomes a filled ink block with a paper `→`, ≥44 px, with a distinct
   disabled state (hairline ghost, ≥3:1 against paper, still legible as disabled, not invisible).
   Pressed and sent states must be visible without colour alone.
3. **Mic.** A bordered 44 px control that states its own state: idle `MIC`, listening `MIC ■` with the
   border and fill changing, streaming `…` — distinguishable in greyscale, not by accent colour only.
4. **Agent toggle.** `AGENT ●` / `AGENT ○` with a border that reads as a control, 44 px, `role="switch"`
   and `aria-checked` preserved.
5. **Structure.** One hairline separating the field from the control row; the microcopy stays but is
   demoted below the controls. Keyboard-inset behaviour and the reduced-motion rules must not change.

## Constraints

- Every control ≥44×44 px; text contrast ≥4.5:1, control boundaries ≥3:1, focus indicators ≥3:1.
- Holds at 384×896 (folded phone), 411×892 (frames), 890×613 (unfolded) — the wide layout shares one
  720 px column with the thread.
- `window.OmdroidVoice` gating, aria labels, keyboard shortcuts and the embed flag all keep working.

## Gates

`npm run typecheck`, `npm run build`, `npm run verify` (37 PASS now — add checks for the composer: field
has a boundary, every control ≥44 px, disabled send ≥3:1, focus ring present), and
`npm run verify:screens` with new state frames at all three sizes: idle, focused, typing, agent on,
listening, streaming, disabled send, keyboard open. View them all. Report the measured contrasts.
Append a section to `docs/omarchy/r20-ascii-ui.md`; PR into `r20/integration`.
