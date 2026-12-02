#!/usr/bin/env python3
"""Host cases for root-capable agent tool calls in qwen-demo-server.py.

One case per invocation so `docs/omarchy/tools/ai-mode-test.sh` can print one PASS/FAIL
row each. No device, no root: the guest sudo client is replaced by a stub that either
runs the command, reports a stopped broker, or is missing entirely.

usage: ai-root-cases.py <case> --proxy <qwen-demo-server.py> --models <models.json> [--work <dir>]
cases: parse events autorun policy missing badroot persisted
Exit status 0 when the case passes.
"""
import argparse
import http.client
import importlib.util
import json
import os
import stat
import sys
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def load_proxy(path):
    spec = importlib.util.spec_from_file_location("qds_root_case", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# Records the argv the proxy hands the sudo client, then runs the wrapped command.
SUDO_STUB = """#!/bin/bash
printf '%s\\n' "$*" >> {calls}
shift
exec "$@"
"""


def write_stub(path, body):
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(body)
    os.chmod(path, os.stat(path).st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return path


class StubEngine(BaseHTTPRequestHandler):
    replies = []

    def log_message(self, fmt, *args):
        pass

    def do_POST(self):
        length = int(self.headers.get("content-length") or 0)
        self.rfile.read(length)
        reply = StubEngine.replies.pop(0) if StubEngine.replies else "Done."
        self.send_response(200)
        self.send_header("content-type", "text/event-stream; charset=utf-8")
        self.send_header("connection", "close")
        self.end_headers()
        for idx in range(0, len(reply), 24):
            frame = json.dumps({"choices": [{"delta": {"content": reply[idx:idx + 24]}}]})
            self.wfile.write(("data: " + frame + "\n\n").encode("utf-8"))
            self.wfile.flush()
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()


def start_engine(replies):
    StubEngine.replies = list(replies)
    srv = ThreadingHTTPServer(("127.0.0.1", 0), StubEngine)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, srv.server_address[1]


def start_proxy(mod, engine_port, models_path, sudo_path):
    class Handler(mod.Handler):
        engine = "http://127.0.0.1:%d" % engine_port
        store = mod.ChatStore()
        prefs = mod.UiPrefsStore()
        agent_coordinator = mod.AgentCoordinator()
        models_json_path = models_path
        agent_command_timeout_s = 10.0
        agent_decision_timeout_s = 15.0
        agent_sudo_path = sudo_path

        def log_message(self, fmt, *args):
            pass

    srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, Handler, srv.server_address[1]


def post_json(port, path, payload):
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        "http://127.0.0.1:%d%s" % (port, path),
        data=data,
        headers={"content-type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=5) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def get_json(port, path):
    with urllib.request.urlopen("http://127.0.0.1:%d%s" % (port, path), timeout=5) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def stream_turn(port, payload, on_event=None, timeout=20):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    conn.request("POST", "/api/chat/stream", body=json.dumps(payload),
                 headers={"content-type": "application/json"})
    resp = conn.getresponse()
    assert resp.status == 200, "bad status %s" % resp.status
    chat_id = resp.getheader("x-chat-id")
    events = []
    try:
        while True:
            raw = resp.fp.readline()
            if not raw:
                break
            line = raw.decode("utf-8", "replace").strip()
            if not line or line.startswith(":") or not line.startswith("data: "):
                continue
            body = line[6:].strip()
            if body == "[DONE]":
                break
            ev = json.loads(body)
            events.append(ev)
            if on_event:
                on_event(ev)
    finally:
        conn.close()
    return chat_id, events


def root_reply(command):
    return "```json\n" + json.dumps({"tool": "shell", "command": command, "root": True, "why": "root case"}) + "\n```"


def case_parse(mod, args):
    ok = mod.parse_agent_reply(root_reply("id"))
    assert ok["command"] == "id" and ok["protocol"] == "json_tool" and ok["root"] is True, ok
    plain = mod.parse_agent_reply('```json\n{"tool": "shell", "command": "id"}\n```')
    assert plain["command"] == "id" and plain["root"] is False, plain
    false_flag = mod.parse_agent_reply('```json\n{"tool": "shell", "command": "id", "root": false}\n```')
    assert false_flag["command"] == "id" and false_flag["root"] is False, false_flag
    sh = mod.parse_agent_reply("```sh\nid\n```")
    assert sh["command"] == "id" and sh["root"] is False, sh
    print("root parses true and defaults false (json and sh)")


def case_events(mod, args):
    seen = {}

    def on_request(ev):
        if ev.get("type") == "command_request":
            seen.setdefault("requests", []).append(ev)
            marker_path = os.path.join(os.environ["HOME"], "root-ran.txt")
            assert not os.path.exists(marker_path), "root command ran before approval"
            threading.Thread(
                target=lambda: post_json(seen["port"], "/api/agent/decision",
                                         {"id": ev["id"], "decision": "approve"}),
                daemon=True,
            ).start()

    marker = os.path.join(os.environ["HOME"], "root-ran.txt")
    sudo = write_stub(os.path.join(os.environ["HOME"], "stub-sudo"),
                      SUDO_STUB.format(calls=os.path.join(os.environ["HOME"], "sudo.calls")))
    engine_srv, engine_port = start_engine([root_reply("touch %s && echo ROOT_EVENT_OK" % marker),
                                            "All done."])
    proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, sudo)
    seen["port"] = port
    try:
        _, events = stream_turn(port, {"prompt": "install it", "agent": True}, on_event=on_request)
        reqs = [e for e in events if e.get("type") == "command_request"]
        assert len(reqs) == 1, reqs
        assert reqs[0].get("root") is True, reqs[0]
        assert reqs[0].get("auto_run") is False, reqs[0]
        results = [e for e in events if e.get("type") == "command_result"]
        assert len(results) == 1 and results[0].get("root") is True, results
        assert results[0]["status"] == "ok" and "ROOT_EVENT_OK" in results[0]["output"], results[0]
        assert os.path.isfile(marker), "approved root command did not execute"
        calls = open(os.path.join(os.environ["HOME"], "sudo.calls"), encoding="utf-8").read()
        assert "/bin/bash -lc" in calls and "ROOT_EVENT_OK" in calls, calls
    finally:
        proxy_srv.shutdown()
        proxy_srv.server_close()
        engine_srv.shutdown()
        engine_srv.server_close()
    print("root request waited, ran through the sudo client, and both events carried root")


def case_autorun(mod, args):
    marker = os.path.join(os.environ["HOME"], "root-ran.txt")
    paused = {"request": None}
    home = os.environ["HOME"]
    sudo = write_stub(os.path.join(home, "stub-sudo"),
                      SUDO_STUB.format(calls=os.path.join(home, "sudo.calls")))
    engine_srv, engine_port = start_engine([root_reply("touch %s && echo AUTO_ROOT_OK" % marker),
                                            "All done."])
    proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, sudo)
    try:
        chat = handler.store.create(title="Auto root", auto_run=True)

        def on_event(ev):
            if ev.get("type") == "command_request":
                paused["request"] = ev
                assert not os.path.exists(marker), "auto-run chat executed a root command without asking"
                threading.Thread(
                    target=lambda: post_json(port, "/api/agent/decision",
                                             {"id": ev["id"], "decision": "approve"}),
                    daemon=True,
                ).start()

        chat_id, events = stream_turn(port, {"chat_id": chat["id"], "prompt": "install it", "agent": True},
                                      on_event=on_event)
        assert paused["request"] is not None, "no command_request in an auto-run chat"
        assert paused["request"].get("root") is True and paused["request"].get("auto_run") is False, paused["request"]
        assert os.path.isfile(marker), "approved root command did not execute"
        tools = [m for m in handler.store.get(chat_id)["messages"] if m["type"] == "tool"]
        assert len(tools) == 1 and tools[0]["approval"] == "approve", tools
        assert handler.store.get(chat_id)["auto_run"] is True, "auto-run chat lost its setting"
    finally:
        proxy_srv.shutdown()
        proxy_srv.server_close()
        engine_srv.shutdown()
        engine_srv.server_close()
    print("auto-run chat still asked for the root command and recorded approval=approve")


def case_policy(mod, args):
    marker = os.path.join(os.environ["HOME"], "policy-ran.txt")
    for cmd in ("sudo touch %s" % marker, "ls /etc/phoshdroid", "echo hi && sudo id"):
        assert mod.validate_agent_command(cmd) is not None, "policy allowed: %s" % cmd
        assert mod.validate_agent_command(cmd, root=True) is None, "root policy blocked: %s" % cmd
    assert mod.validate_agent_command("df -h") is None

    home = os.environ["HOME"]
    sudo = write_stub(os.path.join(home, "stub-sudo"),
                      SUDO_STUB.format(calls=os.path.join(home, "sudo.calls")))
    engine_srv, engine_port = start_engine([
        "```json\n" + json.dumps({"tool": "shell", "command": "sudo touch %s" % marker}) + "\n```",
        "```json\n" + json.dumps({"tool": "shell", "command": "ls /etc/phoshdroid"}) + "\n```",
    ])
    proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, sudo)
    try:
        chat_id, events = stream_turn(port, {"prompt": "do it without root", "agent": True})
        results = [e for e in events if e.get("type") == "command_result"]
        assert len(results) == 2, results
        for res in results:
            assert res["status"] == "denied" and res["approval"] == "policy", res
            assert res.get("root") is None
        assert "root" in results[0]["output"].lower(), results[0]["output"]
        assert not os.path.exists(marker), "policy-blocked command executed"
        assert not os.path.exists(os.path.join(home, "sudo.calls")), "policy-blocked command reached sudo"
        tools = [m for m in handler.store.get(chat_id)["messages"] if m["type"] == "tool"]
        assert len(tools) == 2 and all(t["approval"] == "policy" and "root" not in t for t in tools), tools
    finally:
        proxy_srv.shutdown()
        proxy_srv.server_close()
        engine_srv.shutdown()
        engine_srv.server_close()
    print("sudo and /etc/phoshdroid without root are denied with approval=policy")


