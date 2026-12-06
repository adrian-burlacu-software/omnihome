# r20 stream B — chat UI: tidy, ChatGPT-baseline features, voice controls

Branch `feat/agent-chat-ui`, PR into `r20/integration`. Everything below is the web bundle
(`rootfs/overlay/etc/phoshdroid/ai/web/**`) plus this report; no Kotlin, no manifest, no resources.
Host-side verification only — nothing was installed on or read from the phone.

## Inventory against a ChatGPT-class baseline

The surface was already substantial. "Exists" means it shipped on `43dee9c` and was not rebuilt;
"added" is what this round changed.

| Capability | Before | This round |
|---|---|---|
| SSE streaming with token deltas | exists (`lib/sse.ts`, `lib/timeline.ts`) | untouched |
| Stop generation | exists (`ComposerPrimitive.Cancel`) | same stop path, now also on <kbd>Esc</kbd> |
| Copy answer / copy prompt | exists (`ActionBarPrimitive.Copy`) | untouched |
| Copy on every code block | exists (`MarkdownRenderer`) | untouched |
| Edit a previous prompt and resend | exists (`ActionBarPrimitive.Edit` → `edit_index`) | untouched |
| Regenerate the last answer | exists (`ActionBarPrimitive.Reload`) | **added** a Retry button on a failed turn (message level) and on the error banner |
| Model + token + tok/s + TTFT footer | exists (`formatStatsBadge`, live metrics) | untouched |
| First-token indicator | exists | untouched |
| Streaming caret | **missing** | **added** — CSS `::after` on the last paragraph/list item of a streaming bubble |
| Scroll to bottom | exists (button hides at the bottom) | **added** a "New content" pill and a dot while a reply streams off-screen |
| Conversation rename / delete | exists (sidebar, with confirm) | untouched |
| Conversation search | **missing** | **added** — sidebar field, case-insensitive, all terms must match; <kbd>Ctrl/Cmd K</kbd> focuses it |
| Empty-state starters | exists (2 chips + agent chip) | **added** no-model state, engine-warming state, shortcut crib, "Start a new chat" |
| Error state with Retry | partial — text only, banner dismiss-only | **added** Retry on both, wired to reload the chat / the lists |
| New chat that cannot race a stream | partial — button disabled while streaming | **fixed** — button enabled, stops the turn first, and a turn epoch stops a settling turn from writing over the new chat |
| Message actions | always visible | hover-reveal on fine pointers; always visible on touch (safe fallback) |
| Keyboard shortcuts | Enter sends, Shift+Enter newline | **added** <kbd>Esc</kbd> stop, <kbd>Ctrl/Cmd K</kbd> search, <kbd>Ctrl/Cmd Shift O</kbd> new chat, <kbd>Ctrl/Cmd B</kbd> sidebar |
| Voice input, spoken replies, hands-free | **missing** | **added** — see below |

## Voice (consumes the COMMON contract, implements nothing native)

`src/lib/voice.ts` is the whole wrapper:

- `readVoiceBridge()` / `isVoiceAvailable()` — lazy lookup of `window.OmdroidVoice`; `available()`
  must answer `"1"`. Nothing is touched at module scope, so a plain browser and Node both import it.
- `installVoiceEmit()` — installs `window.__omdroidVoiceEmit` exactly once, validates each frame with
  `normalizeVoiceEvent`, drops unknown types and malformed JSON, and fans out to a `Set` of
  listeners (one bad listener cannot break the channel).
- `startListening()` fails soft (returns `false`, no bridge call) and calls `stopSpeaking()` first:
  opening the mic is a barge-in. `speakText()` trims and refuses empty text.
- `voiceErrorMessage()` maps the SpeechRecognizer codes the brief names (7/13 silence, 6/1 busy,
  9 permission, 12 unavailable) to sentences.
- `SpeechChunker` — sentence chunks at `.!?…` (min 12 chars so "Hi." does not ship alone), a hard
  240-character cap at a word boundary, and `cleanForSpeech()` strips fences, backticks, emphasis,
  links and heading/list markers before the text is queued to `speak()`.
