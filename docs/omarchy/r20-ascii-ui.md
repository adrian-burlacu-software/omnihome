# r20 · ASCII UI restyle — report

The agent chat (`rootfs/overlay/etc/phoshdroid/ai/web`) is now drawn as a phosphor terminal:
monospace everywhere, box-drawing glyphs as real structure, messages framed with a left rail and
stamped `[21:04:12]`. Behaviour, accessibility roles and the harness are unchanged; the harness
gained one check and four frames (listed at the end).

> **The CRT skin described in this first half was superseded within the same round.** Phil asked for
> "more artistic and less 90s"; the shipped skin is now the gallery / Swiss editorial system in
> **“Art direction: gallery / Swiss editorial”** at the end of this report. The earlier sections are
> kept as the record of what was built, measured and then replaced.

## What changed

| File | Change |
| --- | --- |
| `src/styles.css` | Rewritten as a token-driven terminal skin: dark phosphor default, light "daylight terminal", square frames, 4/8 px spacing, 44 px controls. |
| `src/fonts/*.woff2`, `src/fonts/OFL.txt` | JetBrains Mono 2.304 vendored (Regular 400 / Medium 500 / Bold 700) with its licence. |
| `src/components/Ascii.tsx` (new) | `Rule` (repeated `─`, clipped by flex), `AsciiSpinner` (`[|] [/] [-] [\]`), `Sparkline`, `AsciiWordmark`, `DialogFrame` (`┌─ TITLE ─…─ [×] ┐` lid and `└─…─┘` sill around a sheet). |
| `src/lib/ascii.ts` (new) | Pure helpers so the harness can test them without a DOM: `sparklineGlyphs`, `formatClock`, `formatMessageClock`. |
| `src/lib/timeline.ts` | `statsLineParts()` / `liveStatsLineParts()` — the three numbers a stats line prints, null when absent. |
| `src/App.tsx` | Builds the recent-turns tok/s series for the sparkline; marks the row that just arrived for its 300 ms sweep. |
| `src/components/HeaderBar.tsx` | Drawn lid `╭─ OMDROID AGENT ─────── 21:47 ╮` with a live clock; status as a glyph (`●` warm, `◐` cold, `○` offline). |
| `src/components/Sidebar.tsx` | ASCII brand mark, `┌ CHATS ─┐` frame, `├─` row gutters, `▸` on the active row, `[+ NEW CHAT]`. |
| `src/components/ChatThread.tsx` | User turns `> ` on an inset panel with a timestamp; assistant turns framed with a `│` rail, `[agent]`/`[model]` tag, `[21:04:12]`, `▌` streaming cursor; stats line `tok/s ▁▂▃▅ 9.2 · ttft 1.55s · 10 tok`; ASCII wordmark empty state; bracketed composer (`[AGENT:ON]`, `[SEND ⏎]`, `[◉]`). |
| `src/components/ToolCard.tsx`, `SettingsDialog.tsx`, `AgentIntroDialog.tsx`, `MarkdownRenderer.tsx`, `NoticeNote.tsx`, `AutoRunBanner.tsx` | ASCII chrome on the existing markup and classes: bracketed chips, `$` command prompt, `▾/▸` output toggle, dialogs as boxes with `╟──╢` separators, code fences with a drawn language bar, `[AUTO-RUN ON]`. |

Markup changed only where a glyph has to be a real character (corners, rules, rails, tags,
timestamps, the prompt glyph). Every selector and `aria-*` the harness uses is unchanged.

## Palette, with measured contrast

Tokens live at the top of `src/styles.css`. Ratios are WCAG 2.x, computed from the hex pairs
(body text needs 4.5:1, large/UI text 3:1).

**Dark (default)** — near-black with a green cast.

| Pair | Ratio |
| --- | --- |
| body `#d7ffe5` on bg `#05090a` | 18.41:1 |
| body `#d7ffe5` on surface `#0a1210` | 17.46:1 |
| dim `#9fd3b6` on surface `#0a1210` | 11.26:1 |
| phosphor `#8dffb0` on surface | 15.42:1 |
| deep phosphor `#4ade80` on surface | 10.89:1 |
| amber `#ffb454` on bg | 11.34:1 |
| amber `#ffb454` on surface-2 `#0d1a15` | 10.36:1 |
| cyan `#7dd3fc` on surface | 11.38:1 |
| button text `#04120a` on phosphor fill | 11.00:1 |
| error `#ffa8b8` on `#2a0f16` | 9.80:1 |
| ok `#8dffb0` on `#0d2016` | 13.81:1 |
| warn `#ffb454` on `#241a08` | 9.71:1 |
| rule `#24483a` on surface (decorative hairlines only) | 2.41:1 |

**Light ("daylight terminal")** — warm paper, ink and green ink.

| Pair | Ratio |
| --- | --- |
| ink `#16150f` on paper `#f7f4ea` | 16.62:1 |
| ink `#16150f` on surface `#fffdf4` | 17.95:1 |
| dim `#4a473a` on paper | 8.47:1 |
| green ink `#0b6b3a` on surface | 6.48:1 |
| amber ink `#7a4100` on paper | 7.39:1 |
| cyan ink `#075273` on surface | 8.37:1 |
| paper `#f7f4ea` on green fill `#0b6b3a` | 6.61:1 |
| error `#7a1030` on `#f7e6e4` | 8.95:1 |
| warn `#5c3a00` on `#f5ecd8` | 8.67:1 |
| rule `#c9c2a8` on paper (decorative) | 1.93:1 |

Focus rings are a 2 px phosphor outline with 2 px offset (`button:focus-visible` and friends), which
is visible on both themes.

## The font

- **JetBrains Mono 2.304**, SIL Open Font License 1.1 (`src/fonts/OFL.txt`), vendored as two
  subsets: `JetBrainsMono-Regular.woff2` (38.77 kB) and `JetBrainsMono-Bold.woff2` (39.88 kB) —
  78.65 kB for the pair. The 500 weight was folded into 400; nothing in the skin asks for it any
  more. Fallback stack: `ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Noto Sans Mono',
  'Droid Sans Mono', monospace`.
- Subset with `pyftsubset`, keeping `U+0020–007E`, `U+00A0–00FF`, `U+2000–200F`, `U+2010–2027`,
  `U+2030–203A`, `U+2190–2193`, `U+2300–23FF`, the whole box-drawing block `U+2500–257F`, the whole
  block-element block `U+2580–259F`, and the geometric shapes `U+25A0–25FF` (which covers
  `▸ ▾ ◉ ● ○ ◔`). OpenType `kern, liga, calt, ccmp, mark, mkmk` and the licence/name records are
  kept.
- Proof: every character used anywhere under `src/` (131 distinct) resolves in **both** subsets, and
  the ASCII range is complete. The one glyph that used to be missing was `◐` for the "cold engine"
  status: JetBrains Mono never carried it, so it would have rendered as tofu the first time the
  engine went cold. It is now `◔`, which the font does carry.
- The sparkline still carries a pure-ASCII ramp (`_ - = + * # @ %`) behind a one-time canvas probe,
  so a platform that cannot render `█` gets ASCII bars instead of tofu.

## Bundle size (the build prints it)

| Artifact | Before | After |
| --- | --- | --- |
| CSS | 31.78 kB (gzip 6.20 kB) | 35.56 kB (gzip 6.99 kB) |
| JS | 870.01 kB (gzip 260.55 kB) | 873.28 kB (gzip 261.72 kB) |
| Fonts (woff2, already compressed) | — | 78.65 kB (38.77 Regular + 39.88 Bold) |
| **Total served** | **901.79 kB** | **987.49 kB** |

The first pass shipped three full weights (280.57 kB); the polish pass subset them to two, which is
where the 987.49 kB figure comes from.

## Gates

```
npm run typecheck    # clean
npm run build        # ok, sizes above
npm run verify       # 33 PASS, 0 FAIL, 0 SKIP   (originally 31; F2 and F3 added)
npm run verify:screens  # 22 frames, requests outside the origin: none
```

Harness readings from the screens run: composer box top/bottom/innerHeight with the keyboard open
`372/462/470` (fully on screen), sidebar search `python` → 1 row, cleared → 5 rows, voice bridge
starts 1 with the committed transcript intact.

The repository's pre-push hook (`./gradlew :app:test`) cannot run in this worktree: the
`termux-app` / `termux-x11` submodules are not checked out, so Gradle stops while configuring
`:terminal-view` before compiling anything. That is the worktree, not this change — no Kotlin,
Gradle or guest script is touched — and CI checks out recursively and runs `:app:lintDebug` and
`:app:test` on the PR.

## Frame verdicts