def case_missing(mod, args):
    for kind in ("broker", "nosudo"):
        engine_srv, engine_port = start_engine([root_reply("echo SHOULD_NOT_RUN"), "Fine."])
        if kind == "broker":
            sudo = write_stub(
                os.path.join(os.environ["HOME"], "dead-broker-sudo"),
                "#!/bin/bash\n"
                "echo 'sudo: the root broker is not running (start the Omdroid session)' >&2\n"
                "exit 1\n",
            )
        else:
            sudo = os.path.join(os.environ["HOME"], "absent-sudo-binary")
        proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, sudo)
        try:
            started = time.monotonic()
            elapsed = []

            def on_event(ev):
                if ev.get("type") == "command_request":
                    threading.Thread(
                        target=lambda: post_json(port, "/api/agent/decision",
                                                 {"id": ev["id"], "decision": "approve"}),
                        daemon=True,
                    ).start()

            chat_id, events = stream_turn(port, {"prompt": "install it", "agent": True},
                                          on_event=on_event, timeout=20)
            elapsed.append(time.monotonic() - started)
            results = [e for e in events if e.get("type") == "command_result"]
            assert len(results) == 1, results
            res = results[0]
            assert res["status"] == "error", res
            assert res["exit_code"] is None, res
            assert res.get("root") is True, res
            if kind == "broker":
                assert "root broker is not running" in res["output"], res["output"]
            else:
                assert "not installed" in res["output"], res["output"]
            assert elapsed[0] < 8.0, "root failure took %.1fs (looks like a hang)" % elapsed[0]
            tools = [m for m in handler.store.get(chat_id)["messages"] if m["type"] == "tool"]
            assert len(tools) == 1 and tools[0]["status"] == "error", tools
        finally:
            proxy_srv.shutdown()
            proxy_srv.server_close()
            engine_srv.shutdown()
            engine_srv.server_close()
    print("root call with a dead broker and with no sudo client errors in one line, no hang")