- `markVoicePrompt()` / `consumeVoicePrompt()` — one spoken question speaks only its own answer.

Wiring in `App.tsx` / `ChatThread.tsx`:

- one subscription for the session; the transcript is written into the composer textarea through
  `aui.thread.composer().setText` (base text kept, partial appended, final committed on top);
- **send on final** (default on) sends the transcript the moment you stop talking, via the composer's
  own `send()` and a `markVoicePrompt()` so the answer is read aloud;
- **hands-free** (default off, persisted) reopens the mic after `speakDone`, but never while a turn
  is still streaming and never after an error;
- speaking indicator in the composer, `Stop speaking` while `speakStart` is outstanding;
- stop rules: a new turn calls `stopSpeaking()` before streaming; Stop and Esc stop speech and
  recognition; `pagehide` / `visibilitychange` end recognition and silence the speaker; a turn that
  settles after you opened another chat neither speaks nor writes;
- no bridge (a plain browser) hides the mic, the voice panel and the speaking button entirely.

Both prefs live in `localStorage` through `lib/storage.ts` (guarded, UI-only, no chat content) and are
toggled from an inline panel inside the composer — a popover there would have covered the transcript
(the first screenshot pass showed exactly that, so it was changed to the inline panel in frame 15).

## Tidy

Extends the existing tokens in `styles.css`; no fork, no new palette. Message layout and code
blocks unchanged apart from the caret; composer gains the voice controls (mic, options caret,
stop-speaking) inside the same bar, and the composer strip appears only while listening/speaking.
Search field, welcome states, error Retry, the voice panel and its switches are new rules on the
existing `--surface`/`--outline`/`--primary`/`--accent`/`--err-*` tokens, light and dark.

## Visual verdict — every frame `npm run verify:screens` produced (18)

| Frame | Verdict |
|---|---|
| 01-chat-dark | Clean: prompt bubble distinct, assistant card readable, code block + Copy, stats footer, mic and options caret in the composer. |
| 02-chat-light | Same hierarchy in light; borders and code block contrast hold. |
| 03-sidebar-open-dark | Search field sits under New chat, icon aligned with the placeholder, rows unchanged. |
| 03b-settings-sheet-dark | Unchanged; labels, slider and footer buttons clean. |
| 04-streaming-dark | Caret visible after the last token, live tok/s + TTFT, composer in Stop state. |
| 05-stopped-truncated-dark | Truncated badge + stats, Send restored, no caret left behind. |
| 06-agent-intro-dark | Unchanged, three bullets legible. |
| 07-agent-approval-pending-dark | Pending chip, why-line, command and the three decisions all legible with the mic present. |
| 08-agent-approval-pending-light | Light contrast on the pending chip and buttons holds. |
| 09-keyboard-open-dark | At 412×470 the composer is fully visible (box 370→460 of 470), one header row, controls reachable. |
| 10-desktop-docked-light | Docked sidebar, 820 px thread column, actions visible, composer breathing. |
| 10b-export-menu-copied-light | Menu right-aligned under Export, "Copied Markdown" feedback in place. |
| 11-desktop-docked-dark | Same in dark; no stray caret or overlay. |
| 12-message-actions-hover-dark | Actions visible over the message row; the frame is scrolled by the harness's `scrollIntoView`, not by the app. |
| 13-sidebar-search-dark | One row for "python", clear button present, focus ring on the field. |
| 14-voice-listening-dark | "Listening…" strip, live (pink) mic with a tap-to-stop square, partial transcript in the input. |
| 15-voice-menu-dark | Voice panel sits inline above the input: both switches, on/off states distinct, nothing covered. |
| 16-voice-speaking-dark | "Reading the answer aloud" strip, stop-speaking button, committed transcript left in the input. |

**Frame provenance.** The 18 verdicts above are from the run against the build before the
speech-guard fix (`index-BxuHY2oB.js`). After the fix the suite was re-run on the final bundle
(`index-BxSNRI0n.js`); all 18 frames re-rendered with the same layout — the CSS bundle is
byte-identical between the two builds and the only JS change is the speech flush guard — and six
frames (01, 04, 13, 14, 15, 16) were re-viewed with the same verdicts. The frames differ only in
volatile text (tok/s, clock times, the scratch path), which is why they are not byte-comparable.

