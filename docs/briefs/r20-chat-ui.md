# r20 stream B — chat UI: tidy, ChatGPT-baseline features, voice controls

Read `docs/briefs/r20-COMMON.md` first. You own the whole web bundle; you do not touch Kotlin.

Worktree `<repo>-r20-ui`, branch `feat/agent-chat-ui`, PR into `r20/integration`.

## Inventory first (half a page, in the report)

The UI is already substantial: `@assistant-ui/react` thread + composer primitives, `react-markdown` +
GFM, sidebar with chats from `/api/chats`, SSE streaming via `src/lib/sse.ts`, tool cards, export,
settings, a headless verify harness. Before changing anything, list what already exists against a
ChatGPT-class baseline and mark each missing item you will add. Do not rebuild working parts.

## 1. Tidy the UI

- Spacing, type scale, colour and elevation consistent with the rest of Omdroid (read
  `src/styles.css` top-to-bottom first; it has the tokens already — extend them, don't fork them).
- Message layout: clear user/assistant distinction, comfortable line length on a 540-logical-px phone
  screen, no cramped bubbles, readable code blocks with horizontal scroll, visible focus states.
- States: empty conversation (starter prompts), engine warming, streaming, stopped, error with a Retry,
  no-model-yet; each with real copy, not a spinner alone. Sidebar collapsed/expanded must not jump.
- Keep the bundle budget honest: `bash verify/static-checks.sh` must stay green (size, no CDN/font/analytics).

## 2. ChatGPT-baseline features (add what the inventory shows missing)

Regenerate the last answer; edit a previous user message and resend from there; copy answer/user text;
copy on every code block; stop generation (already shipped — verify); scroll-to-bottom button with a
"new content" hint; conversation rename and search in the sidebar; new-chat flow that cannot race a
streaming turn; model + token + tok/s + time-to-first-token footer for the last answer; streaming caret;
keyboard shortcuts (send, newline, stop, new chat) that do not fight the on-screen keyboard.

## 3. Voice controls (consume, don't implement)

Implement exactly the contract in COMMON, against `window.OmdroidVoice`, with a graceful fallback when
it is absent (plain browser): hide the controls, ship nothing broken. Provide

- `src/lib/voice.ts` — thin typed wrapper over `window.OmdroidVoice` + `window.__omdroidVoiceEmit`
  (single listener registration, event fan-out, no globals besides the documented ones).
- A mic button in the composer: press to listen, live partial transcript in the input, final text
  appended (or auto-sent when the "send on final" setting is on), a speaking indicator while the answer
  is read out, and a hands-free toggle: after a spoken answer finishes, listening reopens by itself.
- Stop rules: opening the mic calls `stopSpeaking()`; leaving the screen stops recognition; a new turn
  never queues speech for a stale answer.

## 4. Verify (do all of it, quote the numbers)

```
npm ci
npm run typecheck
npm run build
npm run verify                      # real proxy + scripted engine
npm run verify:screens -- --out <dir>   # then VIEW every screenshot and write one verdict line each
bash verify/static-checks.sh
```

Commit the rebuilt `index.html` + `assets/` (never hand-edit them). If a check needs a tweak to the
harness, that is allowed, but say so in the report and keep the assertions honest.

## Report

`docs/omarchy/r20-chat-ui.md`: the inventory table (exists / added), a compact visual verdict per
screenshot, the numbers from verify and static-checks, and what remains unverified without a device
(WebView rendering, on-screen keyboard behaviour, the native bridge).