Every frame the screens pass wrote, viewed at 412×892 (or the size named), dark unless noted:

- `01-chat-dark` — PASS. Lid sits on one line with its corners, user turn reads `> …` on the inset panel, reply framed with rail, tag and stamp; code fence header is horizontal; stats line reads `tok/s 96.5 · ttft 0ms · 49 tok`.
- `02-chat-light` — PASS. Daylight paper, green ink 6.5:1, tables and code fences legible.
- `02b-empty-dark` — PASS. Wordmark crisp at 411 px, suggestions bracketed, shortcuts and new-chat control aligned.
- `02c-empty-360x640-dark` — PASS. Wordmark shrinks to 10 px (media query ≤379 px) and stays whole inside the card.
- `03-sidebar-open-dark` — PASS. `┌ CHATS ─` frame with the row count flush right, one `├─`/`└─` gutter per row, active row marked `▸` and tinted.
- `03b-settings-sheet-dark` — PASS. The box closes: opaque lid with `┌─ SETTINGS`, visible side rules, `╟──╢` separators, bottom sill.
- `04-streaming-dark` — PASS. `[/]` spinner, live `tok/s`, `▌` cursor at the end of the text, phosphor frame.
- `05-stopped-truncated-dark` — PASS. `[TRUNCATED]` tag, composer back to `[SEND ⏎]`.
- `06-agent-intro-dark` — PASS. Intro dialog reads as a box; list, caps and buttons fit.
- `07-agent-approval-pending-dark` — PASS. `▸ Shell` head, `[Pending approval]` chip, `$ uname -srm`, Approve/Deny/Auto-run.
- `08-agent-approval-pending-light` — PASS. Amber accent 7.4:1 on paper, approving card legible.
- `09-keyboard-open-dark` — PASS. Lid row drops out on a short viewport, composer fully visible.
- `10-desktop-docked-light` — PASS. Sidebar, thread and composer compose cleanly at 1280 px.
- `10b-export-menu-copied-light` — PASS. Export menu as a bordered panel, `copied markdown` feedback shown.
- `11-desktop-docked-dark` — PASS.
- `12-message-actions-hover-dark` — PASS. Actions lit in the footer; the headless browser reports `hover: hover` false, so the measured `1 → 1` is the touch rule doing its job.
- `13-sidebar-search-dark` — PASS. Focused search field, one filtered row with its gutter.
- `14-voice-listening-dark` — PASS. Listening strip with dot, live transcript in the composer, amber mic control.
- `15-voice-menu-dark` — PASS. Voice options panel inside the composer box, both switches visible.
- `16-voice-speaking-dark` — PASS. Speaking strip in phosphor, stop-speaking control present.
- `17-error-retry-dark` — PASS. A real failure (page taken offline) renders `⚠ Failed to fetch` with RETRY inside the framed turn.
- `18-chat-360x640-dark` — PASS. No overflow at 360 px; composer, frames and the error block all fit.

## What the harness cannot reach

- The real Android WebView: layout metrics, `dvh` behaviour and scroll physics differ from headless Chromium; the frames are a stand-in, not a device screenshot.
- The real soft keyboard: the harness emulates the short viewport (412×470), it does not open the IME or exercise `unstable_insertNewlineOnTouchEnter`.
- The native voice bridge: `window.OmdroidVoice` is stood in via `Page.addScriptToEvaluateOnNewDocument`; real speech recognition and TTS are not exercised.
- Real engine numbers: the stub engine's timings are its own; the stats line is proven to print the real values it is given (F2), not that the device produces those values.
- Esc-to-stop, hardware keyboard shortcuts, and reduced-motion behaviour are not driven.
- Downloads (`.md`/`.json`) are not clicked, since the WebView's DownloadListener is host code.

## Harness changes (exact)

