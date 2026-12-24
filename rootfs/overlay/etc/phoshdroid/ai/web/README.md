# Omdroid Agent chat frontend

The offline chat UI that `../qwen-demo-server.py` serves at `/` once `web/index.html` exists
(the proxy keeps its built-in page otherwise; a proxy older than the v2 tool protocol has no
`web/` route and always serves its built-in page). No accounts, no network: the page talks only to
the proxy on loopback, and the proxy owns every chat (`/api/chats`).

## What is committed

`index.html` and `assets/` are the output of `npm run build` from `src/` in this directory, built
with Node 26 and the exact versions pinned in `package-lock.json`:

| package | version | role |
|---|---|---|
| `@assistant-ui/react` (MIT) | 0.15.38 | thread, message, composer and action-bar primitives on `useExternalStoreRuntime` |
| `react` / `react-dom` | 19.3.1 | UI |
| `react-markdown` + `remark-gfm` | 10.1.0 / 4.0.1 | assistant Markdown, rendered as React elements (no raw HTML) |
| `lucide-react` | 0.511.0 | inline SVG icons, tree-shaken |
| `vite` / `typescript` | 6.4.6 / 5.9.3 | build (`vite build --base=/`) and type check |

The bundle is about 255 KB gzipped (script) plus 5 KB (stylesheet). It loads no font, CDN,
analytics or service worker. `localStorage` holds one UI preference, the docked sidebar's open
state, and nothing else; chat content stays on the proxy.

Asset names carry a content hash because the proxy serves `/assets/*` as immutable. The APK's
guest overlay sync never deletes files, so an updated install keeps the previous build's
`assets/index-*.js` next to the new one; `index.html` only names the current pair.

## Rebuild

```bash
cd rootfs/overlay/etc/phoshdroid/ai/web
npm ci
npm run typecheck
npm run build      # clears assets/, writes index.html + assets/ here
```

Commit `index.html`, `assets/` and any `package-lock.json` change; `node_modules/` is ignored.

## Verify without a device

```bash
npm run verify                                    # the repo proxy (qwen-demo-server.py)
node verify/screens.mjs --runs                     # real Chromium reloads during approval and execution
node verify/drive.mjs --proxy <other proxy.py>    # e.g. a newer proxy from another branch
node verify/drive.mjs --tool-style sh             # force the older ```sh tool fence (auto-picked)
npm run verify:screens -- --out /tmp/shots        # headless Chromium screenshots
bash verify/static-checks.sh                      # bundle size, forbidden strings, URLs
```

`verify/drive.mjs` starts `verify/stub-engine.py` (a scripted OpenAI-compatible engine), the
real proxy with `HOME` in a throwaway directory, and `python3 -m http.server` on the bundle, all
on 127.0.0.1. It then runs the UI's own `src/lib` modules (API client, SSE normaliser, live-turn
reducer, tool-card state machine, export) against them and prints a PASS/FAIL table.

## Reconnecting on Android

The host injects a session key into the private copy of the page. With that
capability the client starts a worker once and follows its numbered events.
Reopening a conversation resumes the same run. A chat switch or lost response
leaves the worker alone. Stop and approvals refer to one run. The original
stream remains available on hosts without this capability.

See [the launch contract](../../../../../../docs/omarchy/launch-contract.md#171-reconnectable-agent-turns-v1)
for the start receipt, snapshot and recovery rules.

## Stream shapes the UI reads

`src/lib/sse.ts` maps every frame to one internal event, so the UI works with either name set:

| shown as | proxy frame (agent mode) | contract v2 name |
|---|---|---|
| chat id, run id, auto-run flag | `agent_start` (+ `x-chat-id`, `x-agent-run-id` headers) | `chat` |
| text delta | `delta` (`content`); plain mode passes OpenAI `choices[0].delta.content` chunks | `token` (`text`) |
| approval card | `command_request` (`reason` is the "why") | `tool_request` |
| card running | `command_status` (`approved`) | - |
| card result | `command_result` | `tool_result` |
| quiet note | `notice` | `notice` |
| auto-run banner | `chat_updated` (`auto_run`) | - |
| end of turn | `agent_done` (`completed`, `stopped`, `step_limit`, `decision_timeout`, `error`), then `[DONE]` | `done` |

## Development

```bash
python3 ../qwen-demo-server.py --port 8081 --engine http://127.0.0.1:8080
npm run dev        # Vite on 127.0.0.1:5173, /api proxied to 8081
```

## Packaging

Only `index.html`, `assets/` and this README ship. `syncGuestOverlay` in `app/build.gradle.kts`
excludes `node_modules/`, `src/`, `scripts/`, `verify/` and the build configs from the APK, and
`rootfs/package-omarchy-rootfs.sh` removes the same paths from the guest image.
