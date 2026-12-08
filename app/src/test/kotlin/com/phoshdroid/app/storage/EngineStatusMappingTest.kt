package com.phoshdroid.app.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Pure-Python (no Android) unit tests for the proxy half of `engine.status` lifecycle reporting
 * and `engine.want` / `engine.restart` handling in `rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py`.
 */
class EngineStatusMappingTest {
    @TempDir
    lateinit var tempDir: File

    private val proxyScript: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py") }
            .first { it.isFile }

    private fun runPython(script: String): String {
        val pb = ProcessBuilder("python3", "-B", "-c", script, proxyScript.absolutePath, tempDir.absolutePath)
            .redirectErrorStream(true)
        pb.environment()["PYTHONDONTWRITEBYTECODE"] = "1"
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals(0, code, "python3 test failed (exit $code):\n$output")
        return output
    }

    @Test
    fun `pure status parsing and mapping cover every engine_status lifecycle state`() {
        runPython(
            """
            import importlib.util
            import sys

            proxy_path = sys.argv[1]
            spec = importlib.util.spec_from_file_location("qds_status_map", proxy_path)
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)

            # 1. parse_engine_status validates schema and rejects malformed payloads.
            assert mod.parse_engine_status(None) is None
            assert mod.parse_engine_status([]) is None
            assert mod.parse_engine_status({}) is None
            assert mod.parse_engine_status({"state": "   "}) is None

            parsed = mod.parse_engine_status({
                "state": "crashed",
                "recoverable": True,
                "exit_code": 137,
                "crashes": 1,
                "max_crashes": 3,
                "backoff_s": 2,
                "pid": None,
                "reason": "sigkill_lmk",
                "updated_at": 1700000000,
            })
            assert parsed == {
                "state": "crashed",
                "recoverable": True,
                "exit_code": 137,
                "crashes": 1,
                "max_crashes": 3,
                "backoff_s": 2,
                "pid": None,
                "reason": "sigkill_lmk",
                "updated_at": 1700000000,
            }, parsed

            # Boolean masquerading as int must not slip through.
            sanitized = mod.parse_engine_status({"state": "cold", "exit_code": True, "crashes": -5})
            assert sanitized["exit_code"] is None and sanitized["crashes"] == 0 and sanitized["recoverable"] is True

            # 2. Recoverably crashed engine -> HTTP 200 (alive session, recoverable on next turn).
            code, body = mod.map_engine_status(parsed, proxy_state="warm", engine_up=False, model="Qwen4")
            assert code == 200, (code, body)
            assert body["state"] == "crashed"
            assert body["recoverable"] is True
            assert body["exit_code"] == 137
            assert body["crashes"] == 1
            assert body["max_crashes"] == 3
            assert body["backoff_s"] == 2
            assert body["reason"] == "sigkill_lmk"
            assert body["engine_state"] == "cold"
            assert body["model"] == "Qwen4"

            # 3. Unrecoverable crash-limit failure -> HTTP 503 with full lifecycle fields.
            failed = mod.parse_engine_status({
                "state": "failed",
                "recoverable": False,
                "exit_code": 137,
                "crashes": 3,
                "max_crashes": 3,
                "backoff_s": 0,
                "pid": None,
                "reason": "crash_limit",
                "updated_at": 1700000010,
            })
            code, body = mod.map_engine_status(failed, proxy_state="warm", engine_up=False, model="Qwen4")
            assert code == 503, (code, body)
            assert body["state"] == "failed"
            assert body["recoverable"] is False
            assert body["exit_code"] == 137
            assert body["crashes"] == 3
            assert body["reason"] == "crash_limit"
            assert body["engine_state"] == "offline"

            # 4. Clean stop -> HTTP 503, recoverable False.
            stopped = mod.parse_engine_status({
                "state": "stopped",
                "recoverable": False,
                "exit_code": 0,
                "crashes": 0,
                "reason": "clean_exit",
            })
            code, body = mod.map_engine_status(stopped, proxy_state="warm", engine_up=False)
            assert code == 503 and body["state"] == "stopped" and body["recoverable"] is False and body["reason"] == "clean_exit"

            # 5. Cold (released) -> HTTP 200, recoverable True.
            cold = mod.parse_engine_status({
                "state": "cold",
                "recoverable": True,
                "exit_code": 143,
                "crashes": 0,
                "reason": "released",
            })
            code, body = mod.map_engine_status(cold, proxy_state="warm", engine_up=False, model="Qwen4")
            assert code == 200 and body["state"] == "cold" and body["engine_state"] == "cold"
            assert body["recoverable"] is True and body["exit_code"] == 143 and body["reason"] == "released"

            # 6. Restarting -> HTTP 503, engine_state loading, recoverable True.
            restarting = mod.parse_engine_status({
                "state": "restarting",
                "recoverable": True,
                "exit_code": 143,
                "crashes": 0,
                "reason": "restart",
            })
            code, body = mod.map_engine_status(restarting, proxy_state="loading", engine_up=False)
            assert code == 503 and body["state"] == "restarting" and body["engine_state"] == "loading"
            assert body["recoverable"] is True and body["reason"] == "restart"

            # 7. Running: 503 while initial warm-up is loading; 200 once warm & answering; 503 if not answering yet.
            running = mod.parse_engine_status({
                "state": "running",
                "recoverable": True,
                "exit_code": 0,
                "crashes": 0,
                "pid": 4321,
                "reason": "started",
            })
            code, body = mod.map_engine_status(running, proxy_state="loading", engine_up=True, model="Qwen4")
            assert code == 503 and body["state"] == "running" and body["engine_state"] == "loading"
            code, body = mod.map_engine_status(running, proxy_state="warm", engine_up=True, model="Qwen4")
            assert code == 200 and body["state"] == "running" and body["engine_state"] == "warm" and body["model"] == "Qwen4"
            code, body = mod.map_engine_status(running, proxy_state="warm", engine_up=False, error="timed out")
            assert code == 503 and body["state"] == "running" and body["engine_state"] == "loading"

            # 8. In-flight release marker overrides stale "running" status cleanly without flicker.
            code, body = mod.map_engine_status(running, proxy_state="cold", engine_up=False, release_pending=True)
            assert code == 200 and body["state"] == "cold" and body["engine_state"] == "cold" and body["reason"] == "released"

            # 9. Legacy bare-engine compatibility when both engine.status and proxy_state are absent.
            code, body = mod.map_engine_status(None, proxy_state=None, engine_up=True, model="stub-qwen")
            assert code == 200 and body == {"model": "stub-qwen"}, (code, body)
            code, body = mod.map_engine_status(None, proxy_state=None, engine_up=False, error="conn refused")
            assert code == 503 and body == {"error": "conn refused"}, (code, body)
            """.trimIndent(),
        )
    }