## Numbers

Toolchain: Node 26.12.0, npm 12.2.1, `npm ci` clean (pinned lockfile).

```
npm run typecheck   tsc 5.9.3, 0 errors
npm run build       vite 6.4.6 — js 869,854 B raw / 259,906 B gzip
                    css 31,781 B raw / 6,166 B gzip, index.html 470 B / 308 B gzip
                    gzip total 266,380 B  (baseline 261,132 B: +5,248 B, +2.0%)
npm run verify      31 PASS, 0 FAIL, 0 SKIP   (baseline 27 PASS; +F1, V1, V2, V3)
npm run verify:screens
                    18 screenshots, page requests 20, outside origin: none
                    composer box top/bottom/innerHeight at 412×470: 370/460/470
                    sidebar search "python": 1 row; cleared: 5 rows
                    voice: bridge starts 1; committed transcript "and the kernel version "
                    message-actions opacity 1 -> 1 (this browser matches (hover: hover): false)
bash verify/static-checks.sh
                    forbidden strings: password 2 / login 0 / sign in 0 / api key 0 /
                    auth token 0 / telemetry 0 / analytics 0 — the 2 "password" hits are React's
                    input-type tables and are byte-identical to the shipped bundle (old: 2)
                    dangerouslySetInnerHTML: src 0, bundle 13 (React, unchanged)
                    eval( 0 · new Function 0 · serviceWorker 0 · sendBeacon 0 · WebSocket 0 · EventSource 0
                    localStorage in src: lib/storage.ts only (UI prefs, guarded)
                    http(s) strings: 4, all library doc/error text; none fetched
```

New checks: `F1` sidebar filter (all / case-insensitive / multi-term / no match), `V1` no bridge is
inert, `V2` one emit function fans out all six documented events in order, drops 2 junk frames and
holds the unsubscribe, `V3` sentence chunking + markdown stripping + the 240-character cap
(600 B sentence → 3 chunks).

## Harness changes (disclosed)

1. `verify/screens.mjs` installs a **stand-in** `window.OmdroidVoice` with
   `Page.addScriptToEvaluateOnNewDocument` before navigating, then drives the surface by calling
   `window.__omdroidVoiceEmit(...)` — the harness plays the native side. Without it the voice UI is
   correctly hidden and there is nothing to photograph.
2. `verify/screens.mjs` gained frames 12–16 and three printed measurements (hover opacity plus the
   `(hover: hover)` media-query answer, search row counts, voice bridge starts and the committed
   transcript). No existing assertion was weakened.
3. `verify/drive.mjs` gained F1/V1/V2/V3, importing `src/lib/voice.ts` and `src/lib/search.ts`
   directly. All 27 pre-existing checks are unchanged and still pass.

## Unverified without a device

- **The native bridge itself.** `window.OmdroidVoice` does not exist in a browser, so every voice
  frame here ran against the harness stand-in. Real `SpeechRecognizer` behaviour (partial cadence,
  final-vs-partial wording, codes, offline preference) and Android `TextToSpeech` chunking are
  unproven from the host.
- **Audio.** Nothing can be heard in a headless run: `speak()` reaching the bridge is asserted, the
  audio itself is not.
- **WebView specifics:** DOM storage off (prefs then fall back to in-memory defaults), clipboard
  fallback path, and the on-screen keyboard beyond the 412×470 emulation (the real keyboard is not a
  viewport resize).
- **Hover-reveal message actions** were not exercised: headless Chromium reports
  `(hover: hover) and (pointer: fine)` = false, so the rule stayed inert (opacity 1 → 1). On the
  device it also will not apply — touch keeps the actions visible, which is the intended fallback.
- **The no-model first-run state** was code-reviewed but not screenshotted; it needs a proxy with an
  empty catalogue, which the shared verify fixture does not provide.
- The engine-warming copy is driven by `engine_state`, which the stub engine reports as warm — the
  "Loading model…" path was not captured.
