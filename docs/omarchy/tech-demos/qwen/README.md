# Qwen3.5-9B chat demo inside Omdroid

Shows the phone's GPU serving a 9B model to Brave, from inside Omdroid, with the engine's log visible
in a terminal. Background and measurements: [`../../tech-demo-qwen35.md`](../../tech-demo-qwen35.md).

## Install it into the guest

From a checkout, with the device on adb:

```sh
export TABLET_SERIAL=<adb serial>
docs/omarchy/tools/install-qwen-demo.sh
```

That copies the three scripts to `/home/omarchy/qwen-demo/`, makes them executable and prints the run
instructions. The model is not copied — about 5.6 GB; see
[`../../tech-demo-qwen35.md`](../../tech-demo-qwen35.md) for fetching and converting it.

## Run it

1. Open Omdroid and start a terminal (`foot`).
2. Run the launcher:
   ```sh
   ~/qwen-demo/start-demo.sh
   ```
   It starts the chat page on `8081`, then runs `vulkan_tf serve` in the foreground — so **this
   terminal is the demo**: the engine's log lines are the server running.
3. Open Brave on the phone at **http://127.0.0.1:8081** and ask a question.

`Ctrl+C` in the terminal stops the engine; the chat page exits with it.

## Check on it

From any other terminal in the guest:

```sh
~/qwen-demo/status.sh
```

It reports the process (pid, uptime, RSS), whether the engine API answers on `8080`, whether the chat
page answers on `8081`, the model directory and its size, free memory, and the GPU temperature.

Two things it deliberately does not do: it matches the process by **exact name** (`pgrep -x vulkan_tf`),
because a `-f` pattern also matches the shell whose command line contains it and reports a phantom pid;
and it decides "is it up" from the API, because `/proc/net/tcp` is not readable inside the proot guest.

## Why a proxy

The engine listens on `127.0.0.1:8080` and a page it serves cannot call that API cross-origin without
CORS headers. `qwen-demo-server.py` serves the UI and forwards `/api/chat` to the engine, so the browser
sees one origin and needs no flags.

## Files

| File | Role |
|---|---|
| `start-demo.sh` | env, chat page in the background, engine in the foreground |
| `qwen-demo-server.py` | stdlib chat page + `/api/chat` and `/api/status` proxy |
| `status.sh` | process, API, chat page, model, memory and GPU temperature |

## API

`qwen-demo-server.py` exposes two endpoints on `8081` for scripting or another UI:

| Endpoint | Body | Returns |
|---|---|---|
| `GET /api/status` | — | `{"model": "tensorfold-vulkan"}` |
| `POST /api/chat` | `{"prompt": "..."}` | `{"answer", "completion_tokens", "tokens_per_sec"}` |

The engine's own OpenAI-compatible API is on `8080` (`/v1/models`, `/v1/chat/completions`).

## Notes

- Reachable from other apps on the phone: proot shares Android's network namespace, so
  `127.0.0.1:8081` inside the guest is the phone's loopback. Verified from Brave on a Galaxy Z Fold.
- Memory: about 5.2 GiB resident while serving; Android keeps roughly 1 GB available. Close other apps
  before a demo.
- Thermals: the GPU clamps after roughly a minute of continuous decode and throughput settles near
  4 tok/s. A short demo reads better than a long one.
