# Qwen3.5-9B chat demo inside Omdroid

Shows the phone's GPU serving a 9B model to Brave, from inside Omdroid, with the engine's log visible
in a terminal. Background and measurements: [`../../tech-demo-qwen35.md`](../../tech-demo-qwen35.md).

## Run it

1. Open Omdroid and start a terminal (`foot`).
2. Put the two files in the guest if they are not there yet:
   ```sh
   # from the repo checkout, on the host
   docs/omarchy/tools/gpush.sh docs/omarchy/tech-demos/qwen/start-demo.sh          /home/omarchy/qwen-demo/start-demo.sh
   docs/omarchy/tools/gpush.sh docs/omarchy/tech-demos/qwen/qwen-demo-server.py   /home/omarchy/qwen-demo/qwen-demo-server.py
   ```
   and `chmod +x ~/qwen-demo/start-demo.sh` in the guest.
3. Run the launcher:
   ```sh
   ~/qwen-demo/start-demo.sh
   ```
   It starts the chat page on `8081`, then runs `vulkan_tf serve` in the foreground - so **this
   terminal is the demo**: the engine's log lines are the server running.
3. Open Brave on the phone at **http://127.0.0.1:8081** and ask a question.

`Ctrl+C` in the terminal stops the engine; the chat page exits with it.

## Why a proxy

The engine listens on `127.0.0.1:8080` and a page it serves cannot call that API cross-origin without
CORS headers. `qwen-demo-server.py` serves the UI and forwards `/api/chat` to the engine, so the browser
sees one origin and needs no flags.

## Files

| File | Role |
|---|---|
| `start-demo.sh` | env, chat page in the background, engine in the foreground |
| `qwen-demo-server.py` | stdlib chat page + `/api/chat` and `/api/status` proxy |

## Notes

- Reachable from other apps on the phone: proot shares Android's network namespace, so
  `127.0.0.1:8081` inside the guest is the phone's loopback. Verified from Brave on a Galaxy Z Fold.
- Memory: about 5.2 GiB resident while serving; Android keeps roughly 1 GB available. Close other apps
  before a demo.
- Thermals: the GPU clamps after roughly a minute of continuous decode and throughput settles near
  4 tok/s. A short demo reads better than a long one.
