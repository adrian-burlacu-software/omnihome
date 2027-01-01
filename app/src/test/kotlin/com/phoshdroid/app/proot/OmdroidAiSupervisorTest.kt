package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Exercises `rootfs/overlay/etc/phoshdroid/ai/omdroid-ai.sh` in real bash against shim engines
 * (and, in the crash-survival test, the real `qwen-demo-server.py`) to verify crash recovery,
 * crash-cap stability, `SIGTERM -> SIGKILL` escalation, and `engine.restart`.
 */
class OmdroidAiSupervisorTest {
    @TempDir
    lateinit var tempDir: File

    private val repoRoot: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "rootfs/overlay/etc/phoshdroid/ai/omdroid-ai.sh").isFile }

    private val aiOverlay: File get() = File(repoRoot, "rootfs/overlay/etc/phoshdroid/ai")

    private data class Sandbox(
        val root: File,
        val home: File,
        val stage: File,
        val runtime: File,
        val control: File,
        val script: File,
        val engineSocket: File,
        val proxySocket: File,
        val proxyPort: Int,
        val launchesFile: File,
    )

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun createSandbox(
        name: String,
        useRealProxy: Boolean,
        llamaShimBody: String,
    ): Sandbox {
        val root = File(tempDir, name).apply { mkdirs() }
        val home = File(root, "home").apply { mkdirs() }
        val stage = File(root, "ai").apply { mkdirs() }
        val runtime = File(root, "runtime").apply { mkdirs() }
        val control = File(home, ".local/state/omdroid/engine").apply { mkdirs() }
        File(stage, "bin").mkdirs()
        val bin = File(home, ".local/bin").apply { mkdirs() }
        File(home, ".config/omdroid").mkdirs()
        val modelName = "Qwen4-Test-GGUF"
        val modelDir = File(home, "models/$modelName").apply { mkdirs() }
        File(home, ".config/omdroid/ai-model").writeText("$modelName\n")
        val gguf = File(modelDir, "model.gguf").apply { writeText("GGUF") }
        val engineSocket = File(runtime, "llama.sock")
        val proxySocket = File(runtime, "omdroid-proxy.sock")
        val proxyPort = freePort()
        File(home, ".config/omdroid/ai-engine").writeText(
            """
            backend=llamacpp
            port=41234
            arg=-m
            arg=${gguf.absolutePath}
            arg=-lm
            arg=mmap
            arg=-nr
            arg=--host
            arg=${engineSocket.absolutePath}
            """.trimIndent() + "\n",
        )

        val scriptText =
            File(aiOverlay, "omdroid-ai.sh")
                .readText()
                .replace("/etc/phoshdroid/ai", stage.absolutePath)
        val script =
            File(stage, "omdroid-ai.sh").apply {
                writeText(scriptText)
                setExecutable(true)
            }
        File(aiOverlay, "qwen-demo-server.py").copyTo(File(stage, "qwen-demo-server.py"), overwrite = true)
        File(aiOverlay, "models.json").copyTo(File(stage, "models.json"), overwrite = true)

        val realPython = "/usr/bin/python3"
        val pythonShim =
            if (useRealProxy) {
                """
                #!/bin/bash
                case "${'$'}*" in
                  *"-m pip --version"*) exit 0 ;;
                esac
                exec $realPython "${'$'}@"
                """.trimIndent() + "\n"
            } else {
                """
                #!/bin/bash
                case "${'$'}*" in
                  *"-m pip --version"*) exit 0 ;;
                  *qwen-demo-server.py*) printf '%s\n' "${'$'}${'$'}" > "${'$'}HOME/proxy.pid"; exec sleep 60 ;;
                esac
                exec $realPython "${'$'}@"
                """.trimIndent() + "\n"
            }
        val binPython =
            File(bin, "python3").apply {
                writeText(pythonShim)
                setExecutable(true)
            }
        val venvPython = File(home, ".local/share/omdroid/python/bin/python3")
        venvPython.parentFile?.mkdirs()
        venvPython.writeText("#!/bin/bash\nexec \"${binPython.absolutePath}\" \"\$@\"\n")
        venvPython.setExecutable(true)

        File(bin, "getconf").apply {
            writeText("#!/bin/bash\n[ \"\$1\" = PAGESIZE ] && { echo 4096; exit 0; }\nexec /usr/bin/getconf \"\$@\"\n")
            setExecutable(true)
        }
        File(bin, "vulkan_tf").apply {
            writeText("#!/bin/bash\nexit 0\n")
            setExecutable(true)
        }
        File(bin, "llama-server").apply {
            writeText("#!/bin/bash\n$llamaShimBody\n")
            setExecutable(true)
        }

        return Sandbox(
            root = root,
            home = home,
            stage = stage,
            runtime = runtime,
            control = control,
            script = script,
            engineSocket = engineSocket,
            proxySocket = proxySocket,
            proxyPort = proxyPort,
            launchesFile = File(home, "llama-launches"),
        )
    }

    private fun startScript(
        sandbox: Sandbox,
        extraEnv: Map<String, String> = emptyMap(),
    ): Pair<Process, File> {
        val stderrFile = File(sandbox.root, "stderr.log")
        val stdoutFile = File(sandbox.root, "stdout.log")
        val pb =
            ProcessBuilder("bash", sandbox.script.absolutePath)
                .redirectOutput(stdoutFile)
                .redirectError(stderrFile)
        pb.environment().clear()
        pb.environment()["OMDROID_PROXY_PORT"] = sandbox.proxyPort.toString()
        pb.environment()["HOME"] = sandbox.home.absolutePath
        pb.environment()["PATH"] = "/usr/bin:/bin"
        pb.environment()["LANG"] = "C.UTF-8"
        pb.environment()["XDG_RUNTIME_DIR"] = sandbox.runtime.absolutePath
        pb.environment()["PYTHONDONTWRITEBYTECODE"] = "1"
        pb.environment().putAll(extraEnv)
        return pb.start() to stderrFile
    }

    private fun stopProcess(proc: Process) {
        if (!proc.isAlive) return
        proc.destroy()
        if (!proc.waitFor(10, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            proc.waitFor(5, TimeUnit.SECONDS)
        }
    }

    private fun awaitCondition(
        timeoutMs: Long = 10_000L,
        message: String,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            Thread.sleep(50)
        }
        assertTrue(predicate(), message)
    }

    private fun httpGet(
        port: Int,
        path: String,
    ): Pair<Int, String> {
        val conn = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 2000
        return try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader()?.readText().orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun readStatus(sandbox: Sandbox): String =
        File(sandbox.control, "engine.status").takeIf { it.isFile }?.readText().orEmpty()

    private fun launchCount(sandbox: Sandbox): Int =
        if (sandbox.launchesFile.isFile) sandbox.launchesFile.readLines().count { it.isNotBlank() } else 0

    @Test
    fun `engine crash keeps the real proxy answering status, records crash state, and relaunches on want`() {
        val stubEnginePy = File(tempDir, "stub_unix_engine.py")
        stubEnginePy.writeText(
            """
            import json, os, socketserver, sys
            from http.server import BaseHTTPRequestHandler

            sock_path = sys.argv[1]
            if os.path.exists(sock_path):
                os.unlink(sock_path)

            class H(BaseHTTPRequestHandler):
                protocol_version = "HTTP/1.1"
                def log_message(self, fmt, *args):
                    pass
                def do_GET(self):
                    body = json.dumps({"object": "list", "data": [{"id": "Qwen4-Test-GGUF"}]}).encode()
                    self.send_response(200)
                    self.send_header("content-type", "application/json")
                    self.send_header("content-length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                def do_POST(self):
                    n = int(self.headers.get("content-length") or 0)
                    if n:
                        self.rfile.read(n)
                    frame = b'data: {"choices":[{"index":0,"delta":{"content":"ok"}}]}\n\ndata: [DONE]\n\n'
                    self.send_response(200)
                    self.send_header("content-type", "text/event-stream")
                    self.send_header("content-length", str(len(frame)))
                    self.end_headers()
                    self.wfile.write(frame)

            class UnixServer(socketserver.ThreadingUnixStreamServer):
                daemon_threads = True

            UnixServer(sock_path, H).serve_forever()
            """.trimIndent() + "\n",
        )

        val sandbox =
            createSandbox(
                name = "crash-real-proxy",
                useRealProxy = true,
                llamaShimBody =
                    """
                    echo x >> "${'$'}HOME/llama-launches"
                    sock=""
                    prev=""
                    for a in "${'$'}@"; do
                        [ "${'$'}prev" = "--host" ] && sock="${'$'}a"
                        prev="${'$'}a"
                    done
                    exec /usr/bin/python3 "${stubEnginePy.absolutePath}" "${'$'}sock"
                    """.trimIndent(),
            )

        val (proc, stderrFile) =
            startScript(
                sandbox,
                extraEnv =
                    mapOf(
                        "OMDROID_AI_ENGINE_STOP_WAIT_S" to "1",
                        "OMDROID_AI_ENGINE_BACKOFF_BASE_S" to "0",
                    ),
            )
        try {
            // Wait until the real proxy warms up and /api/status answers 200 warm.
            awaitCondition(15_000L, "real proxy never became warm") {
                runCatching {
                    val (code, body) = httpGet(sandbox.proxyPort, "/api/status")
                    code == 200 && body.contains("\"engine_state\": \"warm\"")
                }.getOrDefault(false)
            }
            val pidFile = File(sandbox.control, "engine.pid")
            val firstPid = pidFile.readText().trim().toLong()

            // Simulate Android LMK SIGKILL on the engine process (exit 137).
            assertEquals(0, ProcessBuilder("kill", "-9", firstPid.toString()).start().waitFor())

            // Supervisor must stay alive, clean pid+socket, record recoverable crash status, and keep proxy serving.
            awaitCondition(10_000L, "crash status was not written") {
                readStatus(sandbox).contains("\"state\":\"crashed\"")
            }
            assertTrue(proc.isAlive, "session script must stay alive across an engine crash")
            assertFalse(pidFile.exists(), "engine.pid must be cleared after crash")
            assertFalse(sandbox.engineSocket.exists(), "stale engine unix socket must be removed after crash")

            val statusJson = readStatus(sandbox)
            assertTrue(statusJson.contains("\"recoverable\":true"), statusJson)
            assertTrue(statusJson.contains("\"exit_code\":137"), statusJson)
            assertTrue(statusJson.contains("\"crashes\":1"), statusJson)
            assertTrue(statusJson.contains("\"reason\":\"sigkill_lmk\""), statusJson)
            assertTrue(stderrFile.readText().contains("low-memory killer"), stderrFile.readText())

            // The real qwen-demo-server.py is still alive and answering HTTP requests.
            // Since r20/durability-storage the proxy reports a *recoverable* engine crash as
            // HTTP 200 carrying the structured lifecycle fields (engine_state cold, state
            // crashed), so the chat stays usable and the next message relaunches the engine.
            // Only an unrecoverable crash-limit stop still answers 503.
            val (statusCode, statusBody) = httpGet(sandbox.proxyPort, "/api/status")
            assertEquals(200, statusCode, statusBody)
            assertTrue(statusBody.contains("\"state\": \"crashed\""), statusBody)
            assertTrue(statusBody.contains("\"recoverable\": true"), statusBody)
            assertTrue(statusBody.contains("\"exit_code\": 137"), statusBody)
            assertTrue(statusBody.contains("\"reason\": \"sigkill_lmk\""), statusBody)
            val (modelsCode, modelsBody) = httpGet(sandbox.proxyPort, "/api/models")
            assertEquals(200, modelsCode, modelsBody)
            assertTrue(modelsBody.contains("\"engine_up\": false"), modelsBody)

            // Writing engine.want relaunches the engine and /api/status recovers to 200.
            File(sandbox.control, "engine.want").writeText("1\n")
            awaitCondition(10_000L, "engine did not relaunch on engine.want") {
                launchCount(sandbox) == 2 && readStatus(sandbox).contains("\"state\":\"running\"")
            }
            awaitCondition(10_000L, "proxy did not recover to 200 after relaunch") {
                runCatching { httpGet(sandbox.proxyPort, "/api/status").first == 200 }.getOrDefault(false)
            }
            val secondPid = pidFile.readText().trim().toLong()
            assertNotEquals(firstPid, secondPid)
        } finally {
            stopProcess(proc)
        }
    }

    @Test
    fun `release marker escalates SIGTERM to SIGKILL and treats exit cleanly without crash count`() {
        val sandbox =
            createSandbox(
                name = "release-escalate",
                useRealProxy = false,
                llamaShimBody =
                    """
                    trap '' TERM
                    echo x >> "${'$'}HOME/llama-launches"
                    while true; do sleep 0.2; done
                    """.trimIndent(),
            )
        val (proc, stderrFile) =
            startScript(
                sandbox,
                extraEnv = mapOf("OMDROID_AI_ENGINE_STOP_WAIT_S" to "1"),
            )
        try {
            val pidFile = File(sandbox.control, "engine.pid")
            awaitCondition(10_000L, "engine did not start") { pidFile.isFile && launchCount(sandbox) == 1 }

            // Exercise the exact host->guest marker writer from ProotService.
            val fakeRoot = File(sandbox.root, "fake-rootfs")
            val homeLink = File(fakeRoot, "home/omarchy").apply { parentFile?.mkdirs() }
            java.nio.file.Files.createSymbolicLink(homeLink.toPath(), sandbox.home.toPath())
            EngineMemoryRelease.writeReleaseMarker(fakeRoot, epochSeconds = 1_700_000_001L)

            awaitCondition(10_000L, "release did not escalate and stop engine") {
                !pidFile.exists() && readStatus(sandbox).contains("\"state\":\"cold\"")
            }
            assertTrue(proc.isAlive, "session must stay alive after release")
            val statusJson = readStatus(sandbox)
            assertTrue(statusJson.contains("\"reason\":\"released\""), statusJson)
            assertTrue(statusJson.contains("\"crashes\":0"), statusJson)
            assertTrue(statusJson.contains("\"recoverable\":true"), statusJson)
            val errText = stderrFile.readText()
            assertTrue(errText.contains("ignored SIGTERM after 1s; sending SIGKILL"), errText)
            assertFalse(errText.contains("low-memory killer"), "release SIGKILL must not be reported as an LMK crash: $errText")

            // Next engine.want relaunches cleanly.
            File(sandbox.control, "engine.want").writeText("1\n")
            awaitCondition(10_000L, "released engine did not relaunch on engine.want") {
                launchCount(sandbox) == 2 && pidFile.isFile
            }
        } finally {
            stopProcess(proc)
        }
    }

    @Test
    fun `engine crash while release marker is present still exits cleanly without crash count`() {
        val sandbox =
            createSandbox(
                name = "crash-with-release",
                useRealProxy = false,
                llamaShimBody =
                    """
                    trap '' TERM
                    echo x >> "${'$'}HOME/llama-launches"
                    # Wait until release marker exists, then die with SIGKILL (exit 137)
                    # to simulate a crash racing with an in-flight release.
                    while [ ! -f "${'$'}HOME/.local/state/omdroid/engine/engine.release" ]; do sleep 0.05; done
                    kill -9 "${'$'}${'$'}"
                    """.trimIndent(),
            )
        val (proc, stderrFile) =
            startScript(
                sandbox,
                extraEnv = mapOf("OMDROID_AI_ENGINE_STOP_WAIT_S" to "2"),
            )
        try {
            val pidFile = File(sandbox.control, "engine.pid")
            awaitCondition(10_000L, "engine did not start") { pidFile.isFile && launchCount(sandbox) == 1 }
            File(sandbox.control, "engine.release").writeText("1\n")

            awaitCondition(10_000L, "crash-during-release did not settle to cold") {
                !pidFile.exists() && readStatus(sandbox).contains("\"state\":\"cold\"")
            }
            assertTrue(proc.isAlive, "session must stay alive after crash with release marker")
            val statusJson = readStatus(sandbox)
            assertTrue(statusJson.contains("\"reason\":\"released\""), statusJson)
            assertTrue(statusJson.contains("\"crashes\":0"), statusJson)
            assertTrue(statusJson.contains("\"exit_code\":137"), statusJson)
            assertFalse(File(sandbox.control, "engine.release").exists())
            assertFalse(stderrFile.readText().contains("low-memory killer"), stderrFile.readText())
        } finally {
            stopProcess(proc)
        }
    }

    @Test
    fun `repeated crashes back off and stop auto-relaunching at the crash cap`() {
        val sandbox =
            createSandbox(
                name = "crash-cap",
                useRealProxy = false,
                llamaShimBody =
                    """
                    echo x >> "${'$'}HOME/llama-launches"
                    exit 42
                    """.trimIndent(),
            )
        val (proc, _) =
            startScript(
                sandbox,
                extraEnv =
                    mapOf(
                        "OMDROID_AI_ENGINE_MAX_CRASHES" to "3",
                        "OMDROID_AI_ENGINE_BACKOFF_BASE_S" to "2",
                        "OMDROID_AI_ENGINE_BACKOFF_MAX_S" to "3",
                    ),
            )
        try {
            // Crash 1 -> recoverable, backoff_s=2.
            awaitCondition(10_000L, "crash 1 status missing") {
                readStatus(sandbox).contains("\"crashes\":1")
            }
            assertTrue(readStatus(sandbox).contains("\"state\":\"crashed\""), readStatus(sandbox))
            assertTrue(readStatus(sandbox).contains("\"exit_code\":42"), readStatus(sandbox))
            assertTrue(readStatus(sandbox).contains("\"backoff_s\":2"), readStatus(sandbox))

            // Want -> launch 2 (honours >= 1s of the 2s integer-second backoff) -> crash 2, backoff_s=3 (bounded by max).
            val beforeWant2 = System.nanoTime()
            File(sandbox.control, "engine.want").writeText("1\n")
            awaitCondition(10_000L, "crash 2 status missing") {
                launchCount(sandbox) == 2 && readStatus(sandbox).contains("\"crashes\":2")
            }
            val elapsed2Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beforeWant2)
            assertTrue(elapsed2Ms >= 900L, "expected backoff delay before launch 2, got ${elapsed2Ms}ms")
            assertTrue(readStatus(sandbox).contains("\"backoff_s\":3"), readStatus(sandbox))

            // Want -> launch 3 -> crash 3 hits cap -> failed, recoverable=false.
            File(sandbox.control, "engine.want").writeText("1\n")
            awaitCondition(10_000L, "crash cap failed status missing") {
                launchCount(sandbox) == 3 && readStatus(sandbox).contains("\"state\":\"failed\"")
            }
            val failedStatus = readStatus(sandbox)
            assertTrue(failedStatus.contains("\"recoverable\":false"), failedStatus)
            assertTrue(failedStatus.contains("\"reason\":\"crash_limit\""), failedStatus)
            assertTrue(failedStatus.contains("\"crashes\":3"), failedStatus)
            assertTrue(proc.isAlive, "proxy session remains alive in stable failed state")

            // Further engine.want requests must NOT launch a 4th attempt.
            val wantFile = File(sandbox.control, "engine.want")
            wantFile.writeText("1\n")
            awaitCondition(5_000L, "capped engine.want was not consumed") { !wantFile.exists() }
            Thread.sleep(700)
            assertEquals(3, launchCount(sandbox), "must not relaunch once crash cap is reached")
            assertTrue(readStatus(sandbox).contains("\"state\":\"failed\""), readStatus(sandbox))
        } finally {
            stopProcess(proc)
        }
    }

    @Test
    fun `engine restart stops a hung engine, resets crash cap, and relaunches`() {
        val sandbox =
            createSandbox(
                name = "restart-marker",
                useRealProxy = false,
                llamaShimBody =
                    """
                    echo x >> "${'$'}HOME/llama-launches"
                    if [ -f "${'$'}HOME/crash-mode" ]; then
                        exit 7
                    fi
                    trap '' TERM
                    while true; do sleep 0.2; done
                    """.trimIndent(),
            )
        val (proc, stderrFile) =
            startScript(
                sandbox,
                extraEnv =
                    mapOf(
                        "OMDROID_AI_ENGINE_STOP_WAIT_S" to "1",
                        "OMDROID_AI_ENGINE_MAX_CRASHES" to "2",
                        "OMDROID_AI_ENGINE_BACKOFF_BASE_S" to "0",
                    ),
            )
        try {
            val pidFile = File(sandbox.control, "engine.pid")
            awaitCondition(10_000L, "initial launch did not start") { pidFile.isFile && launchCount(sandbox) == 1 }
            val firstPid = pidFile.readText().trim()

            // Restart while running (and ignoring SIGTERM): must escalate to SIGKILL and relaunch with a new PID.
            File(sandbox.control, "engine.restart").writeText("1\n")
            awaitCondition(10_000L, "engine did not restart") {
                launchCount(sandbox) == 2 && pidFile.isFile && pidFile.readText().trim() != firstPid
            }
            assertFalse(File(sandbox.control, "engine.restart").exists())
            assertTrue(stderrFile.readText().contains("ignored SIGTERM after 1s; sending SIGKILL"), stderrFile.readText())
            // The relaunched PID appears before the supervisor records `running` + a reset crash
            // count, so await the settled state rather than sampling a transient `restarting`.
            awaitCondition(10_000L, "engine status did not settle to running with a reset crash cap") {
                val settled = readStatus(sandbox)
                settled.contains("\"state\":\"running\"") && settled.contains("\"crashes\":0")
            }

            // Switch shim to crash-mode and hit the crash cap (2 crashes).
            val crashMode = File(sandbox.home, "crash-mode").apply { writeText("1\n") }
            val secondPid = pidFile.readText().trim()
            assertEquals(0, ProcessBuilder("kill", "-9", secondPid).start().waitFor())
            awaitCondition(10_000L, "crash 1 not recorded") { readStatus(sandbox).contains("\"crashes\":1") }
            File(sandbox.control, "engine.want").writeText("1\n")
            awaitCondition(10_000L, "crash cap not reached") {
                launchCount(sandbox) == 3 && readStatus(sandbox).contains("\"state\":\"failed\"")
            }

            // Now clear crash-mode and write engine.restart: must reset cap and relaunch cleanly.
            crashMode.delete()
            File(sandbox.control, "engine.restart").writeText("1\n")
            awaitCondition(10_000L, "engine.restart did not recover from failed state") {
                launchCount(sandbox) == 4 && pidFile.isFile && readStatus(sandbox).contains("\"state\":\"running\"")
            }
            assertTrue(readStatus(sandbox).contains("\"crashes\":0"), readStatus(sandbox))
        } finally {
            stopProcess(proc)
        }
    }
}
