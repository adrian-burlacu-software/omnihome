#!/usr/bin/env python3
"""Run the shipped proxy, a scripted engine and real unprivileged process groups on the host."""
import concurrent.futures
import http.client
import importlib.util
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from http.server import ThreadingHTTPServer
from unittest.mock import patch

AI = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/ai"
RUNS = "/api/v1/runs"
KEY = "d" * 64
HEADERS = {"X-Omdroid-Session": KEY, "Content-Type": "application/json"}


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


proxy = load("proxy", AI / "qwen-demo-server.py")
stub = load("stub", AI / "web/verify/stub-engine.py")
COMMAND = "echo once >> count; while [ ! -e release ]; do sleep .03; done; echo finished"
stub.SCRIPTS["side-effect"] = ([stub.tool_block(COMMAND, "test the running command")], 0)
stub.SCRIPTS["overflow"] = (["x"] * 300, 0)
stub.SCRIPTS["cancel"] = ([stub.tool_block(
    "echo started > started; (sleep 1; touch escaped) & wait", "test group stop")], 0)


def wait_for(predicate):
    end = time.monotonic() + 6
    while not predicate():
        if time.monotonic() > end:
            raise AssertionError("condition did not become true")
        time.sleep(.02)


class PersistentRuns(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.engine = ThreadingHTTPServer(("127.0.0.1", 0), stub.StubEngine)
        threading.Thread(target=cls.engine.serve_forever, daemon=True).start()
        cls.engine_url = "http://127.0.0.1:%d" % cls.engine.server_port

    @classmethod
    def tearDownClass(cls):
        cls.engine.shutdown()
        cls.engine.server_close()

    def setUp(self):
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        self.home = Path(home.name)
        env = patch.dict(os.environ, HOME=home.name)
        env.start()
        self.addCleanup(env.stop)

        class Handler(proxy.Handler):
            engine = self.engine_url
            store = proxy.ChatStore()
            agent_coordinator = proxy.AgentCoordinator()
            run_token = KEY

            def log_message(self, *args):
                pass

        self.handler = Handler
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_port
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": .05}, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.chat = self.request("/api/chats", {}, 201)["id"]
        self.path = "/api/chats/" + self.chat
        self.body = {"chat_id": self.chat, "prompt": "side-effect", "request_id": uuid.uuid4().hex}

    def tearDown(self):
        self.handler.agent_coordinator.stop_run(chat_id=self.chat, persistent=True)

    def request(self, path, data=None, expect=200, headers=HEADERS, method=None, conn=None):
        conn = conn or http.client.HTTPConnection("127.0.0.1", self.port, timeout=12)
        try:
            body = json.dumps(data) if data is not None else None
            conn.request(method or ("POST" if body else "GET"), path, body=body, headers=headers)
            response = conn.getresponse()
            result = json.loads(response.read())
            self.assertIn(response.status, expect if isinstance(expect, tuple) else (expect,), result)
            return result
        finally:
            conn.close()

    def start(self, prompt="side-effect"):
        self.body["prompt"] = prompt
        self.run = RUNS + "/" + self.request(RUNS, self.body, 202)["run_id"]

    def pending(self):
        wait_for(lambda: any(e["type"] == "command_request" for e in self.request(self.run)["events"]))
        return next(e for e in self.request(self.run)["events"] if e["type"] == "command_request")

    def finish(self, state):
        wait_for(lambda: self.request(self.run)["state"] != "active")
        record = self.request(self.run)
        self.assertEqual(record["state"], state, record)
        self.assertEqual(record["events"][-1]["type"], "agent_done")
        return record

    def drop_subscriber(self):
        cursor = self.request(self.run)["cursor"]
        with socket.create_connection(("127.0.0.1", self.port), timeout=3) as sock:
            sock.sendall(("GET %s?after=%d HTTP/1.0\r\nX-Omdroid-Session: %s\r\n\r\n" %
                          (self.run, cursor, KEY)).encode())
        return cursor

    def test_disconnect_approval_then_in_command_and_collect_once(self):
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            replies = list(pool.map(lambda _: self.request(RUNS, self.body, (200, 202)), range(4)))
            self.assertEqual(len({r["run_id"] for r in replies}), 1)
            self.run = RUNS + "/" + replies[0]["run_id"]
            pending = self.pending()
            cursor = self.drop_subscriber()
            self.assertEqual(pending, self.pending())
            self.assertEqual(pending["command"], COMMAND)
            self.assertEqual(pending["cwd"], str(self.home))
            self.assertGreater(pending["expires_at_ms"], time.time() * 1000)
            self.assertEqual(self.request(self.path)["run"]["run_id"], pending["run_id"])
            self.assertFalse((self.home / "count").exists())
            decision = {"id": pending["id"], "decision": "approve"}
            self.request(RUNS + "/" + "0" * 32 + "/decision", decision, 404)
            self.request("/api/agent/decision", decision, 404)
            self.request(RUNS, dict(self.body, prompt="different"), 409)
            self.request(RUNS, dict(self.body, request_id=uuid.uuid4().hex), 409)
            self.request("/api/chat/stream", self.body, 409)
            self.request(self.path, {"truncate_to": 0}, 409, method="PATCH")
            self.request(self.path, expect=409, method="DELETE")
            responses = list(pool.map(lambda _: self.request(self.run + "/decision", decision, (200, 404, 409)), range(4)))
            self.assertEqual(sum(r.get("status") == "accepted" for r in responses), 1)
        wait_for(lambda: (self.home / "count").exists())
        self.assertEqual(self.request(self.run + "?after=%d" % cursor)["events"][0]["type"], "command_status")
        cursor = self.drop_subscriber()
        self.assertEqual(self.request(self.run)["events"][-1]["type"], "command_status")
        (self.home / "release").touch()
        self.finish("completed")
        events = self.request(self.run + "?after=%d" % cursor)["events"]
        self.assertEqual(sum(e["type"] == "command_result" for e in events), 1)
        self.assertEqual(self.request(self.run + "?after=%d" % events[-1]["seq"])["events"], [])
        self.assertEqual(self.request(RUNS, self.body), replies[0])
        self.assertEqual((self.home / "count").read_text(), "once\n")
        chat = self.request(self.path)
        self.assertEqual([m["type"] for m in chat["messages"]], ["user", "tool", "assistant"])
        self.assertEqual(chat["messages"][1]["output"].strip(), "finished")
        self.assertNotIn("_runs", chat)

    def test_legacy_done_allows_the_next_turn_before_the_old_handler_returns(self):
        # Hold the first HTTP thread after its terminal frame to force this race.
        release = threading.Event()
        send_done = self.handler._send_sse_done

        def pause_after_done(handler, run):
            send_done(handler, run)
            release.wait(6)

        self.handler._send_sse_done = pause_after_done
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=6)
        try:
            conn.request("POST", "/api/chat/stream", body=json.dumps({
                "agent": True, "chat_id": self.chat, "prompt": "hello",
            }), headers=HEADERS)
            response = conn.getresponse()
            self.assertEqual(response.status, 200)
            self.assertTrue(any(line.strip() == b"data: [DONE]" for line in response))
            self.start("hello")
            self.finish("completed")
        finally:
            release.set()
            conn.close()

    def test_stop_during_prefill_releases_the_engine(self):
        started = threading.Event()
        closed = threading.Event()

        class SlowEngine(stub.StubEngine):
            def do_POST(self):
                self.rfile.read(int(self.headers["content-length"]))
                started.set()
                self.connection.settimeout(6)
                if not self.connection.recv(1):
                    closed.set()

        sock = str(self.home / "slow.sock")
        engine = proxy.ThreadingUnixHTTPServer(sock, SlowEngine)
        threading.Thread(target=engine.serve_forever, daemon=True).start()
        self.addCleanup(engine.server_close)
        self.addCleanup(engine.shutdown)
        self.handler.engine = "unix:" + sock
        self.start()
        self.assertTrue(started.wait(4))
        self.assertTrue(self.request(self.run + "/stop", {})["stopped"])
        self.assertTrue(closed.wait(2))
        self.finish("stopped")
        self.handler.engine = self.engine_url
        self.body["request_id"] = uuid.uuid4().hex
        self.start("hello")
        self.finish("completed")

    def test_lost_start_response_and_stale_stop_cannot_repeat_work(self):
        body = json.dumps(self.body)
        with socket.create_connection(("127.0.0.1", self.port), timeout=3) as sock:
            sock.sendall(("POST %s HTTP/1.0\r\nX-Omdroid-Session: %s\r\nContent-Length: %d\r\n\r\n%s"
                          % (RUNS, KEY, len(body), body)).encode())
        wait_for(lambda: self.request(self.path).get("run"))
        receipt = self.request(RUNS, self.body)
        self.run = RUNS + "/" + receipt["run_id"]
        old = self.run
        pending = self.pending()
        self.request(old + "/stop", {})
        self.finish("stopped")
        first = self.body.copy()
        self.body["request_id"] = uuid.uuid4().hex
        self.start()
        self.assertNotEqual(self.pending()["id"], pending["id"])
        self.assertFalse(self.request(old + "/stop", {})["stopped"])
        self.request(self.run + "/decision", {"id": pending["id"], "decision": "approve"}, 404)
        self.assertEqual(self.request(RUNS, first), receipt)
        self.assertFalse((self.home / "count").exists())
        self.assertEqual(self.request(self.run)["state"], "active")

    def test_stop_kills_owned_process_group(self):
        self.start("cancel")
        self.request(self.run + "/decision", {"id": self.pending()["id"], "decision": "approve"})
        wait_for(lambda: (self.home / "started").exists())
        self.assertTrue(self.request(self.run + "/stop", {})["stopped"])
        self.finish("stopped")
        time.sleep(1.1)
        self.assertFalse((self.home / "escaped").exists())
        self.assertEqual(self.request(self.path)["messages"][-1]["status"], "stopped")

    def test_timeout_is_denial_even_if_no_subscriber(self):
        self.handler.agent_decision_timeout_s = 1.0
        self.start()
        decision = {"id": self.pending()["id"], "decision": "approve"}
        self.drop_subscriber()
        self.finish("decision_timeout")
        self.request(self.run + "/decision", decision, 404)
        self.assertFalse((self.home / "count").exists())
        self.assertEqual(self.request(self.path)["messages"][-1]["approval"], "timeout")

    def test_root_always_asks_and_stop_invalidates_consent(self):
        self.request(self.path, {"auto_run": True}, method="PATCH")
        self.start("run-root")
        pending = self.pending()
        self.drop_subscriber()
        self.assertTrue(pending["root"])
        self.assertFalse(pending["auto_run"])
        self.assertEqual(self.pending(), pending)
        self.request(self.run + "/decision", {"id": pending["id"], "decision": "auto"}, 400)
        self.request(self.run + "/stop", {})
        self.finish("stopped")
        self.request(self.run + "/decision", {"id": pending["id"], "decision": "approve"}, 404)
        self.assertEqual(self.request(self.path)["messages"][-1]["approval"], "stopped")

    def test_slow_reader_gets_a_compact_snapshot(self):
        self.start("overflow")
        self.finish("completed")
        page = self.request(self.run + "?after=1")
        self.assertTrue(page["reset"])
        self.assertEqual(page["cursor"], page["events"][-1]["seq"])
        self.assertEqual([e["content"] for e in page["events"] if e["type"] == "delta"], ["x" * 300])
        self.assertLess(len(page["events"]), 10)

    def test_auth_and_unix_follow_are_separate(self):
        self.request(RUNS, self.body, 403, headers={})
        self.request("/api/chat/stream", self.body, 403, headers={})
        self.request(self.path, expect=403, headers={})
        self.start()
        pending = self.pending()
        self.request(self.run, expect=403, headers={})
        self.request(self.run + "/stop", {}, 403, headers={})
        path = str(self.home / "follow.sock")
        server = proxy.ThreadingUnixHTTPServer(path, self.handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        page = self.request("/api/v1/follow", headers={}, conn=proxy._UnixHTTPConnection(path, 3))
        self.assertEqual(page["events"][-1], pending)
        observer = load("follow", AI.parent / "complete/follow-agent.py")
        view = observer.render(observer.snapshot(path))
        self.assertIn(COMMAND, view)
        self.assertIn("Approval requested on phone", view)
        self.assertNotIn(KEY, view)
        page["events"].append({"type": "delta", "content": "\033]52;c;secret\a"})
        self.assertNotIn("\033", observer.render(page))
        self.assertNotIn("\a", observer.render(page))
        # A denied request is rejected on headers alone. Send it in a single
        # write so the 403 cannot race a second send on the local socket.
        body = json.dumps({"id": pending["id"], "decision": "approve"})
        with socket.socket(socket.AF_UNIX) as client:
            client.settimeout(3)
            client.connect(path)
            client.sendall(("POST %s/decision HTTP/1.0\r\nContent-Length: %d\r\n\r\n%s"
                            % (self.run, len(body), body)).encode())
            with http.client.HTTPResponse(client) as response:
                response.begin()
                self.assertEqual(response.status, 403)
        self.assertFalse((self.home / "count").exists())

    def test_process_death_does_not_replay_or_restore_approval(self):
        # Use two actual processes against the same private store and rotate the key.
        token = self.home / "run.token"
        token.write_text(KEY)
        def launch():
            with socket.socket() as sock:
                sock.bind(("127.0.0.1", 0))
                self.port = sock.getsockname()[1]
            process = subprocess.Popen([sys.executable, str(AI / "qwen-demo-server.py"),
                                        "--engine", self.engine_url, "--port", str(self.port),
                                        "--run-token-file", str(token)], stdout=subprocess.PIPE)
            self.addCleanup(process.stdout.close)
            self.addCleanup(process.wait, 5)
            self.addCleanup(process.kill)
            self.assertIn(b"serving on", process.stdout.readline())
            return process
        first = launch()
        self.assertFalse(token.exists())
        self.start()
        pending = self.pending()
        first.kill()
        first.wait(timeout=5)
        token.write_text("a" * 64)
        launch()
        headers = {"X-Omdroid-Session": "a" * 64}
        self.request(self.path, expect=403)
        self.assertEqual(self.request(self.path, headers=headers)["run"]["state"], "interrupted")
        self.request(self.run + "/decision", {"id": pending["id"], "decision": "approve"}, 404, headers=headers)
        self.assertEqual(self.request(RUNS, self.body, headers=headers)["run_id"], pending["run_id"])
        self.assertEqual(len(self.request(self.path, headers=headers)["messages"]), 1)
        self.assertFalse((self.home / "count").exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
