package com.phoshdroid.app.ai

import java.util.Locale

/** The single-word session status shown in the compressed masthead bar — never a sentence. */
enum class TensorFoldSessionStatus(val label: String) {
    STOPPED("STOPPED"),
    STARTING("STARTING"),
    RUNNING("RUNNING"),
}

/**
 * Pure presentation state for the compressed masthead's single start/stop icon button.
 *
 * The button uses JetBrains Mono geometric glyphs (`▶` to start, `■` to stop — no icon font, no
 * word). While [TensorFoldSessionStatus.STARTING], the control stays disabled and exposes a busy
 * state description for accessibility.
 */
data class StartStopControlState(
    val status: TensorFoldSessionStatus,
    val glyph: String,
    val enabled: Boolean,
    val busy: Boolean,
    val isStopAction: Boolean,
)

/**
 * Pure, JVM-testable rules for the compressed masthead bar: the 24-hour clock format and the
 * single-word status + icon-button state mapping.
 */
object TensorFoldMasthead {
    /** Mono play glyph (U+25B6), present in JetBrains Mono 2.304. */
    const val PLAY_GLYPH: String = "\u25B6"

    /** Mono stop glyph (U+25A0), present in JetBrains Mono 2.304. */
    const val STOP_GLYPH: String = "\u25A0"

    /** 24-hour clock, zero-padded, minutes only — `21:04`, `09:05`, `00:00`. */
    fun clock(hour24: Int, minute: Int): String {
        require(hour24 in 0..23) { "hour out of range: $hour24" }
        require(minute in 0..59) { "minute out of range: $minute" }
        return String.format(Locale.US, "%02d:%02d", hour24, minute)
    }

    /**
     * Maps the live launch flags onto the compressed bar's single-word status and icon-button state.
     *
     * - [startInProgress]: `STARTING`, disabled, busy (`stateDescription` set).
     * - [headlessRunning]: `RUNNING`, enabled `■` stop action.
     * - Otherwise: `STOPPED`, `▶` start action enabled only when [canStart] (an installed model is selected).
     */
    fun startStopState(
        startInProgress: Boolean,
        headlessRunning: Boolean,
        canStart: Boolean,
    ): StartStopControlState =
        when {
            startInProgress ->
                StartStopControlState(
                    status = TensorFoldSessionStatus.STARTING,
                    glyph = PLAY_GLYPH,
                    enabled = false,
                    busy = true,
                    isStopAction = false,
                )
            headlessRunning ->
                StartStopControlState(
                    status = TensorFoldSessionStatus.RUNNING,
                    glyph = STOP_GLYPH,
                    enabled = true,
                    busy = false,
                    isStopAction = true,
                )
            else ->
                StartStopControlState(
                    status = TensorFoldSessionStatus.STOPPED,
                    glyph = PLAY_GLYPH,
                    enabled = canStart,
                    busy = false,
                    isStopAction = false,
                )
        }
}
