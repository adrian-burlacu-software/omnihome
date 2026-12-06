# r20 · ASCII UI restyle — report

The agent chat (`rootfs/overlay/etc/phoshdroid/ai/web`) is now drawn as a phosphor terminal:
monospace everywhere, box-drawing glyphs as real structure, messages framed with a left rail and
stamped `[21:04:12]`. Behaviour, accessibility roles and the harness are unchanged; the harness
gained one check and four frames (listed at the end).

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
