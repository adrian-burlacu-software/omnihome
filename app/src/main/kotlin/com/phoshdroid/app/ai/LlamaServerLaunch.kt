package com.phoshdroid.app.ai

import com.phoshdroid.app.storage.AgentStorageLayout
import java.io.File
import java.math.BigDecimal

/** How many threads `llama-server` runs, and the CPUs it is pinned to (null: the scheduler places them). */
data class ThreadPlan(
    val threads: Int,
    val cpuMask: String? = null,
)

/**
 * Threads from the dock state and the CPU topology.
 *
 * Fast cores are those whose `cpu_capacity` (the kernel's 0-1024 per-core performance scale) is at least
 * [FAST_CORE_FRACTION] of the fastest core's; little cores sit near a quarter. Handheld, at most
 * [HANDHELD_MAX_THREADS] threads run, which keeps cores for Android and the heat down; docked to a
 * display (usually on power), at most [DOCKED_MAX_THREADS]. When every core is fast, or the capacities
 * cannot be read, two cores stay free and placement is left to the scheduler. When some cores are slow,
 * the threads run on the fast ones only (`-C <mask> --cpu-strict 1`): a decode step waits for its slowest
 * thread, and the slow cores are what Android keeps.
 */
object LlamaThreadPlan {
    const val HANDHELD_MAX_THREADS = 4
    const val DOCKED_MAX_THREADS = 6
    const val FAST_CORE_FRACTION = 0.5

    fun decide(
        cpuCapacities: List<Int?>,
        cpuCount: Int,
        docked: Boolean,
    ): ThreadPlan {
        val cores = maxOf(cpuCount, cpuCapacities.size, 1)
        val cap = if (docked) DOCKED_MAX_THREADS else HANDHELD_MAX_THREADS
        val allKnown = cpuCapacities.size == cores && cpuCapacities.all { it != null && it > 0 }
        val top = if (allKnown) cpuCapacities.maxOf { it!! } else 0
        val fast =
            if (allKnown) {
                cpuCapacities.withIndex().filter { (_, capacity) -> capacity!! >= top * FAST_CORE_FRACTION }.map { it.index }
            } else {
                emptyList()
            }
        if (!allKnown || fast.size == cores || fast.any { it >= 64 }) {
            return ThreadPlan(threads = minOf(cap, maxOf(1, cores - 2)))
        }
        val mask = fast.fold(0L) { acc, cpu -> acc or (1L shl cpu) }
        return ThreadPlan(threads = minOf(cap, fast.size), cpuMask = "0x" + java.lang.Long.toHexString(mask))
    }
}

/** One `llama-server` launch: its loopback port (the explicit TCP fallback), its argv and its pager environment. */
data class LlamaServerLaunchSpec(
    val port: Int,
    val args: List<String>,
    val env: Map<String, String>,
)

/**
 * Builds the `llama-server` command line for a [InferenceBackend.LLAMACPP] catalogue entry.
 *
 * Every flag below is a decision with a reason (docs/omarchy/llamacpp-backend.md, "Launch flags"):
 * - `-lm mmap -nr`, always: the weights stay on the file mapping. The CPU repack would copy K-quant
 *   experts into anonymous RAM (an OOM for a model larger than RAM) and leave the pager nothing to register.
 * - `-ub <small>`: one ubatch's tokens can select every expert of a layer, and the pager's pool cannot
 *   shrink below what a batch selects, so a 512-token ubatch makes the whole expert set resident.
 * - `--no-warmup`: llama.cpp warms a MoE model up through every expert, the same blow-up at load.
 * - `-cram 0`: the server's prompt cache otherwise keeps up to 8 GiB of state in RAM.
 * - `-np 1`: one chat, one slot, one KV cache.
 * - `-fit off`: the memory-fitting pass would re-plan the context and batch the catalogue fixed.
 * - `-rea off`: the template thinks by default, and the chat shows only content, at 2-5 tok/s.
 * - `--alias <path>`: `/v1/models` reports the model directory, as `vulkan_tf` does, so the proxy's
 *   active-model lookup works unchanged.
 * - `--host <runtime socket>`: llama-server listens on an AF_UNIX socket in the guest runtime dir.
 *   Loopback TCP to a guest listener hangs on the phone (docs/omarchy/llamacpp-unix-socket.md); the
 *   launch file's `port=` is only the explicit desktop TCP fallback (`OMDROID_AI_ENGINE_TRANSPORT=tcp`).
 */
object LlamaServerLaunch {
    /** The TCP fallback address, and where the app picks the free port recorded for that fallback. */
    const val LOOPBACK_HOST = "127.0.0.1"
    /**
     * Guest-visible models directory where `filesDir/models/agent` is bound read-only during
     * headless sessions ([AgentStorageLayout.GUEST_MODELS_PATH]).
     */
    const val GUEST_MODELS_DIR = AgentStorageLayout.GUEST_MODELS_PATH

    /**
     * The engine socket. `/run/user/1000` is the guest session runtime dir, bound to the app's
     * `<prefix>/tmp/omarchy-runtime` and wiped before every session, so a socket never outlives one.
     */
    const val UNIX_SOCKET_PATH = "/run/user/1000/omdroid-llama.sock"

