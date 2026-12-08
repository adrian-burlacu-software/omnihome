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

Storage: read at 12:13:30, after both warm-ups and before any message had been sent,
the engine had read **21.2 GB from flash** (`read_bytes` 21,200,265,216; 8.5 GB of it
through `read()`, the rest through page faults) for a 23.4 GB model on a 12 GB phone.
Peak RSS 4.49 GB (`VmHWM`).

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

`TensorFoldActivity.prepareGuestEnvironment()` unpacks `bootstrap.bin`, then
`rootfs-agent.bin`, then the versioned host runtime, one after the other, through the
same `AssetExtractor` and `HostRuntimeUpdate` classes the desktop launcher uses.

The image measured here is the `r20` tree's `rootfs-agent.bin` (sha256 `6e6c1127b3bc…`),
because that is the branch the installed app was built from. Whether it is byte for
byte the asset inside the installed APK is checked by the device chain, not here.

| | value | source |
|---|---|---|
| asset | 229,881,918 bytes, one zstd frame | `zstd -l` |
| decompressed tar | 1,031,434,240 bytes | `zstd -dc \| wc -c` |
| members | 25,004: 19,375 files (1,020,078,474 bytes), 3,718 symlinks | `extract-bench` |
| the desktop image, for scale | 1.0 GB asset, 68,343 members | PR #161 |
| framed copy, 16 MiB frames | 234,669,772 bytes (+2.08 %), 62 frames, same stream sha256 `fc4d025c…` | `reframe-image.py` from PR #161 |

Unpack time **on the host**, three runs each, tree digest `12a1d3ecc14553fc/25004` in
all nine. The host's file system decides these, as it did in PR #161, so they say the
tree is preserved and little else; the phone series is PENDING.

| extractor | image | runs (ms) | median |
|---|---|---|---|
| `main` (this branch) | shipped | 2,134 / 2,052 / 2,057 | 2,057 |
| PR #161 | shipped | 2,814 / 2,710 / 1,915 | 2,710 |
| PR #161, 3 frame decoders | framed | 1,639 / 1,675 / 1,643 | 1,643 |

What the agent app gets from PR #161 when it merges, and what it does not:

| from PR #161 | reaches the agent app? | why |
|---|---|---|
| new tar reader, bulk writers, read-ahead and hashing off the decoder's path | yes | same `AssetExtractor`, used for all three unpack steps |
| host runtime verified in place instead of unpacked twice | yes | same `HostRuntimeUpdate.prepare` |
| frames decoded side by side | only with a framed `rootfs-agent.bin` | the shipped asset is one frame; `reframe-image.py` makes the framed one at +2.08 % |
| host prefix and guest unpacked at the same time | **no** | that is `LauncherActivity.extractHostAndGuest`; PR #161 does not touch `TensorFoldActivity`, which still runs the steps in sequence |

Phase 1 runs once per install. Phase 2 runs on every start and took 95 s.

## Change 1: the prefix is computed once per model, not once per start

`d83ebb7` (proxy and session script), `b6c226b` (test on the real engine), `550cfab`
(bench and documentation).

The KV state a prefill produces depends on the model, the engine and the prompt, and
none of them changes between two starts. `llama-server` can write a slot to a file and
load it back (`--slot-save-path`, `POST /slots/0?action=save|restore`); the committed
binary has both (`--help` under qemu, and the strings in the binary).

- `omdroid-ai.sh` gives the engine `--slot-save-path ~/.cache/omdroid/engine-kv/` and the
  proxy the same directory with a key: sha256 over the launch arguments, the `GGML_MOE_*`
  lines and `stat` of the model files and the engine binary. Thread count, pinning and
  the socket are left out of the key.
- First start: the warm-up prefills as before, then the proxy has the engine save the
  slot, hashes the file and renames it into place.
- Every later engine launch, including the relaunch after an idle release: the proxy
  checks the file's digest, has the engine load it, and sends the same one-token
  warm-up. The engine must report at least 90 % of the restored tokens as reused.
- Any failure (no file, digest mismatch, refusal, a state the engine does not reuse)
  drops the file and prefills as before.

### Proof on the shipped engine, off the phone

