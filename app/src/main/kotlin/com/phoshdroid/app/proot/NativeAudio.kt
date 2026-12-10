package com.phoshdroid.app.proot

import java.io.File

/** One native Android audio output owned by the guest service, at unity gain. */
class NativeAudio(private val prefix: File, private val log: (String) -> Unit) {
    private var process: Process? = null

    @Synchronized fun start() {
        if (process?.isAlive == true) return
        val binary = File(prefix, "bin/pulseaudio")
        if (!binary.isFile) {
            log("audio: bundled pulseaudio is missing")
            return
        }
        // Outside the guest's shared /tmp: its symlinks cannot redirect host log/state writes.
        val directory = File(prefix.parentFile, "audio")
        val runtime = File(directory, "run").apply { mkdirs() }
        val state = File(directory, "state").apply { mkdirs() }
        val config = File(directory, "config").apply { mkdirs() }
        File(config, "pulse").mkdirs()
        val modules = File(prefix, "lib/pulseaudio/modules")
        try {
            val child = ProcessBuilder(
                listOf(
                    "/system/bin/linker64", binary.absolutePath,
                    "-n", "--daemonize=no", "--fail=yes", "--use-pid-file=no",
                    "--exit-idle-time=-1", "--disable-shm=yes", "--enable-memfd=no",
                    "--dl-search-path=${modules.absolutePath}",
                    "--load=module-aaudio-sink",
                    "--load=module-native-protocol-tcp listen=127.0.0.1 port=4715 auth-ip-acl=127.0.0.1",
                ) + suspendOnIdle(modules),
            ).redirectErrorStream(true).redirectOutput(File(directory, "server.log")).apply {
                environment().putAll(mapOf(
                    "LD_LIBRARY_PATH" to "${prefix.absolutePath}/lib",
                    "PULSE_RUNTIME_PATH" to runtime.absolutePath,
                    "PULSE_STATE_PATH" to state.absolutePath,
                    "PULSE_CONFIG_PATH" to config.absolutePath,
                    "XDG_CONFIG_HOME" to config.absolutePath,
                    "TMPDIR" to "${prefix.absolutePath}/tmp",
                ))
            }.start()
            process = child
            Thread({
                val code = child.waitFor()
                log("audio: native output exited ($code)")
            }, "NativeAudioMonitor").apply { isDaemon = true; start() }
            log("audio: started native Android output")
        } catch (error: Exception) {
            log("audio: could not start native output: ${error.message}")
        }
    }

    /**
     * Issue #10: without it the AAudio sink kept an Android output stream started all the time,
     * playing silence, so the audio path and a CPU core never slept (measured: pulseaudio about a
     * quarter of a core and audioserver busy on an idle desktop, AAudio `state:started` in
     * `dumpsys audio`). module-suspend-on-idle suspends the sink, and with it the stream, once no
     * guest stream has played for [IDLE_SECONDS]. Loaded only if it is there: with `--fail=yes` a
     * missing module would stop audio altogether.
     */
    private fun suspendOnIdle(modules: File): List<String> =
        if (File(modules, "module-suspend-on-idle.so").isFile) listOf("--load=module-suspend-on-idle timeout=$IDLE_SECONDS")
        else emptyList<String>().also { log("audio: module-suspend-on-idle missing; the output stays open") }

    @Synchronized fun stop() {
        val child = process ?: return
        process = null
        ProcessStop.stopAsync("NativeAudioStop", JavaProcessStoppable(child), 1000, 1000) {
            log("audio: native output stopped ($it)")
        }
    }

    private companion object {
        const val IDLE_SECONDS = 5
    }
}
