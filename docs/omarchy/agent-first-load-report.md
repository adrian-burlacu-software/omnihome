# Omdroid Agent first load: where the time goes

Target: the time from tapping Omdroid Agent to the first token of the first reply.
Two phases: the first start of the app and its guest (image unpack), and the engine's
cold start (supervisor, `llama-server`, warm-up). Branch `perf/agent-first-load`, cut
from `origin/main` at `43dee9c`.

Status of this file: written as facts land. Every number names its source; a row that
is one run says so.

## What runs on the phone, and what this branch is cut from

| | `origin/main` (`43dee9c`) | installed on the Fold |
|---|---|---|
| Agent version | 0.1.12-alpha (versionCode 41) | 0.1.16-alpha (versionCode 45), updated 2026-12-08 07:39 |
| `ai/omdroid-ai.sh` | sha256 `5676c0cb…` | sha256 `0e9abbbd…`, the blob in `origin/r20/integration` (`caacc73`) |
| `ai/qwen-demo-server.py` | sha256 `408ded97…` | sha256 `214654d9…`, same branch; adds `engine.status` and `POST /api/agent/warm` |
| `ai/bin/llama-server` | sha256 `3b15521b…` | sha256 `3b15521b…` (identical) |
| agent system prompt (`warmup_system_prompt()`) | 3,683 chars | 3,683 chars, 982 tokens in the engine's own count |

The brief names 0.1.12; the phone carries 0.1.16, built from `r20/integration`, which is
ahead of `main`. The engine binary and the system prompt are the same in both, so the
engine numbers below apply to `main` as well. The supervisor differs, and that is
called out where it matters.

## Phase 2 baseline: one real start of the installed app, read passively

The owner started a session at 12:03 UTC on 2026-12-08 (thermal status 0, 4.81 GiB free
by the app's own RAM gate). Nothing was started, stopped or written for this table: it
is `logcat`, the session's own `ai.log` / `ai-ui.log`, file mtimes and
`/proc/<pid>/io`, read through `run-as`. One start, so every row is one run. The app
process was already alive, so this is a session start, not a process-cold app start.

| step | wall clock (UTC) | ms | source |
|---|---|---|---|
| app comes to the foreground | 12:03:20.875 | | logcat |
| low-RAM confirmation shown (4.81 GiB free, 6.00 recommended) | 12:03:21.767 | | logcat |
| owner confirms; overlay check (`files=158 changed=0`) | 12:03:23.842 | 46 | logcat `elapsed_ms` |
| `ai-engine` written, headless service starting | 12:03:23.852 | | logcat |
| proot starts `omdroid-ai.sh` | 12:03:23.869 | | logcat |
| script reaches the engine launch (first script line in logcat) | 12:03:24.451 | **582** | logcat |
| `llama-server` process starts | 12:03:24.465 | 14 | logcat minus the server's own clock |
| model loaded, listening on the socket | +6.411 s | **6,411** | `ai.log` |
| warm-up request accepted (readiness poll, 0.2 s interval) | +6.474 s | 63 | `ai.log` |
| warm-up prefill, 982 tokens at 11.11 tok/s | +94.835 s | **88,360** | `ai.log` `prompt eval time` |
| proxy turns `warm`, `/api/status` answers 200 | 12:04:59.3 | | `ai-ui.log`, `ai.log` |
| app polls `/api/status` every 400 ms (231 polls answered 503) | | ≤ 400 | `READY_POLL_INTERVAL_MS`, `ai-ui.log` |
| second warm-up from the chat page (`/api/agent/warm`, r20 only) | | 448 | `ai.log`, 4 tokens evaluated |

Engine start to warm: **95.4 s**, of which the warm-up prefill is 88.4 s (93 %), the
model load 6.4 s (7 %), and everything the supervisor adds under one second.

Storage: by the time the warm-up finished the engine had read **21.2 GB from flash**
(`read_bytes` 21,200,265,216; 8.5 GB of it through `read()`, the rest through page
faults) for a 23.4 GB model on a 12 GB phone. Peak RSS 4.49 GB (`VmHWM`).

### Ranking

| rank | contributor | ms | share |
|---|---|---|---|
| 1 | warm-up prefill of the 982-token agent system prompt | 88,360 | 93 % |
| 2 | model load (`load_model` to `listening`) | 6,411 | 7 % |
| 3 | proot and `omdroid-ai.sh` up to the engine launch | 582 | 0.6 % |
| 4 | app readiness poll (400 ms) and engine readiness poll (200 ms) | ≤ 463 | < 0.5 % |

`docs/omarchy/llamacpp-backend.md` budgets the warm-up at "200 tokens, about 20 s". That
figure came from a 201-token bench prompt. The prefix the app really sends is 982
tokens, and the warm-up costs 88 s on a rested phone.

### The questions in the brief, answered from this start

| question | answer | evidence |
|---|---|---|
| Is the warm-up the real prefix or a synthetic one? | The real one: `warmup_system_prompt()` is `build_system_prompt(None, agent_mode=True)`, the first message of every agent turn. The second warm-up evaluated 4 of 982 tokens. | `ai.log` task 5: `f_sim_best = 1.000`, 4 tokens, 448 ms |
| Does the readiness poll delay the first request? | No more than 63 ms here. The proxy polls `/v1/models` every 0.2 s; the app polls `/api/status` every 0.4 s with no backoff. | `ai.log`, `TensorFoldActivity.READY_POLL_INTERVAL_MS` |
| Is the first request paying for something later ones do not? | Yes, by design: the whole prefix. `/api/status` stays 503 until the warm-up ends, so the progress card covers it instead of the first message. | `_handle_api_get`, `ai-ui.log` |
| Is the model read twice, or hashed before the load? | Not by the app or the script: availability is sizes only, and the script only checks the file exists. What the 6.4 s load itself reads is not separated yet. | source; PENDING a run with `/proc/<pid>/io` sampled at `listening` |

## Phase 1: first start of the app and guest

PENDING. `rootfs-agent.bin` and `bootstrap.bin` through `extract-bench`, shipped form
and framed form, on the Fold.

## Changes

None yet.

## Unverified

| claim | why it is not proven |
|---|---|
| The phase table holds for `main`'s supervisor | Read from the installed 0.1.16 (`r20/integration`). Same binary and prompt; the script and proxy differ. |
| 6.4 s of model load is mmap set-up and not a read of the weights | `read_bytes` was only read after the warm-up, not at `listening`. |
| First-message TTFT after the warm-up is about 0.4 s plus 90 ms per new token | From `docs/omarchy/qwen4-ttft-tuning.md`; the owner had sent no message when this was read. |
| A process-cold app start adds little | The app process was already alive for this start. |
