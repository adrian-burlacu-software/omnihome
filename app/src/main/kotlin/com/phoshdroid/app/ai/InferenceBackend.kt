package com.phoshdroid.app.ai

/**
 * Which inference engine serves a catalogue entry: the `backend` field of `models.json`.
 *
 * An entry without the field is [TENSORFOLD], so every entry written before the field existed keeps
 * its meaning and its launch path (docs/omarchy/llamacpp-backend.md).
 */
enum class InferenceBackend(
    val catalogueName: String,
) {
    /** TensorFold's `vulkan_tf serve` on 8080: MLX safetensors that must fit in memory. */
    TENSORFOLD("tensorfold"),

    /** llama.cpp's `llama-server` with the smolmaxxing expert pager: a GGUF larger than RAM, experts read from flash. */
    LLAMACPP("llamacpp"),
    ;

    companion object {
        /** Resolves the `backend` field: null (absent) is [TENSORFOLD]; an unknown name is an error, never a guess. */
        fun fromCatalogue(raw: String?): InferenceBackend {
            if (raw == null) return TENSORFOLD
            return entries.firstOrNull { it.catalogueName == raw }
                ?: throw IllegalArgumentException(
                    "unknown backend '$raw' (expected ${entries.joinToString(" or ") { "'${it.catalogueName}'" }})",
                )
        }
    }
}

/** The smolmaxxing expert-pager knobs of a GGUF entry (`pager` in `models.json`), exported as `GGML_MOE_*`. */
data class MoePagerSpec(
    /** `GGML_MOE_POOL`: routed experts kept resident per layer. */
    val pool: Int,
    /** `GGML_MOE_BIAS`: router bias toward resident experts. Lossy: it changes which experts run. */
    val bias: Double,
    /** `GGML_MOE_READERS`: parallel O_DIRECT expert reads. */
    val readers: Int,
    /** `GGML_MOE_OVERLAP`: overlap a layer's expert misses with compute instead of blocking thread 0. */
    val overlap: Boolean = false,
)

/** The llama.cpp-only fields of an entry whose backend is [InferenceBackend.LLAMACPP]. */
data class LlamaCppSpec(
    /** The GGUF passed to `-m`: the first shard; llama.cpp opens the `-0000N-of-0000M` shards beside it. */
    val modelFile: String,
    /** `-c`: the context size in tokens. */
    val context: Int,
    /** `-ub`: the physical batch. Small, because the tokens of one ubatch can select every expert of a layer. */
    val ubatch: Int,
    /** RAM the server keeps resident (dense weights, expert pool, KV): what the RAM gate checks, not the file size. */
    val residentGib: Double,
    val pager: MoePagerSpec,
) {
    companion object {
        const val DEFAULT_UBATCH = 8
        const val MAX_UBATCH = 512
        const val MAX_CONTEXT = 262_144
        const val MAX_READERS = 16
    }
}