`RealLlamaServerThroughTheRealScript.test_the_second_start_loads_the_prefix_the_first_one_saved`:
the real `omdroid-ai.sh`, the real proxy and the committed aarch64 `llama-server` under
qemu-user, on the fixture model with its context length overridden to 4096 (it declares
256, which the real prefix does not fit). One run. **These are qemu times on a 175 MB
fixture, not phone times**; they prove the mechanism and the equivalence, not the saving.

| | start 1: prefill, then save | start 2: restore |
|---|---|---|
| prompt tokens evaluated by the warm-up | 757 | 4 |
| warm-up | 6,070 ms | 80 ms |
| save / restore of the state | 8 ms | 25 ms |
| state file | 1,733,948 bytes | the same file, not rewritten |
| session start to `warm` | 8.0 s (1.4 s of it creating the test's Python environment) | 0.8 s |
| first reply, 12 tokens with log-probabilities | reference | equal token for token, log-probabilities included |
| `cache_n` of that first reply | 745 | 745 |

Negative controls on the same engine: a truncated state file and a missing one are both
refused with HTTP 400, which the proxy turns into a prefill.

`agent-engine-bench.py` on the host, same engine and fixture, one run each, page cache
of the model dropped first: `main`'s scripts reach the first token of the first reply
8.14 s after the session starts, this branch's first start 8.13 s (it saves in 8 ms), a
later start 0.90 s. The reply text is the same in all three.

### On the Fold

PENDING, and the reason is the phone, not the method. It left adb at 12:25 UTC. The
device chain was armed with the owner's gate (screen off, no Agent session, no
`llama-server` of any app, 5 GiB free) and a 45-minute limit. It waited from 12:39:45 to
13:24:45 UTC, never saw the phone, logged `gave up after 2700s` and staged nothing. The
tablet was on adb throughout and has the Agent app installed; it was not used, because
it was running the owner's desktop session with its screen on.

The run is one command once the phone is back:

```bash
TABLET_SERIAL=<the Fold's adb serial> docs/omarchy/tools/agent-first-load-chain.sh
```

It keeps the same gate and gives up after 45 minutes. It alternates `main`'s scripts
with this branch's (three starts per arm, from a dropped page cache and from a warm
one), sends a first message and a greedy question with log-probabilities after every
start, hashes the installed guest before and after, removes what it staged, waits for
the thermal status it started with and prints the median table
(`agent-first-load-summary.py`). It ends with three conversation pairs (Change 2).

The same chain steps and the same table on the host, for the shape of the answer only:
the committed engine under qemu, the 175 MB fixture, 13:06 to 13:31 UTC. Times are from
the session start.

| scripts | page cache | prefix | runs | engine up | warm | first token of the first reply | warm-up tokens evaluated | state read: engine / digest | greedy answer equal to `main`'s |
|---|---|---|---|---|---|---|---|---|---|
| `main` | dropped | prefilled | 1 | 0.58 s | 6.67 s | 6.85 s | 757 | | reference |
| this branch | dropped | from disk | 2 | 0.64 s | 0.95 s | 1.12 s | 4 | 10 ms / 2 ms | 2 of 2 |
| this branch | warm | from disk | 1 | 0.51 s | 0.71 s | 0.89 s | 4 | 9 ms / 7 ms | 1 of 1 |

## The question behind this round: can a warm engine be loaded from disk

"Why can we not persist the state of a warm engine to disk and load it back, so the only
cost is the load." It can, for the part that was being rebuilt. A warm engine is two
things:

| part of "warm" | on the phone | how it comes back |
|---|---|---|
| the weights | 23.4 GB file, 4.49 GB resident at peak | Never copied. `-lm mmap` maps the file, and pages come from flash when touched. Nothing to persist. |
| the KV state of the prompt | about 82 KB per token (derived below) | `llama-server` writes a slot to a file and loads it back. `main` recomputes it on every engine start: 88.4 s for the 982-token prefix. |

The four questions, with what is measured, what is derived and what is PENDING:

