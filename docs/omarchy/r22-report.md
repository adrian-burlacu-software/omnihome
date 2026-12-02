# R22: the local agent — bundled engine, in-app models, streaming chat, shell tools

## What shipped

**The engine travels with the app.** `vulkan_tf` (64,903,464 bytes, sha256 `63f7d132…`, ARM aarch64,
Apache-2.0) now ships at `etc/phoshdroid/ai/bin/vulkan_tf` inside the APK, with a provenance README
naming upstream `ashhart/TensorFold` at `62352c0d`. `omdroid-ai.sh` searches that path first, then
`~/.local/bin`, then `/usr/local/bin`. This removes the failure the owner hit on the standalone app —
"engine binary not found" — and it removes the hand-built guest as a prerequisite.

**Models install from inside the app.** Both catalogue entries are pinned to a repo revision with a
complete file list: Qwen3.5-9B (11 files, 5,977,078,858 bytes) and Qwen3.5-2B (10 files, 1,749,087,341
bytes). Downloads are resumable (`Range` over `<file>.part`), land in `.staging/<dir>`, are verified
per-file by size and by sha256 where upstream publishes one, and become visible only through an atomic
rename. A foreground service carries progress and Cancel; a free-space gate refuses early; Wi-Fi-only
is the default; deleting an installed model is guarded while a session runs on it.

**Answers stream.** `/api/chat/stream` relays the engine's SSE frames as they arrive instead of
buffering the completion. At the measured ~4 tok/s a 200-token answer used to show nothing for ~50 s.
The page appends deltas, shows live tok/s and first-token time, and turns Send into Stop
(`AbortController`).

**The chat client is a local Open WebUI.** Server-side conversations with a sidebar (new, switch,
rename, delete), per-chat system prompt, temperature, max tokens and seed with a visible reset,
markdown rendering with per-block copy built from `createElement`/`textContent` only, copy / edit-and-
resend / regenerate, live and persisted stats, a truncated badge on stopped answers, and Markdown/JSON
export. No login, no accounts, no tokens — a grep for login/password/auth UI is a harness check.

**The model can use the shell.** An Agent toggle in the composer drives a prompted protocol (the
engine's native `tool_calls` path is `inkling2`-only; Qwen3.5 never receives a `tools` array). Each
command is shown as a card with Approve / Deny / Auto-run this chat; `AGENT_MAX_STEPS = 6`, 60 s per
command, 8 KB output kept head-and-tail, process-group kill on Stop, unprivileged `omarchy` only, and
policy blocks on `sudo` and `/etc/phoshdroid`. Every attempt is persisted as a `tool` message with
command, output, status, exit code and approval source.

**Cross-session launch fixed.** `LauncherActivity` decided on "is anything running", so opening Omdroid
after a TensorFold session forwarded into an X11 surface with no compositor behind it. The rule now
forwards only when `bootstrapCompleted && activeKind == DESKTOP`; cross-kind switches are serialised
through `SessionSwitchCoordinator`; `bootstrapCompleted` is cleared when a desktop session ends or is
replaced. `omdroid-ai.sh` honours `OMDROID_GPU` instead of silently overriding `VK_ICD_FILENAMES`.

**Renamed.** The standalone app is **Omdroid Agent** and the entry inside Omdroid is **Omdroid Agent**,
on every user-visible surface — labels, notification, download channel, progress and error lines,
share-root strings, page title. Package ids and the `tensorfold` flavour are unchanged, so an existing
install upgrades in place. The bundled engine keeps its own name and provenance: it is still
TensorFold.

**Parked.** The headless terminal/CLI-only mode is deferred (`docs/omarchy/modes-architecture.md`):
thin use case, a third launcher entry, and the shell tools cover most of it conversationally.
`SessionKind` is `{ DESKTOP, AI }` near-term.

## Architecture

`docs/omarchy/modes-architecture.md` records the mode model: three session kinds (`DESKTOP`, `AI`,
and the parked `TERMINAL`), a UI mode that only `DESKTOP` consumes, and dock state as hardware
conditions (`docked` from the external display, `desk = docked || (keyboard && mouse)`). It also
lists the remaining refactors — `DockMonitor`/`DisplayShiftMonitor` scoping and the typed
`SessionSpec`/`SessionState` contract — as separate rounds.

## Verification

- `:app:test`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleTensorfoldDebug` green.
- Guest harness `docs/omarchy/tools/ai-mode-test.sh`: **24 checks**, including page JavaScript parsed
  as Python renders it, no-auth/safe-DOM greps, chat-store round trip, a functional SSE test proving
  incremental frames and truncated-abort capture, command extraction (0/1/2 fences), output capping,
  timeout killing the process group, pause/approve/deny, auto-run staying per-chat, and the 6-step
  limit.
- GitHub release digests match local builds for every published asset (checked with the API, not the
  upload output).

## Not verified

- **On device.** The phone was off adb for the whole round after the 0.1.1/0.0.30 pair: streaming in
  the WebView, the in-app 2B download, the chat sidebar, the agent approval flow, and the
  AI → Desktop hand-off are unproven on hardware. They are proven at the proxy and page level only.
- Screen-off behaviour across a full long generation; the thermal curve in agent mode; a slim image
  without the desktop.
- The standalone app with a seeded model — only the empty state and the download path are covered.

## Known limits

- ~4 tok/s decode on the Fold, ~10 s to first token after a cold start. Agent loops are minutes, not
  seconds, which is why the step cap is 6.
- The 9B needs ~7.07 GiB recommended headroom against a ~6.3 GiB ceiling; the three-way RAM gate warns
  and lets the owner proceed because weights are mmapped and Android evicts caches.