def case_badroot(mod, args):
    bad = [
        '```json\n{"tool": "shell", "command": "id", "root": "yes"}\n```',
        '```json\n{"tool": "shell", "command": "id", "root": 1}\n```',
        '```json\n{"tool": "shell", "command": "id", "root": null}\n```',
    ]
    for reply in bad:
        res = mod.parse_agent_reply(reply)
        assert res["command"] is None and res["reject_reason"] == "invalid_root", res
    marker = os.path.join(os.environ["HOME"], "badroot-ran.txt")
    engine_srv, engine_port = start_engine([
        '```json\n{"tool": "shell", "command": "touch %s", "root": "yes"}\n```' % marker,
    ])
    proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, None)
    try:
        chat_id, events = stream_turn(port, {"prompt": "run it", "agent": True})
        assert not any(e.get("type") == "command_request" for e in events), events
        assert not os.path.exists(marker), "non-boolean root executed a command"
        chat = handler.store.get(chat_id)
        assert [m["type"] for m in chat["messages"]] == ["user", "assistant"], chat["messages"]
    finally:
        proxy_srv.shutdown()
        proxy_srv.server_close()
        engine_srv.shutdown()
        engine_srv.server_close()
    print('root must be a boolean: "yes", 1 and null are all rejected')


def case_persisted(mod, args):
    marker = os.path.join(os.environ["HOME"], "persist-ran.txt")
    home = os.environ["HOME"]
    sudo = write_stub(os.path.join(home, "stub-sudo"),
                      SUDO_STUB.format(calls=os.path.join(home, "sudo.calls")))
    engine_srv, engine_port = start_engine([root_reply("touch %s && echo PERSIST_OK" % marker),
                                            "All done."])
    proxy_srv, handler, port = start_proxy(mod, engine_port, args.models, sudo)
    try:
        def on_event(ev):
            if ev.get("type") == "command_request":
                threading.Thread(
                    target=lambda: post_json(port, "/api/agent/decision",
                                             {"id": ev["id"], "decision": "approve"}),
                    daemon=True,
                ).start()

        chat_id, _ = stream_turn(port, {"prompt": "install it", "agent": True}, on_event=on_event)
        chat = handler.store.get(chat_id)
        tools = [m for m in chat["messages"] if m["type"] == "tool"]
        assert len(tools) == 1, tools
        assert tools[0].get("root") is True, tools[0]
        assert tools[0]["approval"] == "approve", tools[0]
        assert tools[0]["status"] == "ok", tools[0]
    finally:
        proxy_srv.shutdown()
        proxy_srv.server_close()
        engine_srv.shutdown()
        engine_srv.server_close()

    # A plain tool message has no root key, and a reload keeps both shapes intact.
    store = mod.ChatStore()
    plain_chat = store.create(title="Plain")
    store.append_message(plain_chat["id"], "tool", command="ls", output="x", status="ok", approval="approve")
    store.append_message(plain_chat["id"], "tool", command="id", output="uid=0", status="ok",
                         approval="approve", root=True)
    reloaded = mod.ChatStore().get(plain_chat["id"])["messages"]
    assert "root" not in reloaded[0], reloaded[0]
    assert reloaded[1].get("root") is True, reloaded[1]
    print("persisted tool message carries root: true and a plain message stays root-free")


CASES = {
    "parse": case_parse,
    "events": case_events,
    "autorun": case_autorun,
    "policy": case_policy,
    "missing": case_missing,
    "badroot": case_badroot,
    "persisted": case_persisted,
}


def main(argv):
    parser = argparse.ArgumentParser()
    parser.add_argument("case", choices=sorted(CASES))
    parser.add_argument("--proxy", required=True)
    parser.add_argument("--models", required=True)
    parser.add_argument("--work", default="")
    args = parser.parse_args(argv[1:])
    os.makedirs(os.environ["HOME"], exist_ok=True)
    mod = load_proxy(args.proxy)
    CASES[args.case](mod, args)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
