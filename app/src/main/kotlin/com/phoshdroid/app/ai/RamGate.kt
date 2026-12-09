package com.phoshdroid.app.ai

import java.util.Locale
import kotlin.math.ceil

/**
 * Three-way outcome of checking Android memory before starting a TensorFold model:
 * - [Proceed]: plenty of immediately available RAM (`availMem >= weights + 1.5 GiB`).
 * - [ProceedWithWarning]: immediately available RAM is below `weights + 1.5 GiB`, but the weights
 *   fit the device's total memory with Android cache eviction (`weights + 0.5 <= totalMem * 0.75`).
 * - [Block]: weights cannot fit the device even with eviction (`weights + 0.5 > totalMem * 0.75`).
 */
sealed class RamCheckResult {
    abstract val availableGib: Double
    abstract val totalGib: Double
    abstract val requiredAvailableGib: Double

    data class Proceed(
        override val availableGib: Double,
        override val totalGib: Double,
        override val requiredAvailableGib: Double,
    ) : RamCheckResult()

    data class ProceedWithWarning(
        override val availableGib: Double,
        override val totalGib: Double,
        override val requiredAvailableGib: Double,
        val message: String,
    ) : RamCheckResult()

    data class Block(
        override val availableGib: Double,
        override val totalGib: Double,
        override val requiredAvailableGib: Double,
        val maxDeviceBudgetGib: Double,
        val message: String,
    ) : RamCheckResult()
}

/**
 * Pure memory gate for headless TensorFold inference sessions.
 *
 * Weights are memory-mapped and Android evicts cached apps/page cache under allocation pressure,
 * so `availMem < weights + 1.5 GiB` is a warning with user confirmation rather than a hard block
 * whenever `weights + 0.5 GiB <= totalMem * 0.75`. Only models that cannot fit the device's total
 * memory even with eviction are blocked.
 */
object RamGate {
    const val BYTES_PER_GIB: Long = 1024L * 1024L * 1024L
    const val HEADROOM_GIB: Double = 1.5
    const val MIN_OVERHEAD_GIB: Double = 0.5
    const val TOTAL_MEM_BUDGET_FRACTION: Double = 0.75

    fun requiredGib(weightsGib: Double): Double {
        require(weightsGib.isFinite() && weightsGib >= 0.0) {
            "weightsGib must be a non-negative finite number (got $weightsGib)"
        }
        return weightsGib + HEADROOM_GIB
    }

    /**
     * RAM the gate requires for [model]: [ModelEntry.ramGib] plus [HEADROOM_GIB].
     *
     * Use this, never [requiredGib] with [ModelEntry.weightsGib], for anything shown to the user. A
     * llama.cpp entry pages its experts from flash, so its footprint is `resident_gib` (4.5 GiB for
     * Qwen4-35B-A3B), not its 21.79 GiB of files: deriving the requirement from the file size claimed
     * 23.29 GiB of free RAM for a model that starts in 6.00 GiB, and contradicted the start dialog.
     */
    fun requiredGibFor(model: ModelEntry): Double = requiredGib(model.ramGib)

    /** Exact byte threshold corresponding to `(weightsGib + HEADROOM_GIB) GiB`, rounded up. */
    fun requiredBytes(weightsGib: Double): Long =
        ceil(requiredGib(weightsGib) * BYTES_PER_GIB).toLong()

    /** Maximum model + minimal runtime overhead budget that fits on a device of [totalMemBytes]. */
    fun maxDeviceBudgetGib(totalMemBytes: Long): Double =
        (totalMemBytes.coerceAtLeast(0L).toDouble() / BYTES_PER_GIB) * TOTAL_MEM_BUDGET_FRACTION

    /** True when the checkpoint fits the device in principle (`weights + 0.5 <= total * 0.75`). */
    fun fitsTotalMemory(
        weightsGib: Double,
        totalMemBytes: Long,
    ): Boolean {
        require(weightsGib.isFinite() && weightsGib >= 0.0) {
            "weightsGib must be a non-negative finite number (got $weightsGib)"
        }
        return (weightsGib + MIN_OVERHEAD_GIB) <= maxDeviceBudgetGib(totalMemBytes)
    }

    fun check(
        availMemBytes: Long,
        totalMemBytes: Long,
        weightsGib: Double,
        modelName: String? = null,
    ): RamCheckResult {
        val reqAvailGib = requiredGib(weightsGib)
        val reqAvailBytes = requiredBytes(weightsGib)
        val availGib = availMemBytes.coerceAtLeast(0L).toDouble() / BYTES_PER_GIB
        val totalGib = totalMemBytes.coerceAtLeast(0L).toDouble() / BYTES_PER_GIB
        val maxBudgetGib = maxDeviceBudgetGib(totalMemBytes)
        val subject = if (modelName.isNullOrBlank()) "this model" else modelName

        if (!fitsTotalMemory(weightsGib, totalMemBytes)) {
            val minNeededGib = weightsGib + MIN_OVERHEAD_GIB
            val message =
                String.format(
                    Locale.US,
                    "Not enough device RAM to run %s: %.2f GiB weights (+ %.1f GiB overhead = %.2f GiB) " +
                        "exceeds this device's %.2f GiB total RAM budget (75%% = %.2f GiB). Choose a smaller model.",
                    subject,
                    weightsGib,
                    MIN_OVERHEAD_GIB,
                    minNeededGib,
                    totalGib,
                    maxBudgetGib,
                )
            return RamCheckResult.Block(
                availableGib = availGib,
                totalGib = totalGib,
                requiredAvailableGib = reqAvailGib,
                maxDeviceBudgetGib = maxBudgetGib,
                message = message,
            )
        }

        if (availMemBytes >= reqAvailBytes) {
            return RamCheckResult.Proceed(
                availableGib = availGib,
                totalGib = totalGib,
                requiredAvailableGib = reqAvailGib,
            )
        }

        val warningMessage =
            String.format(
                Locale.US,
                "Free RAM is tight for %s: %.2f GiB free right now (%.2f GiB recommended for %.2f GiB weights + %.1f GiB headroom), " +
                    "out of %.2f GiB total RAM. Starting anyway relies on Android evicting background apps and caches; " +
                    "other apps may close or reload while the model runs.",
                subject,
                availGib,
                reqAvailGib,
                weightsGib,
                HEADROOM_GIB,
                totalGib,
            )
        return RamCheckResult.ProceedWithWarning(
            availableGib = availGib,
            totalGib = totalGib,
            requiredAvailableGib = reqAvailGib,
            message = warningMessage,
        )
    }

    fun check(
        availMemBytes: Long,
        totalMemBytes: Long,
        model: ModelEntry,
    ): RamCheckResult =
        check(
            availMemBytes = availMemBytes,
            totalMemBytes = totalMemBytes,
            weightsGib = model.ramGib,
            modelName = model.name,
        )
}