| question | measured | on the Fold |
|---|---|---|
| 1. How big is a saved state, and what do saving and loading cost? | qemu, fixture: 1,733,948 bytes for 757 tokens and 2,133,520 for 897 (2,291 and 2,379 per token, so not a fixed number of bytes per token). Engine save 4 ms, engine restore 9 to 13 ms, digest check 1 to 7 ms (5 runs). | **PENDING.** Derived: 40 layers x (512 + 512) values x 2 bytes = 81,920 bytes per token, so 80.4 MB for the 982-token prefix and 335.5 MB for a full 4,096-token context. The fixture's files are 12 % and 16 % larger than the same count for its own shape, and that remainder was not traced: read 80 MB as a lower bound. |
| 2. What does launch to first token become, cold page cache included? | qemu, fixture, cache dropped: 6.85 s with `main`, 1.12 s with a restore (table above). | **PENDING.** Measured on the phone so far, one start each: 0.58 s to the engine launch, 6.41 s model load, 88.36 s prefill; and a four-token warm-up on a running engine, 448 ms. The restore replaces the 88.36 s with one file read and those four tokens, which puts the start near 7.5 s plus the read. That is arithmetic, not a measurement. |
| 3. What makes a state file stale, and who notices? | The next section: 17 cases on the shipped engine. | Nothing device-specific. |
| 4. Does a restore skip the prefill, or does llama.cpp re-run part of it? | It re-runs 4 tokens of 757 and reuses 753. The first message then evaluates its own 16 tokens and nothing of the prefix. The greedy answer is equal to the one after a prefill, log-probabilities included (4 of 4 restores). | **PENDING**: the chain asserts the same two numbers and the same equality. |

The floor, as far as it is known: a state file cannot touch the model load, 6.4 s on the
one phone start that was read, and whether that start found the weights in the page
cache is not known. Below that sits the message itself, about 90 ms per prompt token.

Two states are kept, and neither is written on exit, because Android does not announce
one. The prefix is saved once, after the first prefill: after a warm-up the slot holds
the same tokens every time, so one 80 MB write gives what a write per session would. The
conversation is saved when the engine goes quiet (Change 2).

## Change 2: the idle conversation is kept too

The prefix state covers a new chat. The chat page opens the most recent chat instead
(`loadChats(true)`), and a message sent into it carries that chat's history. `main` and
Change 1 both prefill that history again after any engine start, at the same ~90 ms per
token: 1,000 tokens of history are another 90 s before the first token (arithmetic from
the measured prefill rate). This is "persist the warm engine" taken literally.

- When the engine has been quiet for 60 s after a turn, the proxy has it write the slot,
  prefix and conversation, to `conversation-<key>-<prefix hash>.bin`, with the same
  digest and rename as the prefix file. An idle release that comes sooner writes it
  first.
- Every engine launch loads that file before it tries the bare prefix, and then sends no
  warm-up request: that request would cut the slot back to the prefix.
- Only a slot whose last request began with the agent prefix is written, so the file is
  never worse for a new chat than the prefix file. Deleting a chat removes it.
- A kill inside the 60 s loses that turn's state, not the conversation: the previous file
  is still the beginning of the chat, and the engine reuses it up to where the two part.

Proof on the shipped engine, off the phone:
`RealLlamaServerThroughTheRealScript.test_a_conversation_survives_an_engine_restart`,
the real script, proxy and engine under qemu on the fixture, one run.

| | measured |
|---|---|
| prefix | 757 tokens |
| prompt of the first turn (the prefix and a long first message) | 890 tokens |
| slot written after 1 s of quiet | 897 tokens, 2,133,520 bytes |
| second engine process, state loaded | 27 ms (engine 12.6 ms, digest 2 ms), no warm-up request, nothing evaluated before the message |
| second turn of the same chat, after the restart | 23 tokens evaluated, 886 reused |

With the prefix state alone the same turn would have had 745 tokens to reuse (the
`cache_n` of a first message, above) and 164 to evaluate.

The same steps through the bench on the host (`--conversation save`, then
`--conversation continue` in a new session with the page cache dropped), qemu and
fixture again:

| step | runs | measured |
|---|---|---|
| the idle slot is written | 3 | 2,133,520 / 2,133,520 / 2,138,284 bytes for 897 / 897 / 900 tokens, 8 / 9 / 9 ms (engine 4.6 / 4.6 / 5.0 ms) |
| new session, conversation loaded | 3 | 25 ms median (engine 11, digest 3), no warm-up request |
| next message of that chat: session start to its first token | 3 | 0.93 s median (0.95 / 0.89 / 0.93) |
| tokens that message evaluated / reused | 3 | 23 / 886 ; 23 / 886 ; 23 / 889 |

