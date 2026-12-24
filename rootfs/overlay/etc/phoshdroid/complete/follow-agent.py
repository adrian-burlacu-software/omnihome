#!/usr/bin/env python3
"""Read the phone's current Agent run through the private guest socket."""
import http.client
import json
import socket
import time

SOCKET = "/tmp/omdroid-agent/omdroid-proxy.sock"


def snapshot(path=SOCKET):
    with socket.socket(socket.AF_UNIX) as client:
        client.settimeout(3)
        client.connect(path)
        client.sendall(b"GET /api/v1/follow HTTP/1.0\r\n\r\n")
        with http.client.HTTPResponse(client) as response:
            response.begin()
            if response.status == 404:
                return None
            if response.status != 200:
                raise ValueError("Agent unavailable")
            return json.loads(response.read(2 * 1024 * 1024))


def render(page):
    if not page:
        return "Waiting for a run. Start Agent on the phone."
    text = ["Run " + page["run_id"][:8] + "   " + page["state"] + "\n\n"]
    for event in page["events"]:
        kind = event["type"]
        if kind == "delta":
            text.append(event["content"])
        elif kind == "command_request":
            prompt = "root" if event.get("root") else "shell"
            text.append(f"\n\n{prompt} in {event['cwd']}\n$ {event['command']}\n")
            if not event.get("auto_run"):
                text.append("Approval requested on phone\n")
        elif kind == "command_status":
            text.append(event["status"] + "\n")
        elif kind == "command_result":
            text.append(event.get("output", "") + "\n" + event["status"] + "\n\n")
        elif kind == "agent_error":
            text.append("\n" + event["error"])
    # Neither command output nor model text may send escape sequences to Foot.
    return "".join(c if c.isprintable() or c in "\n\t" else " " for c in "".join(text))


def main():
    previous = None
    while True:
        try:
            page = snapshot()
            view = render(page)
        except (OSError, http.client.HTTPException, ValueError, TypeError, KeyError):
            page = None
            view = "Waiting for Agent. Open it on the phone."
        if view != previous:
            print("\033[2J\033[HFollow Agent  ·  Read only  ·  Ctrl+C to close\n\n" + view, flush=True)
            previous = view
        time.sleep(0.5 if page and page.get("state") == "active" else 3)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
