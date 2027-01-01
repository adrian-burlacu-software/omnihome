package com.phoshdroid.app.launch

import com.phoshdroid.app.proot.RootBrokerAuth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

class RootBrokerHardeningTest {
    @TempDir
    lateinit var tempDir: File

    private val brokerScript: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "rootfs/overlay/etc/phoshdroid/omdroid-rootd.py") }
            .first { it.isFile }

    @Test
    fun `writes 0600 64-hex per-session token rotates it and rejects symlinks`() {
        val runtimeDir = File(tempDir, "omarchy-runtime").apply { mkdirs() }
        val first = RootBrokerAuth.writeFreshToken(runtimeDir)
        val tokenFile = RootBrokerAuth.tokenFile(runtimeDir)

        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertEquals(first, tokenFile.readText().trim())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tokenFile.toPath())))

        val second = RootBrokerAuth.writeFreshToken(runtimeDir)
        assertTrue(second.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(first, second)
        assertEquals(second, tokenFile.readText().trim())

        RootBrokerAuth.clearToken(runtimeDir)
        assertFalse(tokenFile.exists())

        val outside = File(tempDir, "outside.txt").apply { writeText("keep") }
        Files.createSymbolicLink(tokenFile.toPath(), outside.toPath())
        assertThrows(IllegalStateException::class.java) {
            RootBrokerAuth.writeFreshToken(runtimeDir)
        }
        assertEquals("keep", outside.readText())
    }

    @Test
    fun `broker enforces session token rejects missing or wrong tokens and fails closed on SO_PEERCRED errors`() {
        val runtimeDir = File(tempDir, "omarchy-runtime").apply { mkdirs() }
        val token = RootBrokerAuth.writeFreshToken(runtimeDir)
        val sockPath = File(tempDir, "broker/sock").absolutePath

        val pythonHarness =
            """
            import importlib.machinery, importlib.util, json, os, pwd, socket, struct, subprocess, sys, tempfile, time

            broker_path, runtime_dir, sock_path, expected_token = sys.argv[1:5]
            me = pwd.getpwuid(os.getuid()).pw_name

            def send_req(path, payload):
                s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                s.settimeout(5.0)
                s.connect(path)
                try:
                    s.sendall(json.dumps(payload).encode("utf-8") + b"\n")
                    s.shutdown(socket.SHUT_WR)
                    buf = bytearray()
                    out = bytearray()
                    err = bytearray()
                    code = None
                    while True:
                        chunk = s.recv(65536)
                        if not chunk:
                            break
                        buf += chunk
                        while len(buf) >= 5:
                            ch, length = struct.unpack(">BI", bytes(buf[:5]))
                            if len(buf) < 5 + length:
                                break
                            body = bytes(buf[5:5 + length])
                            del buf[:5 + length]
                            if ch == 1:
                                out += body
                            elif ch in (2, 5):
                                err += body
                            elif ch == 3:
                                code = struct.unpack(">i", body[:4])[0]
                    return code, bytes(out), bytes(err)
                finally:
                    s.close()

            # 1. End-to-end live broker picking up XDG_RUNTIME_DIR/omdroid-root.token automatically.
            env = dict(os.environ, PYTHONDONTWRITEBYTECODE="1", XDG_RUNTIME_DIR=runtime_dir)
            proc = subprocess.Popen(
                [sys.executable, broker_path, "--socket", sock_path],
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                start_new_session=True,
            )
            try:
                ready = proc.stdout.readline().decode("utf-8", "replace")
                assert "token=required" in ready, f"expected token=required in {ready!r}"
                assert expected_token not in ready, "secret token must never be logged"

                # Missing token -> rejected.
                code, out, err = send_req(sock_path, {"argv": ["echo", "nope"], "user": me})
                assert code == 1 and out == b"" and b"unauthorized" in err, (code, out, err)

                # Wrong token -> rejected.
                code, out, err = send_req(sock_path, {"token": "0" * 64, "argv": ["echo", "nope"], "user": me})
                assert code == 1 and out == b"" and b"unauthorized" in err, (code, out, err)

                # Non-string token -> rejected.
                code, out, err = send_req(sock_path, {"token": ["list"], "argv": ["echo", "nope"], "user": me})
                assert code == 1 and out == b"" and b"unauthorized" in err, (code, out, err)

                # Non-dict JSON request -> rejected cleanly.
                code, out, err = send_req(sock_path, ["not-a-dict"])
                assert code == 1 and out == b"" and b"expected JSON object" in err, (code, out, err)

                # Matching token -> accepted; token env vars stripped even with keep_env=True.
                code, out, err = send_req(
                    sock_path,
                    {
                        "token": expected_token,
                        "argv": ["/bin/sh", "-c", "printf '%s|%s' \"${'$'}{OMDROID_ROOTD_TOKEN:-stripped}\" \"${'$'}{KEPT_VAR:-missing}\""],
                        "user": me,
                        "keep_env": True,
                        "env": {"OMDROID_ROOTD_TOKEN": expected_token, "KEPT_VAR": "ok"},
                    },
                )
                assert code == 0 and out == b"stripped|ok" and err == b"", (code, out, err)
            finally:
                proc.terminate()
                proc.wait(timeout=5)

            # 2. Startup fail-closed checks: bad permissions, symlink, missing --require-token.
            with tempfile.TemporaryDirectory() as d:
                bad_perm = os.path.join(d, "bad.token")
                with open(bad_perm, "w") as fh:
                    fh.write(expected_token + "\n")
                os.chmod(bad_perm, 0o644)
                r = subprocess.run(
                    [sys.executable, broker_path, "--socket", os.path.join(d, "s1"), "--token-file", bad_perm],
                    env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"),
                    capture_output=True, text=True, timeout=5,
                )
                assert r.returncode != 0 and not os.path.exists(os.path.join(d, "s1")), (r.returncode, r.stderr)

                link_tok = os.path.join(d, "link.token")
                os.symlink(os.path.join(runtime_dir, "omdroid-root.token"), link_tok)
                r = subprocess.run(
                    [sys.executable, broker_path, "--socket", os.path.join(d, "s2"), "--token-file", link_tok],
                    env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"),
                    capture_output=True, text=True, timeout=5,
                )
                assert r.returncode != 0 and not os.path.exists(os.path.join(d, "s2")), (r.returncode, r.stderr)

                r = subprocess.run(
                    [sys.executable, broker_path, "--socket", os.path.join(d, "s3"), "--require-token"],
                    env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1", XDG_RUNTIME_DIR=d),
                    capture_output=True, text=True, timeout=5,
                )
                assert r.returncode != 0 and not os.path.exists(os.path.join(d, "s3")), (r.returncode, r.stderr)

            # 3. SO_PEERCRED OSError must fail CLOSED (never fall through to read_header/run).
            loader = importlib.machinery.SourceFileLoader("rootd_hardening", broker_path)
            spec = importlib.util.spec_from_loader("rootd_hardening", loader)
            broker = importlib.util.module_from_spec(spec)
            loader.exec_module(broker)

            class FailingPeerCredSocket:
                def __init__(self):
                    self.sent = bytearray()
                    self.closed = False
                    self.recv_called = False
                def getsockopt(self, *args):
                    raise OSError("SO_PEERCRED unsupported")
                def recv(self, *args):
                    self.recv_called = True
                    return b'{"argv":["id"]}\n'
                def sendall(self, data):
                    self.sent += data
                def close(self):
                    self.closed = True

            fake_sock = FailingPeerCredSocket()
            broker.handle(fake_sock)
            assert fake_sock.closed, "socket must be closed"
            assert not fake_sock.recv_called, "must reject before reading request header"
            assert b"peer credentials unavailable" in bytes(fake_sock.sent), bytes(fake_sock.sent)
            print("ALL_HARDENING_CHECKS_PASSED")
            """.trimIndent()

        val proc =
            ProcessBuilder("python3", "-B", "-c", pythonHarness, brokerScript.absolutePath, runtimeDir.absolutePath, sockPath, token)
                .redirectErrorStream(true)
                .start()
        assertTrue(proc.waitFor(30, TimeUnit.SECONDS), "Python broker hardening harness timed out")
        val output = proc.inputStream.bufferedReader().readText()
        assertEquals(0, proc.exitValue(), "Broker hardening harness failed:\n$output")
        assertTrue(output.contains("ALL_HARDENING_CHECKS_PASSED"), output)
    }
}