On the Fold: **PENDING**. The device chain ends with three such pairs. Derived, not
measured: the saving is the history's tokens times ~90 ms, and the cost is one write of
the slot per turn that is followed by 60 s of quiet, about 82 KB per token, so up to
about 335 MB at `-c 4096`. How long that write keeps the slot busy on the phone is not
known.

## What invalidates a state file, and who notices

`docs/omarchy/tools/prefix-state-invalidation.py`, on the committed `llama-server` under
qemu. A baseline engine prefills the 757-token prefix and saves it (1,733,948 bytes; the
file starts `71736767 04000000`, magic and format version 4). The file is then offered to
engines that differ in one thing each. "Reference" is what an engine with the same
difference answers to a greedy 12-token question after prefilling the prefix itself. One
run per row.

| difference from the engine that saved the file | what `llama-server` does | answers against the reference |
|---|---|---|
| none (control) | loads, reuses 753 of 757 tokens | equal, log-probabilities included |
| file cut to half its length | refuses, HTTP 400 | |
| format version field changed | refuses, HTTP 400 | |
| KV cache type (`-ctk q8_0 -ctv q8_0`) | refuses, HTTP 400 | |
| context smaller than the state (`-c 512`) | refuses, HTTP 400 | |
| context smaller but large enough (`-c 1024`) | loads, reuses 753 | equal |
| thread count (`-t 2`) | loads, reuses 753 | equal |
| micro-batch (`-ub 32`) | loads, reuses 753 | equal |
| sampling of the next request (temperature 0.8, seed 7) | loads, reuses 753 | equal |
| expert bias (`GGML_MOE_BIAS=0.5`) | loads, reuses 753 | equal on this fixture |
| one bit flipped 10 %, 60 % or 90 % into the file | loads, reuses 753 | equal |
| one bit flipped 30 % into the file | **loads, reuses 753** | **differ** (4.8e-07) |
| another model file of the same architecture | **loads, reuses 753** | **differ** (5.7e-06) |
| a third model file | **loads, reuses 753** | **differ** (3.3e-05) |
| rope frequency base (`--rope-freq-base 5000`) | **loads, reuses 753** | **differ** (9.1e-06) |
| expert pager off | **loads, reuses 753** | **differ** (2.6e-05) |
| a prompt that differs in its first word | loads, then reuses 0 tokens | not applicable |

The differences are tiny because the fixture is a toy: its next-token distribution is
close to uniform (log-probabilities near -4.75), so it is a weak detector, and the two
same-architecture fixture files differ in one metadata byte. What the bold rows prove is
that the engine accepts and reuses the file. How wrong the answers get on a real model
was not measured.

So the engine checks the container (length, format version, KV type, room in the
context) and nothing about where the state came from. The rest is the supervisor's:

| what can make a file stale | how the supervisor catches it |
|---|---|
| another model, or the same model replaced | the key holds name, size and mtime of every `.gguf` beside the model. Not a content hash: hashing 23.4 GB would cost more than the prefill it replaces. The downloader verifies sha256 before it renames a model into place. |
| another engine build | the key holds size and mtime of the binary; the engine also refuses another format version |
| rope, context, pager and every other launch setting | the key holds every launch argument except threads, pinning, host and port, and every `GGML_MOE_*` line |
| another system prompt | the prompt's sha256 is part of the file name; the warm-up reuse check is the second line (0 tokens reused above) |
| a chat template that renders differently | same reuse check: the tokens no longer match |
| a damaged file | sha256 sidecar, checked before the file is offered; the engine does not notice a flipped bit |
| a half-written file | saved as `.part`, renamed after the digest is written |
| sampler state | nothing to do: it is not in the file |

Thread count and micro-batch are measured not to matter, which is why threads are left
out of the key. `-ub` and `-c` are in it although a state survives both: a miss costs one
prefill, a false hit costs wrong answers.

## Other findings

