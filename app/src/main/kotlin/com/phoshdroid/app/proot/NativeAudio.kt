package com.phoshdroid.app.proot

import java.io.File
import java.util.concurrent.TimeUnit

/** One native Android audio output owned by the guest service, at unity gain. */
internal class NativeAudio(
    private val directory: File,
    private val launch: (ProcessBuilder) -> Process = ProcessBuilder::start,
    private val signal: (Int, Int) -> Unit = android.os.Process::sendSignal,
    private val log: (String) -> Unit,
) : Stoppable {
    @Volatile private var retired = false
    private var process: Process? = null

    @Synchronized fun start(prefix: File) {
        if (retired || process != null) return
        val binary = File(prefix, "bin/pulseaudio")
        if (!binary.isFile) {
            log("audio: bundled pulseaudio is missing")
            return
        }
        // Outside the guest's shared /tmp: its symlinks cannot redirect host log/state writes.
        val runtime = File(directory, "run").apply { mkdirs() }
        val state = File(directory, "state").apply { mkdirs() }
        val config = File(directory, "config").apply { mkdirs() }
        File(config, "pulse").mkdirs()
        try {
            val modules = File(prefix, "lib/pulseaudio/modules")
            val command = mutableListOf(
                "/system/bin/linker64", binary.absolutePath,
                "-n", "--daemonize=no", "--fail=yes", "--use-pid-file=no",
                "--exit-idle-time=-1", "--disable-shm=yes", "--enable-memfd=no",
                "--dl-search-path=${modules.absolutePath}",
            )
            // This PulseAudio build can hang closing AAudio on idle. Its OpenSL ES sink
            // stops and restarts one player. Preserve the sink name used by the guest.
            if (File(modules, "module-sles-sink.so").isFile &&
                File(modules, "module-suspend-on-idle.so").isFile
            ) {
                command += "--load=module-sles-sink sink_name=AAudio_sink rate=48000 latency=20"
                // -n bypasses default.pa, so load idle suspension explicitly.
                command += "--load=module-suspend-on-idle timeout=5"
            } else {
                command += "--load=module-aaudio-sink"
            }
            command += "--load=module-native-protocol-tcp listen=127.0.0.1 port=4715 auth-ip-acl=127.0.0.1"
            val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(File(directory, "server.log")).apply {
                environment().putAll(mapOf(
                    "LD_LIBRARY_PATH" to "${prefix.absolutePath}/lib",
                    "PULSE_RUNTIME_PATH" to runtime.absolutePath,
                    "PULSE_STATE_PATH" to state.absolutePath,
                    "PULSE_CONFIG_PATH" to config.absolutePath,
                    "XDG_CONFIG_HOME" to config.absolutePath,
                    "TMPDIR" to "${prefix.absolutePath}/tmp",
                ))
            }
            if (retired) return
            val child = launch(builder)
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

    // Detach on the main thread without waiting for a concurrent spawn. The coordinator
    // checks isAlive on its stop worker and drains this child before starting a new desktop.
    fun retire(): NamedStoppable {
        retired = true
        return NamedStoppable("NativeAudioStop", this)
    }

    override val isAlive: Boolean
        @Synchronized get() = process?.isAlive == true

    override fun destroy() {
        process?.destroy()
    }

    override fun destroyForcibly() {
        val child = process ?: return
        // On Android destroyForcibly() can repeat SIGTERM. Signal only our own live,
        // non-daemonized server. Never enumerate processes or kill by executable name.
        val pid = ProcTree.pidOf(child)
        if (!child.isAlive) return
        if (pid > 0) signal(pid, JavaProcessStoppable.SIGKILL) else child.destroyForcibly()
    }

    override fun waitFor(ms: Long): Boolean = process?.waitFor(ms, TimeUnit.MILLISECONDS) != false
}