- `verify/drive.mjs` — added check **F2** (stats line carries the finished turn's own tokens/tok-s/ttft, and `sparklineGlyphs` is monotonic, clamps, refuses to draw for no data, and honours a custom ramp), and **F3** (one gutter branch per chat row, `└─` closing the list). Imports for `statsLineParts`, `sparklineGlyphs`, `chatGutter`, `BLOCK_RAMP`, `ASCII_RAMP`. Count: 31 → 33 PASS. No existing check was weakened.
- `verify/screens.mjs` — four new frames: `02b-empty-dark`, `02c-empty-360x640-dark` (the empty state, and the wordmark at the smallest width), `17-error-retry-dark` (send with `Network.emulateNetworkConditions` offline, so the real error path renders with Retry), `18-chat-360x640-dark`. The export-copy wait became `/copied markdown/i` and null-safe on the popover, because the menu label's casing changed with the restyle; it still requires the feedback to appear.

## Least happy with

1. Two static subsets (78.65 kB) are still the largest single asset after the JS bundle; a variable font might undercut them slightly, not worth the risk now.
2. Message actions are permanently visible on touch (the brief's rule), which makes every footer busier than a terminal would be; hover-only would look better and be wrong.
3. The arrival sweep and the blinking cursor cannot be judged from stills; they are implemented but only their end state is in the frames.
4. The ASCII fallback ramp is dead code on this device (the font always loads) and is only exercised by F2, not by a real missing-glyph environment.
5. The scroll-to-bottom control is still a floating overlay; when the transcript is scrolled up it can sit over the last card, as it did before this round.

## Polish pass

Four fixes after the first hand-over, with no behaviour change:

1. **Chat-list gutters.** Every row starts at the same x and prints one branch: `├─`, with `└─`
   closing the list (`chatGutter()` in `src/lib/ascii.ts`, covered by F3). The active row lost its
   second left edge — it is marked by a single `▸` plus colour — and the `CHATS` head now carries
   the row count flush against its closing `┐`. Checked in `03-sidebar-open-dark`,
   `03b-settings-sheet-dark` (same column behind the sheet) and `13-sidebar-search-dark` (one
   filtered row, count `1`).
2. **Header top edge.** The "stray rule" was the first row of the scanline texture: sampled at
   `(11,17,17)` against a `(5,9,10)` background, i.e. a 3.5 % line sitting at y=0 above the lid. The
   wash is now 1.8 % (`(8,13,13)` at the same point), so it reads as texture rather than a rule, and
   the lid closes `╭─ OMDROID AGENT ─── 21:52 ╮` at both corners (zoomed on `01-chat-dark`).
3. **Font.** 280.57 kB of three full weights → **78.65 kB** of two subsets (38.77 + 39.88), a 202 kB
   cut and under the 140 kB target. Coverage is proved above: 131 distinct characters used in `src/`
   all resolve in both files, the ASCII range is complete, and the full box-drawing and block-element
   blocks are retained. The frames re-rendered against the subset show no tofu in the chat, sidebar,
   approval card, dialogs, markdown table/code, stats line, spinner or the empty-state wordmark.
   The cold-engine glyph was `◐`, which JetBrains Mono has never carried (a latent tofu found by this
   check); it is now `◔`.
4. This report.

After the polish: CSS 35.56 kB + JS 873.28 kB + fonts 78.65 kB = **987.49 kB** served (was
1189.42 kB). Gates: `typecheck` clean, `build` ok, `verify` **33 PASS / 0 FAIL / 0 SKIP**,
`verify:screens` green with 22 frames.

Frames re-viewed after the polish: all 22, including the three named here — chat `01-chat-dark`,
sidebar `03-sidebar-open-dark`, approval `07-agent-approval-pending-dark` — plus the light pair, the
desktop pair and export menu, hover, search, the three voice states, the error/retry frame and the
360×640 frames. No tofu, no metric shift, no new overflow.

Not fixed: the scroll-to-bottom control still floats over the last card when the transcript is
scrolled up (unchanged from before this round); the dialog's `×` is an 11 px glyph inside a 44 px
button — legible, but the smallest mark in the skin; the row count in the `CHATS` head is part of the
aria-hidden chrome rather than announced text.

## Art direction: gallery / Swiss editorial

Phil's call: "I want it more artistic and less 90s." Three directions were mocked up first
(`docs/omarchy/mockups/r20-art/`, PR #134); the decision was **A, gallery / Swiss editorial**, with
B's night palette as its dark mode, **one accent** (signal vermilion) for both. The phosphor CRT skin
was deleted, not layered over.

### Palette, measured

| role | light | dark | pair measured | ratio |
| --- | --- | --- | --- | --- |
| page / body | `#f2efe9` paper | `#0c0c0d` charcoal | paper · ink | **16.54:1** light, **15.89:1** dark |
| ink | `#12100e` | `#ede7dc` bone | — | — |
| secondary | `#5f5a52` | `#9a958c` | paper · ink-2 | **5.96:1** / **6.57:1** |
| tertiary | `#6d685f` | `#8a857c` | paper · ink-3 | **4.82:1** / **5.33:1** |
| structure hairline | `rgba(18,16,14,.14)` | `rgba(237,231,220,.17)` | vs page | 1.34:1 / 1.51:1 (structure, not text) |
| emphasis hairline | `rgba(18,16,14,.9)` | `rgba(237,231,220,.9)` | vs page | 13.14:1 / 12.85:1 |
| live signal | `#e23d1b` | `#ff5a36` | page · accent | **3.72:1** / **6.30:1** |
| live signal as text | `#b83410` | `#ff5a36` | page · accent-ink | **5.17:1** / 6.30:1 |

The raw vermilion clears 3:1 (dot, focus ring, the active row's tick) but not AA for small text at
3.72:1 on paper, so light mode carries a second variable, `--accent-ink: #b83410` (5.17:1), used only
where the accent becomes a glyph: the active row index, `stop`, and the danger hovers. On charcoal
the accent already clears 6.30:1, so dark mode uses one value. That is the only place the "one
accent" rule needed a cut, and it is a shade of the same hue, not a second colour.

### Type

JetBrains Mono, two subsets (400/700, 78.64 kB total — unchanged from the polish pass), no second
family.

| use | size / line | treatment |
| --- | --- | --- |
| empty-state display | 40px / 1.02, −0.02em | `Ask the machine.` |
| user turn | 26px / 1.15, −0.02em | display-size question, no bubble |
| assistant body | 15px / 1.55 | markdown, tables at 13px |
| labels (turn, meta, buttons) | 9.5–11px | uppercase, 0.12–0.14em tracking |
| stats | 11px / tabular | `tok/s … · ttft … · … tok` |

Grid: 16px page margin, 4/8px internal rhythm, 24px between turns, 44px targets.

### What replaced what

| before (CRT) | now |
| --- | --- |
| phosphor green on near-black, scanline wash, glow | paper/ink light mode; charcoal/bone dark; no texture |
| `AsciiWordmark` block letters | masthead `OMDROID` + clock, 9.5px tracked caps |
| `DialogFrame` lids/sills `╭─ … ╮` | sheets: one hairline top, caps title, no frame glyphs |
| bracketed buttons `[ send ]` | text + hairline buttons; `send →`, `stop ■` as text |
| turn header `▸ 21:52 USER` | `01 — YOU` left, clock right, on one hairline |
| boxed tool card with `[ APPROVE ]` rows | `$ cmd` line, meta `PENDING APPROVAL · COPY` right, cwd/why as clipped lines, decisions as text buttons |
| bordered message bubbles | no bubbles: whitespace and the turn rule do the separation |
| boxed code block | hairline band: `BASH` + `COPY` head, rule, then the code |
| `Rule` glyph rows everywhere | `Rule` is gone; a 1px hairline does the work (`border`), the glyph is only in the figure |
| status line `[ WARM ]` | accent dot + `WARM · STUB-QWEN` |
| chat rows `├─` gutters | numbered rows `01`…`04`, accent index on the active row, count flush right |

### The empty state

`Ask the machine.` at 40px, then the manifesto ("Nothing leaves this phone. The model runs here, the
conversation is stored here, and the radio stays quiet."), then the plate: `halftoneFigure(30, 50)`
in `src/lib/ascii.ts` — a fixed sphere rendered once at module load from the density ramp
` .:-=+*#%@`, **no `Math.random` at render** — captioned `FIG. A / LOCAL MODEL / <model> · <state>`
from the live engine values, then the numbered starter prompts, then a hairline footer with the same
model state and `LOOPBACK ONLY`. Under 720px of viewport height the plate is dropped (the headline,
manifesto and starters keep the page); the empty state also opens at the top of the scroll rather
than inheriting the transcript's bottom anchor.

### Gates

`npm run typecheck` clean · `npm run build` ok — CSS 31.13 kB (gzip 5.98), JS 866.53 kB (gzip
260.53), fonts 78.64 kB, **≈976 kB served** (was 987 kB with the CRT skin) · `npm run verify`
**34 PASS / 0 FAIL / 0 SKIP** (33 carried over, plus **F4**: the halftone figure is 30 rows, inside
50 columns, deterministic across calls, every glyph on the ramp, with both light and dark ends
present; F3 was rewritten for the numbered row because the `├─` gutter no longer exists — the check
still asserts one stable two-digit index per row, it was not weakened) · `npm run verify:screens`
green, **22 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-final/`.

Frames viewed: all 22, twelve of them again in the final set after the last three changes (stats
sparkline gate, scroll chip, light-mode accent text); the remaining frames in the set immediately
before it, whose only deltas were those three.

### Per-frame verdicts

1. `01-chat-dark` — the first turn's `01 — YOU` was being scrolled away by the transcript's bottom
   anchor; the rhythm was tightened (padding, gaps, table cells, code band) until a two-turn chat
   fits 412×892. Table reads as a hairline ledger, code band as a documented block.
2. `02-chat-light` — paper is warm, not white; the hairline table and the strong head rule carry the
   structure; the only colour is the live dot.
3. `02b-empty-dark` — the plate reads as a printed sphere; caption and footer both name the real
   model and state; the head is the biggest mark on the page, as intended.
4. `02c-empty-360x640` — used to open scrolled (headline off-screen); now opens at the top with the
   plate dropped for a short viewport. Starters and footer survive.
5. `03-sidebar-open-dark` — numbered rows, one accent index, count flush against the head rule.
   Rename/delete stay visible per row (touch, no hover on a phone).
6. `03b-settings-sheet-dark` — sheet by a single strong hairline; temperature's slider + numeric box
   is the least editorial control in the skin (see below).
7. `04-streaming-dark` — accent caret at the end of the text, live line under it, `stop ■` in the
   composer bar.
8. `05-stopped-truncated-dark` — `TRUNCATED` sits in the stats line, copy/regenerate stay at the
   right; no separate banner.
9. `06-agent-intro-dark` — bottom sheet, caps title, three safety facts; the list has no separators
   between items (noted below).
10. `07-agent-approval-pending-dark` — the tool card is one `$ uname -srm` line with
    `PENDING APPROVAL · COPY` right-aligned, clipped cwd, `why:` line, `APPROVE / DENY / auto-run`
    as text buttons, accent dot + `Awaiting tool approval…` under it.
11. `08-agent-approval-pending-light` — same structure on paper; `APPROVE` is a solid ink block and
    `STOP` uses the darker vermilion.
12. `09-keyboard-open-dark` — 412×470: composer whole, header collapses to masthead + title row,
    approval card still readable.
13. `10-desktop-docked-light` — 630px column centred in the main area; the tool buttons grow labels
    (`SETTINGS`, `EXPORT`); the tool card's `▸ OUTPUT · 1 LINE · 30 B` reads like a figure caption.
14. `10b-export-menu-copied-light` — the popover is the one bounded box left besides sheets; the
    copied state is a row, not a toast.
15. `11-desktop-docked-dark` — holds; sidebar chrome and the page read as one document.
16. `12-message-actions-hover-dark` — `copy`/`edit` align with the stats baseline; the scroll chip is
    now a hairline chip rather than a heavy square.
17. `13-sidebar-search-dark` — filtered to one row, count `1`, the search field shows the accent
    focus ring (one of the three licensed accent uses).
18. `14-voice-listening-dark` — `Listening…` as a hairline row above the input, mic filled, transcript
    writing into the composer.
19. `15-voice-menu-dark` — two switches inside the composer box, 44px rows, each with a one-line
    consequence under the label. Both frames show the off state (see below).
20. `16-voice-speaking-dark` — `Reading the answer aloud` strip with a stop glyph; the mic stays
    reachable while speaking.
21. `17-error-retry-dark` — error is a vermilion left rule + the engine's own message + `RETRY`;
    nothing else changes shape.
22. `18-chat-360x640-dark` — header fits one row at 360 (title, status, select, two icons), no
    overflow, composer intact.

### Still not right

1. The scroll-to-bottom chip is still a floating overlay; it sits over the last turn's label when the
   transcript is scrolled up (quieter now, not solved). Same defect as the CRT round, inherited.
2. The voice switches have only been seen in the **off** state — no frame shows the knob on the other
   side, so the "on" read is unverified visually (the aria state is exercised by the harness).
3. The model `<select>` is native: at 360–412px a long model id loses its last character before the
   arrow (`Qwen3.5-9B` survives at 412, not at 360). Styling the arrow away would need a custom listbox.
4. The settings sheet's temperature pair (slider + numeric input) is two controls where the rest of
   the skin uses one; it is the least resolved widget.
5. `06`'s three safety items have no hairline between them, unlike every other list in the skin.

Additional deviation, documented above: the light-mode `--accent-ink` cut exists because the chosen
vermilion cannot carry 10px text on paper at AA.

## Motion

Phil: "Let's have some 3d looking animations too." This WebView shares the phone's GPU with
llama.cpp while a reply streams, so the budget is explicit: **transform and opacity only**, no
WebGL, no filter, no blur, no animated shadow, nothing that touches layout, and no `requestAnimationFrame`
loop. Every effect is behind `@media (prefers-reduced-motion: no-preference)`; under `reduce` the
page renders the still state and no transition runs.

### What moves

| element | trigger | effect | duration / rate |
| --- | --- | --- | --- |
| `FIG. A` sphere | empty state only, page visible | character grid re-rendered at a new phase: light dot product + object-space graticule | **8 fps**, one turn / 18 s (2.5° per drawn frame) |
| message bubble, tool card | `pointerdown`, released on up/cancel | `perspective(600px) rotateX(2.5deg) translateY(-1px)` — a tip back under the finger, no shadow | 110 ms, reversible mid-transition |
| newest turn | mount | `translateZ` 0 → 6 px → 0 with a short opacity settle, on a `perspective: 900px` column | 240 ms |
| sidebar drawer (drawer mode only) | open / close | page turn: `translateX(0→-101%)` + `rotateY(0→-5deg)`, origin at the left edge | 180 ms |
| dialogs / sheets | mount | `perspective(900px) rotateX(2deg) scale(0.98)` → rest, backdrop fades | 180 ms |

The sphere is the same figure: a fixed 30×50 character grid, the same ` .:-=+*#%@` ramp, the same
lamp at `(-0.42, -0.5, 0.76)`. What changes is the phase: the meridian is read in object space
(un-rotating the surface point about the sphere's axis), so the graticule sweeps as the ball turns
while the shading stays put — a sphere rotating under a fixed light, not a light orbiting a sphere.
Limb darkening (`× (0.72 + 0.28·z)`) keeps the silhouette round. The phase is `frame × 2.5°`, an
integer counter, so **the same frame number always prints the same figure** — no `Math.random` in
the draw, and the reduced-motion rest frame is always phase 0.

It is empty-state art, not decoration: the figure lives inside `ThreadPrimitive.Empty`, so opening a
chat unmounts it and the interval with it (asserted in the harness). `document.hidden` stops the
interval and resumes on return without jumping.

### What it costs

- **0.067 ms per frame** of pure JavaScript (mean of 120 draws, `F5`), for **1132 drawn characters**
  (the grid is 1500 cells; 368 are outside the disc).
- One `textContent` write of ~1.1 kB per frame: at 8 fps that is ~0.5 ms of JS per second, and no
  layout or paint outside the `<pre>`.
- The rest is compositor work only: one 240 ms translate on one row, two 180 ms page/sheet transitions,
  a 110 ms transform while a finger is down. Nothing runs while a chat is open or the page is hidden.
- No `requestAnimationFrame`, no `setTimeout` chains, no canvas, no WebGL. Bundle: CSS 32.46 kB
  (gzip 6.31), JS 867.57 kB (gzip 260.95) — the motion pass added ~1 kB of CSS and ~1 kB of JS.

### Guardrails

- The composer and everything in the keyboard-inset path carry `transform: none !important;
  animation: none !important` (`.composer-dock`, `.composer-box`, `.composer-line`, `.composer-input`,
  `.composer__foot`). Nothing animates the dock, the inset, or the input's height.
- No transform is applied to an input: the edit composer has no `.msg-bubble` (the press target), and
  the dialogs' entrance is opacity/transform on the sheet, not on a focused field.
- Targets keep their 44 px boxes; the press transform does not move hit areas (it is applied to the
  element the finger is already on), and no animation gates pointer events.

### Proof

Screenshots cannot show motion, so three separate proofs ship with the harness:

1. **Two phases as frames.** `19-sphere-t0-dark.png` and `20-sphere-t600-dark.png` are the same
   empty state 600 ms apart. Reading the rendered `<pre>` at both instants: **322 of 1132
   characters changed (28.4 %)** — the screenshot pair and the number agree.
2. **Reduced motion, emulated.** `verify:screens` re-emulates `prefers-reduced-motion: reduce`,
   asserts the `<pre>` text is byte-identical after 700 ms, asserts `transitionDuration` is `0s` on
   the sidebar, the figure and the welcome card, and only then takes `02b-empty-dark` (so that
   frame is always the rest phase). It also proves the **hidden page** holds: with `document.hidden`
   forced true, the text is unchanged over 500 ms (`SPHERE hidden=static`).
3. **Cost, measured.** `F5` in `npm run verify` asserts the fps cap (8), the phase determinism, the
   gate (reduced or hidden ⇒ no frames), a >10 % character change over 600 ms, and times 120 draws
   — printed as `1132 glyphs, 306 changed per 600ms, 0.067 ms/frame`.

Gates after the pass: `typecheck` clean · `build` ok · `verify` **35 PASS / 0 FAIL / 0 SKIP**
(F4 still passes, F5 added) · `verify:screens` **24 frames**, all green, with the three motion
assertions above hard-failing the script if they regress.

### Frames re-viewed

All 24. The two new frames are the sphere at t=0 and t=600 ms; `02b-empty-dark` is now shot under
reduced motion, so the empty state is the same figure every run. The rest of the set is unchanged at
rest — no transform residue, no clipped edge, no target moved. One A-frame defect was fixed in this
pass: the scroll-to-bottom chip moved from the centre of the transcript to the right margin
(`12-message-actions-hover`, `15-voice-menu`), where it no longer covers a turn label or the user's
question.

### Still not right / not proven

1. **The transients are not in the frames.** Press, arrival, drawer and sheet animations are all
   finished by the time a still is taken; they are proven by their CSS and by the reduced-motion
   off-switch, not by a photograph. A screen recording on the tablet is the only real proof of feel.
2. **No on-device GPU measurement.** The 0.067 ms is the draw cost in node; the compositor cost of
   one translateZ row and a 110 ms transform is assumed small but was not measured against a live
   llama.cpp stream on the phone.
3. **The 8 fps cadence is a timer, not a frame budget.** Under thermal load a `setInterval` at 125 ms
   can drift; it cannot stall the compositor, but the actual cadence on the device is unmeasured.
4. The voice switches are still only captured in the off state, and the native model `<select>` still
   truncates a long id at 360 px — both inherited from the art-direction pass.

## Micro-polish before the merge

Three defects from Phil's own review of `01`, `02`, `02b` and `07`, all visible in both modes.
**Dead air under the question:** not a spacer — the user part is assistant-ui's default text node, a
bare `<p>` whose UA margins are `1em` a side, i.e. 23px top and bottom at the mobile type size, 46px
of air; `.msg-bubble--user > * { margin: 0 }` closes it. A second band survived in `07` because the
action bar carried `hideWhenRunning`, so while a reply streamed the footer still reserved its 44px
with nothing in it: the user bar is now always printed (a question can be copied or edited
mid-answer), and the actions are always visible — the hover-only reveal was inherited from the old
app and was what made that band read as emptiness. The screens harness now fails if the user
paragraph keeps a margin. **`[image: …]`:** a markdown image is never fetched; it renders as a figure
slot — tracked caps caption left, `not shown` / `open` right, two hairlines, no brackets — and a safe
`src` becomes the same slot as a link, so a real image stays reachable; the harness fails if a
bracketed fallback renders. **Empty-state balance:** the plate and its caption are centred
(`align-items: center`, `text-align: center`, 28px above), so the sphere sits on the page's axis
under the left-aligned manifesto instead of leaving a void top-left. Gates after the polish:
`typecheck` clean · `build` ok (CSS 32.79 kB / gzip 6.32) · `verify` **35 PASS / 0 FAIL / 0 SKIP** ·
`verify:screens` **24 frames** green; frames re-viewed `01`, `02`, `02b`, `07`, `12`.

## Gallery paper: an explicit theme, and the mockup's voice

Phil compared the device with `docs/omarchy/mockups/r20-art/a-gallery/chat.png` and wanted that.
Two causes: the phone is in system dark mode, so the charcoal variant rendered; and the shipped
microcopy was louder than the plate. Both are now fixed at the source.

**The palette is an explicit preference, not an echo of the system.** `src/lib/theme.ts` resolves a
stored choice (`omdroid.ui.theme`) with `paper` as the default and `night` as the alternative;
`<html data-theme>` is the single value the CSS reads, so a switch is one attribute write and no
reload. `prefers-color-scheme` is only consulted for the `auto` value — which the sheet does not
offer, and which nothing sets by default — so a dark phone can no longer turn the app charcoal.
An inline script in `src/index.html` sets the attribute before the stylesheet paints, so a stored
`night` never flashes paper. The settings sheet carries the control: `PAPER / NIGHT` as two
tracked-caps options, the vermilion dot on the active one (`aria-pressed`, 44px targets). Note: the
WebView runs with DOM storage off (`src/lib/storage.ts` documents it), so on the device the choice
holds for the session and falls back to paper on restart; persisting it across launches needs the
Kotlin preference store, which was out of scope for this pass.

**The voice now matches the plate.** `copy` / `edit` / `regenerate` are lowercase and underlined
(no uppercase transform, ink instead of muted); the composer placeholder is `Message` (the agent-mode
variant is gone; listening still says `Speak now…`); the live line is `● WARM · <model>`; the stats
line keeps `tok/s 9.2 · ttft 1.55s · 10 tok` spacing; `LOOPBACK ONLY` / `ENTER SENDS` are 10px
tracked caps; `01 — YOU` / `02 — AGENT` keep the clock flush right on the same baseline.

**Gates.** `typecheck` clean · `build` ok (CSS 33.48 kB / gzip 6.42) · `verify` **36 PASS / 0 FAIL /
0 SKIP** (F6 added: paper is the default, a dark system cannot override it, night is stored, `auto`
follows the system, an unknown value is paper) · `verify:screens` **24 frames**, green, with three
new hard assertions: with no stored preference and a dark system emulated the page renders
`data-theme="paper"` with the paper background; choosing `NIGHT` in the sheet flips the attribute
and the background without a reload (a page sentinel survives); the old light/dark frame duplicates
are gone, replaced by a paper set plus a night cover.

### Frame against the mockup: what still differs

1. **Type sizes.** The plate is drawn at 411 with a 13.5px body, 19px question and 42px headline; the
   app ships 15px body, 26px question (23px below 640px) and a 40px headline — the approved scale,
   and the app has tables, code and live stats the plate does not.
2. **Masthead.** The plate shows `OMDROID` + `agent · 21:04`; the app shows `OMDROID` + the clock, the
   `● WARM · <model>` line under the title, and the real controls the plate omits (model select,
   settings, export, sidebar).
3. **Tool line.** Same shape (`$ cmd` … `OK · 1 LINE · COPY`), but the app adds the clipped cwd, the
   `why:` line and an expandable output band, because those states exist.
4. **Turn stamps.** The plate stamps the model name on the agent turn; the app stamps the clock on
   both, per the original brief ("timestamp flush right").
5. **Empty state.** The plate puts the figure to the right; the app centres plate and caption (Phil's
   micro-polish call), and adds the numbered starters and the live state footer.
6. **Composer.** The plate has only `Message` and `send →`; the app adds the agent switch, the mic,
   the voice menu and the speaking strip, since those features exist.
7. **Stats size.** Plate 9px; app 11px tabular with the sparkline from the third measured turn.
8. **Night.** The plate is paper only; night exists only in the app.

## Header row

The title row is now two text controls and nothing else: `CHATS` on the left (tracked caps, 44px,
still `aria-label="Toggle conversations sidebar"`) and `MORE` on the right (`aria-label="More
actions"`); the title is mono at 12px with the `● WARM · <model>` line under it. The model picker,
per-chat settings and the export menu moved into the `more` sheet — portalled to the body so it stacks
above the composer and the drawer — keeping their own labels (`Select model`, `Chat settings`,
`Export chat`). No square glyph box, no chevron beside a chip, no second icon shape; there are no
model download/delete actions in the web app to move, so nothing was orphaned. Frames `01`, `03`,
`03b`, `03c` (the sheet itself) and `21c` confirm the row is quiet in both palettes.

The composer's agent control is a word again — `AGENT ○` off, `AGENT ●` on in vermilion — and the mic
reads `MIC ◉` at rest, `MIC ■` while listening, so neither state depends on colour or a lone glyph;
every inline copy affordance (tool card, code block) is lowercase `copy` with the same underline,
while `BASH`, `USAGE CHART`, `PENDING APPROVAL` and the stats stay tracked caps. Gates: 36 PASS,
25 frames; `01` and `07` re-viewed.

## Embedded chrome and the wide composer

On the device the native panel and the page were each printing a masthead: `OMDROID · AGENT · 06:22`
from the app, then the page's own `OMDROID` + clock. `src/lib/embed.ts` now decides from one place —
an explicit `embed` flag wins (`embed=1` hides the page masthead, `embed=0` keeps it), and with no
flag the `window.OmdroidVoice` bridge means embedded. That precedence is deliberate: the bridge is a
voice capability, and the harness stands one up for its voice frames, so the flag is what lets a
standalone frame exist; it also gives a host that wants the page's own chrome a way to say so. The
real app passes no flag and is detected by the bridge the mic already uses. Embedded, the page keeps
`CHATS`, the title, `● WARM · <model>` and `MORE`; a browser tab with neither signal keeps the full
masthead (`F7` pins the matrix; `01b-embed-paper` is the embedded frame).

At tablet width the stacked composer put the input on its own line and pushed the mic and `SEND →`
below the fold. `@media (min-width: 820px)` makes `.composer-box` a wrapping row: the input takes the
free column (`flex: 1 1 320px`), `.composer-bar` sits beside it, and the voice strip, voice panel and
the `LOOPBACK ONLY / ENTER SENDS` foot span the full width beneath. `verify:screens` now shoots the
tablet's CSS size at dpr 2 (`18b-wide-composer-paper`, 1252×1128 → 2504×2256) and asserts that
`SEND →` and the mic are within 8 px of the input's centre line, fully inside the composer and the
viewport, and that the input's right edge stops before the control column.

## The plate is never switched off

On the unfolded tablet the signature figure was missing entirely: `src/styles.css` had two rules
that hid it — `@media (max-height: 720px) { .welcome-card .figure { display: none } }` and the
tiny-phone block's `.manifesto, .figure { display: none }`. At 613 CSS px tall the unfolded tablet
hit the first one, so the one thing Phil was looking at was the one thing turned off. Both rules are
gone; the empty state now fits instead:

- **The grid steps down with the viewport, the glyph size does not.** `HalftoneFigure` renders 34×50
  normally, 20×34 on a short phone (`max-height: 720px and max-width: 819px`) and 15×28 on a very
  short one (`max-height: 660px`), so the sphere stays legible and the starters stay above the fold.
- **At width the plate moves beside the manifesto.** Above 820px `.welcome-card` is a two-column
  grid (display + manifesto left, figure right, starters full width), which is how the full 34×50
  plate still fits at 890×613 — verified in `02d-empty-890x613-paper`.
- **Short viewports pay in rhythm, not content:** the manifesto, figure margin and starter padding
  tighten under `max-height: 720px`, and on a short phone the headline drops to 28px and the
  manifesto to 13px so the whole card lands without a scroll (`02c-empty-360x640-paper`).

**One margin for the page.** Above 820px the masthead, the title row, the thread column and the
composer box all share one 720px column centred inside the main stage, so the row, the turn labels,
the tables and the composer start on the same axis (the page's own sidebar, when docked, is part of
the main stage's width, so the axis holds there too). On the phone the topbar's 10px and the thread
viewport's 12px were the last strays: both now use `--margin` (16px), matching the composer.

**The stats line keeps its actions.** `.msg-footer` wrapped, so a wide stats line plus the sparkline
could push `copy`/`regenerate` onto a second row at tablet width; the footer is `nowrap` now, the
meta takes the free space (`flex: 1 1 auto`) and the actions never shrink (`flex: 0 0 auto`). In the
harness at 890×613 the actions measured present before the change, so this is a hardening plus a
guard rather than a reproduced disappearance: `verify:screens` now asserts, at 890, that every
action bar has width, that its buttons have width, and that its right edge stays inside the column.

**The regression guard.** The empty state is now checked at four viewports — 411×892, 360×640,
384×896 and 890×613 — for the plate's computed `display` never being `none`, a height above 20px, a
halftone of at least 300 glyphs, the starters finishing above the composer, and the headline not
opening above the viewport's top edge. New frames: `02d-empty-890x613-paper`,
`02e-empty-384x896-paper`, `01c-chat-890x613-paper`.

## Composer affordances

Phil on 0.1.16: "I'd like to make the inputs and buttons at the bottom more obvious." The composer
previously rendered bare text and glyphs (`Message`, `AGENT ○`, `MIC ◉`, `▴`, `SEND →`) with no
field boundary and an `opacity: 0.4` disabled send button (~2.58:1 on paper), so at phone width it
read like a caption.

The composer now reads as explicit interactive controls inside the same editorial system (paper,
ink, one vermilion accent, square hairlines, JetBrains Mono, no shadows, no gradients, no rounded
pills, no icon font):

1. **The field (`.composer-input`).** 1 px solid ink hairline (`--control-border`) on paper, 13×14 px
   inner padding, 48 px single-row height (`line-height: 20px`, `minRows={1}`), visible `--ink`
   caret, and `--ink-3` placeholder (`opacity: 1`) clearly distinct from `--ink` typed text. On
   focus, the field lifts to `--field-focus`, its border steps up to 2 px solid `--ink` with padding
   compensated by 1 px (`12×13 px`, still ≥ 12 px) so total height stays 48 px with **0 px layout
   shift** on focus and on the first typed character, and a 2 px vermilion focus ring (`outline: 2px
   solid var(--accent); outline-offset: 2px`) frames the field.
2. **Primary action (`SEND →` / `STOP ■`).** Ready `SEND` is a filled `--ink` block (84×44 px min)
   with `--paper` label and `→`. Disabled `SEND` is a transparent 1 px hairline ghost (`opacity: 1`,
   `--control-disabled-border`, `--ink-3` text) — visibly disabled without fading below 3:1. Pressed
   (`:active`) and `data-sent="true"` invert to a tinted surface with a 2 px `--ink` border, and
   streaming swaps to a hollow 2 px `--ink`-bordered `STOP ■` block of the same 84×44 px footprint —
   all distinguishable in greyscale without colour alone.
3. **Mic and voice options.** The mic is a bordered 64×44 px control whose text, border and fill all
   name its state (`src/lib/composer.ts`): idle `MIC` (hollow 1 px border), listening `MIC ■` (filled
   `--accent-ink` with `--paper` text and 2 px `--ink` border), streaming `…` (disabled 1 px ghost,
   `opacity: 1`). The voice options button (`▴` / `▾` when open) grew from 30 px to a true 44×44 px
   bordered control; the stop-speaking button keeps a bordered 44×44 px box.
4. **Agent toggle (`#agent-mode-toggle`).** Bordered 44 px control preserving `role="switch"` and
   `aria-checked`: hollow 1 px border with `AGENT ○` off, 2 px `--ink` border + `--field-on` wash +
   bold text + vermilion `●` when on, and 1 px ghost when disabled during streaming.
5. **Structure and guardrails.** A 1 px `--hair` rule separates the field from the control row
   (horizontal below 820 px; vertical in the one-row 720 px wide layout at ≥ 820 px). `LOOPBACK
   ONLY` / `ENTER SENDS` sit demoted below the controls at 9 px `--ink-3` (still ≥ 4.5:1). The
   keyboard-inset `transform: none !important; animation: none !important` guardrail, reduced-motion
   rules, `window.OmdroidVoice` gating, ARIA labels, Enter/Shift+Enter/Esc shortcuts and `?embed`
   handling are unchanged. Short-phone padding under `max-width: 640px and max-height: 700px` was
   placed after the 640 px mobile block so `360×640` keeps the empty-state plate and starters above
   the taller bordered composer without scrolling, and mobile `.thread-viewport` padding tightened to
   `12px 16px 16px` so a two-turn chat still opens unclipped at `412×892`.

### Measured composer contrasts (live Chromium `getComputedStyle`, WCAG 2.x)

| pair | paper | night | floor |
| --- | --- | --- | --- |
| field & idle control border vs page (`--control-border`) | **5.96:1** | **6.57:1** | ≥ 3.0:1 |
| idle control label vs page (`--ink`) | **16.54:1** | **15.89:1** | ≥ 4.5:1 |
| focused field border vs page (`--ink`) | **16.54:1** | **15.89:1** | ≥ 3.0:1 |
| typed text on focused field (`--ink` / `--field-focus`) | **17.90:1** | **14.95:1** | ≥ 4.5:1 |
| placeholder on paper / focused field (`--ink-3`) | **4.82:1** / **5.22:1** | **5.33:1** / **5.02:1** | ≥ 4.5:1 |
| 2 px vermilion focus ring vs page / focused field (`--accent`) | **3.72:1** / **4.03:1** | **6.30:1** / **5.93:1** | ≥ 3.0:1 |
| disabled `SEND` border vs page (`--control-disabled-border`) | **3.98:1** | **4.08:1** | ≥ 3.0:1 |
| disabled `SEND` text vs page (`--ink-3`) | **4.82:1** | **5.33:1** | ≥ 4.5:1 |
| ready `SEND` fill / text / `→` (`--paper` on `--ink`) | **16.54:1** | **15.89:1** | ≥ 4.5:1 |
| pressed `SEND` text (`--ink` on `--field-press`) | **13.48:1** | **10.86:1** | ≥ 4.5:1 |
| `STOP ■` text / border (`--accent-ink` / `--ink` on page) | **5.17:1** / **16.54:1** | **6.30:1** / **15.89:1** | ≥ 4.5:1 / ≥ 3.0:1 |
| `MIC ■` listening text / border (`--paper` on `--accent-ink` / `--ink`) | **5.17:1** / **16.54:1** | **6.30:1** / **15.89:1** | ≥ 4.5:1 / ≥ 3.0:1 |
| `MIC …` streaming border / text | **3.98:1** / **4.82:1** | **4.08:1** / **5.33:1** | ≥ 3.0:1 / ≥ 4.5:1 |
| `AGENT ●` on text / dot (`--ink` / `--accent` on `--field-on`) | **14.68:1** / **3.30:1** | **12.89:1** / **5.11:1** | ≥ 4.5:1 / ≥ 3.0:1 |
| demoted microcopy (`LOOPBACK ONLY` / `ENTER SENDS`, `--ink-3`) | **4.82:1** | **5.33:1** | ≥ 4.5:1 |

### Gates

- `npm run typecheck` — clean.
- `npm run build` — CSS 39.51 kB (gzip 7.31 kB), JS 871.09 kB (gzip 262.47 kB), fonts 78.65 kB.
- `npm run verify` — **41 PASS, 0 FAIL, 0 SKIP** (was 37; added **F8** field boundary/padding/height/focus ring, **F9** ≥ 44×44 px bordered controls & state helpers, **F10** WCAG contrast matrix across paper + night including disabled send ≥ 3:1, **F11** no shadows/gradients/pills + inset/motion/ARIA guardrails).
- `npm run verify:screens` — **55 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-composer/` (30 existing + 24 new `c-{384x896,411x892,890x613}-{01-idle,02-focused,03-typing,04-agent-on,05-listening,06-streaming,07-disabled-send,08-keyboard-open}-paper.png` + `21d-composer-night-active.png`), requests outside origin: none, asserting 0 px shift on focus and first character, ≥ 44×44 px controls with no pairwise overlap, 720 px wide alignment, and live WCAG contrasts in both themes. All 24 new state frames, the night active frame, and the affected existing frames (`01`, `02c`, `02d`, `02e`, `15`, `16`, `18`, `18b`, `21c`) were viewed and verified.

**Voice options trigger (follow-up).** Kept the dedicated menu button rather than folding options into `MIC` — all four controls (`AGENT`, `MIC`, `VOICE ▴`, `SEND →`) fit on one uncrowded row down to 360 px (and all five with stop-speaking at 412 px), keeping tap-to-dictate direct. The lone triangle is now labelled `VOICE ▴` / `VOICE ▾` (`voiceMenuControlState` in `src/lib/composer.ts`, preserving `aria-label="Voice options"` and `aria-expanded`), stepping on open to a 2 px `--ink` border, `--field-on` wash (14.68:1 paper / 12.89:1 night), bold underlined `VOICE` and `▾`. Gates after follow-up: `typecheck` clean, `build` ok (CSS 39.85 kB / gzip 7.33 kB, JS 871.33 kB / gzip 262.53 kB), `verify` **42 PASS, 0 FAIL, 0 SKIP** (`F12` added), `verify:screens` **55 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-composer-v2/` (asserting single-row fit and open-state fill/underline/contrast; viewed `c-411x892-{01,03,05}`, `c-384x896-08`, `15`, `16`, `18`, `c-890x613-01` and `21d`).

## Agent mode always on

Phil's instruction: *"Agent mode should be on all the time. There should be no option to turn it off."*

### What `agentMode` gated and how it was removed

Every branch that assumed agent mode could be off was audited and removed rather than left unreachable:

1. **Composer toggle (`#agent-mode-toggle` / `.agent-switch`).** Previously rendered `AGENT ○/●` with `role="switch"` and `aria-checked` inside `.composer-bar__left`. Removed from `src/components/ChatThread.tsx` (along with the `agentMode`/`onToggleAgentMode` props and `.composer-bar__left`/`.composer-bar__right` wrappers), deleted `AgentControlDescriptor` and `agentControlState()` from `src/lib/composer.ts`, and deleted all `.agent-switch*` rules from `src/styles.css`.
2. **Stream request payload (`POST /api/chat/stream`).** Previously passed `agent: agentMode` from `App.tsx` (`runStreamTurn`). Hardcoded unconditionally to `agent: true`. The proxy (`qwen-demo-server.py`) still accepts `agent: false` on direct API calls so the protocol suite (`P1`–`P4`) continues to cover the plain SSE path, while the web app never turns agent mode off.
3. **Agent system-prompt prefix warm-up (`warmAgentPrefix()`).** Previously fired lazily inside `handleToggleAgentMode` / `handleConfirmAgentIntro` when switching agent mode on. Now called unconditionally once during `App.tsx`'s initial mount load.
4. **First-time Agent Intro dialog & `/api/prefs` (`agent_intro_seen`).** Previously gated toggling agent mode on via `AgentIntroDialog.tsx`, `fetchPrefs()`, `updatePrefs()`, and `UiPrefs`. Deleted `src/components/AgentIntroDialog.tsx`, removed `agentMode`, `agentIntroSeen`, `agentIntroOpen`, `handleToggleAgentMode`, `handleConfirmAgentIntro`, and the `/api/prefs` calls from `App.tsx`, removed `fetchPrefs`/`updatePrefs` from `src/lib/api.ts`, removed `UiPrefs` from `src/lib/types.ts`, and deleted `.intro-lead`/`.intro-list*` CSS. Per-command execution still pauses on `ToolCard` for explicit `APPROVE`, `DENY`, or `AUTO-RUN THIS CHAT`.
5. **Empty-state agent starter prompt (`Check disk space & kernel`).** Previously behind `{agentMode && ...}` with `.suggestion-chip--agent`. Now rendered unconditionally as the third `.suggestion-chip`, with `.suggestion-chip--agent` deleted from `src/styles.css`. To keep all three starters plus the halftone plate above the fold at `360×640` with zero scroll, the short-phone block (`@media (max-width: 640px) and (max-height: 700px)`) tightened the empty-state display headline to 24 px and reduced manifesto/figure/starter spacing slightly.
6. **Verified not gated by `agentMode`.** `ToolCard` rendering (always renders any `tool` part), `AutoRunBanner` (keyed on `activeChat.auto_run`), composer placeholder (already `Message` / `Speak now…` with no agent variant), and `src/lib/storage.ts` (never held an agent storage key).

### Three-control composer row balance

With `AGENT` removed, `.composer-bar` directly holds `MIC`, `VOICE ▴/▾`, and `SEND →`/`STOP ■` (plus the 44×44 px stop-speaking button when TTS is active):

- **Phone / narrow (`< 820 px`, covering 360, 384, and 411 px):** the three controls fill the full row edge-to-edge with `gap: 8px` and `height: 44px` — `MIC` (`flex: 1 1 0; min-width: 60px`), `VOICE ▴` (`flex: 1 1 0; min-width: 72px`), and `SEND →`/`STOP ■` (`flex: 1.35 1 0; min-width: 84px`), giving the primary action honest visual weight while keeping every target ≥ 44×44 px (`360 px` row: ~93 / 93 / 126 px; `384 px`: ~100 / 100 / 136 px; `411 px`: ~108 / 108 / 147 px). When `window.OmdroidVoice` is absent, `.send-btn:only-child` / `.stop-btn:only-child` falls back to `flex: 0 0 auto; min-width: 120px; margin-left: auto`.
- **Wide / tablet (`≥ 820 px`, 720 px column at 890 px and 1252 px):** `.composer-line` takes `flex: 1 1 300px` beside the vertical hairline and fixed `flex: 0 0 auto` controls (`MIC` `min-width: 68px`, `VOICE ▴` `min-width: 82px`, `SEND →`/`STOP ■` `min-width: 92px`), all 44 px tall on one aligned row.

### Gates

- `npm run typecheck` — clean.
- `npm run build` — CSS 38.67 kB (gzip 7.23 kB, down from 39.85 kB), JS 867.53 kB (gzip 261.65 kB, down from 871.33 kB), fonts 78.65 kB.
- `npm run verify` — **43 PASS, 0 FAIL, 0 SKIP** (was 42; updated `F9`–`F11` for the 3-control bar and added **F13**: asserts `AgentIntroDialog.tsx` is deleted, no `role="switch"`/`aria-checked`/`AGENT` control exists in the composer, `agent: true` and `warmAgentPrefix()` are unconditional in `App.tsx`, no `fetchPrefs`/`updatePrefs`/`UiPrefs`/agent storage key/dead CSS remain, and the 3rd starter is unconditional).
- `bash verify/static-checks.sh` — clean (`dangerouslySetInnerHTML: src=0`, gzip total 347019 B).
- `npm run verify:screens` — **54 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-agent-always-on/` (29 existing frames without the deleted `06-agent-intro-paper` + 24 `c-{384x896,411x892,890x613}-{01-idle,02-focused,03-typing,04-voice-open,05-listening,06-streaming,07-disabled-send,08-keyboard-open}-paper.png` + `21d-composer-night-active.png`, `0` requests outside origin). Hard assertions now fail if any `AGENT` control or intro dialog appears in the composer, verify 3 unconditional empty-state starters at all four viewports, verify a shell question raises a `ToolCard` approval directly without toggling, verify single-row edge-to-edge fill with ≥ 44×44 px targets at 360, 384, and 411 px, and re-verify every paper and night composer contrast pair (`field-border-rest` 5.96 / 6.57, `control-text-rest` 16.54 / 15.89, `voice-menu-open-text` 14.68 / 12.89, `disabled-send-border` 3.98 / 4.08, `disabled-send-text` 4.82 / 5.33, `focus-ring-on-paper` 3.72 / 6.30, `send-ready` 16.54 / 15.89, `mic-listening-text` 5.17 / 6.30, `stop-text` 5.17 / 6.30). Visually viewed all 8 `411×892` composer frames, `18-chat-360x640-paper`, `02c-empty-360x640-paper`, `c-384x896-01-idle-paper`, `c-890x613-01-idle-paper`, `c-890x613-04-voice-open-paper`, `02d-empty-890x613-paper`, `07-agent-approval-pending-paper`, `16-voice-speaking-paper`, and `21d-composer-night-active`.

## Sidebar icon, edge swipe, and final-answer speech

1. **Three-hairline CSS sidebar icon (`HeaderBar.tsx`, `styles.css`).** Replaced the `CHATS` word in `.chats-btn` with three horizontal CSS rules (`14 × 1.5 px`, `3 px` gap, no font glyph and no `U+2630`) inside a square `44 × 44 px` `1 px solid var(--control-border)` control (`5.96:1` paper / `6.57:1` night). Preserved `aria-label="Toggle conversations sidebar"` and added `aria-expanded={sidebarOpen}`. The open state is readable without colour: `.chats-btn--open` keeps its hairline border (`var(--ink)`), adds `--field-on` wash (`14.68:1` / `12.89:1` bar contrast), and shifts the three bars to `14 / 8 / 11 px` (shortening the middle bar). Both `.chats-btn` and `.chats-icon__bar` sit inside `@media (prefers-reduced-motion: reduce)` (`transition: none !important`). Also restored `padding: 0 var(--margin)` on `.thread-viewport` at `≥ 820 px` so docked desktop widths between `901` and `1000 px` keep the same 16 px margin as the header and composer.
2. **Left-edge swipe drawer gesture (`src/lib/drawerGesture.ts`, `App.tsx`, `Sidebar.tsx`).** Implemented as a pure pointer-event state machine wired to `window` `pointerdown`/`pointermove`/`pointerup`/`pointercancel` on narrow viewports (`≤ 900 px`):
   - **Settled thresholds:** `DRAWER_EDGE_ZONE_PX = 24` (left edge zone to arm open), `DRAWER_COMMIT_DISTANCE_PX = 8` (deadzone before committing or cancelling), `DRAWER_TRAVEL_THRESHOLD_PX = 40` (minimum horizontal travel to open/close), `DRAWER_HORIZONTAL_RATIO = 1.2` (`|dx| >= |dy| * 1.2` checked both at commit and release).
   - **Guards & completion:** never arms outside `24 px`, on docked desktop, while a modal dialog is open, on editable inputs, or inside horizontally scrollable containers (`overflow-x: auto|scroll` with `scrollWidth > clientWidth + 1`, covering `.md-code-pre`, `.md-table-wrap`, and `.tool-card__output-pre`). Vertical drags cancel immediately at `8 px`; live finger tracking applies `translateX` only when `prefers-reduced-motion` is not `reduce`, and always clears inline transforms on release/cancel/blur so the drawer never rests half-open. A one-shot capture-phase `click` suppressor after a committed drag prevents a leftward close-swipe over a sidebar row button from firing that button's click. `Escape` and backdrop clicks keep closing the drawer; no `systemGestureExclusionRects` or `pointerdown` `preventDefault()` are used, leaving Android's OS back gesture intact (`touch-action: pan-y` on `.thread-viewport`/`.sidebar--drawer`/`.scrim` and `pan-x pan-y` on code/table scrollers).
   - **What the harness can and cannot prove about a real finger:** headless Chromium proves exact pointer threshold math, edge-zone gating, mid-screen and vertical-drag rejection, code-block scroll non-stealing, mirror close without triggering row buttons, `Escape`, and reduced-motion snap; it cannot emulate Android's OS-level back-gesture bezel arbitration, touch slop / palm rejection, multi-touch hand-offs, or WebView scroll-physics inertia on physical glass.
3. **Final-answer-only speech and guarded `setWorking` (`src/lib/voice.ts`, `App.tsx`, `ChatThread.tsx`).** Removed per-token `chunker.add(ev.text)` / `speakText` inside `onEvent`; nothing is read aloud while streaming. Added pure functions `extractSpeakableText()` (strips closed/stray-closing/unclosed `<think>`/`<thinking>`/`<thought>`/`<reasoning>`, fenced backtick/tilde code blocks, markdown syntax, link URLs, images, and table pipes while keeping inline-code words and `snake_case`) and `speakableAnswerFromParts()` (ignores tool cards, notices, and any pre-tool narration, speaking only trailing prose after the last tool card and returning `''` for tool-only or code-only replies). On settle (`settledOk && sameChat`), `speakFinalAnswer()` feeds the clean answer once through `SpeechChunker`. Wrapped streaming with `setVoiceWorking(true)` on start and `setVoiceWorking(false)` on settle/stop/hide, guarded with `typeof bridge.setWorking === 'function'` so older native builds no-op without throwing. Also fixed `ChatThread.tsx` to call `api?.setText(committed)` before `send()` when `sendOnFinal` fires without a prior partial transcript.

### Gates

- `npm run typecheck` — clean.
- `npm run build` — CSS 39.76 kB (gzip 7.44 kB), JS 874.39 kB (gzip 263.78 kB), fonts 78.65 kB.
- `npm run verify` — **47 PASS, 0 FAIL, 0 SKIP** (was 43; added **F14** CSS 3-hairline sidebar icon & open-state bar shift/contrast, **F15** edge-swipe threshold/scroll-guard/snap unit tests, **V4** `extractSpeakableText` & `speakableAnswerFromParts` unit tests, **V5** guarded `setWorking` + real proxy/stub stream with reasoning & tool result speaking only final answer).
- `bash verify/static-checks.sh` — clean (`dangerouslySetInnerHTML: src=0`, gzip total 349295 B).
- `npm run verify:screens` — **59 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-sidebar-and-speech-v2/` (0 external requests; adds live pointer swipe open/close/rejection/reduced-motion checks, end-to-end `voice-final-only` speech + `setWorking([true, false])` browser verification, and 5 new frames: `drawer-closed-411x892-paper`, `drawer-open-411x892-paper`, `drawer-closed-384x896-paper`, `drawer-open-384x896-paper`, `drawer-icon-open-paper`). Visually inspected all 5 new frames plus `11-desktop-docked-paper`, `01b-embed-paper`, `01c-chat-890x613-paper`, `18-chat-360x640-paper`, and `21c-chat-night`.

## Human vs agent turn distinction and streaming working mask

1. **Subtle human vs agent turn surfaces (`src/styles.css`).** Human turns (`.msg-row--user`) carry a ~4 % ink-over-paper field wash (`--user-turn-bg: #ece8e2` on paper, `#161514` on night) inset to the gutter with a `1 px solid var(--ink-3)` left rule (`border-top/right/bottom: 0; border-radius: 0; box-shadow: none; padding: 10px 12px 2px 12px`). Agent turns (`.msg-row--assistant`) stay bare paper/charcoal (`background: transparent`) with no fill or left rule. Both keep the `01 — YOU` / `02 — AGENT` labels and turn hairlines. Measured live WCAG 2.x contrasts (all ≥ 4.5:1 AA):
   - **Paper (`#ece8e2` user / `#f2efe9` agent):** user body/actions `--ink` **15.56:1**, label/time `--ink-2` **5.60:1**, `--ink-3` **4.53:1**; agent body `--ink` **16.54:1**, label/meta `--ink-2` **5.96:1**, `--ink-3` **4.82:1**.
   - **Night (`#161514` user / `#0c0c0d` agent):** user body/actions `--ink` **14.82:1**, label/time `--ink-2` **6.12:1**, `--ink-3` **4.97:1**; agent body `--ink` **15.89:1**, label/meta `--ink-2` **6.57:1**, `--ink-3` **5.33:1**.
2. **Working mask with `THINKING >` disclosure (`src/lib/workingMask.ts`, `src/lib/ascii.ts`, `src/components/Ascii.tsx`, `src/components/ChatThread.tsx`, `src/App.tsx`).** While an assistant turn is streaming and before final answer text exists (TTFT wait, `<think>`/`<thinking>`/`<thought>`/`<reasoning>` streams, in-progress ` ```json ` / ` ```sh ` tool fences, or running/completed intermediate tool steps), `<WorkingPanel />` replaces the hidden stream with a hairline band carrying a `3 × 13` pure-ASCII animated wave (`workingFigure()` in `src/lib/ascii.ts`, `HALFTONE_RAMP` glyphs only), vermilion live dot, tracked-caps `WORKING`, tabular elapsed seconds, and a `44 px` `THINKING >` / `THINKING ▾` disclosure button (`aria-expanded`). Default collapsed, stored per-chat in React state (`thinkingOpenByChat`, never written to `localStorage`). Pending-approval `ToolCard`s stay visible beneath the panel so approvals are never hidden; completed/running tool cards, notices, and extracted thinking render inside `.work-mask__body` when expanded. The moment the first final-answer character arrives, `analyzeWorkMask().shouldMask` flips false, `<WorkingPanel />` unmounts with zero delay, and the answer streams normally (with `<think>` blocks stripped from display). `<WorkingFigure />` follows the exact motion budget as `HalftoneFigure`: `8 fps`, direct `preRef.current.textContent` writes only, no rAF/WebGL/filters, pauses on `document.hidden`, and freezes byte-identically on frame 0 under `prefers-reduced-motion: reduce`.

### Gates

- `npm run typecheck` — clean.
- `npm run build` — CSS `42.41 kB` (gzip `7.79 kB`), JS `880.38 kB` (gzip `265.47 kB`), fonts `78.65 kB`.
- `npm run verify` — **50 PASS, 0 FAIL, 0 SKIP** (was 47; added **F16** user vs agent turn surfaces & full AA contrast matrix in both themes, **F17** working-mask classifier / post-answer & settled collapse / per-chat non-persisted state, **F18** `workingFigure` 8 fps / 3×13 pure ASCII / `textContent`-only / reduced-motion budget).
- `bash verify/static-checks.sh` — clean (`dangerouslySetInnerHTML: src=0`, gzip total `351314 B`).
- `npm run verify:screens` — **65 frames** into `~/.hermes/cache/scratch/r20-ascii/frames-tone-and-mask-v2/` (`0` external requests; live audits of both turn surfaces in paper & night, working mask collapsed + animated ASCII + expanded disclosure + answer streaming with `THINKING >` still collapsed + settled turn keeping tools/thinking collapsed until opened + per-chat default collapse + reduced-motion byte-identical hold). Visually viewed `turns-paper-411x892`, `turns-night-411x892`, `work-mask-collapsed-paper`, `work-mask-expanded-paper`, `work-mask-answer-paper`, `work-mask-settled-paper`, `07-agent-approval-pending-paper`, `09-keyboard-open-paper`, and `11-desktop-docked-paper`.

**Follow-up (settled collapse & streaming MIC label).** Completed/running tool cards and thinking blocks now stay collapsed under the same `THINKING >` row (`.work-mask--settled`) after the answer begins and after the turn settles — no bare tool cards re-expand into the thread unless the user opens `THINKING >` (`HiddenToolPart` suppresses bare tool rendering inside `MessagePrimitive.Parts`, while pending approvals remain visible directly beneath the row). Also updated `micControlState(false, true)` so the disabled streaming mic renders the real `MIC` label in its hairline-ghost disabled state instead of `…`, while preserving `window.OmdroidVoice` gating when no bridge exists.