| finding | evidence | status |
|---|---|---|
| The load asks the kernel for the mapped model up front. | `llama-mmap.cpp`: `MAP_POPULATE` when no range is lazy, `POSIX_MADV_WILLNEED` on every range that is not. Host, fixture, cache dropped first: `read_bytes` is 175 to 194 MB when the engine first answers; the file is 175,474,560 bytes. `--numa distribute` does not change it. With both requests removed (`engine-noprefetch.c` preloaded, one prefill start and one restore start): 35 to 58 MB read at that point, engine up at 0.49 s against 0.64 s, first token after a restore at 0.86 s against 1.12 s, greedy answers equal. | Host only. On the phone the pager already keeps the expert tables out of that request, so what is left to gain there is unknown; `ENGINE_PRELOAD=<so>` adds the arm to the device chain. A measurement aid, not a change to the engine. |
| `docs/omarchy/llamacpp-backend.md` budgeted the prefix at 200 tokens and 20 s. | The app's prefix is 982 tokens and took 88.4 s. | Corrected in that file. |
| The older qemu test never warmed up. | The fixture caps the slot at 256 tokens; the 757-token prefix is answered with `exceed_context_size`, and that test does not look. | The new test overrides the context length and asserts on the warm-up. |
| The release watcher and the wake wait poll once a second. | `omdroid-ai.sh`: `sleep 1` loops on `engine.release` and `engine.want`. | Up to 1 s on a wake from idle. Not changed. |
| The low-RAM confirmation was shown on this start. | logcat: 4.81 GiB free against 6.00 recommended; the owner took 2.07 s to confirm. | Observation only. |

## Tests

| suite | result |
|---|---|
| `docs/omarchy/tools/test_llamacpp_backend.py` with the sysroot rebuilt from `rootfs-agent.bin` (`LLAMACPP_TEST_SYSROOT`) | 66 run, 0 failed, 0 skipped (three of them on the real engine under qemu) |
| the same file without a sysroot, as CI sees it | the three qemu tests skip; the other 63 run |
| `test_agent_image_runtime.py`, `test_agents.py` | 2 and 10 run, 0 failed |
| `docs/omarchy/tools/run-guest-tests.sh` (what CI's guest script job runs) | 16 of 16 harnesses pass |
| `:app:test`, `:app:lintDebug` | not run yet on this branch: no Kotlin changed |

CI's guest script harnesses were red on this branch's first push: the overlay proxy is an
image copy of `docs/omarchy/tech-demos/qwen/qwen-demo-server.py`, `ai-mode-test.sh` compares
the two, and the change had gone into the copy only. Both carry it now, and
`run-guest-tests.sh` passes 16 of 16 locally.

`test_the_launch_file_becomes_exactly_that_argv_and_pager_environment` was changed with
the behaviour it pins: the engine's argv is now the launch file's arguments followed by
`--slot-save-path <dir>/`.

## Unverified

| claim | why it is not proven |
|---|---|
| The restore saves about 88 s per engine start on the Fold | Mechanism and equivalence are proven on the shipped engine under qemu. The phone was off adb for the whole 45-minute window (12:39 to 13:24 UTC); `agent-first-load-chain.sh` is the run. |
| The first reply after a restore is as fast as after a prefill | After a prefill the page cache holds what the prefill touched; after a restore it may not. The bench sends a first message in both arms to measure exactly this. |
| The state file is about 80 MB | 81,920 bytes per token by arithmetic from tensor sizes. The fixture's files are 12 % and 16 % larger than the same arithmetic for its shape, and the remainder was not traced. |
| The phase table holds for `main`'s supervisor | Read from the installed 0.1.16 (`r20/integration`). Same binary and prompt; the script and proxy differ. |
| What the model load reads on the phone | The source asks for every range the pager does not own. `read_bytes` on the phone was only read after the warm-up (21.2 GB), so the load's own share is not known. |
| What the conversation state costs and saves on the Fold | Mechanism proven on the shipped engine under qemu. No phone run. The write holds the slot for its duration; that time is unknown on the phone. |
| A process-cold app start adds little | The app process was already alive for the start that was read. |
| The change merges cleanly into `r20/integration` | That branch rewrote the supervisor (`engine.status`, `/api/agent/warm`). The restore is guarded against a second warm-up in one engine life, but no merge was tried. |
| Phase 1 on the phone | Host numbers only so far, and the host's file system decides them. |
| The measured image is the installed APK's asset | It is the `r20` tree's file; the chain compares its sha256 with the asset in the installed APK. |
