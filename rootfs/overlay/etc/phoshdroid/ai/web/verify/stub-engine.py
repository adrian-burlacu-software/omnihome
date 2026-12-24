#!/usr/bin/env python3
"""Scripted stand-in for the TensorFold engine, used by the chat UI checks.

It speaks just enough of the OpenAI API for qwen-demo-server.py: GET /v1/models and
POST /v1/chat/completions, streamed or not. The reply is picked by the latest user
prompt that names a script below. Once anything follows that prompt (a tool result
the proxy fed back), it answers with a short follow-up, so an agent run ends after
one command.

STUB_TOOL_STYLE=json (default) emits the v2 tool call: a lone ```json fence.
STUB_TOOL_STYLE=sh emits the older lone ```sh fence that the main-branch proxy parses.

Usage: stub-engine.py <port>   (0 picks a free port; the port is printed on stdout)
"""
import json
import os
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOOL_STYLE = os.environ.get("STUB_TOOL_STYLE", "json")


def tool_block(command, why):
    if TOOL_STYLE == "sh":
        return "```sh\n%s\n```" % command
    return "```json\n%s\n```" % json.dumps({"tool": "shell", "command": command, "why": why})


def chunks(text, size=7):
    return [text[i:i + size] for i in range(0, len(text), size)]


MARKDOWN = (
    "Two commands cover it:\n\n"
    "1. `df -h` shows free space per mount\n"
    "2. `du -sh ~/*` finds the biggest folders\n\n"
    "| Mount | Size | Used |\n|---|---|---|\n| / | 64G | 41% |\n| /sdcard | 256G | 73% |\n\n"
    "```bash\ndf -h / /sdcard\ndu -sh ~/* | sort -h | tail -5\n```\n\n"
    "**Tip:** sort by size before deleting anything.\n\n"
    "![usage chart](https://example.com/chart.png)"
)

SCRIPTS = {
    "hello": (["Hello", "! How", " can I", " help", " today?"], 0.03),
    "markdown": (chunks(MARKDOWN), 0.01),
    "How do I check free disk space?": (chunks(MARKDOWN), 0.01),
    "long-stream": (["part%d " % i for i in range(1, 400)], 0.05),
    # Four sentences of prose for the streaming-speech probe: the first chunk goes at the first
    # sentence end (12 words), the rest follow as each sentence completes.
    "speech-stream": (
        chunks(
            "Checking the disk is the first step and it takes two commands. "
            "Run df -h to see every mount and its free space. "
            "Then du -sh sorts the biggest folders for you. "
            "Delete carefully and empty the trash afterwards."
        ),
        0.04,
    ),
    "mixed": (chunks("Sure, this prints the kernel:\n\n" + tool_block("uname -a", "show the kernel")), 0.01),
    "run-reconnect": ([tool_block(
        "echo once >> runs; while [ ! -e release ] && [ \"$SECONDS\" -lt 30 ]; do sleep .1; done", "test reconnect"
    )], 0.0),
    "run-ok": ([tool_block("echo verify-ok", "prove the approve path")], 0.0),
    "run-fail": ([tool_block("ls /definitely-missing-dir", "show a failing command")], 0.0),
    "run-policy": ([tool_block("sudo id", "policy check")], 0.0),
    "run-stop": ([tool_block("echo never-runs", "stopped while pending")], 0.0),
    "Which kernel is this phone running?": (
        [tool_block("uname -srm", "read the kernel release and architecture")], 0.0),
    "voice-final-only": (
        chunks(
            "<think>Internal reasoning about checking the kernel version.</think>\n"
            + tool_block("echo kernel-raw-output-42", "check kernel for speech test"),
            15,
        ),
        0.01,
    ),
    "work-mask-demo": (
        chunks(
            "<think>Inspecting system state before running the check.</think>\n"
            + tool_block("echo mask-step-ok", "verify masked working step"),
            18,
        ),
        0.01,
    ),
    "work-mask-hold": (
        [
            "<think>",
            "Holding ",
            "still ",
            "under ",
            "reduced ",
            "motion ",
            "for ",
            "the ",
            "harness ",
            "check.",
            "</think>\n",
            "Held cleanly under reduced motion.",
        ],
        0.15,
    ),
}
FOLLOW_UP = (["The command ", "finished; ", "its output is above."], 0.02)
FOLLOW_UPS = {
    "voice-final-only": (
        chunks(
            "<think>The command printed kernel-raw-output-42. Now summarize cleanly.</think>\n"
            "The **system** is healthy.\n\n"
            "```bash\necho never-speak-this-code\n```\n\n"
            "See [status docs](https://example.com/status) or run `uptime`.",
            11,
        ),
        0.01,
    ),
    "work-mask-demo": (
        [
            "<think>",
            "Reading ",
            "the ",
            "command ",
            "output ",
            "mask-step-ok ",
            "carefully ",
            "and ",
            "verifying ",
            "disk ",
            "headroom ",
            "and ",
            "service ",
            "status ",
            "before ",
            "replying ",
            "to ",
            "the ",
            "user.",
            "</think>\n",
            "The ",
            "system ",
            "check ",
            "succeeded. ",
            "All ",
            "services ",
            "are ",
            "nominal ",
            "and ",
            "disk ",
            "headroom ",
            "is ",
            "healthy.",
        ],
        0.16,
    ),
}

# The root flag only exists in the v2 JSON tool schema.
if TOOL_STYLE == "json":
    SCRIPTS["run-root"] = ([
        "```json\n%s\n```"
        % json.dumps({"tool": "shell", "command": "echo root-verify-ok", "root": True,
                      "why": "prove the root path"})
    ], 0.0)


def pick_reply(messages):
    for pos in range(len(messages) - 1, -1, -1):
        msg = messages[pos]
        if msg.get("role") != "user":
            continue
        key = str(msg.get("content") or "").strip()
        if key in SCRIPTS:
            if pos == len(messages) - 1:
                return SCRIPTS[key]
            return FOLLOW_UPS.get(key, FOLLOW_UP)
    last = ""
    for msg in reversed(messages):
        if msg.get("role") == "user":
            last = str(msg.get("content") or "")
            break
    return (["You said: ", last[:80]], 0.02)


class StubEngine(BaseHTTPRequestHandler):
    def log_message(self, format, *args):  # noqa: A002 - matches the base signature
        pass

    def _json(self, code, obj):
        body = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/v1/models":
            self._json(200, {"object": "list", "data": [{"id": "stub-qwen", "context_length": 4096}]})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self._json(404, {"error": "not found"})
            return
        length = int(self.headers.get("content-length") or 0)
        req = json.loads(self.rfile.read(length).decode("utf-8") or "{}")
        pieces, delay = pick_reply(req.get("messages") or [])
        if not req.get("stream"):
            self._json(200, {
                "id": "stub",
                "choices": [{"index": 0, "message": {"role": "assistant", "content": "".join(pieces)}}],
                "usage": {"completion_tokens": len(pieces)},
            })
            return
        self.send_response(200)
        self.send_header("content-type", "text/event-stream; charset=utf-8")
        self.send_header("connection", "close")
        self.end_headers()
        try:
            for idx, piece in enumerate(pieces):
                if idx and delay:
                    time.sleep(delay)
                frame = json.dumps({"choices": [{"index": 0, "delta": {"content": piece}}]})
                self.wfile.write(("data: " + frame + "\n\n").encode("utf-8"))
                self.wfile.flush()
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 0
    srv = ThreadingHTTPServer(("127.0.0.1", port), StubEngine)
    print("stub-engine listening on %d" % srv.server_address[1], flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