    @Test
    fun `ensure_ready writes engine_restart on hung warm engine, writes engine_want on cold or crashed, and api status exposes lifecycle`() {
        runPython(
            """
            import importlib.util
            import json
            import os
            import sys
            import threading
            import time
            import urllib.error
            import urllib.request
            from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

            proxy_path, tmp_root = sys.argv[1], sys.argv[2]
            os.environ["HOME"] = os.path.join(tmp_root, "home")
            os.makedirs(os.environ["HOME"], exist_ok=True)

            spec = importlib.util.spec_from_file_location("qds_engine_ctrl", proxy_path)
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)

            class ToggleEngine(BaseHTTPRequestHandler):
                ready = False

                def log_message(self, fmt, *args):
                    pass

                def do_GET(self):
                    if not ToggleEngine.ready:
                        self.send_response(503)
                        self.end_headers()
                        self.wfile.write(b'{"error":"not ready"}')
                        return
                    body = json.dumps({"data": [{"id": "Qwen4-test"}]}).encode("utf-8")
                    self.send_response(200)
                    self.send_header("content-type", "application/json")
                    self.send_header("content-length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)

            stub = ThreadingHTTPServer(("127.0.0.1", 0), ToggleEngine)
            threading.Thread(target=stub.serve_forever, daemon=True).start()
            engine_url = f"http://127.0.0.1:{stub.server_address[1]}"

            def write_status(ctrl_dir, payload):
                path = os.path.join(ctrl_dir, "engine.status")
                with open(path, "w", encoding="utf-8") as fh:
                    json.dump(payload, fh)

            try:
                # Case A: Warm engine fails short health probe -> writes engine.restart and waits BOUNDED (not 300 s).
                ctrl_a = os.path.join(tmp_root, "ctrl_a")
                os.makedirs(ctrl_a, exist_ok=True)
                write_status(ctrl_a, {
                    "state": "running", "recoverable": True, "exit_code": 0,
                    "crashes": 0, "max_crashes": 3, "backoff_s": 0, "pid": 999, "reason": "started", "updated_at": 1,
                })
                ToggleEngine.ready = False
                st_a = mod.EngineState(
                    engine_url, ctrl_a, start_timeout_s=300.0, restart_timeout_s=0.4,
                    health_probe_timeout_s=0.5, log=lambda *_: None,
                )
                st_a.state = mod.ENGINE_STATE_WARM
                t0 = time.monotonic()
                ok = st_a.ensure_ready()
                elapsed = time.monotonic() - t0
                assert ok is False
                assert os.path.isfile(os.path.join(ctrl_a, "engine.restart")), "expected engine.restart marker"
                assert not os.path.exists(os.path.join(ctrl_a, "engine.want")), "must not write engine.want for hung warm engine"
                assert elapsed < 3.0, f"expected bounded restart wait, took {elapsed:.2f}s"

                # Now simulate omdroid-ai.sh honouring engine.restart and engine coming back up.
                os.unlink(os.path.join(ctrl_a, "engine.restart"))
                st_a.state = mod.ENGINE_STATE_WARM
                res = {}
                def run_restart():
                    res["ok"] = st_a.ensure_ready()
                th = threading.Thread(target=run_restart, daemon=True)
                th.start()
                deadline = time.monotonic() + 5.0
                while not os.path.isfile(os.path.join(ctrl_a, "engine.restart")) and time.monotonic() < deadline:
                    time.sleep(0.02)
                assert os.path.isfile(os.path.join(ctrl_a, "engine.restart"))
                ToggleEngine.ready = True
                th.join(timeout=5.0)
                assert res.get("ok") is True and st_a.state == mod.ENGINE_STATE_WARM

                # Case B: Cold engine (released externally via onTrimMemory while proxy still thought warm) -> writes engine.want.
                ctrl_b = os.path.join(tmp_root, "ctrl_b")
                os.makedirs(ctrl_b, exist_ok=True)
                write_status(ctrl_b, {
                    "state": "cold", "recoverable": True, "exit_code": 143,
                    "crashes": 0, "max_crashes": 3, "backoff_s": 0, "pid": None, "reason": "released", "updated_at": 2,
                })
                ToggleEngine.ready = False
                st_b = mod.EngineState(
                    engine_url, ctrl_b, start_timeout_s=5.0, restart_timeout_s=1.0,
                    health_probe_timeout_s=0.5, log=lambda *_: None,
                )
                st_b.state = mod.ENGINE_STATE_WARM
                res_b = {}
                def run_cold_wake():
                    res_b["ok"] = st_b.ensure_ready()
                th_b = threading.Thread(target=run_cold_wake, daemon=True)
                th_b.start()
                deadline = time.monotonic() + 5.0
                while not os.path.isfile(os.path.join(ctrl_b, "engine.want")) and time.monotonic() < deadline:
                    time.sleep(0.02)
                assert os.path.isfile(os.path.join(ctrl_b, "engine.want")), "expected engine.want marker for cold engine"
                assert not os.path.exists(os.path.join(ctrl_b, "engine.restart"))
                ToggleEngine.ready = True
                th_b.join(timeout=5.0)
                assert res_b.get("ok") is True and st_b.state == mod.ENGINE_STATE_WARM

                # Case C: Recoverably crashed engine -> /api/status returns 200 with real lifecycle fields,
                #         and ensure_ready() writes engine.want (not engine.restart).
                ctrl_c = os.path.join(tmp_root, "ctrl_c")
                os.makedirs(ctrl_c, exist_ok=True)
                write_status(ctrl_c, {
                    "state": "crashed", "recoverable": True, "exit_code": 137,
                    "crashes": 1, "max_crashes": 3, "backoff_s": 2, "pid": None, "reason": "sigkill_lmk", "updated_at": 3,
                })
                ToggleEngine.ready = False
                st_c = mod.EngineState(
                    engine_url, ctrl_c, start_timeout_s=5.0, restart_timeout_s=1.0,
                    health_probe_timeout_s=0.5, log=lambda *_: None,
                )
                st_c.state = mod.ENGINE_STATE_WARM
                st_c.model = "Qwen4-test"

                class StatusProxy(mod.Handler):
                    engine = engine_url
                    engine_state = st_c
                    def log_message(self, fmt, *args):
                        pass

                proxy = ThreadingHTTPServer(("127.0.0.1", 0), StatusProxy)
                threading.Thread(target=proxy.serve_forever, daemon=True).start()
                try:
                    def get_status():
                        req = urllib.request.Request(f"http://127.0.0.1:{proxy.server_address[1]}/api/status")
                        try:
                            with urllib.request.urlopen(req, timeout=5) as resp:
                                return resp.status, json.loads(resp.read().decode("utf-8"))
                        except urllib.error.HTTPError as err:
                            return err.code, json.loads(err.read().decode("utf-8"))

                    code, body = get_status()
                    assert code == 200, (code, body)
                    assert body["state"] == "crashed"
                    assert body["recoverable"] is True
                    assert body["exit_code"] == 137
                    assert body["crashes"] == 1
                    assert body["reason"] == "sigkill_lmk"
                    assert body["engine_state"] == "cold"

                    # Unrecoverable crash cap -> 503 and ensure_ready() fails fast without writing markers.
                    write_status(ctrl_c, {
                        "state": "failed", "recoverable": False, "exit_code": 137,
                        "crashes": 3, "max_crashes": 3, "backoff_s": 0, "pid": None, "reason": "crash_limit", "updated_at": 4,
                    })
                    code, body = get_status()
                    assert code == 503 and body["state"] == "failed" and body["recoverable"] is False and body["crashes"] == 3
                    t0 = time.monotonic()
                    assert st_c.ensure_ready() is False
                    assert time.monotonic() - t0 < 2.0
                    assert not os.path.exists(os.path.join(ctrl_c, "engine.want"))
                    assert not os.path.exists(os.path.join(ctrl_c, "engine.restart"))
                finally:
                    proxy.shutdown()
                    proxy.server_close()
            finally:
                stub.shutdown()
                stub.server_close()
            """.trimIndent(),
        )
    }
}
