# r20 · ASCII UI restyle

Restyle the Omdroid Agent chat web app so it looks like a beautifully typeset terminal —
"so good you can't believe it's ASCII". Behaviour, accessibility and the harness stay; only the
presentation changes, plus any markup needed to draw the ASCII chrome honestly.

## Where you are

- Worktree: `/home/phil/Development/personal/proot-post-r20-ascii`, branch `feat/ascii-ui`
  (off `r20/integration`). `node_modules` is installed.
- App: `rootfs/overlay/etc/phoshdroid/ai/web` — React + assistant-ui + react-markdown + lucide-react,
  plain CSS in `src/styles.css` (2,204 lines, light/dark via `prefers-color-scheme`), Vite build.
- Harness: `verify/drive.mjs` (`npm run verify`, 31 assertions incl. voice no-ops and chunking) and
  `verify/screens.mjs` (`npm run verify:screens`, headless Chromium over CDP, writes frames).
- It runs inside an Android WebView (in-process Termux:X11 host), **no network at runtime**, on a
  1080x2520 phone: ~411 CSS px wide, dark system theme by default. The composer is bottom-docked and
  the keyboard pushes it up.

## The direction (decided — execute it, do not re-litigate)

**Terminal-native, phosphor-lit, box-drawn.** Real type as structure, not clip-art.

- **Monospace everywhere.** Bundle an OFL mono as woff2 (JetBrains Mono or IBM Plex Mono — fetch it,
  vendor it under `src/fonts/`, ship its licence), weights 400/500/700 Latin subset only. A bundled
  font is required: the WebView's system mono is not guaranteed and there is no network at runtime.
  Keep a strong `--font-mono` fallback stack.
- **Palette.** Dark first: near-black with a green cast (`#05090a`–`#0a1210` surfaces), phosphor
  primary `#8dffb0`/`#4ade80`, amber `#ffb454` for root/approval affordances, cool cyan `#7dd3fc`
  for links, body text `#d7ffe5`. A "daylight terminal" light variant (warm paper `#f7f4ea`, ink
  `#16150f`, green ink `#0b6b3a`) behind `prefers-color-scheme: light`. Contrast must clear AA
  (4.5:1 body, 3:1 for large/UI text) — quote the pair you measured.
- **Box-drawn chrome.** Rules and frames built from `─ │ ┌ ┐ └ ┘ ├ ┤ ╭ ╮ ╰ ╯ ═ ║ ▸ ▾ ▌ █`. Build a
  `<Rule>` primitive that repeats `─` inside a clipped flex item with corner glyphs at each end, so
  it fills any width and stays real text. Header: `╭─ OMDROID AGENT ───────── 21:04 ╮`. Chat list:
  `┌ CHATS ─┐` with `├─` gutters and `▸` on the active row. Dialogs: `┌─ SETTINGS ─┐` with `╟──╢`
  separators. Composer: framed box with a `> ` prompt glyph.
- **Message craft.** User turns prefixed `> ` on an inset panel; assistant turns in a framed block
  with a left `│` rail and a `[agent]`/`[model]` tag; timestamps `[21:04:12]`. Streaming gets a
  blinking `▌` cursor. Code blocks and tables get ASCII frames (markdown renderer must keep working).
- **Stats line, from the real numbers the app already has.** `tok/s ▁▂▃▅▇ 9.2 · ttft 1.55s · 10 tok`
  — a block-element sparkline over recent turns, with a pure-ASCII fallback. Never invent numbers.
- **Controls.** Bracketed, text-first: `[AGENT:ON]`, `[SEND ⏎]`, mic as `[◉]`, with lucide icons only
  where they earn their place. Minimum 44x44 CSS px touch targets; nothing may be revealed by hover
  only (phones have no hover).
- **One signature moment, restrained.** An ASCII wordmark/eye in the empty state (must be crisp at
  411 px, hidden or reduced under ~380 px wide), a 300 ms highlight sweep on newly arrived messages,
  an ASCII spinner `[|] [/] [-] [\]` while streaming, and a very low-opacity scanline overlay
  (≤4%, `pointer-events: none`). No heavy blur/filter/gradient meshes: this renders in a WebView on a
  phone, and jank is a fail.
- **Rhythm and type.** 4/8 px spacing scale, consistent optical alignment of glyph frames, body ≥14
  px at 1.5 line-height, tabular numerals for stats. Long words and code must not overflow.

Anti-goals: emoji-led UI, fake window chrome with drop shadows on every panel, images, external
fonts/URLs at runtime, an ASCII wall that makes messages hard to read, anything that breaks the
keyboard-open layout or the 411 px width.

## What must not regress

- Every control and behaviour: send, stop, retry, edit, copy, regenerate, conversation search
  (`Ctrl/Cmd+K`), agent toggle, mic/hands-free/speaking strip (hidden when `window.OmdroidVoice` is
  absent — that rule stays), tool cards with approve/deny, settings dialog, agent intro dialog,
  auto-run banner, sidebar, empty states (no model, warming, shortcut hint), Esc-to-stop.
- Accessibility: roles/labels/aria attributes, focus rings that are visible on a phone, contrast AA.
- `npm run verify` must stay at 31 PASS / 0 FAIL. You may ADD assertions; never weaken one. If you
  change `verify/screens.mjs`, say exactly what you changed and why.
- Do not touch Kotlin, `qwen-demo-server.py`, or any file outside `.../ai/web` (plus the report).

## Gates you must run, and the frames you must look at

```
cd rootfs/overlay/etc/phoshdroid/ai/web
npm run typecheck && npm run build && npm run verify && npm run verify:screens
```

View every frame the screens pass writes (dark + light, empty, streaming, agent mode with a tool
card, settings, sidebar, search, error/retry, 360x640 small viewport). Iterate at least twice on
taste: your first pass is the baseline, the second pass is where it becomes good. Write a verdict
line per frame in the report, and name any frame you did not view.

## Deliverable

- Commits on `feat/ascii-ui`, then a PR into `r20/integration` (draft is fine), title
  `feat(proot): ASCII terminal restyle for the agent chat`.
- Report at `docs/omarchy/r20-ascii-ui.md`: the palette with measured contrast pairs, the font and its
  licence, bundle size before/after (the build prints it), the verify counts, one verdict line per
  frame, the list of states the harness cannot reach (real WebView, real keyboard, real bridge,
  audio), and anything you changed in the harness.
- Reply with: what you changed, the gates' exact counts, the frames' paths, and what you are least
  happy with.
