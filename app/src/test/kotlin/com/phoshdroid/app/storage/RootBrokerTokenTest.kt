package com.phoshdroid.app.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Pure-Python (no Android) unit tests for per-session root broker token loading and request shaping
 * in `rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py` and
 * `rootfs/overlay/etc/phoshdroid/omdroid_root.py`.
 */
class RootBrokerTokenTest {
    @TempDir
    lateinit var tempDir: File

    private val repoRoot: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "rootfs/overlay/etc/phoshdroid/omdroid_root.py").isFile }

    private fun runPython(script: String): String {
        val pb = ProcessBuilder("python3", "-B", "-c", script, repoRoot.absolutePath, tempDir.absolutePath)
            .redirectErrorStream(true)
        pb.environment()["PYTHONDONTWRITEBYTECODE"] = "1"
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals(0, code, "python3 test failed (exit $code):\n$output")
        return output
    }

    @Test
    fun `request shaping handles token present, absent (logged once at INFO), and unreadable in both proxy and omdroid_root`() {
        runPython(
            """
            import importlib.util
            import os
            import sys

            repo_root, tmp_root = sys.argv[1], sys.argv[2]
            proxy_path = os.path.join(repo_root, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py")
            root_client_path = os.path.join(repo_root, "rootfs/overlay/etc/phoshdroid/omdroid_root.py")

            def load_mod(name, path):
                spec = importlib.util.spec_from_file_location(name, path)
                mod = importlib.util.module_from_spec(spec)
                spec.loader.exec_module(mod)
                return mod

            qds = load_mod("qds_token_test", proxy_path)
            omr = load_mod("omr_token_test", root_client_path)

            # Default path matches omdroid-rootd.py: XDG_RUNTIME_DIR/omdroid-root.token (or /run/user/1000/omdroid-root.token).
            assert qds.default_root_token_path({"XDG_RUNTIME_DIR": "/run/user/1000"}) == "/run/user/1000/omdroid-root.token"
            assert qds.default_root_token_path({}) == "/run/user/1000/omdroid-root.token"
            assert qds.root_token_path({"OMDROID_ROOTD_TOKEN_FILE": "/custom/t.tok"}) == "/custom/t.tok"
            assert omr.default_token_path({"XDG_RUNTIME_DIR": "/run/user/1000"}) == "/run/user/1000/omdroid-root.token"
            assert omr.default_token_path({}) == "/run/user/1000/omdroid-root.token"
            assert omr.token_path({"OMDROID_ROOTD_TOKEN_FILE": "/custom/t.tok"}) == "/custom/t.tok"

            secret = "a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r8s9t0"
            valid_file = os.path.join(tmp_root, "omdroid-root.token")
            with open(valid_file, "w", encoding="ascii") as fh:
                fh.write(secret + "\n")
            os.chmod(valid_file, 0o600)

            missing_file = os.path.join(tmp_root, "does-not-exist.token")

            # Unreadable variants: symlink, directory, empty, bad encoding, oversized, and mode 0000 (non-root).
            sym_file = os.path.join(tmp_root, "symlink.token")
            os.symlink(valid_file, sym_file)
            dir_file = os.path.join(tmp_root, "dir.token")
            os.mkdir(dir_file)
            empty_file = os.path.join(tmp_root, "empty.token")
            with open(empty_file, "w", encoding="ascii") as fh:
                fh.write("   \n")
            bad_bytes_file = os.path.join(tmp_root, "bad.token")
            with open(bad_bytes_file, "wb") as fh:
                fh.write(b"\xff\xfe\x00notascii")
            huge_file = os.path.join(tmp_root, "huge.token")
            with open(huge_file, "w", encoding="ascii") as fh:
                fh.write("x" * 5000)
            noperm_file = os.path.join(tmp_root, "noperm.token")
            with open(noperm_file, "w", encoding="ascii") as fh:
                fh.write(secret + "\n")
            os.chmod(noperm_file, 0o000)

            try:
                unreadable_cases = [sym_file, dir_file, empty_file, bad_bytes_file, huge_file]
                if os.geteuid() != 0:
                    unreadable_cases.append(noperm_file)

                for label, shaper, reset_once in (
                    ("qwen-demo-server", qds.shape_root_broker_request, lambda: setattr(qds, "_ROOT_BROKER_UNAUTH_LOGGED", False)),
                    ("omdroid_root", omr.shape_request, lambda: setattr(omr, "_UNAUTH_LOGGED", False)),
                ):
                    reset_once()
                    base_req = {
                        "argv": ["/bin/true"],
                        "cwd": "/home/omarchy",
                        "env": {
                            "PATH": "/usr/bin",
                            "OMDROID_ROOTD_TOKEN": "leaked-env",
                            "OMDROID_ROOTD_TOKEN_FILE": valid_file,
                        },
                        "env_extra": {"FOO": "1", "OMDROID_ROOTD_TOKEN": "leaked-extra"},
                        "user": "root",
                        "tty": None,
                        "keep_env": False,
                    }

                    # 1. Present: attaches top-level "token", strips token env vars, never mutates input, never logs secret.
                    logs = []
                    shaped = shaper(base_req, token_file=valid_file, log=logs.append)
                    assert shaped["token"] == secret, f"{label}: missing/wrong token: {shaped}"
                    assert "token" not in base_req, f"{label}: must not mutate input dict"
                    assert "OMDROID_ROOTD_TOKEN" not in shaped["env"]
                    assert "OMDROID_ROOTD_TOKEN_FILE" not in shaped["env"]
                    assert "OMDROID_ROOTD_TOKEN" not in shaped["env_extra"]
                    assert shaped["env"]["PATH"] == "/usr/bin" and shaped["env_extra"]["FOO"] == "1"
                    assert not any(secret in line for line in logs), f"{label}: secret leaked into logs!"

                    # 2. Absent: omits "token" and logs ONCE at INFO that root calls are unauthenticated.
                    logs.clear()
                    req_with_stale = dict(base_req, token="stale-should-be-dropped")
                    s1 = shaper(req_with_stale, token_file=missing_file, log=logs.append)
                    s2 = shaper(req_with_stale, token_file=missing_file, log=logs.append)
                    assert "token" not in s1 and "token" not in s2, f"{label}: token must be omitted when absent"
                    assert len(logs) == 1, f"{label}: expected INFO log exactly once, got {logs}"
                    assert "INFO" in logs[0] and "unauthenticated" in logs[0].lower(), f"{label}: unexpected log: {logs[0]}"

                    # 3. Unreadable: omits "token" cleanly and never leaks secret bytes into logs.
                    for bad_path in unreadable_cases:
                        logs.clear()
                        su = shaper(base_req, token_file=bad_path, log=logs.append)
                        assert "token" not in su, f"{label}: unreadable {bad_path} must omit token"
                        assert len(logs) == 1 and "unreadable" in logs[0].lower(), f"{label}: expected unreadable warning for {bad_path}: {logs}"
                        assert not any(secret in line for line in logs), f"{label}: secret leaked in unreadable log!"
            finally:
                os.chmod(noperm_file, 0o600)
            """.trimIndent(),
        )
    }

    @Test
    fun `proxy root shell calls through sudo and omdroid_root attach top-level token on wire and strip env for unprivileged shell`() {
        runPython(
            """
            import hmac
            import importlib.util
            import json
            import os
            import socket
            import struct
            import sys
            import threading

            repo_root, tmp_root = sys.argv[1], sys.argv[2]
            proxy_path = os.path.join(repo_root, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py")
            sudo_path = os.path.join(repo_root, "rootfs/overlay/etc/phoshdroid/sudo")

            spec = importlib.util.spec_from_file_location("qds_wire_test", proxy_path)
            qds = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(qds)

            sock_path = os.path.join(tmp_root, "broker.sock")
            received = []
            state = {"require_token": True, "expected_token": None}

            server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            server.bind(sock_path)
            server.listen(16)
            stop_evt = threading.Event()

            def serve():
                server.settimeout(0.1)
                while not stop_evt.is_set():
                    try:
                        conn, _ = server.accept()
                    except socket.timeout:
                        continue
                    except OSError:
                        break
                    try:
                        buf = b""
                        while b"\n" not in buf:
                            chunk = conn.recv(4096)
                            if not chunk:
                                break
                            buf += chunk
                        req = json.loads(buf.split(b"\n", 1)[0].decode("utf-8"))
                        received.append(req)
                        if state["require_token"]:
                            provided = req.get("token")
                            ok = (
                                isinstance(provided, str)
                                and isinstance(state["expected_token"], str)
                                and hmac.compare_digest(provided, state["expected_token"])
                            )
                            if not ok:
                                err = b"omdroid-rootd: unauthorized request\n"
                                conn.sendall(struct.pack(">BI", 5, len(err)) + err)
                                conn.sendall(struct.pack(">BI", 3, 4) + struct.pack(">i", 1))
                                continue
                        out = ("ran:" + " ".join(req.get("argv", [])) + "\n").encode("utf-8")
                        conn.sendall(struct.pack(">BI", 1, len(out)) + out)
                        conn.sendall(struct.pack(">BI", 3, 4) + struct.pack(">i", 0))
                    finally:
                        conn.close()

            t = threading.Thread(target=serve, daemon=True)
            t.start()

            secret = "9f8e7d6c5b4a32109f8e7d6c5b4a32109f8e7d6c"
            token_file = os.path.join(tmp_root, "omdroid-root.token")
            with open(token_file, "w", encoding="ascii") as fh:
                fh.write(secret + "\n")
            os.chmod(token_file, 0o600)

            old_sock = os.environ.get("OMDROID_ROOTD_SOCK")
            old_tok_env = os.environ.get("OMDROID_ROOTD_TOKEN_FILE")
            old_raw_tok = os.environ.get("OMDROID_ROOTD_TOKEN")
            os.environ["OMDROID_ROOTD_SOCK"] = sock_path
            os.environ["OMDROID_ROOTD_TOKEN_FILE"] = token_file
            os.environ["OMDROID_ROOTD_TOKEN"] = "must-be-stripped"

            try:
                # 1. Token present + broker requires token -> preflight and command both carry top-level "token".
                state["require_token"] = True
                state["expected_token"] = secret
                received.clear()
                res = qds.run_shell_command(
                    "echo root-ok",
                    cwd=tmp_root,
                    root=True,
                    sudo_path=sudo_path,
                    token_file=token_file,
                )
                assert res["status"] == "ok" and res["exit_code"] == 0, res
                assert len(received) == 2, f"expected preflight + command, got {received}"
                assert all(r.get("token") == secret for r in received), received
                assert all("OMDROID_ROOTD_TOKEN" not in (r.get("env") or {}) for r in received)

                # 2. Token absent + broker does NOT require token -> omits "token" and keeps working.
                missing = os.path.join(tmp_root, "absent.token")
                state["require_token"] = False
                received.clear()
                res2 = qds.run_shell_command(
                    "echo unauth-ok",
                    cwd=tmp_root,
                    root=True,
                    sudo_path=sudo_path,
                    token_file=missing,
                )
                assert res2["status"] == "ok" and res2["exit_code"] == 0, res2
                assert len(received) == 2 and all("token" not in r for r in received), received

                # 3. Token absent + broker REQUIRES token -> fails closed cleanly.
                state["require_token"] = True
                received.clear()
                res3 = qds.run_shell_command(
                    "echo must-fail",
                    cwd=tmp_root,
                    root=True,
                    sudo_path=sudo_path,
                    token_file=missing,
                )
                assert res3["status"] == "error" and "unauthorized" in res3["output"], res3

                # 4. Unprivileged shell command has OMDROID_ROOTD_TOKEN* stripped from env.
                res4 = qds.run_shell_command(
                    'python3 -c "import os; print((os.environ.get(\'OMDROID_ROOTD_TOKEN\') or \'\') + \'|\' + (os.environ.get(\'OMDROID_ROOTD_TOKEN_FILE\') or \'\'))"',
                    cwd=tmp_root,
                    root=False,
                )
                assert res4["status"] == "ok" and res4["output"].strip() == "|", res4
            finally:
                stop_evt.set()
                server.close()
                t.join(timeout=2.0)
                for key, old in (
                    ("OMDROID_ROOTD_SOCK", old_sock),
                    ("OMDROID_ROOTD_TOKEN_FILE", old_tok_env),
                    ("OMDROID_ROOTD_TOKEN", old_raw_tok),
                ):
                    if old is None:
                        os.environ.pop(key, None)
                    else:
                        os.environ[key] = old
            """.trimIndent(),
        )
    }
}