    /** Bound on the wait for readiness: a cold load maps an 11 GB shard and registers the expert pages. */
    const val READY_TIMEOUT_MS: Long = 300_000L

    fun build(
        entry: ModelEntry,
        port: Int,
        threads: ThreadPlan,
    ): LlamaServerLaunchSpec {
        require(entry.backend == InferenceBackend.LLAMACPP) {
            "${entry.id} is a ${entry.backend.catalogueName} model, not a llama.cpp one"
        }
        val spec = requireNotNull(entry.llamaCpp) { "${entry.id} has no llama.cpp fields" }
        require(port in 1024..65535) { "port must be in 1024..65535 (got $port)" }
        require(threads.threads >= 1) { "threads must be at least 1 (got ${threads.threads})" }
        val args =
            buildList {
                add("-m")
                add("$GUEST_MODELS_DIR/${entry.path}/${spec.modelFile}")
                add("--alias")
                add(entry.path)
                add("--host")
                add(UNIX_SOCKET_PATH)
                add("-lm")
                add("mmap")
                add("-nr")
                add("-c")
                add(spec.context.toString())
                add("-ub")
                add(spec.ubatch.toString())
                add("-np")
                add("1")
                add("-cram")
                add("0")
                add("--no-warmup")
                add("-fit")
                add("off")
                add("-rea")
                add("off")
                add("--no-webui")
                add("-t")
                add(threads.threads.toString())
                threads.cpuMask?.let { mask ->
                    add("-C")
                    add(mask)
                    add("--cpu-strict")
                    add("1")
                }
            }
        val env = LinkedHashMap<String, String>()
        env["GGML_MOE_PAGER"] = "1"
        env["GGML_MOE_POOL"] = spec.pager.pool.toString()
        env["GGML_MOE_BIAS"] = BigDecimal.valueOf(spec.pager.bias).stripTrailingZeros().toPlainString()
        env["GGML_MOE_READERS"] = spec.pager.readers.toString()
        if (spec.pager.overlap) env["GGML_MOE_OVERLAP"] = "1"
        return LlamaServerLaunchSpec(port = port, args = args, env = env)
    }
}

/**
 * `<rootfs>/home/omarchy/.config/omdroid/ai-engine`: the llama.cpp launch the app decided, read line by
 * line (never sourced) by `/etc/phoshdroid/ai/omdroid-ai.sh`. A missing file means TensorFold, exactly as
 * before the file existed, so a TensorFold start deletes it.
 *
 * One item per line: `backend=llamacpp`, `port=<n>`, `env=GGML_MOE_<KEY>=<value>` (the guest exports
 * only `GGML_MOE_*` keys) and `arg=<one argv element>`, in argv order. Lines starting with `#` are comments.
 */
class AiEngineFile(
    private val rootfsDir: File,
) {
    fun write(spec: LlamaServerLaunchSpec) {
        val text = render(spec)
        val file = File(rootfsDir, PATH)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    /** Removes the file so the guest takes the TensorFold path; true when no file is left behind. */
    fun clear(): Boolean {
        val file = File(rootfsDir, PATH)
        return !file.exists() || file.delete()
    }

    /** The port of the llama.cpp launch on disk, or null for TensorFold (no file) or an unreadable file. */
    fun readPort(): Int? =
        try {
            val file = File(rootfsDir, PATH)
            if (!file.isFile) {
                null
            } else {
                parsePort(file.readText())
            }
        } catch (_: Exception) {
            null
        }

    companion object {
        /** Relative to the guest rootfs; `/etc/phoshdroid/ai/omdroid-ai.sh` reads `$HOME/.config/omdroid/ai-engine`. */
        const val PATH = "home/omarchy/.config/omdroid/ai-engine"
        private val ENV_KEY = Regex("GGML_MOE_[A-Z0-9_]+")

        fun render(spec: LlamaServerLaunchSpec): String {
            val sb = StringBuilder()
            sb.append("# Written by Omdroid Agent before a llama.cpp session; read by /etc/phoshdroid/ai/omdroid-ai.sh.\n")
            sb.append("backend=").append(InferenceBackend.LLAMACPP.catalogueName).append('\n')
            sb.append("port=").append(spec.port).append('\n')
            for ((key, value) in spec.env) {
                require(ENV_KEY.matches(key)) { "environment key '$key' is not a GGML_MOE_* key" }
                requireOneLine(value, "environment value of $key")
                sb.append("env=").append(key).append('=').append(value).append('\n')
            }
            for (arg in spec.args) {
                requireOneLine(arg, "argument")
                sb.append("arg=").append(arg).append('\n')
            }
            return sb.toString()
        }

        fun parsePort(text: String): Int? {
            var backend: String? = null
            var port: Int? = null
            for (line in text.lineSequence()) {
                when {
                    line.startsWith("backend=") -> backend = line.removePrefix("backend=")
                    line.startsWith("port=") -> port = line.removePrefix("port=").toIntOrNull()
                }
            }
            return port?.takeIf { backend == InferenceBackend.LLAMACPP.catalogueName && it in 1..65535 }
        }

        private fun requireOneLine(
            value: String,
            what: String,
        ) {
            require(value.isNotEmpty() && value.none { it == '\n' || it == '\r' || it == '\u0000' }) {
                "$what must be one non-empty line: '$value'"
            }
        }
    }
}
