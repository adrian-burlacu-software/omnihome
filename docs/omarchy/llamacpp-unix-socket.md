# The llama.cpp backend on a unix socket

Follow-up to [llamacpp-backend.md](llamacpp-backend.md) (PR #119). On the Galaxy Z Fold (SM-F976B), inside the
Omdroid guest, **loopback TCP to a listener started in the guest hangs**: `llama-server` reports `listening`, the
socket is in `/proc/net/tcp` as LISTEN, and every connection is dropped after a timeout — from the guest, from the
app UID and from the Android shell. A bare `python3 -m http.server --bind 127.0.0.1` inside the guest is unreachable
from a `curl` in the same shell. A Python AF_UNIX server/client pair in the same guest completes a round trip, and
`llama-server --host <path>` serves over a unix socket. Measured again for this round: guest to guest TCP connect to
an in-guest listener times out after 6 s; AF_UNIX round trip returns `b'hello'`.

## What changed

| Piece | Before | Now |
|---|---|---|
| `LlamaServerLaunch.build` | `--host 127.0.0.1 --port <free>` | `--host /run/user/1000/omdroid-llama.sock`, no `--port` |
| `ai-engine` file | `port=` was the engine port | `port=` is only the explicit TCP fallback port |
| `omdroid-ai.sh` | proxy `--engine http://127.0.0.1:<port>`; llama-server raw args | socket path taken from `--host`, stale socket removed, proxy `--engine unix:<path>`; `--port` refused in unix mode; TCP fallback behind `OMDROID_AI_ENGINE_TRANSPORT=tcp` |
| `qwen-demo-server.py` | engine over `urllib` on TCP only | engine over AF_UNIX (`--engine unix:<path>`) in both the JSON and SSE paths, same parsing/cancellation; also serves the UI on `--unix-socket <path>` |
| readiness | app polls `http://127.0.0.1:<port>/health` | app polls the proxy's `/api/status` (200 only when the engine answers over the socket) |

The socket lives in `/run/user/1000`, the guest session runtime dir (bound to the app's `tmp/omarchy-runtime` and
wiped before every session), so it never outlives a session. The proxy keeps its TCP listener on 8081 for the app and
the desktop guest, and adds `$XDG_RUNTIME_DIR/omdroid-proxy.sock` (default `/run/user/1000/omdroid-proxy.sock`).

## STATUS TABLE

| # | Item | Status | Proof |
|---|------|--------|-------|
| 1 | `LlamaServerLaunchTest`: launch line carries the socket, never `--port` | PASS | `launches llama-server on the runtime unix socket and never on a port`; golden file re-rendered byte for byte |
| 2 | Guest script: argv, env, proxy engine, stale socket removal | PASS | `GuestScript` tests in `test_llamacpp_backend.py` |
| 3 | TCP fallback behind `OMDROID_AI_ENGINE_TRANSPORT=tcp` | PASS (host) | launch rewritten to `--host 127.0.0.1 --port 41234`, proxy `--engine http://127.0.0.1:41234` |
| 4 | Proxy engine client over AF_UNIX (JSON + SSE) | PASS | `ProxyOverUnixSockets` 2/2; the whole chain client → proxy (unix) → stub engine (unix) streams `Hello, wörld 🌍` |
| 5 | `test_llamacpp_backend.py`, whole file | PASS | `Ran 23 tests in 6.120s` / `OK` (includes the qemu-user class) |
| 6 | Real aarch64 `llama-server`, real script, real proxy, under qemu-user | PASS | polls `(None, None), (None, None), (503, 503), (200, 200)` over the socket; tokens `'2343314a'`; `srv stop: cancel task`; `moe-pager: 120 hits, 16 misses (11.8 %) … read 5.1 MB`; no leftovers |
| 7 | `ai-mode-test.sh` | PASS | `VERDICT: PASS`, 38/38 |
| 8 | `./gradlew :app:test` | PASS | `BUILD SUCCESSFUL in 52s`; `testOmdroidDebugUnitTest`, `testOmdroidReleaseUnitTest`, `testTensorfoldDebugUnitTest`, `testTensorfoldReleaseUnitTest` all executed: 548 tests per variant, 0 failures, 0 errors, 2 skipped (547 before this change; the one new test is `launches llama-server on the runtime unix socket and never on a port`) |
| 9 | `./gradlew :app:lintDebug` | PASS, no new errors | `BUILD SUCCESSFUL in 2m 10s`; `omdroidDebug` 0 errors; `tensorfoldDebug` 4 errors, all `ForegroundServiceType` in `ModelDownloadService.kt:178,349` and `ProotService.kt:162,239` — the pre-existing four, in files this change does not touch |
| 10 | Real device run: real script + real `llama-server` + one chat completion through the real proxy over the socket | PASS | see below; `engine health=200 after ~20s`, `answer: 1. Red / 2. Blue / 3. Green`, `done frame: True` |

### Device run (Qwen4-35B-A3B-UD-IQ2_XXS, 23.4 GB, Galaxy Z Fold)

Staged copy of the committed `omdroid-ai.sh` + `qwen-demo-server.py` + `ai/bin/llama-server` in the guest home
(measured from the working tree at `bfcf984`, committed as `0910ffe`), `ai-engine` with
`--host /run/user/1000/omdroid-llama.sock`, pager pool 32, context 2048, 4 threads; weights at `/mnt/qwen4`
(bound from `/data/local/tmp/qwen4`, not re-downloaded).

```
engine health=200 after ~20s
srwxrwxrwx 1 omarchy omarchy 0 Dec  4 15:51 /run/user/1000/omdroid-llama.sock
srwxrwxrwx 1 omarchy omarchy 0 Dec  4 15:51 /run/user/1000/omdroid-proxy.sock
--- chat through the proxy socket (streamed to the end):
stream data lines: 14
answer: 1. Red / 2. Blue / 3. Green
done frame: True
demo: serving on http://127.0.0.1:8081 (engine unix:/run/user/1000/omdroid-llama.sock)
demo: also serving on unix:/run/user/1000/omdroid-proxy.sock
demo: "POST /api/chat/stream HTTP/1.1" 200 -
demo: stream finished, 11 chunks
--- timings:
0.12.781.578 I slot print_timing: id  0 | task 0 | prompt eval time =    2644.24 ms /    27 tokens (   97.93 ms per token,    10.21 tokens per second)
0.12.781.586 I slot print_timing: id  0 | task 0 |        eval time =    1247.10 ms /    12 tokens (  113.37 ms per token,     8.82 tokens per second)
```

No `llama-server` or proxy process was left behind after the session stop.

## Not verified, and the next step

- **The app was not rebuilt or run.** Readiness now polls the proxy's `/api/status`, and the WebView still loads
  `http://127.0.0.1:8081`. The device measurement says loopback TCP into a *guest* listener hangs; whether the app
  process's own TCP connections (WebView and probe) to the guest proxy are affected is not known — if they are, the
  chat UI needs the same treatment (the proxy already serves the UI on the unix socket for that path).
- The **TCP fallback** was tested with the shim (argv and `--engine` value) and unit-level, not with a real
  `llama-server` on a desktop guest; on this phone loopback TCP is blocked, so it cannot be exercised there.
- The 4 KiB page size and the real kernel's page size were checked on the device (`getconf PAGESIZE` = 4096); the
  full-scale Qwen4 context (2048 here) and long-answer speed were not re-measured.
