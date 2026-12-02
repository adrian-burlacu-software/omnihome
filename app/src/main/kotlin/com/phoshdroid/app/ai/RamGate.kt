package com.phoshdroid.app.ai

import java.util.Locale
import kotlin.math.ceil

/** Outcome of checking free Android memory before starting a TensorFold model. */
sealed class RamCheckResult {
    abstract val availableGib: Double
    abstract val requiredGib: Double

    data class Allowed(
        override val availableGib: Double,
        override val requiredGib: Double,
    ) : RamCheckResult()

    data class Refused(
        override val availableGib: Double,
        override val requiredGib: Double,
        val message: String,
    ) : RamCheckResult()
}

/**
 * Pure memory gate for headless inference sessions.
 *
 * Refuses to launch when `availMem < (weights_gib + 1.5) GiB` so the Android low-memory killer
 * does not immediately evict the engine (or the rest of the phone) while weights are uploading.
 */
object RamGate {
    const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L
    const val HEADROOM_GIB: Double = 1.5

    fun requiredGib(weightsGib: Double): Double {
        require(weightsGib.isFinite() && weightsGib >= 0.0) {
            "weightsGib must be a non-negative finite number (got $weightsGib)"
        }
        return weightsGib + HEADROOM_GIB
    }

    /** Exact byte threshold corresponding to `(weightsGib + HEADROOM_GIB) GiB`, rounded up. */
    fun requiredBytes(weightsGib: Double): Long =
        ceil(requiredGib(weightsGib) * BYTES_PER_GIB).toLong()

    fun check(
        availMemBytes: Long,
        weightsGib: Double,
        modelName: String? = null,
    ): RamCheckResult {
        val reqGib = requiredGib(weightsGib)
        val reqBytes = requiredBytes(weightsGib)
        val clampedAvail = availMemBytes.coerceAtLeast(0L)
        val availGib = clampedAvail.toDouble() / BYTES_PER_GIB
        if (availMemBytes < reqBytes) {
            val subject = if (modelName.isNullOrBlank()) "this model" else modelName
            val message =
                String.format(
                    Locale.US,
                    "Not enough free RAM to start %s: %.2f GiB available, need at least %.2f GiB " +
                        "(%.2f GiB weights + %.1f GiB headroom). Close background apps or choose a smaller model.",
                    subject,
                    availGib,
                    reqGib,
                    weightsGib,
                    HEADROOM_GIB,
                )
            return RamCheckResult.Refused(
                availableGib = availGib,
                requiredGib = reqGib,
                message = message,
            )
        }
        return RamCheckResult.Allowed(
            availableGib = availGib,
            requiredGib = reqGib,
        )
    }

    fun check(availMemBytes: Long, model: ModelEntry): RamCheckResult =
        check(availMemBytes = availMemBytes, weightsGib = model.weightsGib, modelName = model.name)
}
